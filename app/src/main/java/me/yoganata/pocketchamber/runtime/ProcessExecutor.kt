package me.yoganata.pocketchamber.runtime

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

data class CommandSpec(
  val command: List<String>,
  val workingDir: File,
  val environment: Map<String, String>,
  val label: String,
  /** Set false for short-lived host helper commands that may run while the server is alive. */
  val sweepRuntimeOrphans: Boolean = true,
)

class ManagedProcess(
  val process: Process,
  val rootPid: Long,
  val pidFile: File,
  val usesProcessGroup: Boolean,
)

class ProcessExecutor(
  private val tmpDir: File,
  private val onLog: (LogLine) -> Unit,
) {
  suspend fun run(spec: CommandSpec): Int =
    coroutineScope {
      onLog(LogLine(LogSource.SYSTEM, "$ ${spec.label}"))
      val managed = start(spec)
      val outJob = launch(Dispatchers.IO) { readStream(managed.process.inputStream, LogSource.STDOUT) }
      val errJob = launch(Dispatchers.IO) { readStream(managed.process.errorStream, LogSource.STDERR) }
      try {
        val exitCode = runInterruptible(Dispatchers.IO) { managed.process.waitFor() }
        outJob.join()
        errJob.join()
        exitCode
      } finally {
        terminate(managed, spec.sweepRuntimeOrphans)
      }
    }

  suspend fun start(spec: CommandSpec): ManagedProcess {
    var started: ManagedProcess? = null
    try {
      return withContext(Dispatchers.IO) {
        if (!tmpDir.isDirectory && !tmpDir.mkdirs() && !tmpDir.isDirectory) {
          throw RuntimeFailure("process", "Unable to create temp directory: ${tmpDir.absolutePath}")
        }
        val pidFile = File(tmpDir, "exec-${UUID.randomUUID()}.pid")
        pidFile.delete()
        // The shell wrapper records its pid and then execs the real binary, preserving that pid.
        // When /system/bin/setsid is available, the wrapper runs as a session/process-group leader
        // so the whole tree can be terminated even after the root process has exited.
        val setsid = File(SETSID_BINARY)
        val usesProcessGroup = setsid.isFile && setsid.canExecute()
        val wrapper = listOf(
          "/system/bin/sh",
          "-c",
          "echo \$\$ > \"\$1\"; shift; exec \"\$@\"",
          "runtime-exec",
          pidFile.absolutePath,
        )
        val launcher = if (usesProcessGroup) listOf(setsid.absolutePath, "-w") + wrapper else wrapper
        val builder = ProcessBuilder(launcher + spec.command)
        builder.directory(spec.workingDir)
        builder.environment().clear()
        builder.environment().putAll(spec.environment)
        builder.redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        val process = try {
          builder.start()
        } catch (e: IOException) {
          throw RuntimeFailure(
            "process",
            "Failed to start ${spec.label}: ${e.message ?: e::class.java.simpleName}",
            "Check that the runtime is installed and executable.",
            e,
          )
        }
        val rootPid = try {
          readPidFile(pidFile)
        } catch (e: CancellationException) {
          process.destroyForcibly()
          pidFile.delete()
          throw e
        } catch (e: Throwable) {
          process.destroyForcibly()
          pidFile.delete()
          if (e is RuntimeFailure) throw e
          throw RuntimeFailure("process", "Failed to read pid for ${spec.label}: ${e.message}", cause = e)
        }
        val result = ManagedProcess(
          process = process,
          rootPid = rootPid,
          pidFile = pidFile,
          usesProcessGroup = usesProcessGroup,
        )
        started = result
        result
      }
    } catch (e: CancellationException) {
      started?.let { terminate(it, spec.sweepRuntimeOrphans) }
      throw e
    }
  }

  fun attachReaders(scope: CoroutineScope, managed: ManagedProcess): List<Job> =
    listOf(
      scope.launch(Dispatchers.IO) { readStream(managed.process.inputStream, LogSource.STDOUT) },
      scope.launch(Dispatchers.IO) { readStream(managed.process.errorStream, LogSource.STDERR) },
    )

  suspend fun terminate(managed: ManagedProcess, sweepRuntimeOrphans: Boolean = true) {
    withContext(NonCancellable + Dispatchers.IO) {
      val rootPid = managed.rootPid
      val descendants = collectDescendants(rootPid)
      val groupAlive = isGroupAlive(rootPid, managed.usesProcessGroup)
      // OpenCode spawns its managed Node server detached, so if the OpenChamber root crashes first
      // it is reparented to init and disappears from the ppid tree. Find any remaining process
      // carrying this app's runtime path and terminate it with the attempt.
      val orphans = if (sweepRuntimeOrphans) collectRuntimeOrphans(rootPid, descendants) else emptyList()
      val knownTargets = LinkedHashSet<Long>().apply {
        addAll(descendants.asReversed())
        addAll(orphans)
      }
      val anyLive = managed.process.isAlive || descendants.any(::isAlive) ||
        knownTargets.any(::isAlive) || groupAlive
      if (!anyLive) {
        managed.pidFile.delete()
        return@withContext
      }
      onLog(
        LogLine(
          LogSource.SYSTEM,
          "[stop] Terminating process tree pid=$rootPid descendants=${descendants.size} " +
            "orphans=${orphans.size} group=${managed.usesProcessGroup}",
        ),
      )
      if (managed.usesProcessGroup) signal(-rootPid, OsConstants.SIGTERM)
      knownTargets.forEach { signal(it, OsConstants.SIGTERM) }
      val deadline = System.currentTimeMillis() + TERMINATE_GRACE_MS
      while (System.currentTimeMillis() < deadline) {
        val survivors = knownTargets.any(::isAlive) || managed.process.isAlive ||
          isGroupAlive(rootPid, managed.usesProcessGroup)
        if (!survivors) break
        Thread.sleep(50)
      }
      // Pick up children or detached processes spawned while SIGTERM was being handled.
      val lateDescendants = collectDescendants(rootPid).filter { it !in knownTargets && isAlive(it) }
      val lateOrphans = if (sweepRuntimeOrphans) {
        collectRuntimeOrphans(rootPid, descendants + knownTargets).filter { it !in knownTargets }
      } else {
        emptyList()
      }
      if (lateDescendants.isNotEmpty() || lateOrphans.isNotEmpty()) {
        onLog(
          LogLine(
            LogSource.SYSTEM,
            "[stop] Found ${lateDescendants.size} late descendant(s) and ${lateOrphans.size} late orphan(s)",
          ),
        )
        knownTargets.addAll(lateDescendants)
        knownTargets.addAll(lateOrphans)
      }
      val survivors = LinkedHashSet<Long>()
      if (isGroupAlive(rootPid, managed.usesProcessGroup)) survivors.add(-rootPid)
      for (pid in knownTargets) {
        if (isAlive(pid)) survivors.add(pid)
      }
      if (managed.process.isAlive) survivors.add(rootPid)
      if (survivors.isNotEmpty()) {
        onLog(LogLine(LogSource.SYSTEM, "[stop] Sending SIGKILL to ${survivors.size} target(s)"))
        survivors.forEach { signal(it, OsConstants.SIGKILL) }
        val remaining = awaitExit(survivors)
        if (remaining.isNotEmpty()) {
          onLog(
            LogLine(
              LogSource.SYSTEM,
              "[stop] Warning: still alive after SIGKILL: ${remaining.joinToString()}",
            ),
          )
        }
      }
      managed.process.destroy()
      try {
        if (!managed.process.waitFor(500, TimeUnit.MILLISECONDS)) {
          managed.process.destroyForcibly()
          managed.process.waitFor(500, TimeUnit.MILLISECONDS)
        }
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
      }
      managed.pidFile.delete()
    }
  }

  private fun awaitExit(targets: Collection<Long>): List<Long> {
    val deadline = System.currentTimeMillis() + SIGKILL_CONFIRM_MS
    while (true) {
      val alive = targets.filter(::isAlive)
      if (alive.isEmpty() || System.currentTimeMillis() >= deadline) return alive
      Thread.sleep(25)
    }
  }

  private fun collectRuntimeOrphans(rootPid: Long, descendants: List<Long>): List<Long> {
    val runtimeRoot = tmpDir.parentFile?.absolutePath ?: return emptyList()
    val skip = HashSet(descendants).apply {
      add(rootPid)
      add(android.os.Process.myPid().toLong())
    }
    val myUid = android.os.Process.myUid()
    val result = ArrayList<Long>()
    val procEntries = File("/proc").listFiles() ?: return emptyList()
    for (entry in procEntries) {
      if (!entry.isDirectory) continue
      val pid = entry.name.toLongOrNull() ?: continue
      if (pid <= 1 || pid in skip) continue
      val uid = try {
        Os.stat(entry.absolutePath).st_uid
      } catch (e: ErrnoException) {
        continue
      }
      if (uid != myUid) continue
      if (isZombie(entry)) continue
      val matches = containsPath(File(entry, "cmdline"), runtimeRoot) ||
        containsPath(File(entry, "environ"), runtimeRoot)
      if (matches && isAlive(pid)) result.add(pid)
    }
    return result
  }

  private fun containsPath(file: File, path: String): Boolean {
    val bytes = try {
      if (!file.isFile) return false
      FileInputStream(file).use { input ->
        val buffer = ByteArray(PROC_READ_LIMIT)
        var total = 0
        while (total < buffer.size) {
          val read = input.read(buffer, total, buffer.size - total)
          if (read < 0) break
          total += read
        }
        buffer.copyOf(total)
      }
    } catch (e: IOException) {
      return false
    }
    return String(bytes, Charsets.ISO_8859_1).contains(path)
  }

  private fun isZombie(entry: File): Boolean =
    try {
      val statText = File(entry, "stat").readText()
      val closeParen = statText.lastIndexOf(')')
      closeParen >= 0 && closeParen + 2 < statText.length && statText[closeParen + 2] == 'Z'
    } catch (e: IOException) {
      true
    }

  private suspend fun readPidFile(pidFile: File): Long {
    val deadline = System.currentTimeMillis() + PID_TIMEOUT_MS
    while (System.currentTimeMillis() < deadline) {
      if (pidFile.isFile) {
        val text = pidFile.readText().trim()
        if (text.isNotEmpty()) {
          return text.toLongOrNull()
            ?: throw RuntimeFailure("process", "Invalid pid file contents: '$text'")
        }
      }
      Thread.sleep(10)
    }
    throw RuntimeFailure("process", "Timed out waiting for child process pid")
  }

  private fun readStream(input: InputStream, source: LogSource) {
    try {
      input.use { stream ->
        BoundedLineReader.read(stream, LogStore.MAX_LINE_CHARS) { line ->
          onLog(LogLine(source, line))
        }
      }
    } catch (e: IOException) {
      onLog(LogLine(LogSource.SYSTEM, "stream read error ($source): ${e.message}"))
    }
  }

  private fun collectDescendants(rootPid: Long): List<Long> {
    // Some Android kernels (for example the Redmi 4A / Android 11 kernel in testing) do not
    // expose /proc/<pid>/task/<tid>/children. Build a ppid map from /proc/<pid>/stat instead;
    // with hidepid the app UID still sees its own processes.
    val childrenByParent = HashMap<Long, MutableList<Long>>()
    val procEntries = File("/proc").listFiles()
      ?: throw RuntimeFailure("process", "Unable to list /proc to find child processes")
    for (entry in procEntries) {
      if (!entry.isDirectory) continue
      val pid = entry.name.toLongOrNull() ?: continue
      val statFile = File(entry, "stat")
      val statText = try {
        if (!statFile.isFile) continue
        statFile.readText()
      } catch (e: IOException) {
        // The process exited between listing /proc and reading its stat file.
        continue
      }
      val closeParen = statText.lastIndexOf(')')
      if (closeParen < 0 || closeParen + 1 >= statText.length) continue
      val fields = statText.substring(closeParen + 1).trim().split(Regex("\\s+"))
      val parentPid = fields.getOrNull(1)?.toLongOrNull() ?: continue
      childrenByParent.getOrPut(parentPid) { ArrayList() }.add(pid)
    }
    val result = ArrayList<Long>()
    val queue = ArrayDeque<Long>()
    val seen = HashSet<Long>()
    queue.add(rootPid)
    seen.add(rootPid)
    while (queue.isNotEmpty()) {
      val parent = queue.removeFirst()
      for (child in childrenByParent[parent].orEmpty()) {
        if (seen.add(child)) {
          result.add(child)
          queue.add(child)
        }
      }
    }
    return result
  }

  private fun isAlive(pid: Long, treatPermissionAsAlive: Boolean = true): Boolean =
    try {
      Os.kill(pid.toInt(), 0)
      true
    } catch (e: ErrnoException) {
      when (e.errno) {
        OsConstants.ESRCH -> false
        else -> treatPermissionAsAlive
      }
    }

  private fun isGroupAlive(rootPid: Long, usesProcessGroup: Boolean): Boolean {
    if (!usesProcessGroup) return false
    return isAlive(-rootPid)
  }

  private fun signal(pid: Long, signal: Int) {
    try {
      Os.kill(pid.toInt(), signal)
    } catch (e: ErrnoException) {
      if (e.errno != OsConstants.ESRCH) {
        onLog(LogLine(LogSource.SYSTEM, "[stop] kill($pid, $signal) failed: errno=${e.errno} ${e.message}"))
      }
    }
  }

  companion object {
    private const val SETSID_BINARY = "/system/bin/setsid"
    private const val PID_TIMEOUT_MS = 3000L
    private const val TERMINATE_GRACE_MS = 1500L
    private const val SIGKILL_CONFIRM_MS = 750L
    private const val PROC_READ_LIMIT = 64 * 1024
  }
}

package me.yoganata.pocketchamber.runtime

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupWaiterTest {
  private fun snapshot() =
    HealthSnapshot(
      status = "ok",
      openChamberVersion = "2.12.0",
      openCodePort = 41234,
      openCodeRunning = true,
      isOpenCodeReady = true,
      openCodeSecureConnection = true,
      openCodeAuthSource = "user-env",
    )

  @Test
  fun waitsForListenerBeforePollingHealth() = runBlocking {
    var fakeNow = 0L
    var listenerChecks = 0
    val attempts = ArrayList<Int>()
    val logs = ArrayList<String>()
    val healthResults = ArrayDeque<HealthResult>(
      listOf(
        HealthResult.NotReady(503, "starting"),
        HealthResult.Healthy(snapshot()),
      ),
    )
    val waiter = StartupWaiter(
      port = 3000,
      isAlive = { true },
      exitCode = { -1 },
      isListening = {
        listenerChecks++
        listenerChecks >= 3
      },
      probeHealth = { healthResults.removeFirst() },
      onConnecting = { attempts.add(it) },
      onLog = { logs.add(it) },
      timeoutMs = 60_000L,
      initialIntervalMs = 500L,
      maxIntervalMs = 2_500L,
      now = { fakeNow },
      waitFor = { fakeNow += it },
    )

    val result = waiter.await() as StartupResult.Ready
    assertEquals("2.12.0", result.snapshot.openChamberVersion)
    assertEquals(3, listenerChecks)
    assertEquals(listOf(1, 2), attempts)
    assertTrue(logs[0].contains("Waiting for OpenChamber to listen"))
    assertTrue(logs[1].contains("is listening on 127.0.0.1:3000"))
    assertTrue(logs[2].contains("Waiting for OpenChamber: HTTP 503: starting"))
  }

  @Test
  fun listenerWaitTimesOutWithoutHealthAttempts() = runBlocking {
    var fakeNow = 0L
    var healthCalls = 0
    val attempts = ArrayList<Int>()
    val logs = ArrayList<String>()
    val waiter = StartupWaiter(
      port = 3000,
      isAlive = { true },
      exitCode = { -1 },
      isListening = { false },
      probeHealth = {
        healthCalls++
        HealthResult.Healthy(snapshot())
      },
      onConnecting = { attempts.add(it) },
      onLog = { logs.add(it) },
      timeoutMs = 2_000L,
      initialIntervalMs = 500L,
      maxIntervalMs = 500L,
      now = { fakeNow },
      waitFor = { fakeNow += it },
    )

    val result = waiter.await() as StartupResult.TimedOut
    assertEquals("server is not listening on 127.0.0.1:3000", result.summary)
    assertEquals(0, healthCalls)
    assertTrue(attempts.isEmpty())
    assertEquals(1, logs.size)
    assertTrue(logs.single().contains("Waiting for OpenChamber to listen"))
  }

  @Test
  fun processExitDuringListenerWaitReturnsExitCode() = runBlocking {
    var listenerChecks = 0
    val waiter = StartupWaiter(
      port = 3000,
      isAlive = { false },
      exitCode = { 7 },
      isListening = {
        listenerChecks++
        true
      },
      probeHealth = { error("health probe must not run after process exit") },
      onConnecting = { error("connecting must not run after process exit") },
      onLog = { error("no logs expected after process exit") },
    )

    val result = waiter.await() as StartupResult.Exited
    assertEquals(7, result.exitCode)
    assertEquals(0, listenerChecks)
  }

  @Test
  fun countsAttemptsAndLogsOnlyChangedHealthDescriptions() = runBlocking {
    var fakeNow = 0L
    val attempts = ArrayList<Int>()
    val logs = ArrayList<String>()
    val healthResults = ArrayDeque<HealthResult>(
      listOf(
        HealthResult.NotReady(null, "Connection refused"),
        HealthResult.NotReady(null, "Connection refused"),
        HealthResult.Healthy(snapshot()),
      ),
    )
    val waiter = StartupWaiter(
      port = 3000,
      isAlive = { true },
      exitCode = { -1 },
      isListening = { true },
      probeHealth = { healthResults.removeFirst() },
      onConnecting = { attempts.add(it) },
      onLog = { logs.add(it) },
      timeoutMs = 60_000L,
      initialIntervalMs = 500L,
      maxIntervalMs = 2_500L,
      now = { fakeNow },
      waitFor = { fakeNow += it },
    )

    val result = waiter.await()
    assertEquals(listOf(1, 2, 3), attempts)
    assertTrue(result is StartupResult.Ready)
    assertEquals(
      logs.count { it.contains("Waiting for OpenChamber: connection failed: Connection refused") },
      1,
    )
  }
}

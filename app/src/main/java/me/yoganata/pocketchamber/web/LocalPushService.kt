package me.yoganata.pocketchamber.web

import android.content.Context
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import org.json.JSONArray
import org.json.JSONObject

/**
 * Loopback HTTPS endpoint that receives RFC 8291 Web Push requests from the local OpenChamber
 * server and turns the decrypted notification payload into a native Android notification.
 */
class LocalPushService(
  context: Context,
  private val notifications: WebNotificationCenter,
) {
  private val appContext = context.applicationContext
  private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val directory = File(appContext.filesDir, "push")
  private val certificateFile = File(directory, "push-cert.pem")
  private val resourceLock = Any()
  private var serverSocket: ServerSocket? = null
  private var executor: ExecutorService? = null
  private var acceptThread: Thread? = null
  private var endpointBase: String? = null
  private var identity: PushKeyPair? = null
  @Volatile
  private var stopping = false

  fun start() {
    synchronized(resourceLock) {
      if (serverSocket != null) return
      stopping = false
      ensureDirectory(directory)
      val pair = loadOrCreateIdentity()
      writeCertificatePem(pair)
      val sslContext = createSslContext(pair)
      val preferred = prefs.getInt(KEY_PORT, DEFAULT_PORT)
      val candidates = if (preferred > 0) listOf(preferred, 0) else listOf(0)
      var bound: SSLServerSocket? = null
      var lastError: IOException? = null
      for (port in candidates) {
        val candidate = sslContext.serverSocketFactory.createServerSocket() as SSLServerSocket
        candidate.needClientAuth = false
        candidate.reuseAddress = true
        try {
          candidate.bind(InetSocketAddress(InetAddress.getByName(LOOPBACK_HOST), port))
          bound = candidate
          break
        } catch (error: IOException) {
          lastError = error
          try {
            candidate.close()
          } catch (_: IOException) {
            // Try the next bind candidate.
          }
        }
      }
      val socket = bound ?: throw IOException(
        "Unable to bind the local push endpoint on $LOOPBACK_HOST: ${lastError?.message ?: "unknown error"}",
      )
      identity = pair
      serverSocket = socket
      endpointBase = "https://$LOOPBACK_HOST:${socket.localPort}"
      prefs.edit().putInt(KEY_PORT, socket.localPort).apply()
      val pool = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "local-push-io").apply { isDaemon = true }
      }
      executor = pool
      val loop = Thread({ acceptLoop(socket, pool) }, "local-push-accept").apply {
        isDaemon = true
      }
      acceptThread = loop
      loop.start()
      Log.i(TAG, "Local push endpoint listening on $endpointBase")
    }
  }

  fun stop() {
    val loop: Thread?
    val socket: ServerSocket?
    val pool: ExecutorService?
    synchronized(resourceLock) {
      stopping = true
      endpointBase = null
      loop = acceptThread
      socket = serverSocket
      pool = executor
      acceptThread = null
      serverSocket = null
      executor = null
    }
    try {
      socket?.close()
    } catch (_: IOException) {
      // The accept loop is already stopping.
    }
    pool?.shutdownNow()
    if (loop != null && loop !== Thread.currentThread()) {
      try {
        loop.join(2000)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
      }
    }
  }

  fun isRunning(): Boolean = synchronized(resourceLock) { serverSocket != null }

  /** PEM file path for NODE_EXTRA_CA_CERTS, or null when the endpoint has not been prepared yet. */
  fun certificateFile(): File? = if (certificateFile.isFile) certificateFile else null

  fun getSubscription(): JSONObject? = synchronized(resourceLock) {
    val base = endpointBase ?: return null
    val record = readRecord() ?: return null
    subscriptionJson(record, base)
  }

  fun subscribe(applicationServerKey: String?): JSONObject = synchronized(resourceLock) {
    val base = endpointBase
      ?: throw IllegalStateException("The local push endpoint is not running.")
    if (!applicationServerKey.isNullOrBlank()) {
      val decoded = try {
        LocalPushCrypto.base64UrlDecode(applicationServerKey)
      } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException("applicationServerKey is not valid base64url.")
      }
      if (decoded.size != 65 || decoded[0] != 4.toByte()) {
        throw IllegalArgumentException("applicationServerKey must be a 65-byte uncompressed P-256 key.")
      }
    }
    val existing = readRecord()
    val record = existing ?: LocalPushCrypto.generatePushKeys().let { material ->
      val created = SubscriptionRecord(
        token = randomToken(),
        publicKeyRaw = material.publicKeyRaw,
        privateKeyPkcs8 = material.privateKeyPkcs8,
        authSecret = material.authSecret,
      )
      writeRecord(created)
      created
    }
    subscriptionJson(record, base)
  }

  fun unsubscribe(endpoint: String?): Boolean = synchronized(resourceLock) {
    val record = readRecord() ?: return false
    val token = endpoint?.let(::tokenFromEndpoint)
    if (token != null && token != record.token) return false
    prefs.edit().remove(KEY_SUBSCRIPTION).commit()
    true
  }

  private fun acceptLoop(socket: ServerSocket, pool: ExecutorService) {
    while (!stopping && !socket.isClosed) {
      val client = try {
        socket.accept()
      } catch (_: SocketException) {
        return
      } catch (error: IOException) {
        if (stopping) return
        Log.w(TAG, "Accept failed on the local push endpoint: ${error.message}")
        continue
      }
      try {
        pool.execute { handleClient(client) }
      } catch (_: RejectedExecutionException) {
        closeQuietly(client)
      }
    }
  }

  private fun handleClient(client: Socket) {
    try {
      client.soTimeout = IO_TIMEOUT_MS
      val input = BufferedInputStream(client.getInputStream())
      val output = BufferedOutputStream(client.getOutputStream())
      val requestLine = readLine(input, MAX_HEADER_BYTES) ?: return
      val parts = requestLine.split(' ')
      if (parts.size < 2) {
        respond(output, 400, "Bad Request")
        return
      }
      val method = parts[0]
      val rawTarget = parts[1]
      val headers = HashMap<String, String>()
      var headerBytes = requestLine.length
      while (true) {
        val line = readLine(input, MAX_HEADER_BYTES - headerBytes) ?: return
        if (line.isEmpty()) break
        headerBytes += line.length + 2
        if (headerBytes > MAX_HEADER_BYTES) {
          respond(output, 431, "Request Header Fields Too Large")
          return
        }
        val separator = line.indexOf(':')
        if (separator <= 0) {
          respond(output, 400, "Bad Request")
          return
        }
        headers[line.substring(0, separator).trim().lowercase()] =
          line.substring(separator + 1).trim()
      }
      if (method != "POST") {
        respond(output, 405, "Method Not Allowed")
        return
      }
      val path = rawTarget.substringBefore('?')
      if (!path.startsWith(PUSH_PATH_PREFIX)) {
        respond(output, 404, "Not Found")
        return
      }
      val token = path.removePrefix(PUSH_PATH_PREFIX)
      if (!TOKEN_PATTERN.matches(token)) {
        respond(output, 404, "Not Found")
        return
      }
      val record = synchronized(resourceLock) { readRecord() }
      if (record == null || record.token != token) {
        respond(output, 410, "Gone")
        return
      }
      val encoding = headers["content-encoding"].orEmpty()
      if (!encoding.equals(CONTENT_ENCODING, ignoreCase = true)) {
        respond(output, 415, "Unsupported Media Type")
        return
      }
      val contentLength = headers["content-length"]?.toLongOrNull()
        ?: run {
          respond(output, 411, "Length Required")
          return
        }
      if (contentLength <= 0L || contentLength > MAX_BODY_BYTES) {
        respond(output, 413, "Payload Too Large")
        return
      }
      val body = ByteArray(contentLength.toInt())
      if (!readExactly(input, body)) {
        respond(output, 400, "Bad Request")
        return
      }
      val plaintext = try {
        LocalPushCrypto.decryptAes128Gcm(
          body = body,
          privateKeyPkcs8 = record.privateKeyPkcs8,
          receiverPublicKeyRaw = record.publicKeyRaw,
          authSecret = record.authSecret,
        )
      } catch (error: Exception) {
        Log.w(TAG, "Rejected encrypted local push request: ${error.message ?: error::class.java.simpleName}")
        respond(output, 400, "Bad Request")
        return
      }
      val payload = try {
        JSONObject(String(plaintext, StandardCharsets.UTF_8))
      } catch (_: Exception) {
        respond(output, 400, "Bad Request")
        return
      }
      deliver(payload)
      respond(output, 201, "Created")
    } catch (error: Exception) {
      Log.w(TAG, "Local push request failed: ${error.message ?: error::class.java.simpleName}")
    } finally {
      closeQuietly(client)
    }
  }

  private fun deliver(payload: JSONObject) {
    val clear = payload.optJSONArray("clear")
    if (clear != null) {
      for (index in 0 until clear.length()) {
        val entry = clear.optString(index, "")
        if (entry.isBlank()) continue
        val separator = entry.lastIndexOf('@')
        val tag = if (separator > 0) entry.substring(0, separator) else entry
        if (tag.isNotBlank()) notifications.closeByTag(tag)
      }
    }
    val title = payload.optString("title", "")
    val body = payload.optString("body", "")
    val tag = payload.optString("tag", "")
    val data = payload.optJSONObject("data")
    val url = data?.optString("url", "")?.takeIf { it.isNotBlank() }
    val nid = data?.opt("nid")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
    val id = when {
      nid != null -> "push-$nid"
      tag.isNotBlank() -> "push-$tag-${System.nanoTime()}"
      else -> "push-${UUID.randomUUID()}"
    }
    notifications.show(id, title, body, tag, silent = false, url = url)
  }

  private fun loadOrCreateIdentity(): PushKeyPair {
    val certFile = File(directory, CERT_FILE)
    val keyFile = File(directory, KEY_FILE)
    if (certFile.isFile && keyFile.isFile) {
      try {
        val certificate = CertificateFactory.getInstance("X.509")
          .generateCertificate(certFile.inputStream()) as java.security.cert.X509Certificate
        val key = KeyFactory.getInstance("RSA")
          .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
        val now = System.currentTimeMillis()
        val validUntil = certificate.notAfter.time
        if (validUntil - now > RENEW_BEFORE_MS && certificate.notBefore.time - now < 24L * 60 * 60 * 1000) {
          return PushKeyPair(
            publicKey = certificate.publicKey,
            privateKey = key,
            certificate = certificate,
            certificateDer = certificate.encoded,
          )
        }
      } catch (error: Exception) {
        Log.w(TAG, "Recreating the local push TLS identity: ${error.message ?: error::class.java.simpleName}")
      }
    }
    val generated = LocalPushCrypto.generateTlsIdentity()
    writeAtomic(certFile, generated.certificateDer)
    writeAtomic(keyFile, generated.privateKey.encoded)
    return generated
  }

  private fun writeCertificatePem(pair: PushKeyPair) {
    val pem = pair.certificatePem().toByteArray(StandardCharsets.US_ASCII)
    if (!certificateFile.isFile || !certificateFile.readBytes().contentEquals(pem)) {
      writeAtomic(certificateFile, pem)
    }
  }

  private fun createSslContext(pair: PushKeyPair): SSLContext {
    val keyStore = KeyStore.getInstance("PKCS12").apply { load(null, null) }
    keyStore.setKeyEntry("local-push", pair.privateKey, EMPTY_PASSWORD, arrayOf(pair.certificate))
    val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
      init(keyStore, EMPTY_PASSWORD)
    }
    return SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
  }

  private fun readRecord(): SubscriptionRecord? {
    val raw = prefs.getString(KEY_SUBSCRIPTION, null) ?: return null
    return try {
      val json = JSONObject(raw)
      val token = json.optString("token", "")
      val publicKey = json.optString("p256dh", "")
      val privateKey = json.optString("privateKey", "")
      val auth = json.optString("auth", "")
      if (!TOKEN_PATTERN.matches(token) || publicKey.isBlank() || privateKey.isBlank() || auth.isBlank()) {
        return null
      }
      SubscriptionRecord(
        token = token,
        publicKeyRaw = LocalPushCrypto.base64UrlDecode(publicKey),
        privateKeyPkcs8 = LocalPushCrypto.base64UrlDecode(privateKey),
        authSecret = LocalPushCrypto.base64UrlDecode(auth),
      )
    } catch (_: Exception) {
      null
    }
  }

  private fun writeRecord(record: SubscriptionRecord) {
    val json = JSONObject().apply {
      put("token", record.token)
      put("p256dh", LocalPushCrypto.base64Url(record.publicKeyRaw))
      put("privateKey", LocalPushCrypto.base64Url(record.privateKeyPkcs8))
      put("auth", LocalPushCrypto.base64Url(record.authSecret))
    }
    if (!prefs.edit().putString(KEY_SUBSCRIPTION, json.toString()).commit()) {
      throw IOException("Unable to persist the local push subscription.")
    }
  }

  private fun subscriptionJson(record: SubscriptionRecord, base: String): JSONObject =
    JSONObject().apply {
      put("endpoint", "$base$PUSH_PATH_PREFIX${record.token}")
      put(
        "keys",
        JSONObject().apply {
          put("p256dh", LocalPushCrypto.base64Url(record.publicKeyRaw))
          put("auth", LocalPushCrypto.base64Url(record.authSecret))
        },
      )
    }

  private fun tokenFromEndpoint(endpoint: String): String? {
    val path = try {
      java.net.URI(endpoint).path
    } catch (_: Exception) {
      endpoint
    } ?: return null
    if (!path.startsWith(PUSH_PATH_PREFIX)) return null
    return path.removePrefix(PUSH_PATH_PREFIX).takeIf { TOKEN_PATTERN.matches(it) }
  }

  private fun randomToken(): String {
    val bytes = ByteArray(16)
    SecureRandom().nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it) }
  }

  private fun ensureDirectory(dir: File) {
    if (dir.isDirectory) return
    if (!dir.mkdirs() && !dir.isDirectory) {
      throw IOException("Unable to create local push directory: ${dir.absolutePath}")
    }
  }

  private fun writeAtomic(destination: File, bytes: ByteArray) {
    val parent = destination.parentFile ?: throw IOException("Push file has no parent.")
    ensureDirectory(parent)
    val temp = File(parent, "${destination.name}.tmp-${System.nanoTime()}")
    try {
      temp.outputStream().use { it.write(bytes) }
      me.yoganata.pocketchamber.runtime.FileTrees.moveAtomically(temp, destination)
    } finally {
      if (temp.exists()) temp.delete()
    }
  }

  private fun readLine(input: BufferedInputStream, limit: Int): String? {
    if (limit <= 0) return null
    val bytes = ByteArrayOutputStream()
    while (bytes.size() <= limit) {
      val value = input.read()
      if (value < 0) return if (bytes.size() == 0) null else bytes.toString(StandardCharsets.UTF_8.name())
      if (value == '\n'.code) {
        val raw = bytes.toByteArray()
        val size = if (raw.isNotEmpty() && raw.last() == '\r'.code.toByte()) raw.size - 1 else raw.size
        return String(raw, 0, size, StandardCharsets.UTF_8)
      }
      bytes.write(value)
    }
    return null
  }

  private fun readExactly(input: BufferedInputStream, target: ByteArray): Boolean {
    var offset = 0
    while (offset < target.size) {
      val read = input.read(target, offset, target.size - offset)
      if (read < 0) return false
      offset += read
    }
    return true
  }

  private fun respond(output: BufferedOutputStream, status: Int, reason: String) {
    val response = "HTTP/1.1 $status $reason\r\n" +
      "Content-Length: 0\r\n" +
      "Cache-Control: no-store\r\n" +
      "Connection: close\r\n" +
      "\r\n"
    output.write(response.toByteArray(StandardCharsets.US_ASCII))
    output.flush()
  }

  private fun closeQuietly(socket: Socket) {
    try {
      socket.close()
    } catch (_: IOException) {
      // Connection is already closed.
    }
  }

  private data class SubscriptionRecord(
    val token: String,
    val publicKeyRaw: ByteArray,
    val privateKeyPkcs8: ByteArray,
    val authSecret: ByteArray,
  )

  companion object {
    const val DEFAULT_PORT = 38473
    private const val TAG = "LocalPushService"
    private const val LOOPBACK_HOST = "127.0.0.1"
    private const val PUSH_PATH_PREFIX = "/push/"
    private const val CONTENT_ENCODING = "aes128gcm"
    private const val MAX_HEADER_BYTES = 16 * 1024
    private const val MAX_BODY_BYTES = 64 * 1024L
    private const val IO_TIMEOUT_MS = 10_000
    private const val PREFS_NAME = "local_push"
    private const val KEY_PORT = "port"
    private const val KEY_SUBSCRIPTION = "subscription"
    private const val CERT_FILE = "server-cert.der"
    private const val KEY_FILE = "server-key.pkcs8"
    private const val RENEW_BEFORE_MS = 30L * 24 * 60 * 60 * 1000
    private val EMPTY_PASSWORD = CharArray(0)
    private val TOKEN_PATTERN = Regex("[a-f0-9]{32}")
  }
}

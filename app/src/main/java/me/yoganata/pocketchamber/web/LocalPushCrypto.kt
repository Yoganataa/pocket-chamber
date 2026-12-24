package me.yoganata.pocketchamber.web

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class PushKeyMaterial(
  val publicKeyRaw: ByteArray,
  val privateKeyPkcs8: ByteArray,
  val authSecret: ByteArray,
)

data class PushKeyPair(
  val publicKey: PublicKey,
  val privateKey: PrivateKey,
  val certificate: X509Certificate,
  val certificateDer: ByteArray,
) {
  fun certificatePem(): String = LocalPushCrypto.buildPem("CERTIFICATE", certificateDer)
}

/** RFC 8291 / RFC 8188 decryption plus local TLS identity helpers. */
object LocalPushCrypto {
  private const val P256_SPKI_PREFIX_HEX =
    "3059301306072a8648ce3d020106082a8648ce3d030107034200"
  private const val TAG_LENGTH = 16
  private const val KEY_LENGTH = 16
  private const val NONCE_LENGTH = 12
  private const val MAX_RECORDS = 128
  private val P256_SPKI_PREFIX: ByteArray = hex(P256_SPKI_PREFIX_HEX)

  fun generatePushKeys(): PushKeyMaterial {
    val generator = KeyPairGenerator.getInstance("EC").apply {
      initialize(ECGenParameterSpec("secp256r1"))
    }
    val pair = generator.generateKeyPair()
    val publicKey = pair.public as ECPublicKey
    val privateKey = pair.private as ECPrivateKey
    val raw = ByteArray(65)
    raw[0] = 0x04
    writeUnsigned32(publicKey.w.affineX, raw, 1)
    writeUnsigned32(publicKey.w.affineY, raw, 33)
    val auth = ByteArray(16)
    SecureRandom().nextBytes(auth)
    return PushKeyMaterial(
      publicKeyRaw = raw,
      privateKeyPkcs8 = privateKey.encoded,
      authSecret = auth,
    )
  }

  fun decryptAes128Gcm(
    body: ByteArray,
    privateKeyPkcs8: ByteArray,
    receiverPublicKeyRaw: ByteArray,
    authSecret: ByteArray,
  ): ByteArray {
    if (receiverPublicKeyRaw.size != 65 || receiverPublicKeyRaw[0] != 4.toByte()) {
      throw IllegalArgumentException("Receiver public key must be an uncompressed P-256 point.")
    }
    if (authSecret.size != 16) {
      throw IllegalArgumentException("Auth secret must be 16 bytes.")
    }
    if (body.size < 21 + 65 + TAG_LENGTH + 1) {
      throw IllegalArgumentException("Encrypted push body is too short.")
    }
    val salt = body.copyOfRange(0, KEY_LENGTH)
    val recordSize = readUInt32(body, KEY_LENGTH)
    val idLength = body[20].toInt() and 0xff
    if (idLength != 65) {
      throw IllegalArgumentException("Unexpected sender key identifier length.")
    }
    val headerEnd = 21 + idLength
    if (recordSize <= TAG_LENGTH + 1 || recordSize > 1024 * 1024 || headerEnd >= body.size) {
      throw IllegalArgumentException("Invalid encrypted push header.")
    }
    val senderPublicRaw = body.copyOfRange(21, headerEnd)
    if (senderPublicRaw[0] != 4.toByte()) {
      throw IllegalArgumentException("Sender public key is not an uncompressed P-256 point.")
    }

    val receiverPrivate = KeyFactory.getInstance("EC")
      .generatePrivate(PKCS8EncodedKeySpec(privateKeyPkcs8))
    val senderSpki = ByteArray(P256_SPKI_PREFIX.size + senderPublicRaw.size)
    System.arraycopy(P256_SPKI_PREFIX, 0, senderSpki, 0, P256_SPKI_PREFIX.size)
    System.arraycopy(senderPublicRaw, 0, senderSpki, P256_SPKI_PREFIX.size, senderPublicRaw.size)
    val senderPublic = KeyFactory.getInstance("EC")
      .generatePublic(X509EncodedKeySpec(senderSpki))

    val agreement = KeyAgreement.getInstance("ECDH")
    agreement.init(receiverPrivate)
    agreement.doPhase(senderPublic, true)
    val sharedSecret = agreement.generateSecret()

    val keyInfo = "WebPush: info".toByteArray(StandardCharsets.US_ASCII) +
      byteArrayOf(0) + receiverPublicKeyRaw + senderPublicRaw
    val ikm = hkdf(authSecret, sharedSecret, keyInfo, 32)
    val prk = hkdfExtract(salt, ikm)
    val contentKey = hkdfExpand(prk, "Content-Encoding: aes128gcm".toByteArray(StandardCharsets.US_ASCII) + byteArrayOf(0), KEY_LENGTH)
    val nonceBase = hkdfExpand(prk, "Content-Encoding: nonce".toByteArray(StandardCharsets.US_ASCII) + byteArrayOf(0), NONCE_LENGTH)

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    val ciphertext = body.copyOfRange(headerEnd, body.size)
    val output = ByteArrayOutputStream()
    var start = 0
    var counter = 0
    while (start < ciphertext.size) {
      if (counter >= MAX_RECORDS) throw IllegalArgumentException("Too many encrypted push records.")
      val end = minOf(start + recordSize.toInt(), ciphertext.size)
      if (end - start <= TAG_LENGTH) {
        throw IllegalArgumentException("Encrypted push record is too small.")
      }
      val nonce = xorNonce(nonceBase, counter)
      cipher.init(
        Cipher.DECRYPT_MODE,
        SecretKeySpec(contentKey, "AES"),
        GCMParameterSpec(128, nonce),
      )
      val plain = cipher.doFinal(ciphertext, start, end - start)
      val last = end == ciphertext.size
      output.write(unpadRecord(plain, last))
      start = end
      counter++
    }
    return output.toByteArray()
  }

  fun generateTlsIdentity(
    nowMillis: Long = System.currentTimeMillis(),
    validityDays: Long = 3650,
  ): PushKeyPair {
    val generator = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
    val keyPair = generator.generateKeyPair()
    val serial = ByteArray(16).also { SecureRandom().nextBytes(it) }
    serial[0] = ((serial[0].toInt() and 0x7f) or 0x01).toByte()
    val der = buildCertificateDer(
      publicKeyEncoded = keyPair.public.encoded,
      serial = serial,
      notBefore = nowMillis - 24L * 60 * 60 * 1000,
      notAfter = nowMillis + validityDays * 24L * 60 * 60 * 1000,
      sign = { tbs ->
        Signature.getInstance("SHA256withRSA").run {
          initSign(keyPair.private)
          update(tbs)
          sign()
        }
      },
    )
    val certificate = CertificateFactory.getInstance("X.509")
      .generateCertificate(der.inputStream()) as X509Certificate
    return PushKeyPair(
      publicKey = keyPair.public,
      privateKey = keyPair.private,
      certificate = certificate,
      certificateDer = der,
    )
  }

  fun base64Url(bytes: ByteArray): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

  fun base64UrlDecode(value: String): ByteArray =
    Base64.getUrlDecoder().decode(value.trim().trimEnd('='))

  fun buildPem(label: String, der: ByteArray): String {
    val encoded = Base64.getMimeEncoder(64, "\n".toByteArray(StandardCharsets.US_ASCII)).encodeToString(der)
    return "-----BEGIN $label-----\n$encoded\n-----END $label-----\n"
  }

  private fun writeUnsigned32(value: BigInteger, target: ByteArray, offset: Int) {
    val raw = value.toByteArray()
    val start = if (raw.size > 32) raw.size - 32 else 0
    val length = raw.size - start
    if (length > 32) throw IllegalArgumentException("Coordinate is larger than 32 bytes.")
    target.fill(0, offset, offset + 32)
    System.arraycopy(raw, start, target, offset + 32 - length, length)
  }

  private fun readUInt32(bytes: ByteArray, offset: Int): Long =
    ((bytes[offset].toLong() and 0xff) shl 24) or
      ((bytes[offset + 1].toLong() and 0xff) shl 16) or
      ((bytes[offset + 2].toLong() and 0xff) shl 8) or
      (bytes[offset + 3].toLong() and 0xff)

  private fun xorNonce(base: ByteArray, counter: Int): ByteArray {
    val nonce = base.copyOf()
    var value = counter.toLong()
    for (index in nonce.indices.reversed()) {
      if (index < 6) break
      val mask = (value and 0xff).toInt()
      nonce[index] = (nonce[index].toInt() xor mask).toByte()
      value = value ushr 8
    }
    if (value != 0L) throw IllegalArgumentException("Record counter overflow.")
    return nonce
  }

  private fun unpadRecord(plain: ByteArray, last: Boolean): ByteArray {
    var index = plain.size - 1
    while (index >= 0 && plain[index] == 0.toByte()) index--
    if (index < 0) throw IllegalArgumentException("Encrypted push record is all padding.")
    val expected = if (last) 2 else 1
    if ((plain[index].toInt() and 0xff) != expected) {
      throw IllegalArgumentException("Encrypted push record delimiter is invalid.")
    }
    return plain.copyOfRange(0, index)
  }

  private fun hkdf(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray =
    hkdfExpand(hkdfExtract(salt, ikm), info, length)

  private fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
    return mac.doFinal(ikm)
  }

  private fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
    if (length <= 0 || length > 255 * 32) throw IllegalArgumentException("Invalid HKDF length.")
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(prk, "HmacSHA256"))
    val output = ByteArrayOutputStream()
    var previous = ByteArray(0)
    var counter = 1
    while (output.size() < length) {
      mac.reset()
      mac.update(previous)
      mac.update(info)
      mac.update(counter.toByte())
      previous = mac.doFinal()
      output.write(previous)
      counter++
    }
    return output.toByteArray().copyOf(length)
  }

  private fun buildCertificateDer(
    publicKeyEncoded: ByteArray,
    serial: ByteArray,
    notBefore: Long,
    notAfter: Long,
    sign: (ByteArray) -> ByteArray,
  ): ByteArray {
    val algorithm = seq(oid("1.2.840.113549.1.1.11"), derNull())
    val name = seq(
      set(
        seq(
          oid("2.5.4.3"),
          tag(0x0c, "Pocket Chamber Local Push".toByteArray(StandardCharsets.UTF_8)),
        ),
      ),
    )
    val validity = seq(
      tag(0x17, utcTime(notBefore).toByteArray(StandardCharsets.US_ASCII)),
      tag(0x17, utcTime(notAfter).toByteArray(StandardCharsets.US_ASCII)),
    )
    val extensions = tag(
      0xa3,
      seq(
        seq(oid("2.5.29.19"), tag(0x01, byteArrayOf(0xff.toByte())), octetString(seq(tag(0x01, byteArrayOf(0xff.toByte()))))),
        seq(
          oid("2.5.29.15"),
          tag(0x01, byteArrayOf(0xff.toByte())),
          octetString(bitString(byteArrayOf(0xa0.toByte()), unusedBits = 5)),
        ),
        seq(oid("2.5.29.37"), octetString(seq(oid("1.3.6.1.5.5.7.3.1")))),
        seq(
          oid("2.5.29.17"),
          octetString(
            seq(
              tag(0x87, byteArrayOf(127, 0, 0, 1)),
              tag(0x82, "localhost".toByteArray(StandardCharsets.US_ASCII)),
            ),
          ),
        ),
      ),
    )
    val tbs = seq(
      tag(0xa0, derInteger(byteArrayOf(2))),
      derInteger(serial),
      algorithm,
      name,
      validity,
      name,
      publicKeyEncoded,
      extensions,
    )
    return seq(tbs, algorithm, bitString(sign(tbs), unusedBits = 0))
  }

  private fun utcTime(millis: Long): String {
    val formatter = java.text.SimpleDateFormat("yyMMddHHmmss'Z'", java.util.Locale.US).apply {
      timeZone = java.util.TimeZone.getTimeZone("UTC")
      isLenient = false
    }
    return formatter.format(java.util.Date(millis))
  }

  private fun derInteger(value: ByteArray): ByteArray {
    var start = 0
    while (start < value.size - 1 && value[start] == 0.toByte()) start++
    var trimmed = value.copyOfRange(start, value.size)
    if (trimmed.isNotEmpty() && (trimmed[0].toInt() and 0x80) != 0) {
      trimmed = byteArrayOf(0) + trimmed
    }
    return tag(0x02, trimmed)
  }

  private fun derNull(): ByteArray = tag(0x05, ByteArray(0))

  private fun octetString(value: ByteArray): ByteArray = tag(0x04, value)

  private fun bitString(value: ByteArray, unusedBits: Int): ByteArray =
    tag(0x03, byteArrayOf(unusedBits.toByte()) + value)

  private fun oid(dotted: String): ByteArray {
    val parts = dotted.split('.').map { it.toLong() }
    val output = ByteArrayOutputStream()
    output.write((parts[0] * 40 + parts[1]).toInt())
    for (index in 2 until parts.size) {
      var value = parts[index]
      val chunk = ArrayList<Int>()
      chunk.add((value and 0x7f).toInt())
      value = value ushr 7
      while (value > 0) {
        chunk.add(((value and 0x7f) or 0x80).toInt())
        value = value ushr 7
      }
      for (item in chunk.reversed()) output.write(item)
    }
    return tag(0x06, output.toByteArray())
  }

  private fun seq(vararg children: ByteArray): ByteArray = tag(0x30, concat(children))

  private fun set(vararg children: ByteArray): ByteArray = tag(0x31, concat(children))

  private fun tag(tag: Int, content: ByteArray): ByteArray {
    val output = ByteArrayOutputStream()
    output.write(tag)
    output.write(length(content.size))
    output.write(content)
    return output.toByteArray()
  }

  private fun length(length: Int): ByteArray {
    if (length < 0x80) return byteArrayOf(length.toByte())
    var value = length
    val bytes = ArrayList<Byte>()
    while (value > 0) {
      bytes.add((value and 0xff).toByte())
      value = value ushr 8
    }
    return byteArrayOf((0x80 or bytes.size).toByte()) + bytes.reversed().toByteArray()
  }

  private fun concat(children: Array<out ByteArray>): ByteArray {
    val output = ByteArrayOutputStream()
    children.forEach(output::write)
    return output.toByteArray()
  }

  private fun hex(value: String): ByteArray =
    value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}

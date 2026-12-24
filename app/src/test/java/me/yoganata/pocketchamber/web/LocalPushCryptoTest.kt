package me.yoganata.pocketchamber.web

import java.nio.charset.StandardCharsets
import java.security.cert.CertificateFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LocalPushCryptoTest {
  @Test
  fun decryptsSingleRecordRfc8291Fixture() {
    val fixture = FIXTURE_1
    val plaintext = LocalPushCrypto.decryptAes128Gcm(
      body = LocalPushCrypto.base64UrlDecode(fixture.body),
      privateKeyPkcs8 = LocalPushCrypto.base64UrlDecode(fixture.privateKeyPkcs8),
      receiverPublicKeyRaw = LocalPushCrypto.base64UrlDecode(fixture.receiverPublicKeyRaw),
      authSecret = LocalPushCrypto.base64UrlDecode(fixture.authSecret),
    )
    assertEquals(fixture.payload, String(plaintext, StandardCharsets.UTF_8))
  }

  @Test
  fun decryptsMultipleRecordFixture() {
    val fixture = FIXTURE_1
    val plaintext = LocalPushCrypto.decryptAes128Gcm(
      body = LocalPushCrypto.base64UrlDecode(fixture.multiBody),
      privateKeyPkcs8 = LocalPushCrypto.base64UrlDecode(fixture.privateKeyPkcs8),
      receiverPublicKeyRaw = LocalPushCrypto.base64UrlDecode(fixture.receiverPublicKeyRaw),
      authSecret = LocalPushCrypto.base64UrlDecode(fixture.authSecret),
    )
    assertArrayEquals(ByteArray(300) { 'A'.code.toByte() }, plaintext)
  }

  @Test
  fun rejectsTamperedCiphertextAndAuthSecret() {
    val fixture = FIXTURE_1
    val body = LocalPushCrypto.base64UrlDecode(fixture.body)
    body[body.size - 1] = (body[body.size - 1].toInt() xor 0x01).toByte()
    try {
      LocalPushCrypto.decryptAes128Gcm(
        body = body,
        privateKeyPkcs8 = LocalPushCrypto.base64UrlDecode(fixture.privateKeyPkcs8),
        receiverPublicKeyRaw = LocalPushCrypto.base64UrlDecode(fixture.receiverPublicKeyRaw),
        authSecret = LocalPushCrypto.base64UrlDecode(fixture.authSecret),
      )
      fail("Tampered ciphertext should fail authentication")
    } catch (_: Exception) {
      // Expected authentication failure.
    }

    try {
      LocalPushCrypto.decryptAes128Gcm(
        body = LocalPushCrypto.base64UrlDecode(fixture.body),
        privateKeyPkcs8 = LocalPushCrypto.base64UrlDecode(fixture.privateKeyPkcs8),
        receiverPublicKeyRaw = LocalPushCrypto.base64UrlDecode(fixture.receiverPublicKeyRaw),
        authSecret = ByteArray(16),
      )
      fail("Wrong auth secret should fail authentication")
    } catch (_: Exception) {
      // Expected authentication failure.
    }
  }

  @Test
  fun generatedPushKeysProduceUncompressedP256Point() {
    val material = LocalPushCrypto.generatePushKeys()
    assertEquals(65, material.publicKeyRaw.size)
    assertEquals(4, material.publicKeyRaw[0].toInt())
    assertEquals(16, material.authSecret.size)
    assertTrue(material.privateKeyPkcs8.isNotEmpty())
    assertTrue(LocalPushCrypto.base64Url(material.publicKeyRaw).length == 87)
  }

  @Test
  fun generatesParseableSelfSignedTlsIdentityForLoopback() {
    val now = 1_800_000_000_000L
    val pair = LocalPushCrypto.generateTlsIdentity(nowMillis = now, validityDays = 365)
    val certificate = CertificateFactory.getInstance("X.509")
      .generateCertificate(pair.certificateDer.inputStream()) as java.security.cert.X509Certificate
    assertEquals(certificate, pair.certificate)
    certificate.verify(pair.publicKey)
    assertTrue(certificate.notBefore.time <= now)
    assertTrue(certificate.notAfter.time > now)
    assertTrue("basicConstraints=${certificate.basicConstraints}", certificate.basicConstraints >= 0)
    assertNotNull(certificate.getExtensionValue("2.5.29.37"))
    val san = certificate.subjectAlternativeNames?.flatMap { entry -> entry.drop(1) }?.map { it.toString() }.orEmpty()
    assertTrue(
      "Expected loopback SAN entries: $san",
      san.any { it == "127.0.0.1" || it == "localhost" },
    )
    val pem = pair.certificatePem()
    assertTrue(pem.startsWith("-----BEGIN CERTIFICATE-----\n"))
    assertTrue(pem.trimEnd().endsWith("\n-----END CERTIFICATE-----"))
    val parsedPem = CertificateFactory.getInstance("X.509")
      .generateCertificate(pem.byteInputStream()) as java.security.cert.X509Certificate
    assertEquals(certificate, parsedPem)
  }

  private class Fixture(
    val receiverPublicKeyRaw: String,
    val privateKeyPkcs8: String,
    val authSecret: String,
    val payload: String,
    val body: String,
    val multiBody: String,
  )

  companion object {
    private val FIXTURE_1 = Fixture(
      receiverPublicKeyRaw = "BK7SnY6AS2cmLJRN1sZJgF9ZFUOR7xebuvvnLLqs94iOLiIHK7fGOP8wGrPluklKY01m-oQ7pIc1bVUmQxfXvU8",
      privateKeyPkcs8 = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgiSCjqNY6-RG-Pt06t6IsztYhSjM1x6UZpKJS65km3nGhRANCAASu0p2OgEtnJiyUTdbGSYBfWRVDke8Xm7r75yy6rPeIji4iByu3xjj_MBqz5bpJSmNNZvqEO6SHNW1VJkMX171P",
      authSecret = "n0wqG26NcFPBorPU5fYHGA",
      payload = "{\"title\":\"Build finished\",\"body\":\"Session ready\",\"tag\":\"ready-session-1\",\"data\":{\"url\":\"/?session=abc\",\"type\":\"ready\",\"sessionId\":\"abc\",\"nid\":\"123\"}}",
      body = "ESIzRFVmd4iZAKq7zN3u_wAAEABBBLkX9Y338rbCWaTey5M4L3Ht0Rrodc0BKcPx_e_6wLcOYCK0lauguHcNatLP7LusXrk0ET4boZjqsGZG5AvFswOnpioSFsTnfwme7hhObOYGzaiRAOdM1IYaAJSsckSk_-3jlxe3AaswwRSQm2Du003-4S9G5-1KwXPlZhe9ojX5pqyQnMNV7vhHZD4mmFYWSl39ttU_UZ7WwLacLug6721rohJOSes_VgvKebDmHX0mse5tLyVrGcbljoylId0VukmSILxRiu3Brd2_XCIyaWkcAhVt4wipE7haEIZHPZNZ3SpfgJAU",
      multiBody = "ABEiM0RVZneImaq7zN3u_wAAAEBBBEQajB83yrfjzELnlfM30Re6CVMaKjrGKc9VMJY37VngTdeQCTv2lrcUTcPZ_z5qHtHhR3qL8UcDVA1dFfQvlLbfq4tIk13GivpXpTGZNLhqvKe42zvsKcc-Ac_sC_y5LJx0b8Rv6c_OXclUgKcPh9yTK-mzN1dGahoQxGdZrn2xG_SvQOESKa8eRqT9V6jON9E8y41kwPxm1drspfcfN3XCVArdcbkGqGmJVrGNO5gArn5neZjRmO16cVu97UyN0ygl7XbizLcp2EAAscEXVfwxcuDLRIWcZ1nCfqXnApbWrKNnZGav_yWZj6Zal51mO4mJNRAEv_1Kp5b0eOYgWdb1PkFhV3blHJQjLOQJAlNJPu6w73LPKNHtYqhTOMCfedTKArfIQKota3QxXteWKpQ4FR0OBhCJ_G5csAc0E07sZUDVzFg5mPjusOOmr2Y5Ya_5e2enJYSlWaMFBagenh5h0Op_AuhsUQG_z8mhGv___HGjm8JUfTWtgM7qX0Z7Hpg2QQ7UxHOO_3Wo4l7E-ukSYn9Wa2yEvW2st7Ve_KA5WVBx5V5mr9NoNpdie4IT7EOLj1KfLZnbuEdmHnfkJKGZywXGvDHi4iSGqtHd6gGGJeWEIsCYAOy8aPGkkpDkuwih_Q",
    )
  }
}

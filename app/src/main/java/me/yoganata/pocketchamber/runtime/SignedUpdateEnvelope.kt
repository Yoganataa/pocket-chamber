package me.yoganata.pocketchamber.runtime

import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.json.JSONException
import org.json.JSONObject

/**
 * Verifies the detached-signature envelope shared by the signed OpenChamber version catalog and
 * the signed host update manifest. The payload is returned only after ECDSA P-256 SHA-256
 * verification against the pinned release public key.
 */
internal object SignedUpdateEnvelope {
  const val MAX_ENVELOPE_BYTES = 128 * 1024
  const val MAX_PAYLOAD_BYTES = 64 * 1024
  const val MAX_SIGNATURE_BYTES = 512
  const val PUBLIC_KEY_ASSET = "update_public_key.pem"

  fun verifyPayload(
    envelopeJson: String,
    expectedFormat: String,
    publicKeyPem: String,
    label: String,
  ): ByteArray {
    val envelopeBytes = envelopeJson.toByteArray(Charsets.UTF_8)
    if (envelopeBytes.size > MAX_ENVELOPE_BYTES) {
      throw failure(label, "$label envelope is too large (${envelopeBytes.size} bytes).")
    }
    val envelope = try {
      JSONObject(envelopeJson)
    } catch (e: JSONException) {
      throw failure(label, "$label envelope is not valid JSON: ${e.message}", e)
    }
    if (envelope.optString("format") != expectedFormat) {
      throw failure(label, "Unsupported ${label.lowercaseFirst()} envelope format.")
    }
    val payloadText = envelope.optString("payload")
    val signatureText = envelope.optString("signature")
    if (payloadText.isBlank() || signatureText.isBlank()) {
      throw failure(label, "$label envelope is missing payload or signature.")
    }
    val payload = decodeBase64(payloadText, "payload", label)
    val signature = decodeBase64(signatureText, "signature", label)
    if (payload.isEmpty() || payload.size > MAX_PAYLOAD_BYTES) {
      throw failure(label, "$label payload has an invalid size (${payload.size} bytes).")
    }
    if (signature.isEmpty() || signature.size > MAX_SIGNATURE_BYTES) {
      throw failure(label, "$label signature has an invalid size (${signature.size} bytes).")
    }
    verifySignature(payload, signature, publicKeyPem, label)
    return payload
  }

  private fun decodeBase64(value: String, field: String, label: String): ByteArray =
    try {
      Base64.getDecoder().decode(value)
    } catch (e: IllegalArgumentException) {
      throw failure(label, "$label $field is not valid base64.", e)
    }

  private fun verifySignature(
    payload: ByteArray,
    signature: ByteArray,
    publicKeyPem: String,
    label: String,
  ) {
    val publicKey = decodePublicKey(publicKeyPem, label)
    val verified = try {
      val verifier = Signature.getInstance("SHA256withECDSA")
      verifier.initVerify(publicKey)
      verifier.update(payload)
      verifier.verify(signature)
    } catch (e: GeneralSecurityException) {
      throw failure(label, "Unable to verify ${label.lowercaseFirst()} signature: ${e.message}", e)
    }
    if (!verified) {
      throw failure(label, "$label signature is invalid.")
    }
  }

  private fun decodePublicKey(publicKeyPem: String, label: String): PublicKey {
    val base64 = publicKeyPem.lineSequence()
      .map { it.trim() }
      .filter { it.isNotEmpty() && !it.startsWith("-----") }
      .joinToString("")
    if (base64.isEmpty()) {
      throw failure(label, "Update signing public key is empty.")
    }
    val encoded = try {
      Base64.getDecoder().decode(base64)
    } catch (e: IllegalArgumentException) {
      throw failure(label, "Update signing public key is not valid base64.", e)
    }
    val key = try {
      KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))
    } catch (e: GeneralSecurityException) {
      throw failure(label, "Update signing public key is not a valid EC key: ${e.message}", e)
    }
    val ec = key as? ECPublicKey
      ?: throw failure(label, "Update signing public key must be an EC P-256 key.")
    if (ec.params.curve.field.fieldSize != 256) {
      throw failure(label, "Update signing public key must use the P-256 curve.")
    }
    return key
  }

  private fun failure(label: String, message: String, cause: Throwable? = null): RuntimeFailure =
    RuntimeFailure(
      "verify",
      message,
      "Check that the ${label.lowercaseFirst()} was published by the Pocket Chamber release key.",
      cause,
    )

  private fun String.lowercaseFirst(): String = replaceFirstChar { it.lowercase() }
}

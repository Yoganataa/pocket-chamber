package me.yoganata.pocketchamber.runtime

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Generates random per-install UI/OpenCode passwords and stores them encrypted with a
 * non-exportable AES-GCM key in Android Keystore. Passwords are never written in plaintext.
 */
class KeystoreSecretStore(
  context: Context,
  private val onWarning: (String) -> Unit,
) {
  private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val secureRandom = SecureRandom()

  @Synchronized
  fun uiPassword(): String = getOrCreate(KEY_UI_PASSWORD, "UI")

  @Synchronized
  fun openCodePassword(): String = getOrCreate(KEY_OPENCODE_PASSWORD, "OpenCode")

  /** Replaces the stored UI password with a fresh random value; the running server keeps the old one until restarted. */
  @Synchronized
  fun resetUiPassword(): String {
    val secret = generateSecret()
    persistSecret(KEY_UI_PASSWORD, secret, "UI")
    return secret
  }

  private fun getOrCreate(prefKey: String, label: String): String {
    val stored = prefs.getString(prefKey, null)
    if (!stored.isNullOrBlank()) {
      try {
        val decrypted = decrypt(stored)
        if (decrypted.isNotBlank()) return decrypted
        onWarning("Stored $label credential was blank; replacing it with a new random credential.")
      } catch (e: GeneralSecurityException) {
        onWarning(
          "Stored $label credential could not be decrypted (${e::class.java.simpleName}); " +
            "replacing it with a new random credential.",
        )
      } catch (e: IllegalArgumentException) {
        onWarning(
          "Stored $label credential is malformed (${e.message ?: "invalid encoding"}); " +
            "replacing it with a new random credential.",
        )
      }
      if (!prefs.edit().remove(prefKey).commit()) {
        throw RuntimeFailure("secrets", "Unable to clear unreadable $label credential.", cause = null)
      }
    }

    val secret = generateSecret()
    persistSecret(prefKey, secret, label)
    return secret
  }

  private fun persistSecret(prefKey: String, secret: String, label: String) {
    val encrypted = try {
      encrypt(secret)
    } catch (e: GeneralSecurityException) {
      throw RuntimeFailure(
        "secrets",
        "Unable to encrypt $label credential: ${e.message ?: e::class.java.simpleName}",
        "Restart the app; if the error persists, clear app data to recreate the Keystore key.",
        e,
      )
    }
    if (!prefs.edit().putString(prefKey, encrypted).commit()) {
      throw RuntimeFailure(
        "secrets",
        "Unable to persist encrypted $label credential.",
        "Check available app storage and retry.",
      )
    }
  }

  private fun generateSecret(): String {
    val bytes = ByteArray(SECRET_BYTES)
    secureRandom.nextBytes(bytes)
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
  }

  private fun encrypt(plaintext: String): String {
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
    val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
    val iv = cipher.iv
    require(iv != null && iv.size == IV_BYTES) { "Unexpected GCM IV length" }
    val encoder = Base64.getEncoder()
    return encoder.encodeToString(iv) + SEPARATOR + encoder.encodeToString(ciphertext)
  }

  private fun decrypt(stored: String): String {
    val parts = stored.split(SEPARATOR, limit = 2)
    if (parts.size != 2) throw IllegalArgumentException("Malformed encrypted credential")
    val decoder = Base64.getDecoder()
    val iv = decoder.decode(parts[0])
    val ciphertext = decoder.decode(parts[1])
    if (iv.size != IV_BYTES) throw IllegalArgumentException("Invalid GCM IV length")
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
    return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
  }

  @Synchronized
  private fun getOrCreateKey(): SecretKey {
    try {
      val keyStore = KeyStore.getInstance(PROVIDER)
      keyStore.load(null)
      val existing = keyStore.getKey(KEY_ALIAS, null)
      if (existing is SecretKey) return existing
      if (existing != null) {
        throw RuntimeFailure(
          "secrets",
          "Keystore entry $KEY_ALIAS has unexpected type ${existing::class.java.name}.",
          "Clear app data to recreate runtime credentials.",
        )
      }
      val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
      val spec = KeyGenParameterSpec.Builder(
        KEY_ALIAS,
        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
      )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(KEY_BITS)
        .setRandomizedEncryptionRequired(true)
        .build()
      generator.init(spec)
      return generator.generateKey()
    } catch (e: GeneralSecurityException) {
      throw keystoreFailure(e)
    } catch (e: IOException) {
      throw keystoreFailure(e)
    } catch (e: ProviderException) {
      throw keystoreFailure(e)
    }
  }

  private fun keystoreFailure(cause: Exception): RuntimeFailure =
    RuntimeFailure(
      "secrets",
      "Android Keystore is unavailable: ${cause.message ?: cause::class.java.simpleName}",
      "Restart the app; if the error persists, clear app data to recreate the Keystore key.",
      cause,
    )

  companion object {
    private const val PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "runtime-secrets-key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128
    private const val IV_BYTES = 12
    private const val SECRET_BYTES = 32
    private const val SEPARATOR = ":"
    private const val PREFS_NAME = "runtime_secrets"
    private const val KEY_UI_PASSWORD = "ui_password"
    private const val KEY_OPENCODE_PASSWORD = "opencode_password"
  }
}

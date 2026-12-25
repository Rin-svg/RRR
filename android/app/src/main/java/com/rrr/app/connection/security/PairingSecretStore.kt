package com.rrr.app.connection.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.rrr.app.connection.Target
import java.io.IOException
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface PairingSecretStore {
    fun pairingIdFor(target: Target): ByteArray?
    fun load(pairingId: ByteArray): ByteArray?
    fun save(pairingId: ByteArray, secret: ByteArray)
    fun saveForTarget(target: Target, pairingId: ByteArray, secret: ByteArray)
    fun remove(pairingId: ByteArray)
}

class AndroidPairingSecretStore(context: Context) : PairingSecretStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    @Synchronized
    override fun pairingIdFor(target: Target): ByteArray? {
        val encoded = preferences.getString(targetPreferenceKey(target), null) ?: return null
        if (encoded.length != PAIRING_ID_SIZE * 2 || encoded.any { it.digitToIntOrNull(16) == null }) {
            throw IllegalStateException("Stored pairing ID has an invalid format")
        }
        return ByteArray(PAIRING_ID_SIZE) { index ->
            encoded.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }

    @Synchronized
    override fun load(pairingId: ByteArray): ByteArray? {
        requirePairingId(pairingId)
        val encoded = preferences.getString(preferenceKey(pairingId), null) ?: return null
        val envelope = Base64.decode(encoded, Base64.NO_WRAP)
        if (envelope.size < ENVELOPE_HEADER_SIZE + GCM_TAG_SIZE) {
            throw IllegalStateException("Stored pairing secret is truncated")
        }

        val buffer = ByteBuffer.wrap(envelope)
        val version = buffer.get().toInt() and 0xff
        if (version != ENVELOPE_VERSION) {
            throw IllegalStateException("Stored pairing secret has an unsupported format")
        }
        val iv = ByteArray(GCM_IV_SIZE)
        buffer.get(iv)
        val ciphertext = ByteArray(buffer.remaining())
        buffer.get(ciphertext)

        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(pairingId)
        return cipher.doFinal(ciphertext)
    }

    @Synchronized
    override fun save(pairingId: ByteArray, secret: ByteArray) {
        requirePairingId(pairingId)
        val envelope = encryptSecret(pairingId, secret)
        if (!preferences.edit().putString(preferenceKey(pairingId), envelope).commit()) {
            throw IOException("Could not persist the pairing secret")
        }
    }

    @Synchronized
    override fun saveForTarget(target: Target, pairingId: ByteArray, secret: ByteArray) {
        requirePairingId(pairingId)
        val envelope = encryptSecret(pairingId, secret)
        val pairingIdHex = pairingId.toHex()
        if (
            !preferences.edit()
                .putString(preferenceKey(pairingId), envelope)
                .putString(targetPreferenceKey(target), pairingIdHex)
                .commit()
        ) {
            throw IOException("Could not persist the target pairing")
        }
    }

    @Synchronized
    override fun remove(pairingId: ByteArray) {
        requirePairingId(pairingId)
        val pairingIdHex = pairingId.toHex()
        val editor = preferences.edit().remove(preferenceKey(pairingId))
        preferences.all
            .filter { (key, value) -> key.startsWith(TARGET_PREFIX) && value == pairingIdHex }
            .keys
            .forEach(editor::remove)
        if (!editor.commit()) {
            throw IOException("Could not remove the pairing secret")
        }
    }

    private fun encryptSecret(pairingId: ByteArray, secret: ByteArray): String {
        require(secret.size == PAIRING_SECRET_SIZE) {
            "Pairing secret must be $PAIRING_SECRET_SIZE bytes"
        }
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(pairingId)
        val ciphertext = cipher.doFinal(secret)
        val iv = cipher.iv
        check(iv.size == GCM_IV_SIZE) { "Android Keystore returned an invalid GCM IV" }
        val envelope = ByteBuffer.allocate(ENVELOPE_HEADER_SIZE + ciphertext.size)
            .put(ENVELOPE_VERSION.toByte())
            .put(iv)
            .put(ciphertext)
            .array()
        return Base64.encodeToString(envelope, Base64.NO_WRAP)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null)
        if (existing != null) {
            return existing as? SecretKey
                ?: throw IllegalStateException("Android Keystore pairing key has an invalid type")
        }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_SIZE_BITS)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun requirePairingId(pairingId: ByteArray) {
        require(pairingId.size == PAIRING_ID_SIZE) { "Pairing ID must be $PAIRING_ID_SIZE bytes" }
    }

    private fun preferenceKey(pairingId: ByteArray): String =
        PREFERENCE_PREFIX + pairingId.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun targetPreferenceKey(target: Target): String {
        val identity = target.companionId
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf(String::isNotEmpty)
            ?: target.address.trim().lowercase(Locale.ROOT)
        require(identity.isNotEmpty()) { "Target identity must not be empty" }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray(Charsets.UTF_8))
        return TARGET_PREFIX + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02x".format(it.toInt() and 0xff) }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFERENCES_NAME = "rrr_pairings"
        private const val PREFERENCE_PREFIX = "pairing."
        private const val TARGET_PREFIX = "target."
        private const val KEY_ALIAS = "rrr.pairing.master.v1"
        private const val KEY_SIZE_BITS = 256
        private const val PAIRING_ID_SIZE = 16
        private const val PAIRING_SECRET_SIZE = 32
        private const val GCM_IV_SIZE = 12
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_SIZE = 16
        private const val ENVELOPE_VERSION = 1
        private const val ENVELOPE_HEADER_SIZE = 1 + GCM_IV_SIZE
    }
}

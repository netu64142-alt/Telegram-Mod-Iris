package app.iris.telegram

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted preference store. AES key material is generated and retained by Android Keystore.
 * AES-GCM authenticates both the ciphertext and the preference name (AAD), preventing values
 * from being silently swapped between keys.
 */
object IrisSecureStore {
    private const val PREFS = "iris_secure"
    private const val KEY_ALIAS = "iris.preferences.aes"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val VERSION_PREFIX = "v2:"

    @Synchronized
    fun contains(context: Context, name: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(name)

    @Synchronized
    fun get(context: Context, name: String): String? {
        if (!name.matches(Regex("[a-z0-9_]{1,64}"))) return null
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(name, null)
            ?: return null
        return try {
            val isCurrentFormat = stored.startsWith(VERSION_PREFIX)
            val payload = if (isCurrentFormat) stored.removePrefix(VERSION_PREFIX) else stored
            val parts = payload.split(':', limit = 2)
            require(parts.size == 2)
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            require(iv.size == 12) { "Invalid AES-GCM IV" }
            val encrypted = Base64.decode(parts[1], Base64.NO_WRAP)
            require(encrypted.size >= 16) { "Invalid AES-GCM ciphertext" }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(context), GCMParameterSpec(128, iv))
            if (isCurrentFormat) cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
            val plaintext = cipher.doFinal(encrypted)
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val value = decoder.decode(ByteBuffer.wrap(plaintext)).toString()

            // Upgrade entries written by the previous version, which did not bind ciphertext
            // to its preference name. Do not discard the recovered value if the upgrade fails.
            if (!isCurrentFormat) runCatching { put(context, name, value) }
            value
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun put(context: Context, name: String, value: String) {
        require(name.matches(Regex("[a-z0-9_]{1,64}"))) { "Invalid secure preference name" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(context))
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val encoded = VERSION_PREFIX +
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(name, encoded)
            .commit()
        check(saved) { "Unable to persist encrypted Iris preference" }
    }

    @Synchronized
    fun remove(context: Context, name: String) {
        require(name.matches(Regex("[a-z0-9_]{1,64}"))) { "Invalid secure preference name" }
        val removed = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(name)
            .commit()
        check(removed) { "Unable to remove encrypted Iris preference" }
    }

    @Synchronized
    private fun secretKey(context: Context): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        // Never silently replace a lost Keystore key while encrypted preferences still exist.
        // Doing so would make the old ciphertext permanently unreadable and could overwrite
        // individual settings under a different key.
        val existingValues = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
        check(existingValues.isEmpty()) {
            "Ключ Android Keystore отсутствует, а зашифрованные настройки ещё существуют"
        }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            spec.setUnlockedDeviceRequired(true)
        }
        generator.init(spec.build())
        return generator.generateKey()
    }
}

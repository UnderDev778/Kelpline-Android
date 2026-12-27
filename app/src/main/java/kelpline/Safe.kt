package kelpline

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/**
 * Keeps the sign-in locked with a key that never leaves Android's key store. A backup of the
 * app can't be read on another phone, where one signs in again.
 */
class Safe(context: Context) {
    private val kept = context.getSharedPreferences("safe", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(NAME, null) as? SecretKey)?.let { return it }
        val how = KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(how) }.generateKey()
    }

    fun open(): JSONObject = runCatching {
        val whole = Base64.decode(kept.getString("all", null) ?: return JSONObject(), Base64.NO_WRAP)
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, whole, 0, 12))
        JSONObject(String(cipher.doFinal(whole, 12, whole.size - 12)))
    }.getOrElse { JSONObject() }

    fun close(all: JSONObject) {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val whole = cipher.iv + cipher.doFinal(all.toString().toByteArray())
        kept.edit().putString("all", Base64.encodeToString(whole, Base64.NO_WRAP)).commit()
    }

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val NAME = "kelpline"
        const val CIPHER = "AES/GCM/NoPadding"
    }
}

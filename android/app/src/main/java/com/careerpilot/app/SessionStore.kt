package com.careerpilot.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class SessionStore(context: Context, private val server: String) {
    private val prefs = context.getSharedPreferences("careerpilot_session", Context.MODE_PRIVATE)

    suspend fun read(): String? = withContext(Dispatchers.IO) {
        val encoded = prefs.getString(TOKEN, null) ?: return@withContext null
        try {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            if (payload.size <= IV_BYTES + TAG_BYTES) throw GeneralSecurityException("Invalid session")
            val key = keyStore().getKey(KEY, null) as? SecretKey
                ?: throw GeneralSecurityException("Session key missing")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, payload, 0, IV_BYTES))
            cipher.updateAAD(server.toByteArray(Charsets.UTF_8))
            cipher.doFinal(payload, IV_BYTES, payload.size - IV_BYTES).toString(Charsets.UTF_8)
        } catch (_: GeneralSecurityException) {
            clearStoredToken()
            null
        } catch (_: IllegalArgumentException) {
            clearStoredToken()
            null
        }
    }

    suspend fun save(token: String): Unit = withContext(Dispatchers.IO) {
        val key = keyStore().getKey(KEY, null) as? SecretKey ?: createKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(server.toByteArray(Charsets.UTF_8))
        check(cipher.iv.size == IV_BYTES)
        val ciphertext = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val encoded = Base64.encodeToString(cipher.iv + ciphertext, Base64.NO_WRAP)
        if (!prefs.edit().putString(TOKEN, encoded).commit()) throw IOException("Cannot save session")
    }

    suspend fun clear() = withContext(Dispatchers.IO) { clearStoredToken() }

    private val recentPrefs = context.getSharedPreferences("careerpilot_recent_accounts", Context.MODE_PRIVATE)

    fun readRecentAccounts(): List<RecentAccountEntry> {
        val raw = recentPrefs.getString(recentKey(), null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx ->
                val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                val email = obj.optString("email").trim()
                if (email.isBlank()) return@mapNotNull null
                val name = obj.optString("display_name").trim().ifBlank { email.substringBefore("@") }
                RecentAccountEntry(email = email, displayName = name)
            }.take(MAX_RECENT_ACCOUNTS)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun recordRecentAccount(email: String, displayName: String) {
        val normalizedEmail = email.trim().lowercase()
        if (normalizedEmail.isBlank()) return
        val normalizedName = displayName.trim().ifBlank { normalizedEmail.substringBefore("@") }
        val updated = buildList {
            add(RecentAccountEntry(email = normalizedEmail, displayName = normalizedName))
            readRecentAccounts()
                .filterNot { it.email.equals(normalizedEmail, ignoreCase = true) }
                .forEach { add(it) }
        }.take(MAX_RECENT_ACCOUNTS)
        val arr = JSONArray()
        updated.forEach { entry ->
            arr.put(JSONObject().put("email", entry.email).put("display_name", entry.displayName))
        }
        recentPrefs.edit().putString(recentKey(), arr.toString()).apply()
    }

    private fun recentKey(): String = "recent_$server"

    private fun clearStoredToken() {
        if (!prefs.edit().remove(TOKEN).commit()) throw IOException("Cannot clear session")
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun createKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val TOKEN = "encrypted_token"
        const val KEY = "careerpilot_access_token"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
        const val MAX_RECENT_ACCOUNTS = 4
    }
}

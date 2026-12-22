package com.careerpilot.app

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class SharedPreferencesPendingStore(
    private val prefs: SharedPreferences,
) : PendingKeyValueStore {
    constructor(context: Context, prefsName: String) : this(
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE),
    )

    override fun contains(key: String): Boolean = prefs.contains(key)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        if (!prefs.edit().putString(key, value).commit()) {
            throw IOException("Failed to persist preference key: $key")
        }
    }

    override fun remove(key: String) {
        if (!prefs.edit().remove(key).commit()) {
            throw IOException("Failed to remove preference key: $key")
        }
    }
}

internal class SessionStore(context: Context, private val server: String) : SessionPersistence {
    private val prefs = context.getSharedPreferences("careerpilot_session", Context.MODE_PRIVATE)
    private val recentStore = RecentAccountStore(
        storage = SharedPreferencesPendingStore(context, "careerpilot_recent_accounts"),
        server = server,
    )
    private val recoveryStore = PendingRecoveryStore(
        storage = SharedPreferencesPendingStore(context, "careerpilot_pending_recovery"),
        server = server,
    )

    override suspend fun read(): String? = withContext(Dispatchers.IO) {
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

    override suspend fun save(token: String): Unit = withContext(Dispatchers.IO) {
        val key = keyStore().getKey(KEY, null) as? SecretKey ?: createKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(server.toByteArray(Charsets.UTF_8))
        check(cipher.iv.size == IV_BYTES)
        val ciphertext = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val encoded = Base64.encodeToString(cipher.iv + ciphertext, Base64.NO_WRAP)
        if (!prefs.edit().putString(TOKEN, encoded).commit()) throw IOException("Cannot save session")
    }

    override suspend fun clear() = withContext(Dispatchers.IO) { clearStoredToken() }

    override fun readRecentAccounts(): List<RecentAccountEntry> = recentStore.read()

    override fun recordRecentAccount(email: String, displayName: String) {
        recentStore.record(email, displayName)
    }

    override fun removeRecentAccount(email: String) {
        recentStore.remove(email)
    }

    override fun readPendingRecovery(): PendingRecoveryMarker? = recoveryStore.read()

    override fun savePendingRecovery(marker: PendingRecoveryMarker) {
        recoveryStore.save(marker)
    }

    override fun clearPendingRecovery() {
        recoveryStore.clear()
    }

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
    }
}

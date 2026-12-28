package com.xdutsuay.chidori.secrets

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Android [SecretStore]: values are AES-256-GCM encrypted by a master key that
 * lives in AndroidKeyStore and never leaves it; ciphertext plus IV are kept in
 * [EncryptedSharedPreferences] under app-private storage.
 *
 * This mirrors the crypto stack already used elsewhere in the app
 * (`cloud/EncryptedCloudKeyStore`, `computer/remote/RemoteKeyVault`,
 * `computer/api/WifiApiPlatform`): the same AndroidX Security
 * `MasterKey` + `EncryptedSharedPreferences`/`EncryptedFile` pattern, so there
 * is exactly one Keystore-backed scheme to reason about.
 *
 * Fails closed like `EncryptedCloudKeyStore`: if the keystore entry was
 * invalidated (backup restore on another device, lock-screen change, ...),
 * reads return null and writes throw [SecretStoreException]. Pairing callers
 * map a missing token to "auth lost, re-pair", never a crash.
 */
class AndroidKeystoreSecretStore private constructor(
    private val prefs: SharedPreferences?,
    private val initError: Throwable?,
) : SecretStore {

    override fun put(key: String, value: String) {
        val store = prefs ?: throw SecretStoreException(
            "Secure secret storage is unavailable on this device",
            initError,
        )
        try {
            // commit(), not apply(): a pairing token that is acknowledged by
            // the desktop but lost on an async disk write means silent auth loss.
            if (!store.edit().putString(prefKey(key), value).commit()) {
                throw SecretStoreException("Secure secret storage rejected the write")
            }
        } catch (e: SecretStoreException) {
            throw e
        } catch (t: Throwable) {
            throw SecretStoreException("Could not write to secure secret storage", t)
        }
    }

    override fun get(key: String): String? {
        val store = prefs ?: return null
        return try {
            store.getString(prefKey(key), null)
        } catch (_: Throwable) {
            // Corrupt ciphertext / invalidated key: behave like "no secret".
            null
        }
    }

    override fun delete(key: String) {
        val store = prefs ?: return
        runCatching { store.edit().remove(prefKey(key)).commit() }
    }

    companion object {
        /**
         * SharedPreferences file holding the encrypted material. Excluded from
         * backup/device transfer in `res/xml/backup_rules.xml` and
         * `res/xml/data_extraction_rules.xml` (the Keystore key is device-bound
         * and never backed up, so a restored copy would be undecryptable).
         */
        const val PREFS_NAME = "companion_secrets"

        private const val KEY_PREFIX = "secret."

        fun create(context: Context): AndroidKeystoreSecretStore = try {
            val masterKey = MasterKey.Builder(context.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            val prefs = EncryptedSharedPreferences.create(
                context.applicationContext,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
            AndroidKeystoreSecretStore(prefs, null)
        } catch (t: Throwable) {
            AndroidKeystoreSecretStore(null, t)
        }

        /** Test/JVM helper wrapping an ordinary [SharedPreferences] (no Keystore). */
        fun forTesting(prefs: SharedPreferences): AndroidKeystoreSecretStore =
            AndroidKeystoreSecretStore(prefs, null)

        /** Test helper for the fail-closed ("Keystore unavailable") path. */
        fun unavailableForTesting(cause: Throwable? = null): AndroidKeystoreSecretStore =
            AndroidKeystoreSecretStore(null, cause)

        /** Namespaced preference key; keeps unrelated secrets from colliding. */
        fun prefKey(key: String): String = KEY_PREFIX + key
    }
}

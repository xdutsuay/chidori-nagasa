package com.xdutsuay.chidori.secrets

/**
 * Portable key/value storage for secrets (auth tokens, API keys) that must not
 * sit in plaintext in a database or ordinary preferences.
 *
 * Deliberately free of Android types: the Android backing lives in
 * [AndroidKeystoreSecretStore], and another platform (desktop, JVM tests) can
 * provide its own implementation without pulling in `android.*`.
 *
 * Implementations must never log values or write them in plaintext.
 */
interface SecretStore {

    /**
     * Stores [value] under [key], replacing any previous value.
     *
     * @throws SecretStoreException when the underlying secure storage cannot
     *   be used (e.g. an invalidated platform keystore entry).
     */
    fun put(key: String, value: String)

    /**
     * Returns the stored value for [key], or null when it is absent *or*
     * unreadable (corrupt ciphertext, invalidated keystore key). Callers must
     * treat null as "the secret is gone" and re-establish it (for pairing
     * tokens: ask the user to repair the pairing) instead of crashing.
     */
    fun get(key: String): String?

    /** Removes [key]; a no-op when it is absent or unreadable. */
    fun delete(key: String)

    fun contains(key: String): Boolean = get(key) != null
}

/** Secure storage could not be opened or written. Never carries secret material. */
class SecretStoreException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

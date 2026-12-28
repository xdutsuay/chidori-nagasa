package com.xdutsuay.chidori.secrets

/**
 * In-memory [SecretStore] for unit tests. Never used in production.
 * [failReads]/[failWrites] simulate an invalidated Keystore entry.
 */
class FakeSecretStore(initial: Map<String, String> = emptyMap()) : SecretStore {

    val values: MutableMap<String, String> = initial.toMutableMap()
    var failReads = false
    var failWrites = false

    override fun put(key: String, value: String) {
        if (failWrites) throw SecretStoreException("forced secret-store write failure")
        values[key] = value
    }

    override fun get(key: String): String? {
        if (failReads) throw SecretStoreException("forced secret-store read failure")
        return values[key]
    }

    override fun delete(key: String) {
        values.remove(key)
    }
}

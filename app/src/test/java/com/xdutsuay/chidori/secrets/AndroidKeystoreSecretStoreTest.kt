package com.xdutsuay.chidori.secrets

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Robolectric-light coverage of the Android SecretStore semantics. The real
 * Keystore-backed encryption comes from AndroidX Security (`MasterKey` +
 * `EncryptedSharedPreferences`, the same stack as EncryptedCloudKeyStore); the
 * Keystore itself is device/emulator territory, so these tests exercise the
 * store logic through ordinary Robolectric SharedPreferences plus the
 * fail-closed paths.
 */
@RunWith(RobolectricTestRunner::class)
class AndroidKeystoreSecretStoreTest {

    private lateinit var prefs: SharedPreferences
    private lateinit var store: AndroidKeystoreSecretStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefs = context.getSharedPreferences("secret-store-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = AndroidKeystoreSecretStore.forTesting(prefs)
    }

    @Test
    fun `round trips a value under a namespaced key`() {
        store.put("pairing.token.srv-1", "tok-1")

        assertEquals("tok-1", store.get("pairing.token.srv-1"))
        assertTrue(store.contains("pairing.token.srv-1"))
        assertEquals(
            "tok-1",
            prefs.getString(AndroidKeystoreSecretStore.prefKey("pairing.token.srv-1"), null),
        )
        assertNull(store.get("pairing.token.srv-2"))
    }

    @Test
    fun `put replaces the previous value and delete removes it`() {
        store.put("pairing.token.srv-1", "old")
        store.put("pairing.token.srv-1", "new")
        assertEquals("new", store.get("pairing.token.srv-1"))

        store.delete("pairing.token.srv-1")

        assertNull(store.get("pairing.token.srv-1"))
        assertFalse(store.contains("pairing.token.srv-1"))
    }

    @Test
    fun `an unreadable backing store behaves like a missing secret`() {
        store.put("pairing.token.srv-1", "tok-1")
        val broken = AndroidKeystoreSecretStore.forTesting(ThrowingSharedPreferences(prefs))

        assertNull(broken.get("pairing.token.srv-1"))
    }

    @Test
    fun `writes fail closed when secure storage is unavailable`() {
        val unavailable = AndroidKeystoreSecretStore.unavailableForTesting(
            IllegalStateException("keystore entry invalidated")
        )

        assertNull(unavailable.get("pairing.token.srv-1"))
        unavailable.delete("pairing.token.srv-1") // no-op, never throws

        val error = assertThrows(SecretStoreException::class.java) {
            unavailable.put("pairing.token.srv-1", "tok-1")
        }
        assertFalse(error.message.orEmpty().contains("tok-1"))
    }
}

/** Delegates everything except reads of stored values, which fail like an invalidated key. */
private class ThrowingSharedPreferences(
    private val delegate: SharedPreferences,
) : SharedPreferences by delegate {
    override fun getString(key: String?, defValue: String?): String? =
        throw IllegalStateException("keystore entry invalidated")
}

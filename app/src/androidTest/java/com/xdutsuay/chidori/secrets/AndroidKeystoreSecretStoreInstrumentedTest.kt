package com.xdutsuay.chidori.secrets

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xdutsuay.chidori.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.security.KeyStore

/**
 * On-device smoke coverage for the real AndroidKeyStore-backed SecretStore
 * (companion bearer tokens), plus the backup-rule exclusions that keep
 * `companion_secrets.xml*` and `chidori_coordinator.db*` on the device.
 *
 * Uses only the application context and deletes the keys it creates in
 * [tearDown], so no other test or app state is disturbed.
 */
@RunWith(AndroidJUnit4::class)
class AndroidKeystoreSecretStoreInstrumentedTest {

    private lateinit var context: Context
    private val testKeys = listOf("smoke.roundtrip.key", "smoke.persistence.key")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearTestKeys()
    }

    @After
    fun tearDown() {
        clearTestKeys()
    }

    private fun clearTestKeys() {
        val store = AndroidKeystoreSecretStore.create(context.applicationContext)
        testKeys.forEach { store.delete(it) }
        // Drop the prefs file only when there are no remaining encrypted
        // entries, so we never wipe secrets belonging to the running app.
        val file = prefsFile()
        if (file.isFile) {
            val contents = file.readText()
            if (!contents.contains("<string") && !contents.contains("<long") &&
                !contents.contains("<int") && !contents.contains("<boolean")
            ) {
                file.delete()
                File(file.parentFile, file.name + ".bak").delete()
            }
        }
    }

    private fun prefsFile(): File =
        File(context.applicationInfo.dataDir, "shared_prefs/${AndroidKeystoreSecretStore.PREFS_NAME}.xml")

    @Test
    fun putGetReplaceDeleteRoundTrip_usesAndroidKeyStore() {
        val store = AndroidKeystoreSecretStore.create(context.applicationContext)
        val key = testKeys.first()

        assertNull("Missing secret must read as null", store.get(key))
        assertFalse(store.contains(key))

        store.put(key, "smoke-token-v1")
        assertEquals("smoke-token-v1", store.get(key))
        assertTrue(store.contains(key))

        // Prove the master key really lives in AndroidKeyStore, not in app storage.
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val masterKeyAliases = keyStore.aliases().toList()
            .filter { it.contains("androidx_security_master_key_") }
        assertTrue(
            "Expected an AndroidKeyStore MasterKey alias, saw: $masterKeyAliases",
            masterKeyAliases.isNotEmpty(),
        )

        store.put(key, "smoke-token-v2")
        assertEquals("Replaced secret must win", "smoke-token-v2", store.get(key))

        store.delete(key)
        assertNull("Deleted secret must be gone", store.get(key))
        assertFalse(store.contains(key))
    }

    @Test
    fun freshStoreOnApplicationContext_readsSameSecret_withoutPlaintextOnDisk() {
        val key = testKeys[1]
        val secret = "smoke-secret-never-in-plaintext-9f8e7d6c"
        val first = AndroidKeystoreSecretStore.create(context.applicationContext)
        first.put(key, secret)

        // Simulate process/app-context recreation with a brand new store instance
        // (no Process.killProcess, which would abort the instrumentation suite).
        val fresh = AndroidKeystoreSecretStore.create(context.applicationContext)
        assertEquals(secret, fresh.get(key))

        val file = prefsFile()
        assertTrue("EncryptedSharedPreferences file should exist", file.isFile)
        val xml = file.readText()
        assertFalse("Plaintext token must not appear in shared_prefs", xml.contains(secret))
        assertFalse("Pref key must be encrypted too", xml.contains(key))
    }

    @Test
    fun unavailableStore_failsClosed() {
        val closed = AndroidKeystoreSecretStore.unavailableForTesting(
            IllegalStateException("simulated invalidated AndroidKeyStore entry"),
        )
        assertNull("Unavailable store must read as 'no secret'", closed.get("any.key"))
        closed.delete("any.key") // no-op, must not throw
        val thrown = assertThrows(SecretStoreException::class.java) {
            closed.put("any.key", "smoke-token")
        }
        assertNotNull(thrown.cause)
        assertEquals("simulated invalidated AndroidKeyStore entry", thrown.cause?.message)
    }

    @Test
    fun backupRules_excludeCompanionSecretsAndCoordinatorDatabase() {
        val fullBackupExcludes = parseExcludes(R.xml.backup_rules)
        assertTrue(
            "Auto Backup must exclude companion_secrets.xml, found: $fullBackupExcludes",
            "sharedpref" to "${AndroidKeystoreSecretStore.PREFS_NAME}.xml" in fullBackupExcludes,
        )
        assertTrue(
            "Auto Backup must exclude companion_secrets.xml.bak",
            "sharedpref" to "${AndroidKeystoreSecretStore.PREFS_NAME}.xml.bak" in fullBackupExcludes,
        )
        assertTrue(
            "Auto Backup must exclude chidori_coordinator.db",
            "database" to "chidori_coordinator.db" in fullBackupExcludes,
        )

        val dataExtraction = parseDataExtractionExcludes(R.xml.data_extraction_rules)
        for (section in listOf("cloud-backup", "device-transfer")) {
            val excludes = dataExtraction[section].orEmpty()
            assertTrue(
                "$section must exclude companion_secrets.xml, found: $excludes",
                "sharedpref" to "${AndroidKeystoreSecretStore.PREFS_NAME}.xml" in excludes,
            )
            assertTrue(
                "$section must exclude chidori_coordinator.db",
                "database" to "chidori_coordinator.db" in excludes,
            )
        }

        // ApplicationInfo.allowBackup/fullBackupContent/dataExtractionRules are
        // no longer exposed in the API 36 stub; assert the effective rules from
        // the merged XML resources above instead.
    }

    private fun parseExcludes(xmlRes: Int): List<Pair<String, String>> {
        val excludes = mutableListOf<Pair<String, String>>()
        val parser = context.resources.getXml(xmlRes)
        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "exclude") {
                    excludes += parser.getAttributeValue(null, "domain") to
                        parser.getAttributeValue(null, "path")
                }
                event = parser.next()
            }
        } finally {
            parser.close()
        }
        return excludes
    }

    private fun parseDataExtractionExcludes(xmlRes: Int): Map<String, List<Pair<String, String>>> {
        val result = mutableMapOf<String, MutableList<Pair<String, String>>>()
        val parser = context.resources.getXml(xmlRes)
        var section: String? = null
        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "cloud-backup", "device-transfer" -> {
                            section = parser.name
                            result.putIfAbsent(parser.name, mutableListOf())
                        }
                        "exclude" -> section?.let {
                            result.getOrPut(it) { mutableListOf() } +=
                                parser.getAttributeValue(null, "domain") to
                                parser.getAttributeValue(null, "path")
                        }
                    }
                    XmlPullParser.END_TAG -> if (parser.name == section) section = null
                }
                event = parser.next()
            }
        } finally {
            parser.close()
        }
        return result
    }
}

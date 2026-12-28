package com.xdutsuay.chidori.coordinator.pairing.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.pairing.PairingSecretKeys
import com.xdutsuay.chidori.secrets.AndroidKeystoreSecretStore
import com.xdutsuay.chidori.secrets.SecretStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device Room migration smoke for `chidori_coordinator.db`:
 * v1 (plaintext `authToken`) -> v2 (token moved to AndroidKeyStore, column
 * dropped) -> v3 (per-desktop metadata columns) -> v4 (remote chat cache +
 * ordering index).
 *
 * Uses a dedicated database file (never `CoordinatorDatabase.getInstance`'s
 * process singleton) and a real [AndroidKeystoreSecretStore]. The v1 schema is
 * reproduced verbatim from `app/schemas/.../1.json`, matching the JVM
 * `CoordinatorDatabaseMigrationTest` approach without adding `room-testing`.
 */
@RunWith(AndroidJUnit4::class)
class CoordinatorMigrationSmokeTest {

    private lateinit var context: Context
    private val dbName = "chidori_coordinator_migration_smoke.db"
    private var db: CoordinatorDatabase? = null
    private val smokeInstanceIds = listOf("smoke-a", "smoke-b", "smoke-repair")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
        clearSecrets()
    }

    @After
    fun tearDown() {
        db?.close()
        db = null
        context.deleteDatabase(dbName)
        clearSecrets()
    }

    private fun clearSecrets() {
        val secrets = AndroidKeystoreSecretStore.create(context.applicationContext)
        smokeInstanceIds.forEach { secrets.delete(PairingSecretKeys.authToken(it)) }
    }

    /** Exact v1 schema from `app/schemas/.../1.json` (with plaintext authToken). */
    private fun createV1Database(vararg insertSql: String) {
        context.getDatabasePath(dbName).parentFile?.mkdirs()
        val legacy = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(dbName), null)
        legacy.execSQL(
            "CREATE TABLE IF NOT EXISTS `paired_instances` (" +
                "`instanceId` TEXT NOT NULL, `displayName` TEXT NOT NULL, " +
                "`lastKnownHost` TEXT NOT NULL, `lastKnownPort` INTEGER NOT NULL, " +
                "`pairingState` TEXT NOT NULL, `nodeModeEnabled` INTEGER NOT NULL, " +
                "`authToken` TEXT, `pairedAtEpochMillis` INTEGER NOT NULL, " +
                "PRIMARY KEY(`instanceId`))"
        )
        insertSql.forEach { legacy.execSQL(it) }
        legacy.version = 1
        legacy.close()
    }

    private fun openLatest(secrets: SecretStore): CoordinatorDatabase =
        Room.databaseBuilder(context, CoordinatorDatabase::class.java, dbName)
            .addMigrations(
                CoordinatorDatabase.migration1To2(secrets),
                CoordinatorDatabase.migration2To3(),
                CoordinatorDatabase.MIGRATION_3_4,
            )
            .allowMainThreadQueries()
            .build()
            .also { db = it }

    private fun readableDb() = db!!.openHelper.readableDatabase

    private fun columnsOf(table: String): List<String> {
        val names = mutableListOf<String>()
        readableDb().query("PRAGMA table_info(`$table`)").use { cursor ->
            val index = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) names += cursor.getString(index)
        }
        return names
    }

    private fun indexesOf(table: String): List<String> {
        val names = mutableListOf<String>()
        readableDb().query("PRAGMA index_list(`$table`)").use { cursor ->
            val index = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) names += cursor.getString(index)
        }
        return names
    }

    private fun tableExists(table: String): Boolean {
        readableDb().query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(table),
        ).use { return it.moveToFirst() }
    }

    private fun schemaIdentityHash(): String? {
        readableDb().query("SELECT identity_hash FROM room_master_table WHERE id = 42").use { cursor ->
            return if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    private fun userVersion(): Int {
        readableDb().query("PRAGMA user_version").use { cursor ->
            cursor.moveToFirst()
            return cursor.getInt(0)
        }
    }

    @Test
    fun v1ToV4Migration_movesTokensToKeystore_preservesRowsAndAddsV3V4Schema() = runBlocking {
        createV1Database(
            "INSERT INTO paired_instances VALUES " +
                "('smoke-a','Studio','10.0.0.5',8027,'PAIRED',0,'smoke-token-a',111)",
            "INSERT INTO paired_instances VALUES " +
                "('smoke-b','Laptop','10.0.0.6',8028,'PAIRED',1,NULL,222)",
        )
        val secrets = AndroidKeystoreSecretStore.create(context.applicationContext)
        val database = openLatest(secrets)

        // v1 -> v2: token relocated to Keystore, plaintext column gone.
        assertEquals("smoke-token-a", secrets.get(PairingSecretKeys.authToken("smoke-a")))
        assertNull(secrets.get(PairingSecretKeys.authToken("smoke-b")))
        val columns = columnsOf("paired_instances")
        assertFalse("Plaintext authToken column must be dropped", "authToken" in columns)

        // v2 -> v3: metadata columns exist and start null for legacy rows.
        for (column in listOf(
            "lastSeenAtEpochMillis",
            "lastConnectedAtEpochMillis",
            "lastProtocolVersion",
            "lastUsedAtEpochMillis",
        )) {
            assertTrue("Missing v3 column $column", column in columns)
        }

        // v3 -> v4: remote chat table and ordering index exist.
        assertTrue("Missing v4 remote chat table", tableExists("remote_chat_messages"))
        assertTrue(
            "Missing v4 ordering index",
            "index_remote_chat_messages_order" in indexesOf("remote_chat_messages"),
        )
        assertEquals(4, userVersion())
        assertEquals(
            "Room validated the migrated schema against exported v4",
            "8114107251e23856cac8382035bca71c",
            schemaIdentityHash(),
        )

        // Paired rows preserved (ordered by pairedAtEpochMillis DESC).
        val rows = database.pairedInstanceDao().getAll()
        assertEquals(listOf("smoke-b", "smoke-a"), rows.map { it.instanceId })
        val desk = rows.first { it.instanceId == "smoke-a" }
        assertEquals("Studio", desk.displayName)
        assertEquals("10.0.0.5", desk.lastKnownHost)
        assertEquals(8027, desk.lastKnownPort)
        assertEquals(PairingState.PAIRED.name, desk.pairingState)
        assertEquals(false, desk.nodeModeEnabled)
        assertEquals(111L, desk.pairedAtEpochMillis)
        assertNull(desk.lastSeenAtEpochMillis)
        assertNull(desk.lastConnectedAtEpochMillis)
        assertNull(desk.lastProtocolVersion)
        assertNull(desk.lastUsedAtEpochMillis)
        val laptop = rows.first { it.instanceId == "smoke-b" }
        assertEquals(true, laptop.nodeModeEnabled)
        assertEquals(PairingState.PAIRED.name, laptop.pairingState)

        // The v4 remote chat cache is actually writable after migration.
        database.remoteChatDao().upsert(
            RemoteChatMessageEntity(
                instanceId = "smoke-a",
                messageId = "migrated-1",
                fromUser = false,
                text = "restored after migration",
                sentAtEpochMillis = 1_000L,
            ),
        )
        assertEquals(
            "restored after migration",
            database.remoteChatDao().getSession("smoke-a").single().text,
        )
    }

    @Test
    fun v1ToV4Migration_whenKeystoreUnavailable_flagsRowForRepair() = runBlocking {
        createV1Database(
            "INSERT INTO paired_instances VALUES " +
                "('smoke-repair','Desk','10.0.0.9',8027,'PAIRED',0,'smoke-token-repair',333)",
        )
        val unavailable = AndroidKeystoreSecretStore.unavailableForTesting(
            IllegalStateException("simulated invalidated keystore"),
        )
        val database = openLatest(unavailable)

        val rows = database.pairedInstanceDao().getAll()
        assertEquals(1, rows.size)
        assertEquals("smoke-repair", rows.single().instanceId)
        assertEquals(PairingState.REQUIRES_REPAIR.name, rows.single().pairingState)
        assertNull(unavailable.get(PairingSecretKeys.authToken("smoke-repair")))
        assertFalse("authToken" in columnsOf("paired_instances"))
        assertEquals(4, userVersion())
    }
}

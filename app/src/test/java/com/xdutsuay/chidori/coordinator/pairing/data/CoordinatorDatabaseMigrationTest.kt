package com.xdutsuay.chidori.coordinator.pairing.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.pairing.PairingSecretKeys
import com.xdutsuay.chidori.secrets.FakeSecretStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Room migration coverage for `chidori_coordinator.db`:
 * - 1 → 2: the plaintext bearer token moves into the SecretStore and the
 *   column disappears; a broken SecretStore keeps the row and flags it for
 *   repair instead of failing the migration.
 * - 2 → 3: nullable per-desktop metadata columns are added without touching
 *   rows, pairing state or endpoints.
 * - 3 → 4: the phone-only remote chat cache table and ordering index are
 *   created without touching paired rows or tokens (F1).
 *
 * Each old database is created with the exact SQL exported in
 * `app/schemas/…/<version>.json` (without Room's identity table, which Room
 * writes after a successful migration), so this exercises the real migration
 * path end to end.
 */
@RunWith(RobolectricTestRunner::class)
class CoordinatorDatabaseMigrationTest {

    private lateinit var context: Context
    private val dbName = "coordinator-migration-test.db"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun createV1Database(vararg rows: String) {
        context.getDatabasePath(dbName).parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(dbName), null)
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `paired_instances` (" +
                "`instanceId` TEXT NOT NULL, `displayName` TEXT NOT NULL, " +
                "`lastKnownHost` TEXT NOT NULL, `lastKnownPort` INTEGER NOT NULL, " +
                "`pairingState` TEXT NOT NULL, `nodeModeEnabled` INTEGER NOT NULL, " +
                "`authToken` TEXT, `pairedAtEpochMillis` INTEGER NOT NULL, " +
                "PRIMARY KEY(`instanceId`))"
        )
        rows.forEach { db.execSQL(it) }
        db.version = 1
        db.close()
    }

    /** Exact v2 schema from `app/schemas/…/2.json` (token already in the SecretStore). */
    private fun createV2Database(vararg rows: String) {
        context.getDatabasePath(dbName).parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(dbName), null)
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `paired_instances` (" +
                "`instanceId` TEXT NOT NULL, `displayName` TEXT NOT NULL, " +
                "`lastKnownHost` TEXT NOT NULL, `lastKnownPort` INTEGER NOT NULL, " +
                "`pairingState` TEXT NOT NULL, `nodeModeEnabled` INTEGER NOT NULL, " +
                "`pairedAtEpochMillis` INTEGER NOT NULL, " +
                "PRIMARY KEY(`instanceId`))"
        )
        rows.forEach { db.execSQL(it) }
        db.version = 2
        db.close()
    }

    /** Exact v3 schema from `app/schemas/…/3.json`. */
    private fun createV3Database(vararg rows: String) {
        context.getDatabasePath(dbName).parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(dbName), null)
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `paired_instances` (" +
                "`instanceId` TEXT NOT NULL, `displayName` TEXT NOT NULL, " +
                "`lastKnownHost` TEXT NOT NULL, `lastKnownPort` INTEGER NOT NULL, " +
                "`pairingState` TEXT NOT NULL, `nodeModeEnabled` INTEGER NOT NULL, " +
                "`pairedAtEpochMillis` INTEGER NOT NULL, `lastSeenAtEpochMillis` INTEGER, " +
                "`lastConnectedAtEpochMillis` INTEGER, `lastProtocolVersion` TEXT, " +
                "`lastUsedAtEpochMillis` INTEGER, PRIMARY KEY(`instanceId`))"
        )
        rows.forEach { db.execSQL(it) }
        db.version = 3
        db.close()
    }

    private fun openLatest(secrets: FakeSecretStore): CoordinatorDatabase =
        Room.databaseBuilder(context, CoordinatorDatabase::class.java, dbName)
            .addMigrations(
                CoordinatorDatabase.migration1To2(secrets),
                CoordinatorDatabase.migration2To3(),
                CoordinatorDatabase.MIGRATION_3_4,
            )
            .allowMainThreadQueries()
            .build()

    @Test
    fun `plaintext tokens move to the secret store and the column is dropped`() = runBlocking {
        createV1Database(
            "INSERT INTO paired_instances VALUES " +
                "('srv-1','Desk','10.0.0.5',8027,'PAIRED',0,'tok-1',111)",
            "INSERT INTO paired_instances VALUES " +
                "('srv-2','Laptop','10.0.0.6',8028,'PAIRED',1,NULL,222)",
        )
        val secrets = FakeSecretStore()
        val db = openLatest(secrets)

        val rows = db.pairedInstanceDao().getAll()

        assertEquals(listOf("srv-2", "srv-1"), rows.map { it.instanceId }) // pairedAt DESC
        assertEquals("tok-1", secrets.get(PairingSecretKeys.authToken("srv-1")))
        assertNull(secrets.get(PairingSecretKeys.authToken("srv-2")))
        assertEquals(PairingState.PAIRED.name, rows.first { it.instanceId == "srv-1" }.pairingState)
        assertEquals("10.0.0.5", rows.first { it.instanceId == "srv-1" }.lastKnownHost)
        assertEquals(8027, rows.first { it.instanceId == "srv-1" }.lastKnownPort)

        // The plaintext column is really gone, not just nulled.
        val columns = mutableListOf<String>()
        db.openHelper.readableDatabase.query("PRAGMA table_info(paired_instances)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) columns += cursor.getString(nameIndex)
        }
        assertFalse("authToken" in columns)
        db.close()
    }

    @Test
    fun `a broken secret store keeps the rows and flags them for repair`() = runBlocking {
        createV1Database(
            "INSERT INTO paired_instances VALUES " +
                "('srv-1','Desk','10.0.0.5',8027,'PAIRED',0,'tok-1',111)",
        )
        val secrets = FakeSecretStore().apply { failWrites = true }
        val db = openLatest(secrets)

        val rows = db.pairedInstanceDao().getAll()

        assertEquals(1, rows.size)
        assertEquals("srv-1", rows.single().instanceId)
        assertEquals(PairingState.REQUIRES_REPAIR.name, rows.single().pairingState)
        db.close()
    }

    @Test
    fun `v2 to v3 adds nullable metadata columns and keeps every row`() = runBlocking {
        createV2Database(
            "INSERT INTO paired_instances VALUES ('srv-1','Desk','10.0.0.5',8027,'PAIRED',0,111)",
            "INSERT INTO paired_instances VALUES ('srv-2','Laptop','10.0.0.6',8028,'REQUIRES_REPAIR',1,222)",
        )
        val db = openLatest(FakeSecretStore())

        val rows = db.pairedInstanceDao().getAll()

        // Same rows, same order (pairedAt DESC), same pairing/endpoint data.
        assertEquals(listOf("srv-2", "srv-1"), rows.map { it.instanceId })
        assertEquals("Laptop", rows[0].displayName)
        assertEquals("10.0.0.6", rows[0].lastKnownHost)
        assertEquals(PairingState.REQUIRES_REPAIR.name, rows[0].pairingState)
        assertEquals(true, rows[0].nodeModeEnabled)
        // The new columns start null for migrated rows.
        rows.forEach {
            assertNull(it.lastSeenAtEpochMillis)
            assertNull(it.lastConnectedAtEpochMillis)
            assertNull(it.lastProtocolVersion)
            assertNull(it.lastUsedAtEpochMillis)
        }
        db.close()
    }

    @Test
    fun `v2 to v3 metadata columns are writable without touching the pairing row`() = runBlocking {
        createV2Database(
            "INSERT INTO paired_instances VALUES ('srv-1','Desk','10.0.0.5',8027,'PAIRED',0,111)",
        )
        val db = openLatest(FakeSecretStore())
        val dao = db.pairedInstanceDao()

        dao.markSeen("srv-1", at = 500L, protocolVersion = "1.2.0")
        dao.markUsed("srv-1", at = 900L)

        val row = dao.get("srv-1")!!
        assertEquals(500L, row.lastSeenAtEpochMillis)
        assertEquals("1.2.0", row.lastProtocolVersion)
        assertEquals(900L, row.lastUsedAtEpochMillis)
        assertEquals(PairingState.PAIRED.name, row.pairingState)
        assertEquals("10.0.0.5", row.lastKnownHost)
        assertEquals(111L, row.pairedAtEpochMillis)
        db.close()
    }

    @Test
    fun `v3 to v4 adds the remote chat cache and index without touching paired rows`() = runBlocking {
        createV3Database(
            "INSERT INTO paired_instances VALUES " +
                "('srv-1','Desk','10.0.0.5',8027,'PAIRED',0,111,NULL,500,'1.2.0',700)",
            "INSERT INTO paired_instances VALUES " +
                "('srv-2','Laptop','10.0.0.6',8028,'REQUIRES_REPAIR',1,222,NULL,NULL,NULL,NULL)",
        )
        val db = openLatest(FakeSecretStore())

        val rows = db.pairedInstanceDao().getAll()
        assertEquals(listOf("srv-2", "srv-1"), rows.map { it.instanceId })
        assertEquals("Desk", rows.first { it.instanceId == "srv-1" }.displayName)
        assertEquals("10.0.0.5", rows.first { it.instanceId == "srv-1" }.lastKnownHost)
        assertEquals(PairingState.PAIRED.name, rows.first { it.instanceId == "srv-1" }.pairingState)
        assertEquals(700L, rows.first { it.instanceId == "srv-1" }.lastUsedAtEpochMillis)

        db.remoteChatDao().upsert(
            RemoteChatMessageEntity(
                instanceId = "srv-1",
                messageId = "m1",
                fromUser = false,
                text = "restored",
                sentAtEpochMillis = 1_000L,
            ),
        )
        assertEquals("restored", db.remoteChatDao().getSession("srv-1").single().text)

        val indexNames = mutableListOf<String>()
        db.openHelper.readableDatabase.query("PRAGMA index_list(`remote_chat_messages`)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) indexNames += cursor.getString(nameIndex)
        }
        assertTrue("index_remote_chat_messages_order" in indexNames)
        db.close()
    }
}

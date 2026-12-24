package com.xdutsuay.chidori.coordinator.pairing

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.pairing.data.CoordinatorDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Room-backed store semantics for the M2 metadata: a later upsert (pairing
 * state, endpoint refresh, auth-lost flag) must not wipe lastSeen / lastUsed /
 * lastProtocolVersion, and the metadata writers update only their own columns.
 */
@RunWith(RobolectricTestRunner::class)
class RoomPairedInstanceStoreTest {

    private lateinit var db: CoordinatorDatabase
    private lateinit var store: RoomPairedInstanceStore
    private val id = InstanceId("srv-1")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, CoordinatorDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = RoomPairedInstanceStore(db.pairedInstanceDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun record(state: PairingState = PairingState.PAIRED) = PairedInstance(
        instanceId = id,
        displayName = "Desk",
        lastKnownHost = "10.0.0.5",
        lastKnownPort = 8027,
        pairingState = state,
    )

    @Test
    fun `upsert after a pairing-state change keeps durable metadata`() = runBlocking {
        store.upsert(record())
        store.markSeen(id, atEpochMillis = 100L, protocolVersion = "1.2.0")
        store.markConnected(id, atEpochMillis = 200L, protocolVersion = "1.2.0")
        store.markUsed(id, atEpochMillis = 300L)

        // A caller that knows nothing about the metadata (auth-lost flagging,
        // endpoint refresh, re-pair) must not reset it.
        store.upsert(record(state = PairingState.REQUIRES_REPAIR))

        val row = store.get(id)!!
        assertEquals(PairingState.REQUIRES_REPAIR, row.pairingState)
        // markConnected also counts as seen, so lastSeen is its timestamp.
        assertEquals(200L, row.lastSeenAtEpochMillis)
        assertEquals(200L, row.lastConnectedAtEpochMillis)
        assertEquals("1.2.0", row.lastProtocolVersion)
        assertEquals(300L, row.lastUsedAtEpochMillis)
        assertTrue(row.pairedAtEpochMillis > 0L)
    }

    @Test
    fun `markSeen without a version keeps the last known protocol version`() = runBlocking {
        store.upsert(record())
        store.markSeen(id, atEpochMillis = 100L, protocolVersion = "1.2.0")

        store.markSeen(id, atEpochMillis = 200L, protocolVersion = null)

        val row = store.get(id)!!
        assertEquals(200L, row.lastSeenAtEpochMillis)
        assertEquals("1.2.0", row.lastProtocolVersion)
    }

    @Test
    fun `markConnected also counts as seen and markUsed does not touch other columns`() = runBlocking {
        store.upsert(record())

        store.markConnected(id, atEpochMillis = 500L, protocolVersion = "1.3.0")
        store.markUsed(id, atEpochMillis = 900L)

        val row = store.get(id)!!
        assertEquals(500L, row.lastSeenAtEpochMillis)
        assertEquals(500L, row.lastConnectedAtEpochMillis)
        assertEquals("1.3.0", row.lastProtocolVersion)
        assertEquals(900L, row.lastUsedAtEpochMillis)
    }

    @Test
    fun `metadata updates are scoped to their instance`() = runBlocking {
        val other = InstanceId("srv-2")
        store.upsert(record())
        store.upsert(record().copy(instanceId = other, displayName = "Laptop"))

        store.markUsed(id, atEpochMillis = 900L)

        assertNull(store.get(other)!!.lastUsedAtEpochMillis)
        assertEquals(900L, store.get(id)!!.lastUsedAtEpochMillis)
    }

    @Test
    fun `the last-used ordering puts the most recently used desktop first`() = runBlocking {
        val other = InstanceId("srv-2")
        store.upsert(record())
        store.upsert(record().copy(instanceId = other, displayName = "Laptop"))

        // Newer than both pairedAt stamps, which default to "now".
        store.markUsed(other, atEpochMillis = System.currentTimeMillis() + 10_000L)

        val ordered = db.pairedInstanceDao().observeAllByLastUsed().first()
        assertEquals(listOf("srv-2", "srv-1"), ordered.map { it.instanceId })
    }
}

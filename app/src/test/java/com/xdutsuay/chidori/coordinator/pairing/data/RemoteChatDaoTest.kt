package com.xdutsuay.chidori.coordinator.pairing.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * F1 cache DAO coverage: dedupe by the desktop's message id, deterministic
 * ordering, per-desktop/session isolation, bounded growth and unpair cleanup.
 */
@RunWith(RobolectricTestRunner::class)
class RemoteChatDaoTest {

    private lateinit var context: Context
    private lateinit var db: CoordinatorDatabase
    private val dbName = "remote-chat-dao-test.db"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
        db = Room.databaseBuilder(context, CoordinatorDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(dbName)
    }

    private fun row(
        instanceId: String = "desk-a",
        sessionId: String = DEFAULT_REMOTE_CHAT_SESSION_ID,
        messageId: String,
        text: String,
        sentAt: Long,
        fromUser: Boolean = false,
    ) = RemoteChatMessageEntity(
        instanceId = instanceId,
        sessionId = sessionId,
        messageId = messageId,
        fromUser = fromUser,
        text = text,
        sentAtEpochMillis = sentAt,
    )

    @Test
    fun `round trip orders by sentAt then messageId and isolates desktops and sessions`() = runBlocking {
        val dao = db.remoteChatDao()
        dao.upsertAll(
            listOf(
                row(instanceId = "desk-a", messageId = "b", text = "same-ts-b", sentAt = 100L),
                row(instanceId = "desk-a", messageId = "a", text = "same-ts-a", sentAt = 100L),
                row(instanceId = "desk-a", messageId = "c", text = "earlier", sentAt = 50L),
                row(instanceId = "desk-b", messageId = "a", text = "other desktop", sentAt = 10L),
                row(instanceId = "desk-a", sessionId = "other-session", messageId = "a", text = "other session", sentAt = 10L),
            ),
        )

        assertEquals(
            listOf("c", "a", "b"),
            dao.getSession("desk-a").map { it.messageId },
        )
        assertEquals(
            listOf("earlier", "same-ts-a", "same-ts-b"),
            dao.observeSession("desk-a").first().map { it.text },
        )
        assertEquals(listOf("other desktop"), dao.getSession("desk-b").map { it.text })
        assertEquals(listOf("other session"), dao.getSession("desk-a", "other-session").map { it.text })
        assertEquals(5, dao.getAll().size)
    }

    @Test
    fun `upsert dedupes by desktop message id and updates text in place`() = runBlocking {
        val dao = db.remoteChatDao()
        val first = row(messageId = "m1", text = "Hel", sentAt = 100L, fromUser = true)

        dao.upsert(first)
        dao.upsert(first.copy(text = "Hello", sentAtEpochMillis = 101L))

        val rows = dao.getSession("desk-a")
        assertEquals(1, rows.size)
        assertEquals("Hello", rows.single().text)
        assertEquals(101L, rows.single().sentAtEpochMillis)
        assertTrue(rows.single().fromUser)
    }

    @Test
    fun `trimOldest keeps only the newest rows for one desktop session`() = runBlocking {
        val dao = db.remoteChatDao()
        dao.upsertAll(
            (1..8).map { i ->
                row(messageId = "m$i", text = "msg-$i", sentAt = i * 10L)
            },
        )
        dao.upsert(row(instanceId = "desk-b", messageId = "other", text = "keep me", sentAt = 1L))

        dao.trimOldest("desk-a", keepCount = 3)

        assertEquals(listOf("m6", "m7", "m8"), dao.getSession("desk-a").map { it.messageId })
        assertEquals(listOf("other"), dao.getSession("desk-b").map { it.messageId })
    }

    @Test
    fun `unpair delete removes every cached session for that desktop only`() = runBlocking {
        val dao = db.remoteChatDao()
        dao.upsertAll(
            listOf(
                row(instanceId = "desk-a", messageId = "m1", text = "default", sentAt = 1L),
                row(instanceId = "desk-a", sessionId = "s2", messageId = "m2", text = "other session", sentAt = 2L),
                row(instanceId = "desk-b", messageId = "m3", text = "other desktop", sentAt = 3L),
            ),
        )

        dao.deleteForInstance("desk-a")

        assertEquals(emptyList<RemoteChatMessageEntity>(), dao.getSession("desk-a"))
        assertEquals(emptyList<RemoteChatMessageEntity>(), dao.getSession("desk-a", "s2"))
        assertEquals(listOf("m3"), dao.getSession("desk-b").map { it.messageId })
    }

    @Test
    fun `deleteForSession leaves other sessions of the same desktop intact`() = runBlocking {
        val dao = db.remoteChatDao()
        dao.upsert(row(messageId = "m1", text = "default", sentAt = 1L))
        dao.upsert(row(sessionId = "s2", messageId = "m2", text = "other", sentAt = 2L))

        dao.deleteForSession("desk-a")

        assertEquals(emptyList<RemoteChatMessageEntity>(), dao.getSession("desk-a"))
        assertEquals(listOf("m2"), dao.getSession("desk-a", "s2").map { it.messageId })
    }
}

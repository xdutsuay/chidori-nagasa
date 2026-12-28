package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.RemoteChatMessage
import com.xdutsuay.chidori.coordinator.pairing.data.DEFAULT_REMOTE_CHAT_SESSION_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F1 pure cache-merge coverage: dedupe by desktop id, deterministic order,
 * bounded size and cached provenance that clears on fresh delivery.
 */
class RemoteChatHistoryCacheTest {

    private fun msg(id: String, text: String, sentAt: Long, fromUser: Boolean = false) =
        RemoteChatMessage(id = id, fromUser = fromUser, text = text, sentAtEpochMillis = sentAt)

    @Test
    fun `merge dedupes by desktop id with live winning and orders by sentAt then id`() {
        val cached = listOf(
            msg("c2", "cached-b", 200L),
            msg("c1", "cached-a", 200L),
            msg("old", "cached-old", 100L),
            msg("dup", "cached version", 150L, fromUser = true),
        )
        val live = listOf(msg("dup", "fresh version", 151L, fromUser = true))

        val merged = mergeRemoteChatHistory(cached, live)

        assertEquals(
            listOf("old", "dup", "c1", "c2"),
            merged.messages.map { it.id },
        )
        assertEquals("fresh version", merged.messages.first { it.id == "dup" }.text)
        assertEquals(setOf("old", "c1", "c2"), merged.cachedMessageIds)
        assertTrue(merged.hasCachedMessages)
    }

    @Test
    fun `merge caps to the last limit entries in sorted order`() {
        val cached = (1..6).map { i -> msg("m$i", "text-$i", i * 10L) }
        val live = listOf(msg("live", "fresh", 999L))

        val merged = mergeRemoteChatHistory(cached, live, limit = 3)

        assertEquals(listOf("m5", "m6", "live"), merged.messages.map { it.id })
        assertEquals(setOf("m5", "m6"), merged.cachedMessageIds)
    }

    @Test
    fun `live receipt clears cached provenance for the replaced id`() {
        val state = mergeRemoteChatHistory(
            cached = listOf(msg("c1", "old", 100L), msg("c2", "other", 200L)),
            live = emptyList(),
        )

        val after = appendLiveRemoteChat(state, msg("c1", "fresh", 300L))

        // Same-id live frames replace in place (coalesceRemoteChat's UI rule),
        // so ordering stays stable while cached provenance is cleared.
        assertEquals(listOf("c1", "c2"), after.messages.map { it.id })
        assertEquals("fresh", after.messages.first().text)
        assertEquals(setOf("c2"), after.cachedMessageIds)
    }

    @Test
    fun `consecutive assistant frames coalesce and clear cached marker on the touched bubble`() {
        val state = mergeRemoteChatHistory(
            cached = listOf(msg("a1", "Hel", 100L)),
            live = emptyList(),
        )

        val delta = msg("a2", "lo", 101L)
        val after = appendLiveRemoteChat(state, delta)

        assertEquals(1, after.messages.size)
        assertEquals("a1", after.messages.single().id)
        assertEquals("Hello", after.messages.single().text)
        assertEquals(emptySet<String>(), after.cachedMessageIds)
        assertEquals("a1", coalesceRemoteChatForPersistence(state.messages, delta).id)
        assertEquals("Hello", coalesceRemoteChatForPersistence(state.messages, delta).text)
    }

    @Test
    fun `persistence target is the incoming frame for user echoes and new bubbles`() {
        val existing = listOf(msg("a1", "Hello", 100L))
        val userEcho = msg("u1", "hi", 101L, fromUser = true)
        val newAssistant = msg("a2", "World", 102L)

        assertEquals("u1", coalesceRemoteChatForPersistence(existing, userEcho).id)
        // Consecutive assistant frames persist onto the coalesced bubble id.
        assertEquals("a1", coalesceRemoteChatForPersistence(existing, newAssistant).id)
        assertEquals("HelloWorld", coalesceRemoteChatForPersistence(existing, newAssistant).text)
    }

    @Test
    fun `default session key is stable until a wire session id exists`() {
        assertEquals("default", DEFAULT_REMOTE_CHAT_SESSION_ID)
    }
}

package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.CoordinatorConnectionState
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.model.RemoteChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * M4 keying coverage: chat state (messages, draft, banner, awaiting reply,
 * reconnect budget) belongs to one desktop and survives switching away,
 * without ever leaking into another desktop's session.
 */
class ChatSessionRegistryTest {

    private fun desktop(id: String, name: String = id) = PairedInstance(
        instanceId = InstanceId(id),
        displayName = name,
        lastKnownHost = "192.168.1.10",
        lastKnownPort = 8027,
        pairingState = PairingState.PAIRED,
    )

    private fun message(id: String, text: String) = RemoteChatMessage(
        id = id,
        fromUser = false,
        text = text,
        sentAtEpochMillis = 0L,
    )

    @Test
    fun `each desktop gets its own session - messages and drafts never mix`() {
        val registry = ChatSessionRegistry()
        val a = registry.sessionFor(desktop("a"))
        val b = registry.sessionFor(desktop("b"))

        assertNotSame(a, b)

        a.update {
            it.copy(
                messages = listOf(message("m1", "from a")),
                input = "draft a",
                awaitingReply = true,
                connectionState = CoordinatorConnectionState.CONNECTED,
            )
        }
        b.update { it.copy(input = "draft b") }

        assertEquals("draft a", registry.get("a")!!.state.value.input)
        assertEquals("draft b", registry.get("b")!!.state.value.input)
        assertEquals(listOf("from a"), registry.get("a")!!.state.value.messages.map { it.text })
        assertEquals(emptyList<String>(), registry.get("b")!!.state.value.messages.map { it.text })
        assertEquals(false, registry.get("b")!!.state.value.awaitingReply)
        assertEquals(
            CoordinatorConnectionState.DISCONNECTED,
            registry.get("b")!!.state.value.connectionState,
        )
    }

    @Test
    fun `switching away and back preserves the draft and the backoff`() {
        val registry = ChatSessionRegistry()
        val a = registry.sessionFor(desktop("a"))
        a.update { it.copy(input = "unfinished") }
        a.backoff.nextDelayMillis()
        a.backoff.nextDelayMillis()

        // The visible session switches to b, then back to a.
        registry.sessionFor(desktop("b"))
        val reopened = registry.sessionFor(desktop("a"))

        assertSame(a, reopened)
        assertEquals("unfinished", reopened.state.value.input)
        assertEquals(2, reopened.backoff.attempt)
    }

    @Test
    fun `backoff is per desktop - a failure on one never advances another`() {
        val registry = ChatSessionRegistry()
        val a = registry.sessionFor(desktop("a"))
        val b = registry.sessionFor(desktop("b"))

        a.backoff.nextDelayMillis()
        a.backoff.nextDelayMillis()

        assertEquals(2, a.backoff.attempt)
        assertEquals(0, b.backoff.attempt)
    }

    @Test
    fun `unpairing drops only that desktop's session`() {
        val registry = ChatSessionRegistry()
        registry.sessionFor(desktop("a"))
        registry.sessionFor(desktop("b"))

        val removed = registry.remove("a")

        assertEquals("a", removed?.instanceId)
        assertNull(registry.get("a"))
        assertEquals("b", registry.get("b")?.instanceId)
        assertEquals(listOf("b"), registry.all().map { it.instanceId })
    }

    @Test
    fun `retainOnly prunes sessions for desktops that are gone`() {
        val registry = ChatSessionRegistry()
        registry.sessionFor(desktop("a"))
        registry.sessionFor(desktop("b"))
        registry.sessionFor(desktop("c"))

        registry.retainOnly(setOf("b", "c"))

        assertEquals(setOf("b", "c"), registry.all().map { it.instanceId }.toSet())
    }

    @Test
    fun `sync refreshes the record and drops unpaired desktops`() {
        val registry = ChatSessionRegistry()
        registry.sessionFor(desktop("a", name = "Old name"))
        registry.sessionFor(desktop("b"))

        registry.sync(listOf(desktop("a", name = "New name")))

        assertEquals("New name", registry.get("a")!!.instance.displayName)
        assertEquals("New name", registry.get("a")!!.state.value.desktop?.displayName)
        assertNull(registry.get("b"))
    }
}

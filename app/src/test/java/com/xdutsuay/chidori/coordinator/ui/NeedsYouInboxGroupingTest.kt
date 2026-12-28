package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.AgentMode
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M5 inbox grouping: events are grouped by desktop (first-seen order) and a
 * group can be marked stale without losing its rows.
 */
class NeedsYouInboxGroupingTest {

    private fun item(instanceId: String, name: String, runId: String) = NeedsYouInboxItem(
        instanceId = instanceId,
        displayName = name,
        run = AgentRunSummary(
            runId = runId,
            mode = AgentMode.AGENT,
            startedAtEpochMillis = 0L,
            state = AgentRunState.NEEDS_YOU,
        ),
    )

    @Test
    fun `groups by desktop in first-seen order and keeps row order`() {
        val items = listOf(
            item("a", "Studio", "run-1"),
            item("b", "Lab", "run-1"),
            item("a", "Studio", "run-2"),
        )

        val groups = groupNeedsYouInboxItems(items)

        assertEquals(listOf("a", "b"), groups.map { it.instanceId })
        assertEquals(listOf("Studio", "Lab"), groups.map { it.displayName })
        assertEquals(listOf("run-1", "run-2"), groups[0].items.map { it.run.runId })
        assertEquals(listOf("run-1"), groups[1].items.map { it.run.runId })
    }

    @Test
    fun `stale desktops keep their rows but are flagged`() {
        val groups = groupNeedsYouInboxItems(
            listOf(item("a", "Studio", "run-1"), item("b", "Lab", "run-1")),
            staleInstanceIds = setOf("a"),
        )

        assertTrue(groups.first { it.instanceId == "a" }.stale)
        assertEquals(1, groups.first { it.instanceId == "a" }.items.size)
        assertEquals(false, groups.first { it.instanceId == "b" }.stale)
    }

    @Test
    fun `empty list has no groups`() {
        assertTrue(groupNeedsYouInboxItems(emptyList()).isEmpty())
    }
}

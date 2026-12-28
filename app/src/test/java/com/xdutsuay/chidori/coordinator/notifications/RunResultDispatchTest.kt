package com.xdutsuay.chidori.coordinator.notifications

import com.xdutsuay.chidori.coordinator.model.CompanionNotificationEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class RunResultDispatchTest {

    private fun event(id: Long, state: String, reason: String = "") =
        CompanionNotificationEvent(id, "run-$id", state, reason, id * 10L)

    @Test
    fun `only exact completed and failed tokens dispatch, in page order`() {
        val events = listOf(
            event(1, "running"),
            event(2, "completed", "done"),
            event(3, "needs_you", "approval"),
            event(4, "failed", "exit 1"),
            event(5, "COMPLETED"),
            event(6, "completed_ok"),
        )
        val seen = mutableListOf<RunResultEvent>()
        val count = dispatchRunResults(events, seen::add)

        assertEquals(2, count)
        assertEquals(
            listOf(
                RunResultEvent("run-2", "done", RunResultKind.COMPLETED),
                RunResultEvent("run-4", "exit 1", RunResultKind.FAILED),
            ),
            seen,
        )
    }

    @Test
    fun `empty or unrelated pages dispatch nothing`() {
        assertEquals(0, dispatchRunResults(emptyList()) { error("unexpected") })
        assertEquals(0, dispatchRunResults(listOf(event(1, "needs_you"))) { error("unexpected") })
    }
}

package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.InstanceId

/**
 * What a node-offer toggle should do to the registration and to the
 * per-desktop map (MULTI-DESKTOP-COMPANION-PLAN §2.3/§6 slice M7).
 *
 * [next] is the map after the toggle, [register] the desktop to register (if
 * any) and [unregister] the desktops whose registration must be dropped. The
 * node host still serves one registration at a time (§9), so enabling a
 * desktop unregisters the previously offering one instead of pretending two
 * are active.
 */
internal data class NodeOfferingToggle(
    val next: Map<InstanceId, Boolean>,
    val register: InstanceId? = null,
    val unregister: List<InstanceId> = emptyList(),
) {
    val isNoOp: Boolean get() = register == null && unregister.isEmpty()
}

/**
 * Pure toggle for the per-desktop node-offering map. Toggling one desktop
 * only ever unregisters that desktop (or the one being replaced) — leaving a
 * detail screen is not a toggle and never unregisters anything.
 */
internal fun toggleNodeOffering(
    current: Map<InstanceId, Boolean>,
    instanceId: InstanceId,
    enabled: Boolean,
): NodeOfferingToggle {
    val offering = current.filterValues { it }.keys
    if (enabled) {
        if (current[instanceId] == true) return NodeOfferingToggle(current)
        val replaced = offering.filter { it != instanceId }
        return NodeOfferingToggle(
            next = current - replaced.toSet() + (instanceId to true),
            register = instanceId,
            unregister = replaced,
        )
    }
    if (current[instanceId] != true) return NodeOfferingToggle(current)
    return NodeOfferingToggle(
        next = current - instanceId,
        unregister = listOf(instanceId),
    )
}

/** The desktop currently offering this phone as a node, if any. */
internal fun offeringDesktop(map: Map<InstanceId, Boolean>): InstanceId? =
    map.entries.firstOrNull { it.value }?.key

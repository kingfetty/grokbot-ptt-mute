package com.kingfetty.grokptt

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque
import java.util.Locale

/** Pure view-tree helpers for locating Grok Bot's voice-chat controls. */
object GrokUi {
    const val GROK_PACKAGE = "ai.x.grok.bot"
    private const val MAX_NODES = 4000

    data class Match(val node: AccessibilityNodeInfo, val how: String)

    fun norm(cs: CharSequence?): String = cs?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""

    /** Breadth-first walk with a node cap so a huge tree can't stall the main thread. */
    inline fun walk(root: AccessibilityNodeInfo, visit: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var count = 0
        while (queue.isNotEmpty() && count < 4000) {
            val n = queue.removeFirst()
            count++
            if (visit(n)) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    fun idMatches(node: AccessibilityNodeInfo, id: String): Boolean {
        if (id.isBlank()) return false
        val vid = node.viewIdResourceName ?: return false
        // RN testIDs may come back bare ("voice-call-island-tap") or prefixed ("pkg:id/voice-call-island-tap").
        return vid == id || vid.endsWith("/$id") || vid.endsWith(":$id")
    }

    /**
     * Find a control labelled [label]. Order: exact text (via findAccessibilityNodeInfosByText),
     * exact contentDescription, optional view id, then "contains" matching that refuses to match
     * [otherLabel] when it is a superstring (so "Mute" never matches "Unmute").
     */
    fun findControl(
        roots: List<AccessibilityNodeInfo>,
        label: String,
        otherLabel: String,
        viewId: String,
    ): Match? {
        val l = norm(label)
        if (l.isEmpty() && viewId.isBlank()) return null
        val other = norm(otherLabel)
        val excl = if (other.isNotEmpty() && other != l && other.contains(l)) other else null

        if (l.isNotEmpty()) {
            for (root in roots) {
                val hits = try { root.findAccessibilityNodeInfosByText(label.trim()) } catch (_: Exception) { emptyList() }
                hits.firstOrNull { it.isVisibleToUser && norm(it.text) == l }?.let { return Match(it, "text=\"$label\"") }
                hits.firstOrNull { it.isVisibleToUser && norm(it.contentDescription) == l }?.let { return Match(it, "desc=\"$label\"") }
            }
            for (root in roots) {
                walk(root) { it.isVisibleToUser && norm(it.text) == l }?.let { return Match(it, "text=\"$label\" (walk)") }
                walk(root) { it.isVisibleToUser && norm(it.contentDescription) == l }?.let { return Match(it, "desc=\"$label\" (walk)") }
            }
        }
        if (viewId.isNotBlank()) {
            for (root in roots) walk(root) { it.isVisibleToUser && idMatches(it, viewId.trim()) }?.let { return Match(it, "id=$viewId") }
        }
        if (l.isNotEmpty()) {
            for (root in roots) {
                walk(root) { n ->
                    if (!n.isVisibleToUser) return@walk false
                    val t = norm(n.text)
                    val d = norm(n.contentDescription)
                    fun ok(s: String) = s.contains(l) && (excl == null || !s.contains(excl))
                    ok(t) || ok(d)
                }?.let { return Match(it, "contains \"$label\"") }
            }
        }
        return null
    }

    fun findAnyId(roots: List<AccessibilityNodeInfo>, ids: List<String>): Match? {
        for (root in roots) for (id in ids) {
            walk(root) { it.isVisibleToUser && idMatches(it, id) }?.let { return Match(it, "id=$id") }
        }
        return null
    }

    /** Voice UI is "visible" if any marker label, Mute/Unmute label, or island id is on screen. */
    fun isVoiceScreen(roots: List<AccessibilityNodeInfo>, s: PttSettings): Boolean {
        if (roots.isEmpty()) return false
        val labels = (s.markerList() + listOf(s.muteLabel, s.unmuteLabel)).map { norm(it) }.filter { it.isNotEmpty() }.toSet()
        val ids = s.islandIdList()
        return roots.any { root ->
            walk(root) { n ->
                n.isVisibleToUser && (norm(n.text) in labels || norm(n.contentDescription) in labels || ids.any { idMatches(n, it) })
            } != null
        }
    }

    fun inferMuteState(roots: List<AccessibilityNodeInfo>, s: PttSettings): MuteState = when {
        roots.isEmpty() -> MuteState.UNKNOWN
        findControl(roots, s.unmuteLabel, s.muteLabel, s.unmuteViewId) != null -> MuteState.MUTED
        findControl(roots, s.muteLabel, s.unmuteLabel, s.muteViewId) != null -> MuteState.UNMUTED
        else -> MuteState.UNKNOWN
    }

    fun describe(n: AccessibilityNodeInfo): String {
        val r = Rect().also { n.getBoundsInScreen(it) }
        val sb = StringBuilder()
        sb.append(n.className?.toString()?.substringAfterLast('.') ?: "?")
        n.text?.let { sb.append(" text=\"").append(it.toString().replace("\n", "\\n")).append('"') }
        n.contentDescription?.let { sb.append(" desc=\"").append(it.toString().replace("\n", "\\n")).append('"') }
        n.viewIdResourceName?.let { sb.append(" id=").append(it) }
        if (n.isClickable) sb.append(" CLICKABLE")
        if (n.isLongClickable) sb.append(" longClickable")
        if (!n.isEnabled) sb.append(" disabled")
        if (!n.isVisibleToUser) sb.append(" invisible")
        if (n.isCheckable) sb.append(" checkable checked=").append(n.isChecked)
        sb.append(" bounds=").append(r.toShortString())
        return sb.toString()
    }

    fun dumpTree(root: AccessibilityNodeInfo, out: StringBuilder) {
        var count = 0
        fun rec(n: AccessibilityNodeInfo, depth: Int) {
            if (count++ > MAX_NODES || depth > 80) return
            out.append("  ".repeat(depth)).append(describe(n)).append('\n')
            for (i in 0 until n.childCount) n.getChild(i)?.let { rec(it, depth + 1) }
        }
        rec(root, 0)
    }
}

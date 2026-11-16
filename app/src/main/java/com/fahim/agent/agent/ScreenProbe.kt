package com.fahim.agent.agent

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Pulls the foreground window's accessibility tree and turns it into a
 * compact numbered element list the model can act on. Runs on demand —
 * no event listening, no caching of other apps' content.
 */
object ScreenProbe {

    data class Elem(
        val idx: Int,
        val type: String,
        val text: String,
        val desc: String,
        val x1: Int,
        val y1: Int,
        val x2: Int,
        val y2: Int,
        val clickable: Boolean,
        val editable: Boolean,
        val pkg: String
    )

    data class Dump(val pkg: String, val elems: List<Elem>)

    private const val MAX_ELEMS = 240
    private const val MAX_NODES = 900

    fun dump(service: AccessibilityService): Dump? {
        val root = try {
            service.rootInActiveWindow ?: return null
        } catch (_: Throwable) {
            return null
        }
        val out = ArrayList<Elem>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        val rect = Rect()
        while (queue.isNotEmpty() && out.size < MAX_ELEMS && visited < MAX_NODES) {
            val node = try {
                queue.removeFirst()
            } catch (_: Throwable) {
                break
            }
            visited++
            val txt = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val cls = node.className?.toString()?.substringAfterLast('.') ?: "Node"
            node.getBoundsInScreen(rect)
            val useful = txt.isNotEmpty() || desc.isNotEmpty() || node.isClickable || node.isEditable
            if (useful && rect.width() > 0 && rect.height() > 0 && rect.top >= 0 && rect.left >= 0) {
                out.add(
                    Elem(
                        out.size, cls, txt.take(90), desc.take(60),
                        rect.left, rect.top, rect.right, rect.bottom,
                        node.isClickable, node.isEditable,
                        node.packageName?.toString().orEmpty()
                    )
                )
            }
            for (i in 0 until node.childCount) {
                val child = try {
                    node.getChild(i)
                } catch (_: Throwable) {
                    null
                }
                if (child != null) queue.add(child)
            }
        }
        return Dump(root.packageName?.toString().orEmpty(), out)
    }

    /** Compact text form for the prompt, capped so it stays cheap. */
    fun format(dump: Dump, capChars: Int = 8500): String {
        val sb = StringBuilder()
        for (e in dump.elems) {
            if (sb.length > capChars) {
                sb.append("… (list truncated)")
                break
            }
            val label = when {
                e.text.isNotEmpty() -> e.text.replace('\n', ' ')
                e.desc.isNotEmpty() -> e.desc.replace('\n', ' ')
                else -> ""
            }
            sb.append('[').append(e.idx).append("] ").append(e.type)
            if (label.isNotEmpty()) sb.append(" \"").append(label).append('"')
            sb.append(" (").append(e.x1).append(',').append(e.y1)
                .append(")-(").append(e.x2).append(',').append(e.y2).append(')')
            if (e.clickable) sb.append(" clickable")
            if (e.editable) sb.append(" editable")
            sb.append('\n')
        }
        if (sb.isEmpty()) sb.append("(no readable elements on this screen)")
        return sb.toString()
    }

    /** Best element whose text or description contains the needle. */
    fun findByText(dump: Dump, needle: String): Elem? {
        val n = needle.trim().lowercase()
        if (n.isEmpty()) return null
        val matches = dump.elems.filter {
            it.text.lowercase().contains(n) || it.desc.lowercase().contains(n)
        }
        return matches.firstOrNull { it.clickable || it.editable } ?: matches.firstOrNull()
    }
}

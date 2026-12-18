package com.ignacio.cofre.runtime

import android.content.Context
import androidx.core.content.edit
import kotlin.math.max
import kotlin.math.min

/** The overlay's movable controls, with their size in dp at scale 1. */
internal enum class TouchControl(val sizeDp: Float) {
    STICK(140f), JUMP(64f), SNEAK(56f), ATTACK(64f), USE(64f), INVENTORY(44f), CHAT(40f), PAUSE(40f),
}

/** A square on screen, in pixels. */
internal data class Box(val left: Float, val top: Float, val size: Float) {
    val right get() = left + size
    val bottom get() = top + size
    val cx get() = left + size / 2
    val cy get() = top + size / 2

    fun contains(x: Float, y: Float, slop: Float = 0f) = x >= left - slop && x <= right + slop && y >= top - slop && y <= bottom + slop

    companion object {
        fun centered(cx: Float, cy: Float, size: Float) = Box(cx - size / 2, cy - size / 2, size)
    }
}

/** Where the player put a control: its center as a fraction of the screen, its scale and its opacity. */
internal data class Placement(val x: Float, val y: Float, val scale: Float = 1f, val opacity: Float = 1f)

/**
 * The player's touch layout (Bedrock's "Customize controls"): per-control position, size and opacity over the
 * defaults, plus the overlay options. Positions are screen fractions, so a layout survives a resolution change.
 */
internal class TouchLayout(
    val placements: MutableMap<TouchControl, Placement> = mutableMapOf(),
    /** Controls fade after a few idle seconds. */
    var fadeWhenIdle: Boolean = true,
    /** Attack and Use buttons; without them world taps and holds act (Bedrock's tap-to-interact). */
    var actionButtons: Boolean = true,
    /** The player hid the controls (only the menu chip stays). */
    var hidden: Boolean = false,
) {
    /** The control's square on a [width]×[height] px screen. */
    fun frame(c: TouchControl, width: Float, height: Float, density: Float): Box {
        val p = placements[c]
        val size = c.sizeDp * density * (p?.scale ?: 1f)
        val (cx, cy) = if (p != null) p.x * width to p.y * height else defaultCenter(c, width, height, density)
        return Box.centered(cx, cy, size)
    }

    fun opacity(c: TouchControl) = placements[c]?.opacity ?: 1f

    fun scale(c: TouchControl) = placements[c]?.scale ?: 1f

    /** Moves [c]'s center to ([cx], [cy]) px, kept fully on screen. */
    fun move(c: TouchControl, cx: Float, cy: Float, width: Float, height: Float, density: Float) {
        val half = frame(c, width, height, density).size / 2
        val x = cx.coerceIn(half, max(half, width - half))
        val y = cy.coerceIn(half, max(half, height - half))
        placements[c] = (placements[c] ?: Placement(0f, 0f)).copy(x = x / width, y = y / height)
    }

    fun setScale(c: TouchControl, scale: Float, width: Float, height: Float, density: Float) {
        val box = frame(c, width, height, density)
        placements[c] = (placements[c] ?: Placement(box.cx / width, box.cy / height)).copy(scale = scale.coerceIn(MIN_SCALE, MAX_SCALE))
        val resized = frame(c, width, height, density)
        move(c, resized.cx, resized.cy, width, height, density) // a bigger control near an edge stays on screen
    }

    fun setOpacity(c: TouchControl, opacity: Float, width: Float, height: Float, density: Float) {
        val box = frame(c, width, height, density)
        placements[c] = (placements[c] ?: Placement(box.cx / width, box.cy / height)).copy(opacity = opacity.coerceIn(MIN_OPACITY, 1f))
    }

    /** Back to the defaults; the overlay options stay. */
    fun reset() = placements.clear()

    /** `jump=0.9,0.8,1.0,1.0;…|fade=1|buttons=1|hidden=0`. */
    fun encode(): String =
        placements.entries.sortedBy { it.key }.joinToString(";") { (c, p) -> "${c.name.lowercase()}=${p.x},${p.y},${p.scale},${p.opacity}" } +
            "|fade=${flag(fadeWhenIdle)}|buttons=${flag(actionButtons)}|hidden=${flag(hidden)}"

    fun save(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY, encode()) }
    }

    companion object {
        const val MIN_SCALE = 0.6f
        const val MAX_SCALE = 1.8f
        const val MIN_OPACITY = 0.2f
        private const val PREFS = "cofre_touch"
        private const val KEY = "layout"
        private const val MARGIN_DP = 24f

        private fun flag(on: Boolean) = if (on) "1" else "0"

        fun load(context: Context): TouchLayout =
            decode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null).orEmpty())

        /** Unknown controls and broken entries are skipped: an older or newer layout still loads. */
        fun decode(text: String): TouchLayout {
            val parts = text.split('|')
            val placements = mutableMapOf<TouchControl, Placement>()
            parts.first().split(';').forEach { entry ->
                val (name, values) = entry.split('=', limit = 2).takeIf { it.size == 2 } ?: return@forEach
                val c = TouchControl.entries.firstOrNull { it.name.lowercase() == name } ?: return@forEach
                val v = values.split(',').mapNotNull { it.toFloatOrNull() }.takeIf { it.size == 4 } ?: return@forEach
                placements[c] = Placement(
                    v[0].coerceIn(0f, 1f), v[1].coerceIn(0f, 1f), v[2].coerceIn(MIN_SCALE, MAX_SCALE), v[3].coerceIn(MIN_OPACITY, 1f),
                )
            }
            val options = parts.drop(1).mapNotNull { o -> o.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            return TouchLayout(
                placements,
                fadeWhenIdle = options["fade"] != "0",
                actionButtons = options["buttons"] != "0",
                hidden = options["hidden"] == "1",
            )
        }

        /**
         * Bedrock-like defaults: the stick at bottom left, jump and sneak at bottom right with Attack and Use above
         * them, inventory right of the hotbar, chat and pause beside the menu chip at top center.
         */
        fun defaultCenter(c: TouchControl, width: Float, height: Float, density: Float): Pair<Float, Float> {
            val m = MARGIN_DP * density
            fun half(c: TouchControl) = c.sizeDp * density / 2
            val jumpX = width - m - half(TouchControl.JUMP)
            val jumpY = height - m - half(TouchControl.JUMP) - 8 * density
            return when (c) {
                TouchControl.STICK -> m + half(c) to height - m - half(c)
                TouchControl.JUMP -> jumpX to jumpY
                TouchControl.SNEAK -> jumpX - 80 * density to height - m - half(c)
                TouchControl.USE -> jumpX to jumpY - 84 * density
                TouchControl.ATTACK -> jumpX - 80 * density to jumpY - 84 * density
                TouchControl.INVENTORY -> {
                    val bar = hotbar(width, height, null)
                    min(bar.right + 8 * density + half(c), width - m) to bar.bottom - half(c)
                }
                TouchControl.CHAT -> width / 2 - 52 * density to 8 * density + half(c)
                TouchControl.PAUSE -> width / 2 + 52 * density to 8 * density + half(c)
            }
        }

        /** Minecraft's automatic GUI scale for a [width]×[height] px window (Window.calculateScale with 0). */
        fun autoGuiScale(width: Float, height: Float): Int {
            var scale = 1
            while (width / (scale + 1) >= 320 && height / (scale + 1) >= 240) scale++
            return scale
        }

        /** The vanilla hotbar (182×22 GUI px, bottom center) in px: left, top, right, bottom. */
        fun hotbar(width: Float, height: Float, guiScale: Int?): Hotbar {
            val gs = (guiScale ?: autoGuiScale(width, height)).toFloat()
            val guiWidth = kotlin.math.ceil(width / gs)
            val left = (guiWidth / 2 - 91) * gs
            return Hotbar(left, height - 22 * gs, left + 182 * gs, height, gs)
        }
    }
}

internal data class Hotbar(val left: Float, val top: Float, val right: Float, val bottom: Float, val guiScale: Float) {
    /** The hotbar slot (0–8) under ([x], [y]), or null. */
    fun slot(x: Float, y: Float): Int? {
        if (x < left || x > right || y < top || y > bottom) return null
        return (((x - left) / guiScale - 1) / 20).toInt().coerceIn(0, 8)
    }
}

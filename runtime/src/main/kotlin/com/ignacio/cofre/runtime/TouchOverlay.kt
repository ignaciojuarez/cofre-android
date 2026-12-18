package com.ignacio.cofre.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import androidx.core.graphics.withClip
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Bedrock-style touch controls over the game's SurfaceView: a plain Canvas view, so the game's Vulkan window is never
 * touched. In the world it owns every touch: the stick (WASD, sprint past the ring), jump, sneak (double tap locks),
 * Attack and Use, the hotbar, inventory, chat and pause, and look-drags anywhere else. On game screens it only keeps
 * its close and keyboard buttons; other touches fall through to the SurfaceView (menu pointer).
 *
 * With Cofre Touch reporting ([state] non-null), world taps and holds and the action buttons go out as the mod's
 * gesture keys and the game picks attack, use, break, eat or interact. Without it they are mouse clicks: tap = right
 * click, hold = left button, Attack = left, Use = right. Each gesture keeps the mode it started in.
 */
@SuppressLint("ViewConstructor")
internal class TouchOverlay(
    context: Context,
    /** The game captured the cursor: the player is in the world, no screen open. */
    private val inWorld: () -> Boolean,
    private val keyboardUp: () -> Boolean,
    private val toggleKeyboard: () -> Unit,
) : View(context) {

    private val density = resources.displayMetrics.density
    private val layout = TouchLayout.load(context)

    /** Cofre Touch's latest report, or null (vanilla, or the mod went quiet). */
    var state: TouchState? = null
        set(value) {
            if (field?.screenOpen != value?.screenOpen) releaseAll() // a screen opened or closed under a held gesture
            field = value
            value?.guiScale?.let { guiScale = it }
            invalidate()
        }
    private var guiScale: Int? = null

    private var controllerHidden = false
    private var menuOpen = false
    private var editing = false
    private var editPaused = false
    private var selected: TouchControl? = null
    private var lastTouch = SystemClock.uptimeMillis()

    // ---- What each finger is doing -------------------------------------------------------------

    private sealed interface Target
    private class ButtonTarget(val control: TouchControl, val gesture: Boolean) : Target
    private class StickTarget(val cx: Float, val cy: Float) : Target {
        var knobX = 0f
        var knobY = 0f
    }
    private class WorldTarget(var lastX: Float, var lastY: Float, val gesture: Boolean, val lookOnly: Boolean) : Target {
        val startX = lastX
        val startY = lastY
        val startTime = SystemClock.uptimeMillis()
        var looking = false
        var holding = false
        var hold: Runnable? = null
    }
    private class ChipTarget(val chip: Chip) : Target
    private class DragTarget(val control: TouchControl, val dx: Float, val dy: Float) : Target
    private class SliderTarget(val opacity: Boolean) : Target
    private object Swallow : Target

    private enum class Chip { MENU, EDIT, HIDE, INTERACT, CLOSE, KEYBOARD, FADE, BUTTONS, RESET, DONE }

    private val targets = HashMap<Int, Target>()
    private val keys = HashSet<Int>()
    private val mouse = HashSet<Int>()
    private val stickKeys = HashSet<Int>()
    private val sneak = SneakToggle()

    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val c = selected ?: return false
            layout.setScale(c, layout.scale(c) * detector.scaleFactor, w, h, density)
            invalidate()
            return true
        }
    })

    private val w get() = width.toFloat()
    private val h get() = height.toFloat()

    // ---- Called by GameActivity ----------------------------------------------------------------

    /** The game captured or released the cursor (a screen opened or closed). */
    fun worldChanged() {
        menuOpen = false
        releaseAll()
        invalidate()
    }

    /** A hardware controller is in use: the controls fade out until the next touch. */
    fun controllerUsed() {
        if (controllerHidden || editing) return
        controllerHidden = true
        releaseAll()
        invalidate()
    }

    /** Lets go of every key and button the overlay holds (focus lost, mode change). */
    fun releaseAll() {
        targets.values.forEach { (it as? WorldTarget)?.hold?.let(::removeCallbacks) }
        targets.clear()
        keys.toList().forEach(::release)
        mouse.toList().forEach { mouse(it, false) }
        stickKeys.clear()
        sneak.reset()
        invalidate()
    }

    // ---- Touch ---------------------------------------------------------------------------------

    override fun performClick(): Boolean = super.performClick()

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (editing) scale.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val x = e.getX(i)
                val y = e.getY(i)
                lastTouch = SystemClock.uptimeMillis()
                scheduleIdle()
                if (controllerHidden) {
                    controllerHidden = false
                    invalidate()
                }
                val target = targetFor(x, y)
                if (target == null) return e.actionMasked != MotionEvent.ACTION_DOWN && targets.isNotEmpty()
                targets[e.getPointerId(i)] = target
                begin(target, x, y)
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) {
                val target = targets[e.getPointerId(i)] ?: continue
                move(target, e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                targets.remove(e.getPointerId(i))?.let { target ->
                    if (target is ChipTarget || target is ButtonTarget) performClick()
                    end(target, e.getX(i), e.getY(i))
                }
                scheduleIdle()
            }
            MotionEvent.ACTION_CANCEL -> releaseAll()
        }
        return true
    }

    private fun targetFor(x: Float, y: Float): Target? {
        if (editing) return editTarget(x, y)
        chips().entries.firstOrNull { it.value.contains(x, y) }?.let { return ChipTarget(it.key) }
        if (menuOpen) {
            menuOpen = false
            invalidate()
            return Swallow
        }
        if (layout.hidden || !inWorld()) return null
        val gesture = state != null
        for (c in shownControls().reversed()) {
            val box = layout.frame(c, w, h, density)
            if (!box.contains(x, y, slop = 6 * density)) continue
            return if (c == TouchControl.STICK) StickTarget(box.cx, box.cy) else ButtonTarget(c, gesture)
        }
        TouchLayout.hotbar(w, h, guiScale).slot(x, y)?.let { slot ->
            GameBridge.key(GlfwKeys.DIGIT_1 + slot, GameBridge.PRESS)
            GameBridge.key(GlfwKeys.DIGIT_1 + slot, GameBridge.RELEASE)
            haptic()
            return Swallow
        }
        // Bedrock's floating stick: a thumb anywhere in the lower left moves.
        if (x < w * 0.4f && y > h * 0.35f && targets.values.none { it is StickTarget }) return StickTarget(x, y)
        if (targets.values.any { it is WorldTarget }) return Swallow // one finger looks at a time
        return WorldTarget(x, y, gesture, lookOnly = layout.actionButtons)
    }

    private fun begin(target: Target, x: Float, y: Float) {
        when (target) {
            is ButtonTarget -> {
                haptic()
                when (target.control) {
                    TouchControl.JUMP -> press(GlfwKeys.SPACE)
                    TouchControl.SNEAK -> if (sneak.down(SystemClock.uptimeMillis())) press(GlfwKeys.LEFT_SHIFT) else release(GlfwKeys.LEFT_SHIFT)
                    TouchControl.ATTACK -> if (target.gesture) press(GlfwKeys.INSERT) else mouse(LEFT, true)
                    TouchControl.USE -> if (target.gesture) press(GlfwKeys.PRINT_SCREEN) else mouse(RIGHT, true)
                    TouchControl.INVENTORY -> tap(GlfwKeys.E)
                    TouchControl.CHAT -> tap(GlfwKeys.T)
                    TouchControl.PAUSE -> tap(GlfwKeys.ESCAPE)
                    TouchControl.STICK -> {}
                }
            }
            is StickTarget -> stick(target, x, y)
            is WorldTarget -> if (!target.lookOnly) {
                val hold = Runnable { holdStarted(target) }
                target.hold = hold
                postDelayed(hold, HOLD_MS)
            }
            is DragTarget, is SliderTarget -> move(target, x, y)
            is ChipTarget, Swallow -> {}
        }
        invalidate()
    }

    private fun holdStarted(t: WorldTarget) {
        if (t !in targets.values || t.looking || t.holding) return
        t.holding = true
        haptic()
        if (t.gesture) press(GlfwKeys.SCROLL_LOCK) else mouse(LEFT, true)
    }

    private fun move(target: Target, x: Float, y: Float) {
        when (target) {
            is StickTarget -> stick(target, x, y)
            is WorldTarget -> {
                if (!target.looking && hypot(x - target.startX, y - target.startY) >= SLOP_DP * density) {
                    target.looking = true
                    if (!target.holding) target.hold?.let(::removeCallbacks)
                }
                if (target.looking) GameBridge.cursorBy((x - target.lastX).toDouble(), (y - target.lastY).toDouble())
                target.lastX = x
                target.lastY = y
            }
            is DragTarget -> if (!scale.isInProgress) {
                layout.move(target.control, x - target.dx, y - target.dy, w, h, density)
                invalidate()
            }
            is SliderTarget -> {
                val c = selected ?: return
                val track = sliderTrack(target.opacity)
                val f = ((x - track.left) / track.width()).coerceIn(0f, 1f)
                if (target.opacity) {
                    layout.setOpacity(c, TouchLayout.MIN_OPACITY + f * (1 - TouchLayout.MIN_OPACITY), w, h, density)
                } else {
                    layout.setScale(c, TouchLayout.MIN_SCALE + f * (TouchLayout.MAX_SCALE - TouchLayout.MIN_SCALE), w, h, density)
                }
                invalidate()
            }
            is ButtonTarget, is ChipTarget, Swallow -> {}
        }
    }

    private fun end(target: Target, x: Float, y: Float) {
        when (target) {
            is ButtonTarget -> when (target.control) {
                TouchControl.JUMP -> release(GlfwKeys.SPACE)
                TouchControl.SNEAK -> if (!sneak.up(SystemClock.uptimeMillis())) release(GlfwKeys.LEFT_SHIFT)
                TouchControl.ATTACK -> if (target.gesture) release(GlfwKeys.INSERT) else mouse(LEFT, false)
                TouchControl.USE -> if (target.gesture) release(GlfwKeys.PRINT_SCREEN) else mouse(RIGHT, false)
                else -> {}
            }
            is StickTarget -> {
                stickKeys.toList().forEach(::release)
                stickKeys.clear()
            }
            is WorldTarget -> {
                target.hold?.let(::removeCallbacks)
                when {
                    target.holding -> if (target.gesture) release(GlfwKeys.SCROLL_LOCK) else mouse(LEFT, false)
                    target.lookOnly || target.looking -> {}
                    target.gesture -> tap(GlfwKeys.PAUSE)
                    else -> {
                        mouse(RIGHT, true)
                        mouse(RIGHT, false)
                    }
                }
            }
            is ChipTarget -> if (chips()[target.chip]?.contains(x, y) == true) chip(target.chip)
            is DragTarget, is SliderTarget, Swallow -> {}
        }
        invalidate()
    }

    private fun stick(t: StickTarget, x: Float, y: Float) {
        val radius = layout.frame(TouchControl.STICK, w, h, density).size / 2
        val now = stickKeysFor(x - t.cx, y - t.cy, radius)
        (stickKeys - now).forEach(::release)
        (now - stickKeys).forEach(::press)
        stickKeys.clear()
        stickKeys += now
        val limit = radius * KNOB_TRAVEL
        val len = hypot(x - t.cx, y - t.cy)
        val k = if (len > limit) limit / len else 1f
        t.knobX = (x - t.cx) * k
        t.knobY = (y - t.cy) * k
        invalidate()
    }

    private fun chip(chip: Chip) {
        haptic()
        when (chip) {
            Chip.MENU -> menuOpen = !menuOpen
            Chip.EDIT -> startEditing()
            Chip.HIDE -> {
                menuOpen = false
                releaseAll()
                layout.hidden = !layout.hidden
                layout.save(context)
            }
            Chip.INTERACT -> tap(GlfwKeys.PRINT_SCREEN) // Cofre Touch's use button: the entity's action
            Chip.CLOSE -> tap(GlfwKeys.ESCAPE)
            Chip.KEYBOARD -> toggleKeyboard()
            Chip.FADE -> layout.fadeWhenIdle = !layout.fadeWhenIdle
            Chip.BUTTONS -> layout.actionButtons = !layout.actionButtons
            Chip.RESET -> {
                layout.reset()
                selected = null
            }
            Chip.DONE -> finishEditing()
        }
        invalidate()
    }

    // ---- Editing (Bedrock's Customize controls) ------------------------------------------------

    private fun startEditing() {
        menuOpen = false
        releaseAll()
        editing = true
        selected = null
        if (inWorld()) {
            tap(GlfwKeys.ESCAPE) // pause the game while the layout changes
            editPaused = true
        }
    }

    private fun finishEditing() {
        editing = false
        selected = null
        layout.save(context)
        if (editPaused && !inWorld()) tap(GlfwKeys.ESCAPE)
        editPaused = false
    }

    private fun editTarget(x: Float, y: Float): Target {
        chips().entries.firstOrNull { it.value.contains(x, y) }?.let { return ChipTarget(it.key) }
        if (selected != null) {
            for (opacity in listOf(false, true)) {
                val track = sliderTrack(opacity)
                if (RectF(track).apply { inset(0f, -14 * density) }.contains(x, y)) return SliderTarget(opacity)
            }
        }
        for (c in editableControls().reversed()) {
            val box = layout.frame(c, w, h, density)
            if (box.contains(x, y, slop = 6 * density)) {
                selected = c
                return DragTarget(c, x - box.cx, y - box.cy)
            }
        }
        if (targets.isEmpty()) selected = null // a second finger (pinch) keeps the selection
        return Swallow
    }

    private fun editableControls() =
        TouchControl.entries.filter { layout.actionButtons || (it != TouchControl.ATTACK && it != TouchControl.USE) }

    private fun shownControls() = if (layout.hidden) emptyList() else editableControls()

    // ---- Layout of the chips -------------------------------------------------------------------

    private fun chips(): Map<Chip, RectF> {
        val out = LinkedHashMap<Chip, RectF>()
        val d = density
        if (editing) {
            val panel = toolbar()
            var right = panel.right - 8 * d
            for (chip in listOf(Chip.DONE, Chip.RESET, Chip.BUTTONS, Chip.FADE)) {
                val width = text.measureText(chipLabel(chip)) + 24 * d
                out[chip] = RectF(right - width, panel.top + 8 * d, right, panel.top + 44 * d)
                right -= width + 8 * d
            }
            return out
        }
        if (inWorld()) {
            val menu = RectF(w / 2 - 22 * d, 8 * d, w / 2 + 22 * d, 48 * d)
            out[Chip.MENU] = menu
            if (menuOpen) {
                var top = menu.bottom + 8 * d
                for (chip in if (layout.hidden) listOf(Chip.HIDE) else listOf(Chip.EDIT, Chip.HIDE)) {
                    val width = 200 * d
                    out[chip] = RectF(w / 2 - width / 2, top, w / 2 + width / 2, top + 44 * d)
                    top += 52 * d
                }
            }
            val s = state
            if (!layout.hidden && s?.hint != null && !s.screenOpen) {
                val bar = TouchLayout.hotbar(w, h, guiScale)
                val width = text.measureText(chipLabel(Chip.INTERACT)) + 32 * d
                val cx = (bar.left + bar.right) / 2
                out[Chip.INTERACT] = RectF(cx - width / 2, bar.top - 52 * d, cx + width / 2, bar.top - 12 * d)
            }
            return out
        }
        val s = state
        val panel = s?.panel?.let { p ->
            val gs = (s.guiScale ?: guiScale ?: TouchLayout.autoGuiScale(w, h)).toFloat()
            Area(p[0] * gs, p[1] * gs, (p[0] + p[2]) * gs, (p[1] + p[3]) * gs)
        }
        val keyboard = s == null || s.typing || s.sideSearch || keyboardUp()
        val (close, kb) = screenButtons(panel, h, 36 * d, 6 * d, 8 * d)
        out[Chip.CLOSE] = close.rect()
        if (keyboard) out[Chip.KEYBOARD] = kb.rect()
        return out
    }

    private fun toolbar(): RectF {
        val width = min(620 * density, w - 32 * density)
        val tall = if (selected != null) 100 * density else 52 * density
        return RectF(w / 2 - width / 2, 8 * density, w / 2 + width / 2, 8 * density + tall)
    }

    private fun sliderTrack(opacity: Boolean): RectF {
        val panel = toolbar()
        val half = panel.width() / 2
        val left = panel.left + (if (opacity) half else 0f) + 90 * density
        val y = panel.top + 74 * density
        return RectF(left, y - 2 * density, panel.left + (if (opacity) panel.width() else half) - 24 * density, y + 2 * density)
    }

    // ---- Drawing -------------------------------------------------------------------------------

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14 * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val dashed = DashPathEffect(floatArrayOf(6 * density, 4 * density), 0f)

    override fun onDraw(canvas: Canvas) {
        if (editing) return drawEditor(canvas)
        if (controllerHidden) return
        val idle = layout.fadeWhenIdle && targets.isEmpty() && SystemClock.uptimeMillis() - lastTouch > IDLE_MS
        val fade = if (idle) 0.45f else 1f
        val chips = chips()
        if (inWorld() && !layout.hidden) {
            for (c in shownControls()) drawControl(canvas, c, layout.frame(c, w, h, density), layout.opacity(c) * fade, pressed(c))
        }
        for ((chip, r) in chips) drawChip(canvas, chip, r, if (chip == Chip.MENU && layout.hidden) 0.5f else fade)
    }

    private fun pressed(c: TouchControl): Boolean = when (c) {
        TouchControl.SNEAK -> sneak.locked || targets.values.any { it is ButtonTarget && it.control == c }
        TouchControl.STICK -> targets.values.any { it is StickTarget }
        else -> targets.values.any { it is ButtonTarget && it.control == c }
    }

    private fun drawControl(canvas: Canvas, c: TouchControl, box: Box, alpha: Float, on: Boolean) {
        if (c == TouchControl.STICK) {
            val active = targets.values.filterIsInstance<StickTarget>().firstOrNull()
            val cx = active?.cx ?: box.cx
            val cy = active?.cy ?: box.cy
            fill.color = argb(0.25f * alpha, 0)
            canvas.drawCircle(cx, cy, box.size / 2, fill)
            stroke.color = argb(0.6f * alpha, 0xFFFFFF)
            canvas.drawCircle(cx, cy, box.size / 2, stroke)
            fill.color = argb((if (active != null) 0.8f else 0.55f) * alpha, 0xFFFFFF)
            canvas.drawCircle(cx + (active?.knobX ?: 0f), cy + (active?.knobY ?: 0f), box.size * 0.22f, fill)
            return
        }
        fill.color = if (on) argb(0.65f * alpha, 0xFFFFFF) else argb(0.4f * alpha, 0)
        canvas.drawCircle(box.cx, box.cy, box.size / 2, fill)
        stroke.color = argb(0.7f * alpha, 0xFFFFFF)
        canvas.drawCircle(box.cx, box.cy, box.size / 2, stroke)
        val ink = if (on) argb(alpha, 0) else argb(alpha, 0xFFFFFF)
        val r = box.size * 0.18f
        stroke.color = ink
        fill.color = ink
        when (c) {
            TouchControl.JUMP -> chevron(canvas, box.cx, box.cy + r * 0.4f, r, up = true)
            TouchControl.SNEAK -> chevron(canvas, box.cx, box.cy - r * 0.4f, r, up = false)
            TouchControl.INVENTORY -> for (i in -1..1) canvas.drawCircle(box.cx + i * r, box.cy, 2.5f * density, fill)
            TouchControl.PAUSE -> {
                canvas.drawLine(box.cx - r * 0.45f, box.cy - r, box.cx - r * 0.45f, box.cy + r, stroke)
                canvas.drawLine(box.cx + r * 0.45f, box.cy - r, box.cx + r * 0.45f, box.cy + r, stroke)
            }
            TouchControl.CHAT -> {
                canvas.drawRoundRect(box.cx - r * 1.2f, box.cy - r * 0.9f, box.cx + r * 1.2f, box.cy + r * 0.6f, r * 0.4f, r * 0.4f, stroke)
                canvas.drawLine(box.cx - r * 0.5f, box.cy + r * 0.6f, box.cx - r * 0.8f, box.cy + r * 1.2f, stroke)
            }
            TouchControl.ATTACK, TouchControl.USE -> {
                text.color = ink
                text.textSize = box.size * 0.22f
                canvas.drawText(actionLabel(c), box.cx, box.cy + text.textSize * 0.35f, text)
                text.textSize = 14 * density
            }
            TouchControl.STICK -> {}
        }
    }

    private fun chevron(canvas: Canvas, cx: Float, cy: Float, r: Float, up: Boolean) {
        val dy = if (up) -r else r
        canvas.drawPath(Path().apply {
            moveTo(cx - r, cy)
            lineTo(cx, cy + dy)
            lineTo(cx + r, cy)
        }, stroke)
    }

    private fun drawChip(canvas: Canvas, chip: Chip, r: RectF, alpha: Float) {
        val accent = chip == Chip.DONE || chip == Chip.INTERACT
        fill.color = if (accent) argb(0.9f * alpha, ACCENT) else argb(0.55f * alpha, 0)
        canvas.drawRoundRect(r, 8 * density, 8 * density, fill)
        stroke.color = argb(0.6f * alpha, 0xFFFFFF)
        canvas.drawRoundRect(r, 8 * density, 8 * density, stroke)
        val ink = if (accent) argb(alpha, 0) else argb(alpha, 0xFFFFFF)
        stroke.color = ink
        fill.color = ink
        val cx = r.centerX()
        val cy = r.centerY()
        val s = min(r.width(), r.height()) * 0.22f
        when (chip) {
            Chip.MENU -> for (i in -1..1) canvas.drawCircle(cx, cy + i * s, 2.5f * density, fill)
            Chip.CLOSE -> {
                canvas.drawLine(cx - s, cy - s, cx + s, cy + s, stroke)
                canvas.drawLine(cx - s, cy + s, cx + s, cy - s, stroke)
            }
            Chip.KEYBOARD -> {
                canvas.drawRoundRect(cx - s * 1.5f, cy - s, cx + s * 1.5f, cy + s, 3 * density, 3 * density, stroke)
                canvas.drawLine(cx - s * 0.8f, cy + s * 0.4f, cx + s * 0.8f, cy + s * 0.4f, stroke)
            }
            else -> {
                text.color = ink
                canvas.drawText(chipLabel(chip), cx, cy + text.textSize * 0.35f, text)
            }
        }
    }

    private fun drawEditor(canvas: Canvas) {
        canvas.drawColor(argb(0.5f, 0))
        for (c in editableControls()) {
            val box = layout.frame(c, w, h, density)
            drawControl(canvas, c, box, layout.opacity(c), on = c == selected)
            stroke.color = if (c == selected) argb(1f, ACCENT) else argb(0.6f, 0xFFFFFF)
            stroke.pathEffect = if (c == selected) null else dashed
            canvas.drawRect(box.left - 4 * density, box.top - 4 * density, box.right + 4 * density, box.bottom + 4 * density, stroke)
            stroke.pathEffect = null
        }
        val panel = toolbar()
        fill.color = argb(0.8f, 0)
        canvas.drawRect(panel, fill)
        stroke.color = argb(0.4f, 0xFFFFFF)
        canvas.drawRect(panel, stroke)
        text.color = argb(1f, 0xFFFFFF)
        text.textAlign = Paint.Align.LEFT
        val title = selected?.let(::controlName) ?: context.getString(R.string.touch_drag_hint)
        val titleRight = chips().values.minOfOrNull { it.left } ?: panel.right
        canvas.withClip(panel.left, panel.top, titleRight - 8 * density, panel.bottom) {
            drawText(title, panel.left + 12 * density, panel.top + 31 * density, text)
        }
        selected?.let { c ->
            drawSlider(canvas, context.getString(R.string.touch_size), sliderTrack(false),
                (layout.scale(c) - TouchLayout.MIN_SCALE) / (TouchLayout.MAX_SCALE - TouchLayout.MIN_SCALE), layout.scale(c))
            drawSlider(canvas, context.getString(R.string.touch_opacity), sliderTrack(true),
                (layout.opacity(c) - TouchLayout.MIN_OPACITY) / (1 - TouchLayout.MIN_OPACITY), layout.opacity(c))
        }
        text.textAlign = Paint.Align.CENTER
        for ((chip, r) in chips()) drawChip(canvas, chip, r, 1f)
    }

    private fun drawSlider(canvas: Canvas, label: String, track: RectF, fraction: Float, value: Float) {
        text.color = argb(0.8f, 0xFFFFFF)
        canvas.drawText(label, track.left - 78 * density, track.centerY() + 5 * density, text)
        fill.color = argb(0.3f, 0xFFFFFF)
        canvas.drawRect(track, fill)
        val x = track.left + fraction.coerceIn(0f, 1f) * track.width()
        fill.color = argb(1f, ACCENT)
        canvas.drawRect(track.left, track.top, x, track.bottom, fill)
        canvas.drawCircle(x, track.centerY(), 9 * density, fill)
        text.color = argb(1f, 0xFFFFFF)
        canvas.drawText("${(value * 100).toInt()}%", track.right + 4 * density, track.centerY() + 5 * density, text)
    }

    // ---- Labels --------------------------------------------------------------------------------

    private fun controlName(c: TouchControl) = context.getString(
        when (c) {
            TouchControl.STICK -> R.string.touch_control_stick
            TouchControl.JUMP -> R.string.touch_control_jump
            TouchControl.SNEAK -> R.string.touch_control_sneak
            TouchControl.ATTACK -> R.string.touch_attack
            TouchControl.USE -> R.string.touch_use
            TouchControl.INVENTORY -> R.string.touch_control_inventory
            TouchControl.CHAT -> R.string.touch_control_chat
            TouchControl.PAUSE -> R.string.touch_control_pause
        },
    )

    /** What Attack and Use will do, from Cofre Touch's suggested icons (generic without it). */
    private fun actionLabel(c: TouchControl): String {
        val s = state
        val id = if (c == TouchControl.ATTACK) {
            when (s?.attackIcon) {
                "pickaxe", "axe", "shovel", "hoe", "shears" -> R.string.touch_break
                else -> R.string.touch_attack
            }
        } else {
            actionString(s?.useIcon) ?: R.string.touch_use
        }
        return context.getString(id)
    }

    private fun actionString(action: String?): Int? = when (action) {
        "place", "block" -> R.string.touch_place
        "eat" -> R.string.touch_eat
        "drink" -> R.string.touch_drink
        "open" -> R.string.touch_open
        "sleep" -> R.string.touch_sleep
        "bow", "crossbow", "trident" -> R.string.touch_shoot
        "shield" -> R.string.touch_block
        "throw" -> R.string.touch_throw
        "trade", "barter" -> R.string.touch_trade
        "ride", "board", "saddle" -> R.string.touch_ride
        "feed" -> R.string.touch_feed
        "lead", "leash", "unleash" -> R.string.touch_leash
        "tag", "name" -> R.string.touch_name
        "shears", "shear" -> R.string.touch_shear
        "milk" -> R.string.touch_milk
        "fire", "ignite" -> R.string.touch_ignite
        "brush" -> R.string.touch_brush
        "sit" -> R.string.touch_sit
        "equip" -> R.string.touch_equip
        else -> null
    }

    private fun chipLabel(chip: Chip): String = when (chip) {
        Chip.EDIT -> context.getString(R.string.touch_edit)
        Chip.HIDE -> context.getString(if (layout.hidden) R.string.touch_show else R.string.touch_hide)
        Chip.INTERACT -> context.getString(actionString(state?.hint) ?: R.string.touch_use)
        Chip.FADE -> context.getString(if (layout.fadeWhenIdle) R.string.touch_fade_on else R.string.touch_fade_off)
        Chip.BUTTONS -> context.getString(if (layout.actionButtons) R.string.touch_buttons_on else R.string.touch_buttons_off)
        Chip.RESET -> context.getString(R.string.touch_reset)
        Chip.DONE -> context.getString(R.string.touch_done)
        Chip.MENU, Chip.CLOSE, Chip.KEYBOARD -> ""
    }

    // ---- Keys ----------------------------------------------------------------------------------

    private fun press(key: Int) {
        if (keys.add(key)) GameBridge.key(key, GameBridge.PRESS)
    }

    private fun release(key: Int) {
        if (keys.remove(key)) GameBridge.key(key, GameBridge.RELEASE)
    }

    private fun tap(key: Int) {
        GameBridge.key(key, GameBridge.PRESS)
        GameBridge.key(key, GameBridge.RELEASE)
    }

    private fun mouse(button: Int, down: Boolean) {
        if (down == (button in mouse)) {
            if (!down) return
            GameBridge.mouseButton(button, GameBridge.RELEASE) // a click while held: lift first, so it counts
        }
        if (down) mouse += button else mouse -= button
        GameBridge.mouseButton(button, if (down) GameBridge.PRESS else GameBridge.RELEASE)
    }

    private fun haptic() {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private val idleCheck = Runnable { invalidate() }

    private fun scheduleIdle() {
        removeCallbacks(idleCheck)
        postDelayed(idleCheck, IDLE_MS + 50)
    }

    private fun Box.rect() = RectF(left, top, right, bottom)

    private fun argb(alpha: Float, rgb: Int) = ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24) or (rgb and 0xFFFFFF)

    companion object {
        private const val LEFT = 0
        private const val RIGHT = 1
        private const val HOLD_MS = 200L // Bedrock-like hold before a world touch breaks or uses
        private const val SLOP_DP = 10f
        private const val IDLE_MS = 4000L
        private const val KNOB_TRAVEL = 0.6f
        private const val ACCENT = 0x6CC24A

        /**
         * The stick's keys for a thumb at ([dx], [dy]) from its center: WASD by direction (diagonals press two), and
         * sprint (left Control) when pushed forward past the ring, like Bedrock.
         */
        fun stickKeysFor(dx: Float, dy: Float, radius: Float): Set<Int> {
            val limit = radius * KNOB_TRAVEL
            val dead = limit * 0.35f
            val len = hypot(dx, dy)
            if (len < dead) return emptySet()
            return buildSet {
                if (dy < -dead && abs(dy) >= abs(dx) * 0.4f) add(GlfwKeys.W)
                if (dy > dead && abs(dy) >= abs(dx) * 0.4f) add(GlfwKeys.S)
                if (dx < -dead && abs(dx) >= abs(dy) * 0.4f) add(GlfwKeys.A)
                if (dx > dead && abs(dx) >= abs(dy) * 0.4f) add(GlfwKeys.D)
                if (len > radius && dy < 0 && abs(dy) > abs(dx)) add(GlfwKeys.LEFT_CONTROL)
            }
        }

        /**
         * Where ✕ and ⌨ go on a game screen ([panel]: a container's panel in px). Above the panel with ✕'s right edge on
         * the panel's, so it never covers a side list (JEI); else left of the panel at its top; else the top-left corner.
         */
        fun screenButtons(panel: Area?, height: Float, size: Float, gap: Float, margin: Float): Pair<Box, Box> {
            if (panel != null && panel.top - gap - size >= margin) {
                val close = Box(panel.right - size, panel.top - gap - size, size)
                return close to Box(close.left - gap - size, close.top, size)
            }
            if (panel != null && panel.left - gap - size >= margin && maxOf(panel.top, margin) + 2 * size + gap <= height) {
                val close = Box(panel.left - gap - size, maxOf(panel.top, margin), size)
                return close to Box(close.left, close.bottom + gap, size)
            }
            val close = Box(margin, margin, size)
            return close to Box(close.right + gap, margin, size)
        }
    }
}

/** A rectangle in px (a container's panel). */
internal data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** Sneak: held while pressed; a double tap locks it until the next tap (Bedrock). */
internal class SneakToggle {
    var locked = false
        private set
    private var unlocking = false
    private var lastUp = -1L
    private var downAt = 0L

    /** Returns whether Shift goes down (false: this tap unlocks it). */
    fun down(time: Long): Boolean {
        downAt = time
        if (locked) {
            locked = false
            unlocking = true
            return false
        }
        return true
    }

    /** Returns whether Shift stays down (the second quick tap locked it). */
    fun up(time: Long): Boolean {
        if (unlocking) {
            unlocking = false
            lastUp = -1
            return false
        }
        val quick = time - downAt < DOUBLE_TAP_MS
        locked = quick && lastUp >= 0 && downAt - lastUp < DOUBLE_TAP_MS
        lastUp = if (locked) -1 else if (quick) time else -1
        return locked
    }

    fun reset() {
        locked = false
        unlocking = false
        lastUp = -1
    }

    companion object {
        const val DOUBLE_TAP_MS = 300L
    }
}

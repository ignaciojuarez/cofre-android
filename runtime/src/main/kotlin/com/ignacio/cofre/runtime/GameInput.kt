package com.ignacio.cofre.runtime

import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import kotlin.math.abs

/** GLFW key codes (LWJGL 3.4.1 GLFW_KEY_*) for the Android keys a keyboard sends. */
internal object GlfwKeys {
    const val SPACE = 32
    const val ESCAPE = 256
    const val TAB = 258
    const val BACKSPACE = 259
    const val F = 70
    const val E = 69
    const val Q = 81
    const val W = 87
    const val A = 65
    const val S = 83
    const val D = 68
    const val T = 84
    const val DIGIT_1 = 49
    const val F5 = 294
    const val LEFT_SHIFT = 340
    const val LEFT_CONTROL = 341

    // Cofre Touch's gesture keys (CofreTouch.java): nobody binds them and phone keyboards don't have them.
    const val INSERT = 260 // attack button
    const val SCROLL_LOCK = 281 // world hold
    const val PRINT_SCREEN = 283 // use button
    const val PAUSE = 284 // world tap

    private val map = HashMap<Int, Int>().apply {
        for (i in 0..25) put(KeyEvent.KEYCODE_A + i, 65 + i)
        for (i in 0..9) put(KeyEvent.KEYCODE_0 + i, 48 + i)
        for (i in 0..11) put(KeyEvent.KEYCODE_F1 + i, 290 + i)
        for (i in 0..9) put(KeyEvent.KEYCODE_NUMPAD_0 + i, 320 + i)
        putAll(
            listOf(
                KeyEvent.KEYCODE_SPACE to SPACE, KeyEvent.KEYCODE_APOSTROPHE to 39, KeyEvent.KEYCODE_COMMA to 44,
                KeyEvent.KEYCODE_MINUS to 45, KeyEvent.KEYCODE_PERIOD to 46, KeyEvent.KEYCODE_SLASH to 47,
                KeyEvent.KEYCODE_SEMICOLON to 59, KeyEvent.KEYCODE_EQUALS to 61, KeyEvent.KEYCODE_LEFT_BRACKET to 91,
                KeyEvent.KEYCODE_BACKSLASH to 92, KeyEvent.KEYCODE_RIGHT_BRACKET to 93, KeyEvent.KEYCODE_GRAVE to 96,
                KeyEvent.KEYCODE_ESCAPE to ESCAPE, KeyEvent.KEYCODE_ENTER to 257, KeyEvent.KEYCODE_TAB to TAB,
                KeyEvent.KEYCODE_DEL to 259, KeyEvent.KEYCODE_INSERT to 260, KeyEvent.KEYCODE_FORWARD_DEL to 261,
                KeyEvent.KEYCODE_DPAD_RIGHT to 262, KeyEvent.KEYCODE_DPAD_LEFT to 263, KeyEvent.KEYCODE_DPAD_DOWN to 264,
                KeyEvent.KEYCODE_DPAD_UP to 265, KeyEvent.KEYCODE_PAGE_UP to 266, KeyEvent.KEYCODE_PAGE_DOWN to 267,
                KeyEvent.KEYCODE_MOVE_HOME to 268, KeyEvent.KEYCODE_MOVE_END to 269, KeyEvent.KEYCODE_CAPS_LOCK to 280,
                KeyEvent.KEYCODE_SCROLL_LOCK to 281, KeyEvent.KEYCODE_NUM_LOCK to 282, KeyEvent.KEYCODE_SYSRQ to 283,
                KeyEvent.KEYCODE_BREAK to 284, KeyEvent.KEYCODE_NUMPAD_DOT to 330, KeyEvent.KEYCODE_NUMPAD_DIVIDE to 331,
                KeyEvent.KEYCODE_NUMPAD_MULTIPLY to 332, KeyEvent.KEYCODE_NUMPAD_SUBTRACT to 333,
                KeyEvent.KEYCODE_NUMPAD_ADD to 334, KeyEvent.KEYCODE_NUMPAD_ENTER to 335,
                KeyEvent.KEYCODE_NUMPAD_EQUALS to 336, KeyEvent.KEYCODE_SHIFT_LEFT to LEFT_SHIFT,
                KeyEvent.KEYCODE_CTRL_LEFT to LEFT_CONTROL, KeyEvent.KEYCODE_ALT_LEFT to 342,
                KeyEvent.KEYCODE_META_LEFT to 343, KeyEvent.KEYCODE_SHIFT_RIGHT to 344, KeyEvent.KEYCODE_CTRL_RIGHT to 345,
                KeyEvent.KEYCODE_ALT_RIGHT to 346, KeyEvent.KEYCODE_META_RIGHT to 347, KeyEvent.KEYCODE_MENU to 348,
            ),
        )
    }

    fun fromAndroid(keyCode: Int): Int? = map[keyCode]

    /** GLFW_MOD_* bits from Android meta state. */
    fun mods(metaState: Int): Int =
        (if (metaState and KeyEvent.META_SHIFT_ON != 0) 0x1 else 0) or
            (if (metaState and KeyEvent.META_CTRL_ON != 0) 0x2 else 0) or
            (if (metaState and KeyEvent.META_ALT_ON != 0) 0x4 else 0) or
            (if (metaState and KeyEvent.META_META_ON != 0) 0x8 else 0) or
            (if (metaState and KeyEvent.META_CAPS_LOCK_ON != 0) 0x10 else 0) or
            (if (metaState and KeyEvent.META_NUM_LOCK_ON != 0) 0x20 else 0)
}

/**
 * Built-in controller support: turns gamepad input into the keyboard and mouse events Minecraft
 * already understands, so the game is playable with no mods. The pad also goes to the GLFW shim as
 * joystick 0 ([PadState]); once a controller mod reads it there (claims it), this mapping releases
 * what it holds and steps aside until the pad disconnects.
 *
 *   left stick → WASD          right stick → mouse look     R2 → attack (left click)   L2 → use (right click)
 *   A → jump (Space)           B / Start → Escape           X → drop (Q)               Y → inventory (E)
 *   L1 / R1 → hotbar left/right (scroll)                    L3 → sprint (Ctrl)         R3 → sneak (Shift)
 *   D-pad up → perspective (F5), down → swap hands (F), left/right → hotbar            Select → player list (Tab)
 *   In menus ([inMenu]): D-pad → arrow keys, which move between buttons (A presses the focused one)
 */
internal class GamepadMapper(private val inMenu: () -> Boolean) {
    private val held = HashSet<Int>() // GLFW keys / mouse buttons (as -1 - button) we've pressed
    private val pad = PadState()
    private var deviceId = NO_DEVICE // the pad joystick 0 shows: the last one used
    private var hatX = 0 // the hat's last direction per axis: -1, 0, 1
    private var hatY = 0
    private var lookX = 0f
    private var lookY = 0f
    private var lastFrameNanos = 0L
    private var looking = false

    private val lookFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val dt = if (lastFrameNanos == 0L) 1f / 60 else ((frameTimeNanos - lastFrameNanos) / 1e9f).coerceAtMost(0.1f)
            lastFrameNanos = frameTimeNanos
            if (lookX == 0f && lookY == 0f) {
                looking = false
                lastFrameNanos = 0L
                return
            }
            GameBridge.cursorBy((curve(lookX) * LOOK_SPEED * dt).toDouble(), (curve(lookY) * LOOK_SPEED * dt).toDouble())
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun handles(event: KeyEvent): Boolean =
        KeyEvent.isGamepadButton(event.keyCode) ||
            (event.isFromSource(InputDevice.SOURCE_GAMEPAD) && event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT)

    fun handles(event: MotionEvent): Boolean =
        event.isFromSource(InputDevice.SOURCE_JOYSTICK) && event.action == MotionEvent.ACTION_MOVE

    /** Connected pads changed (and at start): joystick 0 follows the current one, or goes away with the last. */
    fun refresh() {
        val ids = InputDevice.getDeviceIds().filter { isPad(InputDevice.getDevice(it)) }
        if (deviceId in ids) return
        releaseAll()
        deviceId = ids.firstOrNull() ?: NO_DEVICE
        pad.reset()
        publish()
    }

    private fun isPad(device: InputDevice?): Boolean = device != null && !device.isVirtual &&
        (device.supportsSource(InputDevice.SOURCE_GAMEPAD) || device.supportsSource(InputDevice.SOURCE_JOYSTICK))

    private fun follow(device: Int) {
        if (device == deviceId) return
        deviceId = device
        pad.reset()
    }

    private fun publish() {
        val name = InputDevice.getDevice(deviceId)?.name
        if (deviceId == NO_DEVICE || name == null) GameBridge.setGamepad(null, pad.buttons, pad.axes, 0)
        else GameBridge.setGamepad(name.toByteArray(), pad.buttons, pad.axes, pad.hat)
    }

    /** A controller mod reads the pad itself: let go of everything we hold and map nothing more. */
    private fun claimed(): Boolean {
        if (!GameBridge.gamepadClaimed()) return false
        if (held.isNotEmpty() || looking) releaseKeys()
        return true
    }

    /** Returns true when the event was a controller button we map. */
    fun onKey(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        if (down && event.repeatCount > 0) return true
        follow(event.deviceId)
        val padButton = pad.key(event.keyCode, down)
        if (padButton) publish()
        if (claimed()) return padButton
        when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> key(GlfwKeys.SPACE, down)
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_START -> key(GlfwKeys.ESCAPE, down)
            KeyEvent.KEYCODE_BUTTON_X -> key(GlfwKeys.Q, down)
            KeyEvent.KEYCODE_BUTTON_Y -> key(GlfwKeys.E, down)
            KeyEvent.KEYCODE_BUTTON_L1 -> if (down) GameBridge.scroll(0.0, 1.0)
            KeyEvent.KEYCODE_BUTTON_R1 -> if (down) GameBridge.scroll(0.0, -1.0)
            KeyEvent.KEYCODE_BUTTON_L2 -> button(RIGHT_BUTTON, down)
            KeyEvent.KEYCODE_BUTTON_R2 -> button(LEFT_BUTTON, down)
            KeyEvent.KEYCODE_BUTTON_THUMBL -> key(GlfwKeys.LEFT_CONTROL, down)
            KeyEvent.KEYCODE_BUTTON_THUMBR -> key(GlfwKeys.LEFT_SHIFT, down)
            KeyEvent.KEYCODE_BUTTON_SELECT -> key(GlfwKeys.TAB, down)
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> dpad(event.keyCode, down)
            else -> return false
        }
        return true
    }

    fun onMotion(event: MotionEvent) {
        follow(event.deviceId)
        pad.motion(
            event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y),
            event.getAxisValue(MotionEvent.AXIS_Z), event.getAxisValue(MotionEvent.AXIS_RZ),
            maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE)),
            maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS)),
            event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_HAT_Y),
        )
        publish()
        if (claimed()) return
        val x = deadzone(event.getAxisValue(MotionEvent.AXIS_X))
        val y = deadzone(event.getAxisValue(MotionEvent.AXIS_Y))
        stickKey(GlfwKeys.D, x, positive = true)
        stickKey(GlfwKeys.A, x, positive = false)
        stickKey(GlfwKeys.S, y, positive = true)
        stickKey(GlfwKeys.W, y, positive = false)

        lookX = deadzone(event.getAxisValue(MotionEvent.AXIS_Z))
        lookY = deadzone(event.getAxisValue(MotionEvent.AXIS_RZ))
        if ((lookX != 0f || lookY != 0f) && !looking) {
            looking = true
            Choreographer.getInstance().postFrameCallback(lookFrame)
        }

        val right = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
        val left = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE))
        trigger(LEFT_BUTTON, right)
        trigger(RIGHT_BUTTON, left)

        // Some pads report the d-pad as a hat instead of key codes.
        hatX = hat(event.getAxisValue(MotionEvent.AXIS_HAT_X), hatX, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
        hatY = hat(event.getAxisValue(MotionEvent.AXIS_HAT_Y), hatY, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)
    }

    /** Releases everything held (focus lost): no stuck keys or joystick buttons when the game comes back. */
    fun releaseAll() {
        releaseKeys()
        if (deviceId != NO_DEVICE) {
            pad.reset()
            publish()
        }
    }

    private fun releaseKeys() {
        for (code in held.toList()) if (code >= 0) key(code, false) else button(-1 - code, false)
        lookX = 0f
        lookY = 0f
        hatX = 0
        hatY = 0
    }

    private fun key(glfwKey: Int, down: Boolean) {
        if (down == (glfwKey in held)) return
        if (down) held += glfwKey else held -= glfwKey
        GameBridge.key(glfwKey, if (down) GameBridge.PRESS else GameBridge.RELEASE)
    }

    private fun button(button: Int, down: Boolean) {
        val id = -1 - button
        if (down == (id in held)) return
        if (down) held += id else held -= id
        GameBridge.mouseButton(button, if (down) GameBridge.PRESS else GameBridge.RELEASE)
    }

    // Hysteresis so a stick resting near the threshold doesn't chatter.
    private fun stickKey(glfwKey: Int, value: Float, positive: Boolean) {
        val v = if (positive) value else -value
        if (v > PRESS_AT) key(glfwKey, true) else if (v < RELEASE_AT) key(glfwKey, false)
    }

    private fun trigger(button: Int, value: Float) {
        if (value > PRESS_AT) button(button, true) else if (value < RELEASE_AT) button(button, false)
    }

    // A release lets go of both meanings: a menu may have opened or closed while it was held.
    private fun dpad(keyCode: Int, down: Boolean) {
        val arrow = GlfwKeys.fromAndroid(keyCode) ?: return
        val inGame = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> GlfwKeys.F5
            KeyEvent.KEYCODE_DPAD_DOWN -> GlfwKeys.F
            else -> null // left/right: the hotbar
        }
        when {
            !down -> {
                key(arrow, false)
                inGame?.let { key(it, false) }
            }
            inMenu() -> key(arrow, true)
            inGame != null -> key(inGame, true)
            else -> GameBridge.scroll(0.0, if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) 1.0 else -1.0)
        }
    }

    /** A hat axis as d-pad presses: one press and one release per direction it moves to. Returns the new direction. */
    private fun hat(value: Float, was: Int, negativeKey: Int, positiveKey: Int): Int {
        val now = if (value < -0.5f) -1 else if (value > 0.5f) 1 else 0
        if (now != was) {
            if (was != 0) dpad(if (was < 0) negativeKey else positiveKey, false)
            if (now != 0) dpad(if (now < 0) negativeKey else positiveKey, true)
        }
        return now
    }

    private fun deadzone(v: Float) = if (abs(v) < DEADZONE) 0f else v

    private fun curve(v: Float) = v * abs(v)

    private companion object {
        const val NO_DEVICE = -1
        const val LEFT_BUTTON = 0
        const val RIGHT_BUTTON = 1
        const val DEADZONE = 0.15f
        const val PRESS_AT = 0.5f
        const val RELEASE_AT = 0.35f
        const val LOOK_SPEED = 1400f // pixels per second at full tilt
    }
}

/**
 * The pad as GLFW's joystick 0 sees it (GLFWgamepadstate): buttons in GLFW_GAMEPAD_BUTTON_* order, axes in
 * GLFW_GAMEPAD_AXIS_* order (Y down, triggers -1 at rest to 1), and the d-pad as hat bits. A d-pad may arrive as keys
 * or as hat axes; either presses it.
 */
internal class PadState {
    val buttons = ByteArray(BUTTONS)
    val axes = FloatArray(AXES)
    var hat = 0
        private set
    private var keyDpad = 0 // GLFW_HAT_* bits from d-pad keys
    private var axisDpad = 0 // and from the hat axes
    private var analogLeft = -1f
    private var analogRight = -1f
    private var digitalLeft = false // L2/R2 as keys (pads without analog triggers)
    private var digitalRight = false

    init {
        reset()
    }

    fun reset() {
        buttons.fill(0)
        axes.fill(0f)
        keyDpad = 0
        axisDpad = 0
        analogLeft = -1f
        analogRight = -1f
        digitalLeft = false
        digitalRight = false
        update()
    }

    /** Returns whether [keyCode] is a pad button. */
    fun key(keyCode: Int, down: Boolean): Boolean {
        val dpad = DPAD[keyCode]
        when {
            dpad != null -> keyDpad = if (down) keyDpad or dpad else keyDpad and dpad.inv()
            keyCode == KeyEvent.KEYCODE_BUTTON_L2 -> digitalLeft = down
            keyCode == KeyEvent.KEYCODE_BUTTON_R2 -> digitalRight = down
            else -> buttons[BUTTON[keyCode] ?: return false] = if (down) 1 else 0
        }
        update()
        return true
    }

    /** Sticks, triggers (0..1) and hat axes (-1..1) from a joystick motion event. */
    fun motion(x: Float, y: Float, z: Float, rz: Float, leftTrigger: Float, rightTrigger: Float, hatX: Float, hatY: Float) {
        axes[0] = x
        axes[1] = y
        axes[2] = z
        axes[3] = rz
        analogLeft = leftTrigger.coerceIn(0f, 1f) * 2 - 1
        analogRight = rightTrigger.coerceIn(0f, 1f) * 2 - 1
        axisDpad = (if (hatY < -0.5f) UP else 0) or (if (hatX > 0.5f) RIGHT else 0) or
            (if (hatY > 0.5f) DOWN else 0) or (if (hatX < -0.5f) LEFT else 0)
        update()
    }

    private fun update() {
        axes[4] = if (digitalLeft) 1f else analogLeft
        axes[5] = if (digitalRight) 1f else analogRight
        hat = keyDpad or axisDpad
        buttons[11] = if (hat and UP != 0) 1 else 0
        buttons[12] = if (hat and RIGHT != 0) 1 else 0
        buttons[13] = if (hat and DOWN != 0) 1 else 0
        buttons[14] = if (hat and LEFT != 0) 1 else 0
    }

    companion object {
        const val BUTTONS = 15
        const val AXES = 6
        const val UP = 1
        const val RIGHT = 2
        const val DOWN = 4
        const val LEFT = 8
        private val DPAD = mapOf(
            KeyEvent.KEYCODE_DPAD_UP to UP, KeyEvent.KEYCODE_DPAD_RIGHT to RIGHT,
            KeyEvent.KEYCODE_DPAD_DOWN to DOWN, KeyEvent.KEYCODE_DPAD_LEFT to LEFT,
        )
        private val BUTTON = mapOf(
            KeyEvent.KEYCODE_BUTTON_A to 0, KeyEvent.KEYCODE_BUTTON_B to 1, KeyEvent.KEYCODE_BUTTON_X to 2,
            KeyEvent.KEYCODE_BUTTON_Y to 3, KeyEvent.KEYCODE_BUTTON_L1 to 4, KeyEvent.KEYCODE_BUTTON_R1 to 5,
            KeyEvent.KEYCODE_BUTTON_SELECT to 6, KeyEvent.KEYCODE_BUTTON_START to 7, KeyEvent.KEYCODE_BUTTON_MODE to 8,
            KeyEvent.KEYCODE_BUTTON_THUMBL to 9, KeyEvent.KEYCODE_BUTTON_THUMBR to 10,
        )
    }
}

/**
 * Android's soft keyboard typing into the game (shown when the game turns GLFW_IME on): committed text becomes
 * characters, deletes become Backspace. Enter and other keys come as key events through dispatchKeyEvent, like a
 * hardware keyboard's, so nothing arrives twice.
 */
internal class SoftKeyboard(view: View) : BaseInputConnection(view, false) {
    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
        editable?.clear() // any composing text this replaces
        text.toString().codePoints().forEach { GameBridge.char(it) }
        return true
    }

    // A keyboard that composes anyway: what it composed counts as typed.
    override fun finishComposingText(): Boolean = commitText(editable?.toString().orEmpty(), 1)

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        repeat(beforeLength) {
            GameBridge.key(GlfwKeys.BACKSPACE, GameBridge.PRESS)
            GameBridge.key(GlfwKeys.BACKSPACE, GameBridge.RELEASE)
        }
        return true
    }
}

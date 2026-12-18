package org.lwjgl.glfw;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;

/**
 * Joystick 0 without libcofre: the test writes cofre.c's gamepad struct into {@link GLFW#PAD}, as the native copy would.
 * Each test uses its own connection generation, since the claim is per connection.
 */
class JoystickTest {

    @AfterEach
    void disconnect() {
        pad(false, 0);
    }

    /** A connected pad: A and d-pad up down, left stick right, right trigger half in. */
    private static void pad(boolean connected, int generation) {
        ByteBuffer p = GLFW.PAD;
        for (int i = 0; i < GLFW.PAD_SIZE; i++) p.put(i, (byte) 0);
        p.putInt(GLFW.PAD_CONNECTED, connected ? 1 : 0);
        p.putInt(GLFW.PAD_GENERATION, generation);
        if (!connected) return;
        p.put(GLFW.PAD_BUTTONS + GLFW.GLFW_GAMEPAD_BUTTON_A, (byte) 1);
        p.put(GLFW.PAD_BUTTONS + GLFW.GLFW_GAMEPAD_BUTTON_DPAD_UP, (byte) 1);
        p.putFloat(GLFW.PAD_AXES + 4 * GLFW.GLFW_GAMEPAD_AXIS_LEFT_X, 1f);
        p.putFloat(GLFW.PAD_AXES + 4 * GLFW.GLFW_GAMEPAD_AXIS_LEFT_TRIGGER, -1f);
        p.putFloat(GLFW.PAD_AXES + 4 * GLFW.GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER, 0f);
        p.putInt(GLFW.PAD_HAT, GLFW.GLFW_HAT_UP);
        p.put(GLFW.PAD_NAME, "Pad".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void noPadMeansNoJoystick() {
        assertFalse(GLFW.glfwJoystickPresent(GLFW.GLFW_JOYSTICK_1));
        assertNull(GLFW.glfwGetJoystickAxes(GLFW.GLFW_JOYSTICK_1));
        assertNull(GLFW.glfwGetJoystickButtons(GLFW.GLFW_JOYSTICK_1));
        assertNull(GLFW.glfwGetJoystickName(GLFW.GLFW_JOYSTICK_1));
        assertFalse(GLFW.glfwJoystickIsGamepad(GLFW.GLFW_JOYSTICK_1));
        assertFalse(GLFW.gamepadClaimed());
    }

    @Test
    void joystickZeroIsTheConnectedPad() {
        pad(true, 10);
        assertTrue(GLFW.glfwJoystickPresent(GLFW.GLFW_JOYSTICK_1));
        assertFalse(GLFW.glfwJoystickPresent(GLFW.GLFW_JOYSTICK_2), "only joystick 0");
        assertTrue(GLFW.glfwJoystickIsGamepad(GLFW.GLFW_JOYSTICK_1));
        assertEquals("Pad", GLFW.glfwGetJoystickName(GLFW.GLFW_JOYSTICK_1));
        assertEquals("Pad", GLFW.glfwGetGamepadName(GLFW.GLFW_JOYSTICK_1));
        assertEquals(GLFW.PAD_GUID, GLFW.glfwGetJoystickGUID(GLFW.GLFW_JOYSTICK_1));

        FloatBuffer axes = GLFW.glfwGetJoystickAxes(GLFW.GLFW_JOYSTICK_1);
        assertEquals(6, axes.remaining());
        assertEquals(1f, axes.get(GLFW.GLFW_GAMEPAD_AXIS_LEFT_X));
        assertEquals(-1f, axes.get(GLFW.GLFW_GAMEPAD_AXIS_LEFT_TRIGGER), "a trigger at rest is -1");

        ByteBuffer buttons = GLFW.glfwGetJoystickButtons(GLFW.GLFW_JOYSTICK_1);
        assertEquals(15, buttons.remaining());
        assertEquals(GLFW.GLFW_PRESS, buttons.get(GLFW.GLFW_GAMEPAD_BUTTON_A));
        assertEquals(GLFW.GLFW_RELEASE, buttons.get(GLFW.GLFW_GAMEPAD_BUTTON_B));
        assertEquals(GLFW.GLFW_PRESS, buttons.get(GLFW.GLFW_GAMEPAD_BUTTON_DPAD_UP));

        ByteBuffer hats = GLFW.glfwGetJoystickHats(GLFW.GLFW_JOYSTICK_1);
        assertEquals(1, hats.remaining());
        assertEquals(GLFW.GLFW_HAT_UP, hats.get(0));
    }

    @Test
    void gamepadStateCopiesButtonsAndAxes() {
        pad(true, 20);
        ByteBuffer buttons = BufferUtils.createByteBuffer(15);
        FloatBuffer axes = BufferUtils.createFloatBuffer(6);
        assertTrue(GLFW.gamepadState(GLFW.GLFW_JOYSTICK_1, buttons, axes));
        assertEquals(GLFW.GLFW_PRESS, buttons.get(GLFW.GLFW_GAMEPAD_BUTTON_A));
        assertEquals(GLFW.GLFW_RELEASE, buttons.get(GLFW.GLFW_GAMEPAD_BUTTON_Y));
        assertEquals(1f, axes.get(GLFW.GLFW_GAMEPAD_AXIS_LEFT_X));
        assertEquals(0f, axes.get(GLFW.GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER));
        assertFalse(GLFW.gamepadState(GLFW.GLFW_JOYSTICK_2, buttons, axes));
    }

    @Test
    void readingTheControlsClaimsThePadUntilItDisconnects() {
        pad(true, 30);
        GLFW.glfwJoystickPresent(GLFW.GLFW_JOYSTICK_1);
        GLFW.glfwGetJoystickName(GLFW.GLFW_JOYSTICK_1);
        GLFW.glfwGetJoystickHats(GLFW.GLFW_JOYSTICK_1);
        assertFalse(GLFW.gamepadClaimed(), "listing pads doesn't take them over");

        GLFW.glfwGetJoystickButtons(GLFW.GLFW_JOYSTICK_1);
        assertTrue(GLFW.gamepadClaimed(), "a controller mod reads the buttons");

        pad(false, 30);
        assertFalse(GLFW.gamepadClaimed(), "a disconnect hands the pad back");

        pad(true, 31);
        assertFalse(GLFW.gamepadClaimed(), "a new connection isn't claimed until a mod reads it");
        GLFW.glfwGetJoystickAxes(GLFW.GLFW_JOYSTICK_1);
        assertTrue(GLFW.gamepadClaimed());
    }

    /** glfwGetGamepadState goes through gamepadState. */
    @Test
    void gamepadStateClaims() {
        pad(true, 40);
        GLFW.gamepadState(GLFW.GLFW_JOYSTICK_1, BufferUtils.createByteBuffer(15), BufferUtils.createFloatBuffer(6));
        assertTrue(GLFW.gamepadClaimed());
    }
}

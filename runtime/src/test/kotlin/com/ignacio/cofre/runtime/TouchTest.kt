package com.ignacio.cofre.runtime

import android.view.KeyEvent
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TouchModTest {
    @get:Rule val tmp = TemporaryFolder()

    private val jar = byteArrayOf(1, 2, 3)

    private fun mods() = tmp.newFolder("mods")

    private fun modJar(file: File, toml: String) = ZipOutputStream(file.outputStream()).use { zip ->
        zip.putNextEntry(ZipEntry("META-INF/neoforge.mods.toml"))
        zip.write(toml.toByteArray())
        zip.closeEntry()
    }

    @Test fun installsIntoAMissingModsFolder() {
        val mods = File(tmp.root, "instance/mods")
        assertTrue(TouchMod.install(jar, mods))
        assertContentEquals(jar, File(mods, TouchMod.FILE).readBytes())
        assertFalse(File(mods, "${TouchMod.FILE}.tmp").exists())
    }

    @Test fun identicalBytesAreLeftAlone() {
        val mods = mods()
        val target = File(mods, TouchMod.FILE).apply { writeBytes(jar) }
        target.setLastModified(1_000_000L)
        assertTrue(TouchMod.install(jar, mods))
        assertEquals(1_000_000L, target.lastModified())
    }

    @Test fun anOlderCopyIsReplaced() {
        val mods = mods()
        File(mods, TouchMod.FILE).writeBytes(byteArrayOf(9))
        assertTrue(TouchMod.install(jar, mods))
        assertContentEquals(jar, File(mods, TouchMod.FILE).readBytes())
    }

    @Test fun aCopyThePlayerTurnedOffStaysOff() {
        val mods = mods()
        File(mods, "${TouchMod.FILE}.disabled").writeBytes(byteArrayOf(9))
        assertFalse(TouchMod.install(jar, mods))
        assertFalse(File(mods, TouchMod.FILE).exists())
    }

    @Test fun anotherJarWithTheModIdWins() {
        val mods = mods()
        modJar(File(mods, "cofre-touch-2.2.0.jar"), "[[mods]]\nmodId = \"cofre_touch\"\n")
        File(mods, TouchMod.FILE).writeBytes(jar) // ours from an earlier launch: two copies stop NeoForge
        assertTrue(TouchMod.install(jar, mods))
        assertFalse(File(mods, TouchMod.FILE).exists())
    }

    @Test fun otherModsDoNotCount() {
        val mods = mods()
        modJar(File(mods, "jei.jar"), "[[mods]]\nmodId = \"jei\"\n")
        File(mods, "broken.jar").writeText("not a zip")
        assertTrue(TouchMod.install(jar, mods))
        assertTrue(File(mods, TouchMod.FILE).exists())
    }

    @Test fun withoutABundledJarOnlyAnExistingCopyLoads() {
        val mods = mods()
        assertFalse(TouchMod.install(null, mods))
        File(mods, TouchMod.FILE).writeBytes(jar)
        assertTrue(TouchMod.install(null, mods))
    }
}

class TouchStateTest {
    @Test fun parsesAWorldState() {
        val s = assertNotNull(TouchState.parse("v=1 t=entity i=1 m=sword o=shield e=1 g=survival a=sword u=trade h=trade s=0 k=none gs=3"))
        assertEquals("entity", s.target)
        assertTrue(s.interactable)
        assertEquals("sword", s.mainHand)
        assertEquals("shield", s.offHand)
        assertEquals("survival", s.gameMode)
        assertEquals("trade", s.useIcon)
        assertEquals("trade", s.hint)
        assertFalse(s.screenOpen)
        assertEquals(3, s.guiScale)
    }

    @Test fun parsesAContainerScreen() {
        val s = assertNotNull(TouchState.parse("v=1 g=none k=container gs=2 p=100,40,176,166 tf=0 xs=1 s=1 h=-"))
        assertEquals(listOf(100, 40, 176, 166), s.panel)
        assertTrue(s.sideSearch)
        assertTrue(s.screenOpen)
        assertNull(s.hint)
    }

    @Test fun refusesOtherVersionsAndIgnoresUnknownKeys() {
        assertNull(TouchState.parse("v=2 t=block"))
        assertNull(TouchState.parse("t=block"))
        assertEquals("block", TouchState.parse("v=1 t=block zz=9 junk")?.target)
        assertNull(TouchState.parse("v=1 p=1,2,0,4")?.panel, "an empty panel is no panel")
    }
}

class TouchLayoutTest {
    private val w = 2400f
    private val h = 1080f
    private val d = 3f

    @Test fun defaultsSitOnScreenWithoutOverlapping() {
        val layout = TouchLayout()
        val frames = TouchControl.entries.associateWith { layout.frame(it, w, h, d) }
        frames.values.forEach { b -> assertTrue(b.left >= 0 && b.top >= 0 && b.right <= w && b.bottom <= h, "$b on screen") }
        val list = frames.entries.toList()
        for (i in list.indices) for (j in i + 1 until list.size) {
            val (a, b) = list[i].value to list[j].value
            val overlap = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
            assertFalse(overlap, "${list[i].key} overlaps ${list[j].key}")
        }
    }

    @Test fun movesAndResizesStayOnScreenAndSurviveEncoding() {
        val layout = TouchLayout()
        layout.move(TouchControl.JUMP, w + 500, -50f, w, h, d)
        val jump = layout.frame(TouchControl.JUMP, w, h, d)
        assertEquals(w, jump.right, 0.01f)
        assertEquals(0f, jump.top, 0.01f)
        layout.setScale(TouchControl.JUMP, 5f, w, h, d)
        assertEquals(TouchLayout.MAX_SCALE, layout.scale(TouchControl.JUMP))
        assertTrue(layout.frame(TouchControl.JUMP, w, h, d).right <= w + 0.01f, "a bigger control near the edge stays on screen")
        layout.setOpacity(TouchControl.USE, 0f, w, h, d)
        assertEquals(TouchLayout.MIN_OPACITY, layout.opacity(TouchControl.USE))
        layout.fadeWhenIdle = false
        layout.hidden = true

        val back = TouchLayout.decode(layout.encode())
        assertEquals(layout.placements, back.placements)
        assertFalse(back.fadeWhenIdle)
        assertTrue(back.hidden)
        assertTrue(back.actionButtons)
    }

    @Test fun resetKeepsOptions() {
        val layout = TouchLayout.decode("jump=0.5,0.5,1.2,0.8|fade=0|buttons=0")
        assertEquals(1, layout.placements.size)
        layout.reset()
        assertTrue(layout.placements.isEmpty())
        assertFalse(layout.fadeWhenIdle)
        assertFalse(layout.actionButtons)
    }

    @Test fun brokenOrUnknownEntriesAreSkipped() {
        val layout = TouchLayout.decode("rocket=0.1,0.1,1,1;jump=x;stick=0.2,0.8,9,0")
        assertEquals(setOf(TouchControl.STICK), layout.placements.keys)
        assertEquals(TouchLayout.MAX_SCALE, layout.scale(TouchControl.STICK))
        assertEquals(TouchLayout.MIN_OPACITY, layout.opacity(TouchControl.STICK))
        assertTrue(TouchLayout.decode("").placements.isEmpty())
    }

    @Test fun hotbarFollowsMinecraftsGuiScale() {
        assertEquals(4, TouchLayout.autoGuiScale(2400f, 1080f))
        assertEquals(2, TouchLayout.autoGuiScale(854f, 480f))
        val bar = TouchLayout.hotbar(w, h, 3)
        assertEquals(1200f - 273f, bar.left)
        assertEquals(h - 66f, bar.top)
        assertEquals(0, bar.slot(bar.left + 3 * 3, h - 10))
        assertEquals(8, bar.slot(bar.right - 3, h - 10))
        assertEquals(4, bar.slot(1200f, h - 10))
        assertNull(bar.slot(1200f, bar.top - 1))
    }
}

class TouchControlsTest {
    @Test fun stickPressesWasdAndSprintsPastTheRing() {
        val r = 100f
        assertEquals(emptySet(), TouchOverlay.stickKeysFor(5f, 5f, r), "dead zone")
        assertEquals(setOf(GlfwKeys.W), TouchOverlay.stickKeysFor(0f, -50f, r))
        assertEquals(setOf(GlfwKeys.S, GlfwKeys.D), TouchOverlay.stickKeysFor(40f, 40f, r))
        assertEquals(setOf(GlfwKeys.A), TouchOverlay.stickKeysFor(-50f, 5f, r))
        assertEquals(setOf(GlfwKeys.W, GlfwKeys.LEFT_CONTROL), TouchOverlay.stickKeysFor(0f, -120f, r))
        assertFalse(GlfwKeys.LEFT_CONTROL in TouchOverlay.stickKeysFor(0f, 120f, r), "no sprint backwards")
    }

    @Test fun sneakHoldsAndADoubleTapLocks() {
        val s = SneakToggle()
        assertTrue(s.down(0))
        assertFalse(s.up(1000), "a long hold lets go")
        assertTrue(s.down(2000))
        assertFalse(s.up(2100))
        assertTrue(s.down(2250))
        assertTrue(s.up(2320), "second quick tap locks")
        assertTrue(s.locked)
        assertFalse(s.down(5000), "next tap unlocks")
        assertFalse(s.up(5050))
        assertFalse(s.locked)
    }

    @Test fun closeSitsAboveThePanelClearOfSideLists() {
        val (close, kb) = TouchOverlay.screenButtons(Area(600f, 300f, 1128f, 800f), 1080f, 96f, 18f, 24f)
        assertEquals(1128f, close.right, "right edges align: never over JEI's list beside the panel")
        assertEquals(300f - 18f, close.bottom)
        assertEquals(close.left - 18f, kb.right)
    }

    @Test fun closeGoesLeftOfATallPanelThenToTheCorner() {
        val (close, kb) = TouchOverlay.screenButtons(Area(600f, 20f, 1128f, 1060f), 1080f, 96f, 18f, 24f)
        assertEquals(600f - 18f, close.right)
        assertEquals(close.bottom + 18f, kb.top)
        val (corner, _) = TouchOverlay.screenButtons(null, 1080f, 96f, 18f, 24f)
        assertEquals(Box(24f, 24f, 96f), corner)
    }
}

class PadStateTest {
    @Test fun restsWithTriggersAtMinusOne() {
        val p = PadState()
        assertContentEquals(floatArrayOf(0f, 0f, 0f, 0f, -1f, -1f), p.axes)
        assertEquals(0, p.hat)
    }

    @Test fun buttonsFollowGlfwGamepadOrder() {
        val p = PadState()
        assertTrue(p.key(KeyEvent.KEYCODE_BUTTON_A, true))
        assertTrue(p.key(KeyEvent.KEYCODE_BUTTON_START, true))
        assertTrue(p.key(KeyEvent.KEYCODE_BUTTON_THUMBR, true))
        assertFalse(p.key(KeyEvent.KEYCODE_VOLUME_UP, true), "not a pad button")
        assertEquals(1, p.buttons[0])
        assertEquals(1, p.buttons[7])
        assertEquals(1, p.buttons[10])
        p.key(KeyEvent.KEYCODE_BUTTON_A, false)
        assertEquals(0, p.buttons[0])
    }

    @Test fun dpadFromKeysOrHatAxesIsHatAndButtons() {
        val p = PadState()
        p.key(KeyEvent.KEYCODE_DPAD_UP, true)
        assertEquals(PadState.UP, p.hat)
        assertEquals(1, p.buttons[11])
        p.motion(0f, 0f, 0f, 0f, 0f, 0f, hatX = 1f, hatY = 0f)
        assertEquals(PadState.UP or PadState.RIGHT, p.hat)
        assertEquals(1, p.buttons[12])
        p.key(KeyEvent.KEYCODE_DPAD_UP, false)
        p.motion(0f, 0f, 0f, 0f, 0f, 0f, hatX = 0f, hatY = 1f)
        assertEquals(PadState.DOWN, p.hat)
        assertEquals(listOf<Byte>(0, 0, 1, 0), p.buttons.slice(11..14))
    }

    @Test fun sticksAndTriggersMapToGlfwAxes() {
        val p = PadState()
        p.motion(0.5f, -1f, 0.25f, 1f, 1f, 0.5f, 0f, 0f)
        assertContentEquals(floatArrayOf(0.5f, -1f, 0.25f, 1f, 1f, 0f), p.axes)
        p.motion(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        p.key(KeyEvent.KEYCODE_BUTTON_R2, true)
        assertEquals(1f, p.axes[5], "a digital trigger reads as fully in")
        p.reset()
        assertEquals(-1f, p.axes[5])
    }
}

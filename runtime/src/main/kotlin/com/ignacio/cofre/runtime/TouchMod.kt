package com.ignacio.cofre.runtime

import android.content.Context
import java.io.File
import java.io.FileNotFoundException
import java.util.zip.ZipFile

/**
 * Cofre Touch (`tools/cofre-touch`, built by `scripts/cofre-touch.sh`): a NeoForge 26.2 client mod that turns the
 * overlay's raw gestures into attack, use, break, eat or interact by Bedrock's rules, which only the game can apply.
 * The APK carries the jar as `assets/runtime/cofre-touch.jar`; each NeoForge launch copies it into the instance's
 * mods folder. Without it (vanilla, or the player turned it off) a world tap stays a right click and a hold a left one.
 */
object TouchMod {
    const val FILE = "cofre-touch.jar"
    const val MOD_ID = "cofre_touch"
    private const val ASSET = "runtime/$FILE"

    /**
     * Installs or refreshes the bundled jar in [modsDir] (a NeoForge 26.2 instance's `mods`). Returns whether the game
     * will load Cofre Touch. A copy the player turned off (`cofre-touch.jar.disabled`) stays off, and another jar
     * with the same mod ID wins over ours.
     */
    fun ensureInstalled(context: Context, modsDir: File): Boolean {
        val bundled = try {
            context.assets.open(ASSET).use { it.readBytes() }
        } catch (_: FileNotFoundException) {
            null // a debug build without scripts/cofre-touch.sh
        }
        return install(bundled, modsDir)
    }

    internal fun install(bundled: ByteArray?, modsDir: File): Boolean {
        val target = File(modsDir, FILE)
        if (File(modsDir, "$FILE.disabled").exists()) return false
        if (otherCopy(modsDir)) {
            // Two jars with one mod ID stop NeoForge from starting: the player's copy wins, ours goes.
            target.delete()
            return true
        }
        if (bundled == null) return target.isFile
        if (target.isFile && target.length() == bundled.size.toLong() && target.readBytes().contentEquals(bundled)) return true
        modsDir.mkdirs()
        val tmp = File(modsDir, "$FILE.tmp")
        tmp.writeBytes(bundled)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            return false
        }
        return true
    }

    /** Another enabled jar in [modsDir] declares [MOD_ID]. */
    private fun otherCopy(modsDir: File): Boolean =
        modsDir.listFiles { f -> f.isFile && f.name.endsWith(".jar") && f.name != FILE }.orEmpty().any(::declaresModId)

    private val MODS_TOML_ID = Regex("""modId\s*=\s*"$MOD_ID"""")
    private val FABRIC_ID = Regex(""""id"\s*:\s*"$MOD_ID"""")

    private fun declaresModId(jar: File): Boolean = try {
        ZipFile(jar).use { zip ->
            fun text(name: String) = zip.getEntry(name)?.let { e -> zip.getInputStream(e).use { it.readBytes().decodeToString() } }
            text("META-INF/neoforge.mods.toml")?.let(MODS_TOML_ID::containsMatchIn) == true ||
                text("fabric.mod.json")?.let(FABRIC_ID::containsMatchIn) == true
        }
    } catch (_: Exception) {
        false // not a zip: the game will say so, not us
    }
}

package com.ignacio.cofre.kit.compat

import com.ignacio.cofre.kit.common.FileOps
import com.ignacio.cofre.kit.common.Hashes
import com.ignacio.cofre.kit.common.Kit
import kotlinx.serialization.Serializable
import java.io.File

/**
 * The OpenGL risk per jar, cached on disk by SHA-1 so a jar is scanned once, whether the Installed tab or Play asks
 * first. Findings of another [GlUsageScanner.VERSION] are dropped. The scan reads every class and is slow on big jars:
 * call [scan] off the main thread. Each jar's SHA-1 is remembered too (by path, size and time), so reopening a folder
 * after a restart doesn't hash it again.
 */
class GlScanCache(private val file: File) {
    @Serializable private data class Saved(val scanner: Int, val risks: Map<String, GlRisk>, val hashes: Map<String, String> = emptyMap())
    private val scanning = Any()
    private var entries: MutableMap<String, GlRisk>? = null

    /** path|size|time → SHA-1, oldest first so the cap drops the stalest. */
    private val hashes = LinkedHashMap<String, String>()

    /** The cached finding for this jar, or null when it hasn't been scanned or isn't a file (a folder in `mods/`). */
    fun cached(jar: File): GlRisk? {
        if (!jar.isFile) return null
        val hash = hashOf(jar)
        return synchronized(this) { load()[hash] }
    }

    /** [cached] without hashing: null unless this exact file (path, size, time) was hashed before. Safe on a fast path. */
    fun peek(jar: File): GlRisk? {
        val hash = synchronized(this) { load(); hashes[key(jar)] } ?: return null
        return synchronized(this) { load()[hash] }
    }

    /** One scan at a time, so the same jar is never scanned twice at once. Throws when the scanner can't read the jar. */
    fun scan(jar: File): GlRisk = synchronized(scanning) {
        cached(jar)?.let { if (hashesDirty) save(); return it }
        val found = GlUsageScanner.scan(jar).risk
        val hash = hashOf(jar)
        synchronized(this) { load()[hash] = found }
        save()
        found
    }

    /**
     * Scans every jar in [jars] not scanned yet and saves the cache once at the end, not after each jar. [onFound]
     * hears each finding as it lands (cached ones included); a jar the scanner can't read is left out.
     */
    fun scanAll(jars: List<File>, onFound: (File, GlRisk) -> Unit = { _, _ -> }): Map<File, GlRisk> = synchronized(scanning) {
        val found = linkedMapOf<File, GlRisk>()
        var dirty = false
        try {
            for (jar in jars) {
                if (Thread.currentThread().isInterrupted) break
                val cached = runCatching { cached(jar) }.getOrNull()
                val risk = cached ?: runCatching { GlUsageScanner.scan(jar).risk }.getOrNull() ?: continue
                if (cached == null) {
                    val hash = hashOf(jar)
                    synchronized(this) { load()[hash] = risk }
                    dirty = true
                }
                found[jar] = risk
                onFound(jar, risk)
            }
        } finally {
            if (dirty || hashesDirty) save()
        }
        found
    }

    @Volatile private var hashesDirty = false

    private fun save() = synchronized(this) {
        file.parentFile?.mkdirs()
        while (hashes.size > MAX_HASHES) hashes.remove(hashes.keys.first())
        FileOps.atomic(file, Kit.json.encodeToString(Saved(GlUsageScanner.VERSION, load().toMap(), hashes.toMap())).toByteArray())
        hashesDirty = false
    }

    private fun load(): MutableMap<String, GlRisk> = entries ?: run {
        val saved = runCatching { Kit.json.decodeFromString<Saved>(file.readText()) }.getOrNull()
        saved?.hashes?.let(hashes::putAll)
        saved?.takeIf { it.scanner == GlUsageScanner.VERSION }?.risks.orEmpty().toMutableMap().also { entries = it }
    }

    private fun key(jar: File): String = "${jar.path}|${jar.length()}|${jar.lastModified()}"

    private fun hashOf(jar: File): String {
        val key = key(jar)
        synchronized(this) { load(); hashes[key] }?.let { return it }
        val hash = Hashes.sha1(jar)
        synchronized(this) { hashes[key] = hash; hashesDirty = true }
        return hash
    }

    private companion object {
        const val MAX_HASHES = 4096
    }
}

package com.ignacio.cofre.kit.logs

import com.ignacio.cofre.kit.common.Zip
import java.io.File
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AgentTextAuditProbe {
    @TempDir lateinit var root: File

    private fun write(path: String, body: String, time: Long = 0) =
        File(root, path).apply {
            parentFile.mkdirs()
            writeText(body)
            if (time > 0) assertTrue(setLastModified(time))
        }

    private fun crash(index: Int, body: String) =
        write("game/crash-reports/$index.txt", body, 1000L * index)

    private fun bundle(context: ReportContext = ReportContext()): Map<String, String> {
        val store = LogStore(File(root, "game"), File(root, "launcher.log"))
        val zip = ReportBundle(store, context).make(File(root, "report.zip"))
        return Zip.entries(zip).filterNot { it.directory }.associate { entry ->
            entry.path to Zip.read(zip, entry.path).decodeToString()
        }
    }

    private fun namesAbsent(files: Map<String, String>, vararg names: String) {
        for ((path, text) in files) {
            for (name in names) assertFalse(name in text, "$path retained a name")
        }
    }

    @Test fun p1() {
        write("launcher.log", "Launching --username LogProbeA")
        write("game/logs/latest.log", "Setting user: LogProbeB")
        crash(1, "<LogProbeA> LogProbeB left ProbeLogProbeAX alone")
        crash(2, "A second report")
        val files = bundle(ReportContext(clue = "LogProbeA and LogProbeB disconnected"))
        namesAbsent(files.mapValues { (_, text) -> text.replace("ProbeLogProbeAX", "") },
            "LogProbeA", "LogProbeB")
        assertTrue(files.values.any { "ProbeLogProbeAX" in it })
        assertTrue(files.values.any { "<redacted-player>" in it })
    }

    @Test fun p2() {
        write("game/logs/latest.log", "LocalProbe8 saw RemoteProbe7 and ServerProbe6")
        crash(1, "All players: [LocalPlayer['LocalProbe8'/12], RemotePlayer['RemoteProbe7'/13], ServerPlayer['ServerProbe6'/14]]")
        for (i in 2..49) crash(i, "Diagnostic frame")
        crash(50, "ServerProbe6 called LocalProbe8")
        namesAbsent(bundle(), "LocalProbe8", "RemoteProbe7", "ServerProbe6")
    }

    @Test fun p3() {
        crash(1, "Entity Type: minecraft:player (player)\r\n\tEntity ID: 8\r\n\tEntity Name: EntityProbe8")
        crash(2, "Entity Type: minecraft:zombie (mob)\n\tEntity ID: 9\n\tEntity Name: KeepThisMob")
        val context = ReportContext(instance = ReportInstance(mods = mapOf("EntityProbe8" to "EntityProbe8")))
        val files = bundle(context)
        namesAbsent(files, "EntityProbe8")
        assertTrue("KeepThisMob" in files.values.joinToString("\n"))
        assertTrue("<redacted-player>" in files.getValue("report.json"))
    }

    @Test fun p4() {
        val raw = "access_token=ProbeSecret\nSetting user: SourceProbe6\nuseful detail"
        val log = write("game/logs/latest.log", raw)
        crash(1, "Excluded report")
        for (i in 2..51) crash(i, "SourceProbe6 carried a box")
        val files = bundle()
        assertEquals(50, files.keys.count { it.startsWith("crash-reports/") })
        namesAbsent(files, "ProbeSecret", "SourceProbe6", "Excluded report")
        assertTrue("useful detail" in files.getValue("logs.txt"))
        assertEquals(raw, log.readText())
    }
}

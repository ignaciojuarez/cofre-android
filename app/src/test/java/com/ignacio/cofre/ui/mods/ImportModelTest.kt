package com.ignacio.cofre.ui.mods

import com.ignacio.cofre.kit.curseforge.CurseForge
import com.ignacio.cofre.kit.instances.InstanceStore
import com.ignacio.cofre.kit.modfolders.ModFolderStore
import com.ignacio.cofre.kit.modpacks.PackFile
import com.ignacio.cofre.kit.modrinth.Modrinth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Import pack on real archives: what's inside, the typed rejection, and a staged install into a new instance. */
class ImportModelTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun tearDown() = scope.cancel()

    private fun pack(name: String, game: String, loader: String) = File(temp.root, name).also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("modrinth.index.json"))
            zip.write(
                """{"formatVersion":1,"game":"minecraft","versionId":"1","name":"Handheld","files":[],
                   "dependencies":{"minecraft":"$game","$loader":"26.2.0.93"}}""".toByteArray(),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("overrides/config/sodium-options.json"))
            zip.write("{}".toByteArray())
            zip.closeEntry()
        }
    }

    private fun model(store: InstanceStore) =
        ImportModel(scope, store, ModFolderStore(File(temp.root, "mod-folders")), Modrinth(), { null }, File(temp.root, "cache"), Dispatchers.IO)

    private suspend fun ImportModel.settle(check: (ImportPhase) -> Boolean) = withTimeout(5_000) { phase.first(check) }

    @Test fun aFabricPackIsRejectedWithTheReason() = runBlocking {
        val import = model(InstanceStore(temp.newFolder("instances")))
        val archive = pack("fabric.mrpack", "1.21.1", "fabric-loader")
        import.open(archive.name) { archive }
        val ready = assertIs<ImportPhase.Ready>(import.settle { it is ImportPhase.Ready || it is ImportPhase.Failed })
        assertNull(ready.plan)
        assertEquals("It's for Minecraft 1.21.1. Cofre runs 26.2 only.", ready.rejected)
    }

    @Test fun aNeoForgePackBecomesANewInstance() = runBlocking {
        val store = InstanceStore(temp.newFolder("instances"))
        val import = model(store)
        val archive = pack("handheld.mrpack", "26.2", "neoforge")
        import.open(archive.name) { archive }
        val ready = assertIs<ImportPhase.Ready>(import.settle { it is ImportPhase.Ready || it is ImportPhase.Failed })
        assertNotNull(ready.plan)
        assertEquals(1, ready.pack.overrides.size)
        import.install()
        val done = assertIs<ImportPhase.Done>(import.settle { it is ImportPhase.Done || it is ImportPhase.Failed })
        assertEquals("Handheld", done.instance.name)
        assertEquals("26.2.0.93", done.instance.loaderVersion)
        val dir = store.directory(done.instance)
        assertTrue(File(dir, "config/sodium-options.json").isFile)
        assertEquals("Handheld mods", ModFolderStore(File(temp.root, "mod-folders")).get(assertNotNull(done.instance.modFolder)).name, "the pack gets its own mod folder")
        assertTrue(java.nio.file.Files.isSymbolicLink(File(dir, "mods").toPath()))
        assertEquals(listOf(done.instance.id), store.list().map { it.id }, "no stage left behind")
        assertFalse(archive.exists(), "the picked copy is deleted once installed")
    }

    @Test fun pastedLinksKeepTheVersionAndOnlyTrustModrinth() {
        assertEquals(ImportModel.PackLink.Modrinth("fabulously", null), ImportModel.parseLink("modrinth.com/modpack/fabulously"))
        assertEquals(ImportModel.PackLink.Modrinth("fabulously", "AbC123"), ImportModel.parseLink("https://modrinth.com/modpack/fabulously/version/AbC123"))
        assertEquals(ImportModel.PackLink.Direct("https://cdn.example/p.mrpack"), ImportModel.parseLink("https://cdn.example/p.mrpack"))
        for (bad in listOf("https://evilmodrinth.com/modpack/x", "https://modrinth.com.evil.net/modpack/x", "http://modrinth.com/modpack/x", "https://modrinth.com/mod/sodium", "https://user:pw@modrinth.com/modpack/x")) {
            assertFailsWith<IllegalArgumentException>(bad) { ImportModel.parseLink(bad) }
        }
    }

    @Test fun curseForgePacksRouteFilesByClassAndOptionalFailuresOnlyWarn() = runBlocking {
        MockWebServer().use { server ->
            val jar = "jar".toByteArray(); val zip = "zip".toByteArray()
            fun sha1(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }
            fun file(mod: Int, id: Int, name: String, bytes: ByteArray) = """{"data":{"id":$id,"modId":$mod,"fileName":"$name","fileLength":${bytes.size},"downloadUrl":"${server.url("/dl/$name")}","hashes":[{"value":"${sha1(bytes)}","algo":1}]}}"""
            server.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse = when (request.url.encodedPath) {
                    "/v1/mods" -> MockResponse(body = """{"data":[{"id":1,"name":"A","classId":6},{"id":2,"name":"B","classId":12},{"id":3,"name":"C","classId":6}]}""")
                    "/v1/mods/1/files/10" -> MockResponse(body = file(1, 10, "a.jar", jar))
                    "/v1/mods/2/files/20" -> MockResponse(body = file(2, 20, "b.zip", zip))
                    "/dl/a.jar" -> MockResponse.Builder().body(okio.Buffer().write(jar)).build()
                    "/dl/b.zip" -> MockResponse.Builder().body(okio.Buffer().write(zip)).build()
                    else -> MockResponse(code = 404)
                }
            }
            server.start()
            val archive = File(temp.root, "cf.zip").also { f ->
                ZipOutputStream(f.outputStream()).use { z ->
                    z.putNextEntry(ZipEntry("manifest.json"))
                    z.write("""{"name":"CF","minecraft":{"version":"26.2","modLoaders":[{"id":"neoforge-26.2.0.93","primary":true}]},"files":[{"projectID":1,"fileID":10},{"projectID":2,"fileID":20},{"projectID":3,"fileID":30,"required":false}]}""".toByteArray())
                    z.closeEntry()
                }
            }
            val store = InstanceStore(temp.newFolder("instances"))
            val import = ImportModel(scope, store, ModFolderStore(File(temp.root, "mod-folders")), Modrinth(), { CurseForge("key", baseUrl = server.url("/v1/")) }, File(temp.root, "cache"), Dispatchers.IO)
            import.open(archive.name) { archive }
            assertIs<ImportPhase.Ready>(import.settle { it is ImportPhase.Ready || it is ImportPhase.Failed })
            import.install()
            val done = assertIs<ImportPhase.Done>(import.settle { it is ImportPhase.Done || it is ImportPhase.Failed })
            assertEquals(1, done.warnings.size, "the optional file is left out, not the pack")
            val dir = store.directory(done.instance)
            assertTrue(File(dir, "mods/a.jar").isFile, "a mod goes to mods/")
            assertTrue(File(dir, "resourcepacks/b.zip").isFile, "a resource pack goes to resourcepacks/, not mods/")
            assertFalse(File(dir, "mods/b.zip").exists())
        }
    }

    @Test fun aFailedRequiredCurseForgeFileRollsTheWholePackBack() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse = when (request.url.encodedPath) {
                    "/v1/mods" -> MockResponse(body = """{"data":[{"id":1,"name":"A","classId":6}]}""")
                    else -> MockResponse(code = 404)
                }
            }
            server.start()
            val archive = File(temp.root, "cf.zip").also { f ->
                ZipOutputStream(f.outputStream()).use { z ->
                    z.putNextEntry(ZipEntry("manifest.json"))
                    z.write("""{"name":"CF","minecraft":{"version":"26.2","modLoaders":[{"id":"neoforge-26.2.0.93","primary":true}]},"files":[{"projectID":1,"fileID":10}]}""".toByteArray())
                    z.closeEntry()
                }
            }
            val root = temp.newFolder("instances")
            val import = ImportModel(scope, InstanceStore(root), ModFolderStore(File(temp.root, "mod-folders")), Modrinth(), { CurseForge("key", baseUrl = server.url("/v1/")) }, File(temp.root, "cache"), Dispatchers.IO)
            import.open(archive.name) { archive }
            assertIs<ImportPhase.Ready>(import.settle { it is ImportPhase.Ready || it is ImportPhase.Failed })
            import.install()
            assertIs<ImportPhase.Failed>(import.settle { it is ImportPhase.Done || it is ImportPhase.Failed })
            assertTrue(root.listFiles().orEmpty().isEmpty(), "no stage or half instance left")
        }
    }

    @Test fun curseForgeFilesGetAPlainNameAndTheirSha1() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            fun file(name: String) = """{"data":{"id":34,"modId":12,"fileName":"$name","fileLength":3,"downloadUrl":"https://edge.forgecdn.net/x.jar","hashes":[{"value":"${"a".repeat(32)}","algo":2},{"value":"${"b".repeat(40)}","algo":1}]}}"""
            server.enqueue(MockResponse(body = file("../evil.jar")))
            server.enqueue(MockResponse(body = file("sodium.jar")))
            val import = ImportModel(scope, InstanceStore(temp.newFolder("instances")), ModFolderStore(File(temp.root, "mod-folders")), Modrinth(), { CurseForge("key", baseUrl = server.url("/")) }, File(temp.root, "cache"), Dispatchers.IO)
            val stage = temp.newFolder("stage")
            val pack = PackFile("mods/curseforge-12-34.jar", projectID = 12, fileID = 34)
            assertFailsWith<IllegalArgumentException> { import.download(pack, stage) }
            val item = import.download(pack, stage)
            assertEquals(File(stage, "mods/sodium.jar").path, item.destination)
            assertEquals("b".repeat(40), item.sha1)
        }
    }
}

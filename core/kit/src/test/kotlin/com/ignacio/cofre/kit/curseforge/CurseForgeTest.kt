package com.ignacio.cofre.kit.curseforge

import com.ignacio.cofre.kit.common.ContentKind
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import kotlin.test.*

class CurseForgeTest {
    @Test fun searchUsesCallerKeyAndNeoForgeFilters() = runBlocking {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse(body = """{"data":[{"id":1,"name":"Test"}]}"""))
            val cf = CurseForge("runtime-only", baseUrl = server.url("/v1/"))
            assertEquals("Test", cf.search("test", "26.2").single().name)
            val request = server.takeRequest()
            assertEquals("runtime-only", request.headers["x-api-key"])
            assertEquals("6", request.url.queryParameter("modLoaderType"))
            assertEquals("26.2", request.url.queryParameter("gameVersion"))
        }
    }
    @Test fun eachKindSearchesItsClassAndOnlyModsAndPacksTakeTheLoader() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val cf = CurseForge("key", baseUrl = server.url("/v1/"))
            val expected = listOf(ContentKind.Mods to ("6" to "6"), ContentKind.ResourcePacks to ("12" to null), ContentKind.Shaders to ("6552" to null), ContentKind.DataPacks to ("6945" to null), ContentKind.Modpacks to ("4471" to "6"))
            for ((kind, want) in expected) {
                val (classId, loader) = want
                server.enqueue(MockResponse(body = """{"data":[{"id":1,"name":"P","classId":$classId}]}"""))
                assertEquals(kind, cf.search("x", "26.2", kind = kind).single().kind)
                val search = server.takeRequest().url
                assertEquals(classId, search.queryParameter("classId"), "$kind class")
                assertEquals(loader, search.queryParameter("modLoaderType"), "$kind loader on search")
                server.enqueue(MockResponse(body = """{"data":[]}"""))
                cf.files(1, "26.2", kind = kind)
                assertEquals(loader, server.takeRequest().url.queryParameter("modLoaderType"), "$kind loader on files")
            }
        }
    }
    @Test fun bulkModsPostsTheIdsAndKeepsEachClass() = runBlocking {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse(body = """{"data":[{"id":1,"name":"A","classId":6},{"id":2,"name":"B","classId":12}]}"""))
            val mods = CurseForge("key", baseUrl = server.url("/v1/")).mods(listOf(1, 2, 1))
            val request = server.takeRequest()
            assertEquals("POST", request.method); assertEquals("""{"modIds":[1,2]}""", request.body!!.utf8().filterNot(Char::isWhitespace))
            assertEquals(listOf(ContentKind.Mods, ContentKind.ResourcePacks), mods.map { it.kind })
        }
    }
    @Test fun disabledDownloadsCarryWebsite() {
        assertEquals(CurseForge.Download.Disabled("https://curseforge.com/a"), CurseForge("key").download(CurseForge.File(2, 1, fileName = "a.jar"), "https://curseforge.com/a"))
    }
    @Test fun modFilesDescriptionAndChangelog() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            listOf("""{"data":{"id":1,"name":"A","links":{"websiteUrl":"https://curseforge.com/a"}}}""", """{"data":[{"id":2,"modId":1,"fileName":"a.jar","downloadUrl":"https://cdn/a.jar"}]}""", """{"data":"<p>About</p>"}""", """{"data":"<p>Fixed</p>"}""").forEach { server.enqueue(MockResponse(body = it)) }
            val cf = CurseForge("key", baseUrl = server.url("/"))
            assertEquals(1, cf.mod(1).id)
            assertIs<CurseForge.Download.Available>(cf.download(cf.files(1).single(), "https://curseforge.com/a"))
            assertEquals("<p>About</p>", cf.description(1)); assertEquals("<p>Fixed</p>", cf.changelog(1, 2))
        }
    }
    @Test fun emptyKeyFailsBeforeNetwork() = runBlocking {
        assertFailsWith<IllegalArgumentException> { CurseForge("").mod(1) }
    }
}

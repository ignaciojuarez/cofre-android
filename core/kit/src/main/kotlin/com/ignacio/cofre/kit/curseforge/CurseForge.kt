package com.ignacio.cofre.kit.curseforge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.ignacio.cofre.kit.common.ContentKind
import com.ignacio.cofre.kit.common.Kit
import com.ignacio.cofre.kit.common.HttpFailure
import com.ignacio.cofre.kit.common.await
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** The caller supplies its own API key at runtime. It is never persisted. */
class CurseForge(
    private val apiKey: String,
    private val http: OkHttpClient = Kit.http,
    private val baseUrl: HttpUrl = "https://api.curseforge.com/v1/".toHttpUrl(),
) {
    @Serializable data class Links(val websiteUrl: String = "", val wikiUrl: String? = null, val issuesUrl: String? = null, val sourceUrl: String? = null)
    @Serializable data class Image(val id: Int = 0, val url: String, val thumbnailUrl: String? = null, val title: String? = null, val description: String? = null)
    @Serializable data class Author(val name: String = "")
    @Serializable data class Mod(
        val id: Int, val name: String, val slug: String = "", val summary: String = "", val links: Links = Links(), val logo: Image? = null,
        val screenshots: List<Image> = emptyList(), val classId: Int? = null, val authors: List<Author> = emptyList(), val dateModified: String? = null,
        /** CurseForge sends a JSON number that may carry a fraction. */
        val downloadCount: Double? = null,
    ) {
        val downloads: Long? get() = downloadCount?.toLong()
        /** What this project is, from its class; null for classes Cofre doesn't browse. */
        val kind: ContentKind? get() = classId?.let(::kindOf)
    }
    @Serializable data class Hash(val value: String, val algo: Int)
    @Serializable data class Dependency(val modId: Int, val relationType: Int)
    @Serializable data class File(
        val id: Int, val modId: Int, val displayName: String = "", val fileName: String,
        val releaseType: Int = 1, val fileLength: Long = 0, val downloadUrl: String? = null,
        val hashes: List<Hash> = emptyList(), val gameVersions: List<String> = emptyList(),
        val dependencies: List<Dependency> = emptyList(), val fileDate: String? = null,
    )
    sealed interface Download {
        data class Available(val url: String) : Download
        data class Disabled(val websiteUrl: String) : Download
    }
    @Serializable private data class Envelope<T>(val data: T)
    @Serializable private data class ModsRequest(val modIds: List<Int>)

    /**
     * Projects of [kind] (its CurseForge `classId`). [neoForge] adds the NeoForge loader filter, which only mods and
     * modpacks carry: resource packs, shaders and data packs have no loader on CurseForge and would come back empty.
     */
    suspend fun search(query: String, gameVersion: String? = null, neoForge: Boolean = true, index: Int = 0, pageSize: Int = 50, kind: ContentKind = ContentKind.Mods): List<Mod> {
        require(index >= 0 && pageSize in 1..50)
        val url = endpoint("mods", "search").newBuilder().addQueryParameter("gameId", "432").addQueryParameter("classId", classId(kind).toString())
            .addQueryParameter("searchFilter", query).addQueryParameter("index", index.toString()).addQueryParameter("pageSize", pageSize.toString())
        if (gameVersion != null) url.addQueryParameter("gameVersion", gameVersion)
        if (neoForge && loaderScoped(kind)) url.addQueryParameter("modLoaderType", NEOFORGE.toString())
        return Kit.json.decodeFromString<Envelope<List<Mod>>>(get(url.build())).data
    }
    suspend fun mod(id: Int): Mod = Kit.json.decodeFromString<Envelope<Mod>>(get(endpoint("mods", id.toString()))).data
    /** Many projects in one request (`POST /mods`): a pack's whole manifest, to route each file by its class. */
    suspend fun mods(ids: List<Int>): List<Mod> {
        if (ids.isEmpty()) return emptyList()
        return ids.distinct().chunked(500).flatMap { chunk -> Kit.json.decodeFromString<Envelope<List<Mod>>>(get(endpoint("mods"), Kit.json.encodeToString(ModsRequest(chunk)))).data }
    }
    /** A project's files, 50 a page; the loader filter applies to mods and modpacks only (see [search]). */
    suspend fun files(modId: Int, gameVersion: String? = null, neoForge: Boolean = true, index: Int = 0, kind: ContentKind = ContentKind.Mods): List<File> {
        val url = endpoint("mods", "$modId", "files").newBuilder().addQueryParameter("index", "$index").addQueryParameter("pageSize", "50")
        if (gameVersion != null) url.addQueryParameter("gameVersion", gameVersion)
        if (neoForge && loaderScoped(kind)) url.addQueryParameter("modLoaderType", NEOFORGE.toString())
        return Kit.json.decodeFromString<Envelope<List<File>>>(get(url.build())).data
    }
    suspend fun file(modId: Int, fileId: Int): File = Kit.json.decodeFromString<Envelope<File>>(get(endpoint("mods", "$modId", "files", "$fileId"))).data
    suspend fun description(modId: Int): String = Kit.json.decodeFromString<Envelope<String>>(get(endpoint("mods", "$modId", "description"))).data
    suspend fun changelog(modId: Int, fileId: Int): String = Kit.json.decodeFromString<Envelope<String>>(get(endpoint("mods", "$modId", "files", "$fileId", "changelog"))).data
    fun download(file: File, websiteUrl: String): Download = file.downloadUrl?.takeIf { it.isNotBlank() }?.let { Download.Available(it) } ?: Download.Disabled(websiteUrl)
    companion object {
        /** CurseForge's `ModLoaderType.NeoForge`. */
        const val NEOFORGE = 6
        /** Minecraft's project classes on CurseForge. */
        fun classId(kind: ContentKind): Int = when (kind) {
            ContentKind.Mods -> 6
            ContentKind.ResourcePacks -> 12
            ContentKind.Shaders -> 6552
            ContentKind.DataPacks -> 6945
            ContentKind.Modpacks -> 4471
        }
        fun kindOf(classId: Int): ContentKind? = ContentKind.entries.firstOrNull { classId(it) == classId }
        /** Only mods and modpacks have a mod loader. */
        fun loaderScoped(kind: ContentKind): Boolean = kind == ContentKind.Mods || kind == ContentKind.Modpacks
    }
    private fun endpoint(vararg segments: String): HttpUrl = baseUrl.newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()
    private suspend fun get(url: HttpUrl, body: String? = null): String {
        require(apiKey.isNotBlank()) { "A CurseForge API key is required" }
        val request = Request.Builder().url(url).header("x-api-key", apiKey).apply { if (body != null) post(body.toRequestBody("application/json".toMediaType())) }.build()
        return withContext(Dispatchers.IO) {
            http.newCall(request).await().use {
                if (!it.isSuccessful) throw HttpFailure(it.code)
                it.body.string()
            }
        }
    }
}

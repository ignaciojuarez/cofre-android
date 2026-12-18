package com.ignacio.cofre.ui.mods

import androidx.compose.runtime.Immutable
import com.ignacio.cofre.design.Tone
import com.ignacio.cofre.kit.common.ContentKind
import com.ignacio.cofre.kit.common.Loader
import com.ignacio.cofre.kit.common.Target
import com.ignacio.cofre.kit.compat.CompatibilityIssue
import com.ignacio.cofre.kit.compat.ContentCompatibility
import com.ignacio.cofre.kit.curseforge.CurseForge
import com.ignacio.cofre.kit.mods.InstalledMod
import com.ignacio.cofre.kit.mods.ModCandidate
import com.ignacio.cofre.kit.mods.ModResolver
import com.ignacio.cofre.kit.modrinth.Modrinth
import com.ignacio.cofre.kit.modrinth.ProjectFilters
import com.ignacio.cofre.kit.pages.ProjectPage

/** A search hit from either source: what a browse row and the top of a mod page show. */
@Immutable
data class ProjectSummary(
    val id: String,
    val source: ProjectPage.Source,
    val kind: ContentKind,
    val title: String,
    val summary: String,
    val iconUrl: String? = null,
    val downloads: Long? = null,
    val slug: String? = null,
    val pageUrl: String? = null,
    val author: String? = null,
    /** ISO-8601 time of the last update. */
    val updated: String? = null,
) {
    /** "modrinth:AANobbMI" / "curseforge:238222". */
fun identity(source: ProjectPage.Source, id: String): String = "${source.name.lowercase()}:$id"

/** What the known-mods rules say about it on Vulkan + NeoForge 26.2, if anything. */
    val issue: CompatibilityIssue? get() = ContentCompatibility.issue(slug ?: id, title, kind)

    /** The detail route; a plain string so the list-detail layout can save it. */
    val route: String get() = "project:${source.name}:$id"

    /** Source-aware identity, matching [identity] of a mod index entry: the same id on two sources is two projects. */
    val identity: String get() = identity(source, id)
}

/**
 * What the browser searches: text, kind, source and filters, for the mod folder's [game] version and [loader]. Equal
 * queries never search twice.
 */
@Immutable
data class BrowseQuery(
    val text: String = "",
    val kind: ContentKind = ContentKind.Mods,
    val source: ProjectPage.Source = ProjectPage.Source.Modrinth,
    val filters: ProjectFilters = ProjectFilters(),
    val game: String = Target.GAME_VERSION,
    val loader: Loader = Target.LOADER,
) {
    /** The filters that differ from "fits this instance, by relevance". */
    val activeFilters: Int
        get() = filters.extras + (if (filters.sort != "relevance") 1 else 0) + (if (!fitsInstance) 1 else 0)

    val fitsInstance: Boolean get() = filters.followGame && filters.followLoader
}

/** Short badge text for a compatibility issue. Only known-bad rules sound certain; scan findings are graded. */
val CompatibilityIssue.badge: String
    get() = when {
        kind == ContentKind.Shaders -> "Not on Vulkan"
        severity == "likely" -> "Likely to crash"
        severity == "may" -> "May not work"
        severity == "slow" -> "Slow on Vulkan"
        reason.contains("OpenGL") -> "Needs OpenGL"
        else -> "Won't run"
    }

/** Danger for what will or likely will crash; a warning for the rest. */
val CompatibilityIssue.tone: Tone
    get() = if (severity == "may" || severity == "slow") Tone.Warn else Tone.Danger

/**
 * The two project sources behind one search and resolve surface. CurseForge works only when the user gave a key.
 * Networking stays in kit; this only maps both into [ProjectSummary] and [ModCandidate].
 */
class Catalog(private val modrinth: Modrinth, private val curseForge: CurseForge?) {
    val hasCurseForge: Boolean get() = curseForge != null

    suspend fun search(query: BrowseQuery, offset: Int, limit: Int): List<ProjectSummary> = when (query.source) {
        ProjectPage.Source.Modrinth ->
            modrinth.search(query.text, query.filters.facets(query.kind, query.game, query.loader), query.filters.sort, offset, limit).map { hit ->
                ProjectSummary(
                    hit.projectId, ProjectPage.Source.Modrinth, kindOf(hit.projectType, query.kind), hit.title, hit.description,
                    hit.iconUrl, hit.downloads, hit.slug, hit.pageUrl, hit.author, hit.dateModified,
                )
            }
        ProjectPage.Source.CurseForge -> {
            val client = requireNotNull(curseForge) { "CurseForge needs a key" }
            // The class keeps the search to the picked kind; the loader filter only applies to mods and modpacks.
            client.search(
                query.text,
                gameVersion = if (query.filters.followGame) query.game else null,
                neoForge = query.filters.followLoader && query.loader == Loader.NeoForge,
                index = offset,
                pageSize = limit.coerceAtMost(50),
                kind = query.kind,
            ).map { mod ->
                ProjectSummary(
                    "${mod.id}", ProjectPage.Source.CurseForge, mod.kind ?: query.kind, mod.name, mod.summary,
                    mod.logo?.thumbnailUrl ?: mod.logo?.url, mod.downloads, mod.slug, mod.links.websiteUrl.ifBlank { null },
                    mod.authors.firstOrNull()?.name?.ifBlank { null }, mod.dateModified,
                )
            }
        }
    }

    suspend fun page(project: ProjectSummary): ProjectPage = when (project.source) {
        ProjectPage.Source.Modrinth -> ProjectPage.load(modrinth, project.id, project.author)
        ProjectPage.Source.CurseForge -> ProjectPage.load(requireNotNull(curseForge) { "CurseForge needs a key" }, project.id.toInt(), project.kind)
    }

    suspend fun changelog(project: ProjectSummary, versionId: String): ProjectPage.Body? = when (project.source) {
        ProjectPage.Source.Modrinth -> ProjectPage.changelog(modrinth, versionId)
        ProjectPage.Source.CurseForge -> ProjectPage.changelog(requireNotNull(curseForge), project.id.toInt(), versionId.toInt())
    }

    /** Every build of a project, newest first, as install candidates; [kind] picks each version's file (a data pack's .zip). */
    suspend fun candidates(source: ProjectPage.Source, id: String, kind: ContentKind = ContentKind.Mods): List<ModCandidate> = when (source) {
        ProjectPage.Source.Modrinth -> {
            val title = modrinth.project(id).title
            modrinth.versions(id, includeChangelog = false).map { ModCandidate.from(it, title, kind) }
        }
        ProjectPage.Source.CurseForge -> {
            val client = requireNotNull(curseForge) { "CurseForge needs a key" }
            val mod = client.mod(id.toInt())
            client.files(mod.id, Target.GAME_VERSION, kind = kind).sortedByDescending { it.fileDate }.map { ModCandidate.from(it, mod) }
        }
    }

    fun resolver(project: ProjectSummary, installed: List<InstalledMod>, game: String = Target.GAME_VERSION, loader: Loader = Target.LOADER): ModResolver = ModResolver(
        installed,
        game = game,
        loader = loader,
        kind = project.kind,
        versionById = { id -> if (project.source == ProjectPage.Source.Modrinth) ModCandidate.from(modrinth.version(id)) else null },
        versions = { id -> candidates(project.source, id, project.kind) },
    )

    /**
     * Modrinth calls many data packs "mod" (they ship a mod build beside the .zip): a data pack search keeps every
     * hit a data pack, so Get puts the .zip in a world instead of a jar in `mods/`.
     */
    internal fun kindOf(type: String, fallback: ContentKind): ContentKind = if (fallback == ContentKind.DataPacks) fallback else when (type) {
        "mod" -> ContentKind.Mods
        "resourcepack" -> ContentKind.ResourcePacks
        "shader" -> ContentKind.Shaders
        "datapack" -> ContentKind.DataPacks
        "modpack" -> ContentKind.Modpacks
        else -> fallback
    }
}

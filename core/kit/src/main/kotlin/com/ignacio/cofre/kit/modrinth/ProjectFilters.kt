package com.ignacio.cofre.kit.modrinth

import com.ignacio.cofre.kit.common.ContentKind
import com.ignacio.cofre.kit.common.Loader
import com.ignacio.cofre.kit.common.Target

/**
 * Facets are AND groups containing OR values. Empty fields mean any. [clientSide] keeps projects that run on the
 * client (server-only mods do nothing in single player); [resolutions] are resource pack sizes, any of them.
 */
data class ProjectFilters(
    val followGame: Boolean = true, val followLoader: Boolean = true,
    val categories: Set<String> = emptySet(), val sort: String = "relevance",
    val clientSide: Boolean = false, val resolutions: Set<String> = emptySet(),
) {
    /** How many filters differ from the defaults (fitting the instance and sort aside). */
    val extras: Int get() = categories.size + (if (clientSide) 1 else 0) + (if (resolutions.isNotEmpty()) 1 else 0)
    fun facets(kind: ContentKind = ContentKind.Mods, game: String = Target.GAME_VERSION, loader: Loader = Target.LOADER): List<List<String>> = buildList {
        val type = when (kind) {
            ContentKind.Mods -> "mod"
            ContentKind.Shaders -> "shader"
            ContentKind.ResourcePacks -> "resourcepack"
            ContentKind.DataPacks -> "datapack"
            ContentKind.Modpacks -> "modpack"
        }
        add(listOf("project_type:$type"))
        if (followGame && game.isNotBlank()) add(listOf("versions:$game"))
        if (followLoader && kind in listOf(ContentKind.Mods, ContentKind.Modpacks) && loader !in listOf(Loader.Vanilla, Loader.Unknown)) add(listOf("categories:${loader.modrinthId}"))
        if (kind == ContentKind.Shaders && loader in listOf(Loader.Fabric, Loader.Quilt, Loader.NeoForge)) add(listOf("categories:iris"))
        categories.filter { it in categoryIds(kind) }.sorted().forEach { add(listOf("categories:$it")) }
        if (clientSide && kind in listOf(ContentKind.Mods, ContentKind.Modpacks)) add(listOf("client_side:required", "client_side:optional"))
        if (kind == ContentKind.ResourcePacks) resolutions.filter { it in RESOLUTIONS }.sorted().takeIf { it.isNotEmpty() }?.let { add(it.map { r -> "categories:$r" }) }
    }
    companion object {
        /** Modrinth's resource pack resolution categories, smallest first. */
        val RESOLUTIONS: List<String> = listOf("8x-", "16x", "32x", "48x", "64x", "128x", "256x", "512x+")
        fun categoryIds(kind: ContentKind): List<String> = when (kind) {
            ContentKind.Mods -> listOf("adventure", "decoration", "library", "magic", "optimization", "storage", "technology", "utility", "worldgen")
            ContentKind.Modpacks -> listOf("adventure", "kitchen-sink", "lightweight", "magic", "multiplayer", "optimization", "quests", "technology")
            ContentKind.Shaders -> listOf("realistic", "vanilla-like", "fantasy", "cartoon", "potato", "low", "medium", "high", "screenshot")
            ContentKind.ResourcePacks -> listOf("vanilla-like", "realistic", "simplistic", "themed", "gui", "audio", "models", "tweaks")
            ContentKind.DataPacks -> emptyList()
        }
        fun categoryLabel(id: String): String = if (id == "gui") "GUI" else id.replaceFirstChar { it.uppercase() }
    }
}

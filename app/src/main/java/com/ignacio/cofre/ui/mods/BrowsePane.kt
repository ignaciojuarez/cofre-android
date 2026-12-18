package com.ignacio.cofre.ui.mods

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ignacio.cofre.R
import com.ignacio.cofre.design.Badge
import com.ignacio.cofre.design.BlockButton
import com.ignacio.cofre.design.BlockRow
import com.ignacio.cofre.design.BlockSheet
import com.ignacio.cofre.design.ButtonRole
import com.ignacio.cofre.design.ButtonSize
import com.ignacio.cofre.design.Chip
import com.ignacio.cofre.design.ChipGroup
import com.ignacio.cofre.design.CofreBlock
import com.ignacio.cofre.design.CofreText
import com.ignacio.cofre.design.CofreTheme
import com.ignacio.cofre.design.ColumnHeader
import com.ignacio.cofre.design.EmptyState
import com.ignacio.cofre.design.Field
import com.ignacio.cofre.design.FieldKind
import com.ignacio.cofre.design.Meta
import com.ignacio.cofre.design.PixelGlyph
import com.ignacio.cofre.design.PixelIcon
import com.ignacio.cofre.design.RemoteImage
import com.ignacio.cofre.design.SectionLabel
import com.ignacio.cofre.design.SheetHeader
import com.ignacio.cofre.design.Spinner
import com.ignacio.cofre.design.ToggleRow
import com.ignacio.cofre.design.outline
import com.ignacio.cofre.design.pageScroll
import com.ignacio.cofre.kit.common.ContentKind
import com.ignacio.cofre.design.ControllerGlyph
import com.ignacio.cofre.design.Pad
import com.ignacio.cofre.design.Tone
import com.ignacio.cofre.kit.mods.VersionLabel
import com.ignacio.cofre.ui.folders.FolderIcon
import com.ignacio.cofre.ui.folders.label
import com.ignacio.cofre.kit.modrinth.ProjectFilters
import com.ignacio.cofre.kit.pages.ProjectPage
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.Locale

/** Kinds in the order the chips show them. Shaders stay listed; their rows say they can't run on Vulkan. */
private val Kinds = listOf(
    ContentKind.Mods to R.string.mods_kind_mods,
    ContentKind.ResourcePacks to R.string.mods_kind_resource,
    ContentKind.DataPacks to R.string.mods_kind_data,
    ContentKind.Modpacks to R.string.mods_kind_packs,
    ContentKind.Shaders to R.string.mods_kind_shaders,
)

private val Sorts = listOf(
    "relevance" to R.string.mods_sort_relevance,
    "downloads" to R.string.mods_sort_downloads,
    "follows" to R.string.mods_sort_follows,
    "newest" to R.string.mods_sort_newest,
    "updated" to R.string.mods_sort_updated,
)

/** M01 browse: search, kind, source, filters and an endless list of results. */
@Composable
internal fun BrowsePane(
    state: BrowseState,
    selected: String?,
    updates: Int,
    onQueryChange: ((BrowseQuery) -> BrowseQuery) -> Unit,
    onOpen: (ProjectSummary) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onFilters: () -> Unit,
    onInstalled: () -> Unit,
    onImport: () -> Unit,
    onAddKey: () -> Unit,
    modifier: Modifier = Modifier,
    searchFocus: FocusRequester = remember { FocusRequester() },
    folder: FolderInfo? = null,
    onFolder: () -> Unit = {},
    /** [ProjectSummary.identity] → what the folder has of it (both sources), for the row badges. */
    inFolder: Map<String, FolderStatus> = emptyMap(),
    /** The Retry row after a failed next page. */
    onRetryMore: () -> Unit = {},
    /** Holds the whole pane below the title, so short screens scroll the search and tabs away with the results. */
    list: LazyListState = rememberLazyListState(),
) {
    val query = state.query
    val field = rememberTextFieldState(query.text)
    val change by rememberUpdatedState(onQueryChange)
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.distinctUntilChanged().collect { text -> change { it.copy(text = text) } }
    }
    // A new search starts at the top, with the field in view.
    LaunchedEffect(query) { if (list.firstVisibleItemIndex > 0) list.scrollToItem(0) }
    val more by rememberUpdatedState(onLoadMore)
    val count by rememberUpdatedState(state.results.size)
    // Ten rows before the end, fetch the next page so scrolling doesn't stop.
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.run { totalItemsCount - (visibleItemsInfo.lastOrNull()?.index ?: 0) } }
            .distinctUntilChanged()
            .collect { left -> if (count > 0 && left <= 10) more() }
    }
    val margin = 20.dp
    Column(modifier.fillMaxSize()) {
        ColumnHeader(stringResource(R.string.mods_get_mods)) {
            BlockButton(stringResource(R.string.mods_import), onImport, size = ButtonSize.Small)
            // The folder pane is beside the list unless a project or Import replaced it; only then bring it back.
            if (folder != null && selected != null && selected != ModsRoutes.INSTALLED) {
                BlockButton(
                    if (updates > 0) stringResource(R.string.mods_folder_updates, updates) else stringResource(R.string.mods_folder),
                    onInstalled,
                    size = ButtonSize.Small,
                )
            }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().pageScroll(list),
            state = list,
            contentPadding = PaddingValues(start = margin, end = margin, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            item(key = "head") {
                Column(Modifier.padding(bottom = 1.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (folder != null) AddingTo(folder, onFolder)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Field(
                            field,
                            label = stringResource(R.string.mods_search_label, kindName(query.kind)),
                            modifier = Modifier.weight(1f).focusRequester(searchFocus),
                            kind = FieldKind.Search,
                        )
                        // Always there: picking CurseForge without a key shows "Add key" instead of hiding the source.
                        val other = if (query.source == ProjectPage.Source.Modrinth) ProjectPage.Source.CurseForge else ProjectPage.Source.Modrinth
                        BlockButton(sourceName(query.source) + " ⇄", { onQueryChange { it.copy(source = other) } }, size = ButtonSize.Small)
                        BlockButton(
                            if (query.activeFilters > 0) stringResource(R.string.mods_filters_count, query.activeFilters) else stringResource(R.string.mods_filters),
                            onFilters,
                            size = ButtonSize.Small,
                        )
                    }
                    ChipGroup(
                        selection = query.kind,
                        onSelect = { kind -> onQueryChange { it.copy(kind = kind, filters = it.filters.copy(categories = emptySet())) } },
                        options = Kinds.map { (kind, label) -> kind to stringResource(label) },
                    )
                    CofreText(filterSummary(query), CofreTheme.type.label, color = CofreTheme.colors.muted, maxLines = 1)
                }
            }
            when {
                !state.sourceReady -> item(key = "state") {
                    EmptyState(
                        stringResource(R.string.mods_needs_key),
                        stringResource(R.string.mods_needs_key_message),
                        PixelGlyph.Key,
                    ) { BlockButton(stringResource(R.string.mods_add_key), onAddKey, role = ButtonRole.Primary) }
                }
                state.error != null && state.results.isEmpty() && !state.searching -> item(key = "state") {
                    EmptyState(
                        stringResource(R.string.mods_offline, sourceName(query.source)),
                        stringResource(R.string.mods_offline_message),
                        PixelGlyph.Cross,
                    ) { BlockButton(stringResource(R.string.mods_try_again), onRetry, role = ButtonRole.Primary) }
                }
                state.results.isEmpty() && state.searching -> item(key = "state") {
                    BlockRow(stringResource(R.string.mods_searching), leading = { Spinner() })
                }
                state.results.isEmpty() -> item(key = "state") {
                    EmptyState(stringResource(R.string.mods_no_results), stringResource(R.string.mods_no_results_message), PixelGlyph.Book) {
                        if (query.activeFilters > 0) {
                            BlockButton(stringResource(R.string.mods_clear_filters), { onQueryChange { it.copy(filters = ProjectFilters()) } }, role = ButtonRole.Primary)
                        }
                    }
                }
                else -> {
                    items(state.results, key = { it.source.name + it.id }) { project ->
                        ProjectRow(project, selected = project.route == selected, onClick = { onOpen(project) }, status = inFolder[project.identity])
                    }
                    when {
                        state.loadingMore -> item(key = "more") {
                            Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { Spinner() }
                        }
                        state.moreError != null -> item(key = "more") {
                            BlockRow(
                                stringResource(R.string.mods_load_more_failed),
                                subtitle = state.moreError,
                                leading = { PixelIcon(PixelGlyph.Cross, size = 18.dp) },
                                trailing = { BlockButton(stringResource(R.string.mods_retry), onRetryMore, size = ButtonSize.Small) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One result: icon, title, summary, downloads, what the folder has of it, and a Vulkan badge when the rules know it can't run. */
@Composable
internal fun ProjectRow(
    project: ProjectSummary,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    status: FolderStatus? = null,
) {
    val issue = remember(project) { project.issue }
    BlockRow(
        project.title,
        modifier,
        selected = selected,
        onClick = onClick,
        leading = { ModIcon(project.iconUrl, 40.dp) },
        subtitleContent = {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                CofreText(project.summary, CofreTheme.type.caption, color = CofreTheme.colors.muted, maxLines = 1)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    project.downloads?.let { Meta("↓ " + count(it)) }
                    when {
                        status == null -> Unit
                        status.update != null -> Badge(stringResource(R.string.mods_update_badge, VersionLabel.clean(status.update)), tone = Tone.Accent)
                        !status.enabled -> Badge(stringResource(R.string.mods_off))
                        else -> Badge(stringResource(R.string.mods_in_folder), tone = Tone.Success)
                    }
                    issue?.let { Badge(it.badge, tone = it.tone) }
                }
            }
        },
    )
}

/** "Adding to" the folder Get installs into; A (or LT anywhere in Mods) opens the folder picker. */
@Composable
private fun AddingTo(folder: FolderInfo, onClick: () -> Unit, modifier: Modifier = Modifier) {
    BlockRow(
        folder.folder.name,
        modifier,
        onClick = onClick,
        leading = { FolderIcon(folder.folder, 36.dp) },
        subtitleContent = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                CofreText(stringResource(R.string.mods_adding_to), CofreTheme.type.label, color = CofreTheme.colors.muted, maxLines = 1)
                CofreText(
                    pluralStringResource(R.plurals.mods_folder_line, folder.mods, folder.folder.label, folder.mods, folder.usedBy.size),
                    CofreTheme.type.caption, color = CofreTheme.colors.muted, maxLines = 1,
                )
            }
        },
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                ControllerGlyph(Pad.L2)
                CofreText("▾", CofreTheme.type.label, color = CofreTheme.colors.muted)
            }
        },
    )
}

/** A project icon, kept sharp when pixel art is scaled up; ore while it loads or when there's none. */
@Composable
internal fun ModIcon(
    url: String?,
    size: Dp,
    modifier: Modifier = Modifier,
    glyph: PixelGlyph = PixelGlyph.Ore,
) {
    Box(modifier.size(size).outline()) {
        val inner = Modifier.fillMaxSize().padding(CofreBlock.outline)
        if (url == null) {
            PixelIcon(glyph, inner, size = size - CofreBlock.outline * 2)
        } else {
            RemoteImage(url, inner, ContentScale.Crop, pixelated = true) { PixelIcon(glyph, size = size - CofreBlock.outline * 2) }
        }
    }
}

/** Filters for the current kind. Changes search live (through the debounce), so there's no Apply. */
@Composable
internal fun FiltersSheet(
    query: BrowseQuery,
    onQueryChange: (BrowseQuery) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BlockSheet(onDismiss, modifier, hugsContent = true) {
        SheetHeader(stringResource(R.string.mods_filters_title, kindName(query.kind)), onDismiss)
        // Many categories don't fit a short landscape screen: the body scrolls.
        val scroll = rememberScrollState()
        FiltersContent(query, onQueryChange, onDismiss, Modifier.pageScroll(scroll).verticalScroll(scroll))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FiltersContent(
    query: BrowseQuery,
    onQueryChange: (BrowseQuery) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val filters = query.filters
    Column(modifier.padding(horizontal = 16.dp).padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ToggleRow(
            stringResource(R.string.mods_fits_instance),
            checked = query.fitsInstance,
            onCheckedChange = { on -> onQueryChange(query.copy(filters = filters.copy(followGame = on, followLoader = on))) },
            subtitle = stringResource(R.string.mods_fits_instance_detail, query.game, query.loader.displayName),
        )
        if (query.source == ProjectPage.Source.Modrinth) {
            SectionLabel(stringResource(R.string.mods_sort))
            ChipGroup(
                selection = filters.sort,
                onSelect = { sort -> onQueryChange(query.copy(filters = filters.copy(sort = sort))) },
                options = Sorts.map { (id, label) -> id to stringResource(label) },
            )
            if (query.kind == ContentKind.Mods || query.kind == ContentKind.Modpacks) {
                ToggleRow(
                    stringResource(R.string.mods_client_side),
                    checked = filters.clientSide,
                    onCheckedChange = { on -> onQueryChange(query.copy(filters = filters.copy(clientSide = on))) },
                    subtitle = stringResource(R.string.mods_client_side_detail),
                )
            }
            val categories = ProjectFilters.categoryIds(query.kind)
            if (categories.isNotEmpty()) {
                SectionLabel(stringResource(R.string.mods_categories))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    categories.forEach { id ->
                        Chip(
                            ProjectFilters.categoryLabel(id),
                            selected = id in filters.categories,
                            onSelectedChange = { on ->
                                val next = if (on) filters.categories + id else filters.categories - id
                                onQueryChange(query.copy(filters = filters.copy(categories = next)))
                            },
                        )
                    }
                }
            }
            if (query.kind == ContentKind.ResourcePacks) {
                SectionLabel(stringResource(R.string.mods_resolution))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    ProjectFilters.RESOLUTIONS.forEach { id ->
                        Chip(
                            id,
                            selected = id in filters.resolutions,
                            onSelectedChange = { on ->
                                val next = if (on) filters.resolutions + id else filters.resolutions - id
                                onQueryChange(query.copy(filters = filters.copy(resolutions = next)))
                            },
                        )
                    }
                }
            }
        }
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BlockButton(stringResource(R.string.mods_clear), { onQueryChange(query.copy(filters = ProjectFilters())) }, Modifier.weight(1f))
            BlockButton(stringResource(R.string.mods_done), onDone, Modifier.weight(1f), role = ButtonRole.Primary)
        }
    }
}

@Composable
private fun filterSummary(query: BrowseQuery): String {
    val parts = buildList {
        add(if (query.fitsInstance) stringResource(R.string.mods_from_folder, query.game, query.loader.displayName) else stringResource(R.string.mods_any_version))
        Sorts.firstOrNull { it.first == query.filters.sort }?.let { add(stringResource(it.second)) }
        query.filters.categories.sorted().forEach { add(ProjectFilters.categoryLabel(it)) }
        if (query.filters.clientSide) add(stringResource(R.string.mods_client_side))
        query.filters.resolutions.sortedBy { ProjectFilters.RESOLUTIONS.indexOf(it) }.forEach { add(it) }
    }
    return parts.joinToString(" · ")
}

@Composable
internal fun kindName(kind: ContentKind): String = stringResource(Kinds.first { it.first == kind }.second)

internal fun sourceName(source: ProjectPage.Source): String = when (source) {
    ProjectPage.Source.Modrinth -> "Modrinth"
    ProjectPage.Source.CurseForge -> "CurseForge"
}

/** 1234 → "1.2K", 3_400_000 → "3.4M". */
internal fun count(n: Long): String = when {
    n >= 1_000_000_000 -> String.format(Locale.ROOT, "%.1fB", n / 1e9)
    n >= 1_000_000 -> String.format(Locale.ROOT, "%.1fM", n / 1e6)
    n >= 1_000 -> String.format(Locale.ROOT, "%.1fK", n / 1e3)
    else -> "$n"
}.replace(".0", "")

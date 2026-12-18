package com.ignacio.cofre.ui.mods

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ignacio.cofre.R
import com.ignacio.cofre.design.Badge
import com.ignacio.cofre.design.Banner
import com.ignacio.cofre.design.BlockButton
import com.ignacio.cofre.design.BlockRow
import com.ignacio.cofre.design.ButtonRole
import com.ignacio.cofre.design.ButtonSize
import com.ignacio.cofre.design.CofreText
import com.ignacio.cofre.design.CofreTheme
import com.ignacio.cofre.design.ColumnHeader
import com.ignacio.cofre.design.ControllerAction
import com.ignacio.cofre.design.EmptyState
import com.ignacio.cofre.design.GalleryGrid
import com.ignacio.cofre.design.GalleryItem
import com.ignacio.cofre.design.ListSection
import com.ignacio.cofre.design.Meta
import com.ignacio.cofre.design.Pad
import com.ignacio.cofre.design.PaneScroll
import com.ignacio.cofre.design.PixelGlyph
import com.ignacio.cofre.design.Segmented
import com.ignacio.cofre.design.Spinner
import com.ignacio.cofre.design.Tone
import com.ignacio.cofre.design.ValueRow
import com.ignacio.cofre.design.controllerActions
import com.ignacio.cofre.design.cycle
import com.ignacio.cofre.kit.mods.VersionLabel
import com.ignacio.cofre.kit.pages.Gallery
import com.ignacio.cofre.kit.pages.ProjectPage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** M02 wired to its model: tab saved per page, changelog loaded on demand. */
@Composable
internal fun ProjectRoute(
    project: ProjectModel,
    onGet: (versionId: String?) -> Unit,
    onRemove: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onGallery: (List<GalleryItem>, Int) -> Unit,
    modifier: Modifier = Modifier,
    onTurnOn: () -> Unit = {},
) {
    val state by project.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(PageTab.About) }
    ModPage(
        state, tab,
        onTab = { tab = it },
        onAction = {
            when (state.action) {
                PageAction.Get -> onGet(null)
                PageAction.Update -> onGet(state.update?.versionId)
                PageAction.TurnOn -> onTurnOn()
                PageAction.Remove -> onRemove()
                PageAction.Unavailable -> Unit
            }
        },
        onGetVersion = onGet,
        onChangelog = project::changelog,
        onOpenUrl = onOpenUrl,
        onGallery = onGallery,
        onRetry = project::load,
        modifier = modifier,
        onTurnOn = onTurnOn,
        onSelect = project::select,
        onChannel = project::channel,
    )
}

/** M02 Mod page: header, the Get/Update/Remove action, then About · Gallery · Versions · Changelog · Links. L1/R1 switch tabs. */
@Composable
internal fun ModPage(
    state: ProjectState,
    tab: PageTab,
    onTab: (PageTab) -> Unit,
    onAction: () -> Unit,
    onGetVersion: (String) -> Unit,
    onChangelog: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onGallery: (List<GalleryItem>, Int) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onTurnOn: () -> Unit = {},
    onSelect: (String?) -> Unit = {},
    onChannel: (ChannelFilter) -> Unit = {},
) {
    val p = state.summary
    val tabs = state.tabs
    val current = if (tab in tabs) tab else PageTab.About
    val previous = stringResource(R.string.mods_tab_previous)
    val next = stringResource(R.string.mods_tab_next)
    Column(
        modifier
            .fillMaxSize()
            .controllerActions(
                ControllerAction(Pad.L1, previous) { onTab(tabs.cycle(current, -1)) },
                ControllerAction(Pad.R1, next) { onTab(tabs.cycle(current, 1)) },
            ),
    ) {
        ColumnHeader(p.title)
        PaneScroll(readable = true) {
            PageHeader(state)
            p.issue?.let { issue ->
                Banner(issue.badge + " · " + issue.reason, PixelGlyph.Ore, tone = issue.tone)
            }
            ActionButton(state, onAction)
            // Off, with an update waiting: both are one press away.
            if (state.canTurnOn && state.action != PageAction.TurnOn) BlockButton(stringResource(R.string.mods_turn_on), onTurnOn)
            Segmented(
                selection = current,
                onSelect = onTab,
                options = tabs.map { it to tabTitle(it, state) },
                small = true,
            )
            when {
                state.loading && state.page == null -> BlockRow(stringResource(R.string.mods_loading_page), leading = { Spinner() })
                state.page == null -> EmptyState(
                    stringResource(R.string.mods_offline, sourceName(p.source)),
                    state.error ?: stringResource(R.string.mods_offline_message),
                    PixelGlyph.Cross,
                    Modifier.padding(top = 20.dp),
                ) { BlockButton(stringResource(R.string.mods_try_again), onRetry, role = ButtonRole.Primary) }
                else -> when (current) {
                    PageTab.About -> AboutTab(state.page)
                    PageTab.Gallery -> GalleryTab(state.page, onGallery, onOpenUrl)
                    PageTab.Versions -> VersionsTab(state, onGetVersion, onSelect, onChannel, onChangelog)
                    PageTab.Changelog -> ChangelogTab(state, onChangelog)
                    PageTab.Links -> LinksTab(state, onOpenUrl)
                }
            }
        }
    }
}

@Composable
private fun PageHeader(state: ProjectState) {
    val p = state.summary
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        ModIcon(state.page?.iconUrl ?: p.iconUrl, 64.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CofreText(p.summary.ifEmpty { state.page?.summary.orEmpty() }, CofreTheme.type.secondary, color = CofreTheme.colors.inkSoft, maxLines = 3)
            val author = state.page?.author ?: p.author
            val updated = date(state.page?.updated ?: p.updated)
            if (author != null || updated != null) {
                CofreText(
                    listOfNotNull(author?.let { stringResource(R.string.mods_by_author, it) }, updated?.let { stringResource(R.string.mods_updated_on, it) }).joinToString(" · "),
                    CofreTheme.type.caption, color = CofreTheme.colors.muted, maxLines = 1,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Badge(sourceName(p.source))
                p.downloads?.let { Meta("↓ " + count(it)) }
                state.page?.license?.let { Meta(it) }
                state.installed?.let { Badge(stringResource(if (it.item.enabled) R.string.mods_installed_badge else R.string.mods_off), tone = Tone.Success) }
            }
        }
    }
}

@Composable
private fun ActionButton(state: ProjectState, onAction: () -> Unit) {
    when (state.action) {
        PageAction.Get -> BlockButton(
            stringResource(if (state.summary.issue != null) R.string.mods_get_anyway else R.string.mods_get),
            onAction,
            role = if (state.summary.issue != null) ButtonRole.Secondary else ButtonRole.Primary,
            icon = PixelGlyph.Chest,
        )
        PageAction.Update -> BlockButton(
            stringResource(R.string.mods_update_to, state.update?.version.orEmpty()),
            onAction,
            role = ButtonRole.Primary,
        )
        PageAction.TurnOn -> BlockButton(stringResource(R.string.mods_turn_on), onAction, role = ButtonRole.Primary)
        PageAction.Remove -> BlockButton(stringResource(R.string.mods_remove), onAction, role = ButtonRole.Danger)
        PageAction.Unavailable -> BlockButton(stringResource(R.string.mods_no_build), onAction, enabled = false)
    }
}

@Composable
private fun tabTitle(tab: PageTab, state: ProjectState): String = when (tab) {
    PageTab.About -> stringResource(R.string.mods_tab_about)
    PageTab.Gallery -> stringResource(R.string.mods_tab_gallery, state.page?.let { Gallery(it).count } ?: 0)
    PageTab.Versions -> stringResource(R.string.mods_tab_versions)
    PageTab.Changelog -> stringResource(R.string.mods_tab_changelog)
    PageTab.Links -> stringResource(R.string.mods_tab_links)
}

@Composable
private fun AboutTab(page: ProjectPage) {
    val body = page.body
    if (body == null) {
        CofreText(page.summary, CofreTheme.type.body)
    } else {
        ProjectBody(body)
    }
}

@Composable
private fun GalleryTab(page: ProjectPage, onGallery: (List<GalleryItem>, Int) -> Unit, onOpenUrl: (String) -> Unit) {
    val gallery = Gallery(page)
    val videos = gallery.videos.map { GalleryItem(it.thumb, "Video", video = true, full = it.watch) }
    val images = gallery.images.mapIndexed { i, image ->
        GalleryItem(image.thumb, image.title ?: "Image ${i + 1} of ${gallery.images.size}", full = image.full, title = image.title, caption = image.caption)
    }
    val items = videos + images
    GalleryGrid(items, onOpen = { i ->
        val item = items[i]
        if (item.video) item.full?.let(onOpenUrl) else onGallery(images, i - videos.size)
    })
}

/**
 * Every version, newest first, through the channel chips, a page of [VERSION_PAGE] at a time (no cutoff). Tapping a
 * version selects it: what it needs (or why it can't go in) and its changelog show under it, with Get for exactly it.
 */
@Composable
private fun VersionsTab(state: ProjectState, onGet: (String) -> Unit, onSelect: (String?) -> Unit, onChannel: (ChannelFilter) -> Unit, onChangelog: (String) -> Unit) {
    var all by rememberSaveable { mutableStateOf(false) }
    var shown by rememberSaveable { mutableIntStateOf(VERSION_PAGE) }
    Segmented(
        selection = state.channel,
        onSelect = onChannel,
        options = ChannelFilter.entries.map { it to channelLabel(it) },
        small = true,
    )
    val fitting = state.shownFitting
    ListSection(label = stringResource(R.string.mods_versions_fit)) {
        if (fitting.isEmpty()) {
            CofreText(stringResource(R.string.mods_versions_none), CofreTheme.type.secondary, color = CofreTheme.colors.muted)
        }
        fitting.take(shown).forEach { version ->
            VersionRow(version, fits = true, installed = version.id == state.installed?.mod?.versionId, selected = version.id == state.selected, onSelect = onSelect)
            if (version.id == state.selected) SelectedVersion(state, version, onGet, onChangelog)
        }
        if (fitting.size > shown) BlockButton(stringResource(R.string.mods_versions_more, minOf(VERSION_PAGE, fitting.size - shown)), { shown += VERSION_PAGE }, size = ButtonSize.Small, fullWidth = false)
    }
    val others = state.shownOthers
    if (others.isNotEmpty()) {
        if (all) {
            ListSection(label = stringResource(R.string.mods_versions_other)) {
                others.take(shown).forEach { version ->
                    VersionRow(version, fits = false, installed = false, selected = version.id == state.selected, onSelect = onSelect)
                    if (version.id == state.selected) SelectedVersion(state, version, onGet, onChangelog)
                }
                if (others.size > shown) BlockButton(stringResource(R.string.mods_versions_more, minOf(VERSION_PAGE, others.size - shown)), { shown += VERSION_PAGE }, size = ButtonSize.Small, fullWidth = false)
            }
        } else {
            BlockButton(stringResource(R.string.mods_versions_show_all, others.size), { all = true }, size = ButtonSize.Small, fullWidth = false)
        }
    }
}

private const val VERSION_PAGE = 50

@Composable
private fun channelLabel(filter: ChannelFilter): String = stringResource(
    when (filter) {
        ChannelFilter.All -> R.string.mods_channel_all
        ChannelFilter.Release -> R.string.mods_channel_release
        ChannelFilter.Beta -> R.string.mods_channel_beta
        ChannelFilter.Alpha -> R.string.mods_channel_alpha
    },
)

@Composable
private fun VersionRow(version: ProjectPage.Version, fits: Boolean, installed: Boolean, selected: Boolean, onSelect: (String?) -> Unit) {
    val detail = (version.gameVersions.take(3) + version.loaders.take(2) + listOfNotNull(date(version.published))).joinToString(" · ")
    BlockRow(
        version.name,
        subtitle = detail,
        dimmed = !fits,
        selected = selected,
        onClick = { onSelect(if (selected) null else version.id) },
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (version.channel != "release") Badge(version.channel, tone = Tone.Warn)
                when {
                    installed -> Badge(stringResource(R.string.mods_installed_badge), tone = Tone.Success)
                    selected -> Badge(stringResource(R.string.mods_selected_version), tone = Tone.Accent)
                }
            }
        },
    )
}

/** Under the selected version: what Get would add for exactly it, or why it can't go in; its changelog; Get. */
@Composable
private fun SelectedVersion(state: ProjectState, version: ProjectPage.Version, onGet: (String) -> Unit, onChangelog: (String) -> Unit) {
    Column(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val preview = state.preview?.takeIf { it.versionId == version.id }
        val plan = preview?.plan
        when {
            preview == null || preview.loading -> BlockRow(stringResource(R.string.mods_planning), leading = { Spinner() })
            preview.error != null -> Banner(preview.error, PixelGlyph.Cross, tone = Tone.Danger)
            plan?.blocked != null -> Banner(plan.blocked.describe(state.summary.title), PixelGlyph.Cross, tone = Tone.Warn)
            plan != null -> {
                val lines = listOfNotNull(
                    plan.required.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.mods_version_needs, it.joinToString { c -> c.title }) },
                    plan.turnsOn.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.mods_version_turns_on, it.joinToString { m -> m.name }) },
                    plan.present.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.mods_version_has, it.joinToString()) },
                ).ifEmpty { listOf(stringResource(R.string.mods_version_ready)) }
                lines.forEach { CofreText(it, CofreTheme.type.secondary, color = CofreTheme.colors.inkSoft) }
            }
        }
        Changelog(state, version, onChangelog)
        val installed = version.id == state.installed?.mod?.versionId
        if (!installed) {
            BlockButton(
                stringResource(R.string.mods_get_version, VersionLabel.clean(version.name)),
                { onGet(version.id) },
                role = ButtonRole.Primary,
                size = ButtonSize.Small,
                fullWidth = false,
                enabled = plan != null && plan.blocked == null,
            )
        }
    }
}

@Composable
private fun ChangelogTab(state: ProjectState, onChangelog: (String) -> Unit) {
    val version = state.changelogVersion
    if (version == null) {
        CofreText(stringResource(R.string.mods_versions_none), CofreTheme.type.secondary, color = CofreTheme.colors.muted)
        return
    }
    CofreText(version.name, CofreTheme.type.rowTitle)
    Changelog(state, version, onChangelog)
}

/** One version's changelog: loading, the text, "none", or a failure with Retry. */
@Composable
private fun Changelog(state: ProjectState, version: ProjectPage.Version, onChangelog: (String) -> Unit) {
    LaunchedEffect(version.id) { onChangelog(version.id) }
    when {
        version.id in state.changelogFailed -> Banner(stringResource(R.string.mods_changelog_failed), PixelGlyph.Cross, tone = Tone.Warn) {
            BlockButton(stringResource(R.string.mods_retry), { onChangelog(version.id) }, size = ButtonSize.Small)
        }
        version.id !in state.changelogs -> BlockRow(stringResource(R.string.mods_loading_page), leading = { Spinner() })
        else -> state.changelogs[version.id]?.let { ProjectBody(it) }
            ?: CofreText(stringResource(R.string.mods_no_changelog), CofreTheme.type.secondary, color = CofreTheme.colors.muted)
    }
}

/** An ISO-8601 time as a short local date; null when missing or unreadable. */
private fun date(iso: String?): String? = iso?.let {
    runCatching { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()).format(Instant.parse(it)) }.getOrNull()
}

@Composable
private fun LinksTab(state: ProjectState, onOpenUrl: (String) -> Unit) {
    ListSection {
        state.summary.pageUrl?.let { ValueRow(sourceName(state.summary.source), stringResource(R.string.mods_open), { onOpenUrl(it) }) }
        state.page?.links.orEmpty().forEach { link ->
            ValueRow(linkTitle(link.kind), link.url.removePrefix("https://").substringBefore('/'), { onOpenUrl(link.url) })
        }
    }
}

private fun linkTitle(kind: String): String = when {
    kind.startsWith("donate:") -> "Donate" + kind.removePrefix("donate:").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
    else -> kind.replaceFirstChar { it.uppercase() }
}

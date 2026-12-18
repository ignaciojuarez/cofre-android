package com.ignacio.cofre.ui.settings

import android.content.res.AssetManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ignacio.cofre.AppGraph
import com.ignacio.cofre.BuildConfig
import com.ignacio.cofre.R
import com.ignacio.cofre.SettingsPane
import com.ignacio.cofre.design.AdaptiveListDetail
import com.ignacio.cofre.design.BlockButton
import com.ignacio.cofre.design.BlockKind
import com.ignacio.cofre.design.BlockRow
import com.ignacio.cofre.design.BlockSlider
import com.ignacio.cofre.design.ButtonRole
import com.ignacio.cofre.design.ButtonSize
import com.ignacio.cofre.design.Chevron
import com.ignacio.cofre.design.CofreText
import com.ignacio.cofre.design.CofreTheme
import com.ignacio.cofre.design.ColumnHeader
import com.ignacio.cofre.design.ControllerAction
import com.ignacio.cofre.design.ControllerHintBar
import com.ignacio.cofre.design.DesignGallery
import com.ignacio.cofre.design.Field
import com.ignacio.cofre.design.FieldKind
import com.ignacio.cofre.design.ListSection
import com.ignacio.cofre.design.LogView
import com.ignacio.cofre.design.Meta
import com.ignacio.cofre.design.Pad
import com.ignacio.cofre.design.PaneScroll
import com.ignacio.cofre.design.PixelGlyph
import com.ignacio.cofre.design.PixelIcon
import com.ignacio.cofre.design.ProgressBar
import com.ignacio.cofre.design.Segmented
import com.ignacio.cofre.design.ToggleRow
import com.ignacio.cofre.design.Tone
import com.ignacio.cofre.design.ValueRow
import com.ignacio.cofre.design.Banner
import com.ignacio.cofre.design.BlockSheet
import com.ignacio.cofre.design.SectionLabel
import com.ignacio.cofre.design.SheetHeader
import com.ignacio.cofre.design.block
import com.ignacio.cofre.design.controllerActions
import com.ignacio.cofre.kit.logs.LogFile
import com.ignacio.cofre.kit.options.JavaHeap
import com.ignacio.cofre.ui.common.Fmt
import com.ignacio.cofre.ui.common.Note
import com.ignacio.cofre.updates.AppUpdates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** Settings: a pane list beside the open pane. */
@Composable
fun SettingsSection(
    graph: AppGraph,
    modifier: Modifier = Modifier,
) {
    val nav = graph.nav
    AdaptiveListDetail(
        selection = nav.settingsPane,
        list = { SettingsList(nav.settingsPane, onOpen = { nav.settingsPane = it }) },
        detail = { pane -> SettingsPaneContent(graph, pane) },
        modifier = modifier,
    )
}

@Composable
private fun SettingsList(selected: SettingsPane?, onOpen: (SettingsPane) -> Unit) {
    val groups = listOf(
        R.string.settings_group_game to listOf(SettingsPane.Game, SettingsPane.Controller),
        R.string.settings_group_account to listOf(SettingsPane.Accounts, SettingsPane.CurseForge),
        R.string.settings_group_app to SettingsPane.entries.filter {
            it in listOf(SettingsPane.Storage, SettingsPane.Logs, SettingsPane.About, SettingsPane.Licenses) || (it.debugOnly && BuildConfig.DEBUG)
        },
    )
    Column {
        ColumnHeader(stringResource(R.string.section_settings))
        PaneScroll {
            groups.forEach { (label, panes) ->
                ListSection(label = stringResource(label)) {
                    panes.forEach { pane ->
                        BlockRow(
                            stringResource(pane.title),
                            Modifier.testTag("settings.${pane.name}"),
                            selected = pane == selected,
                            onClick = { onOpen(pane) },
                            leading = { PixelIcon(pane.glyph, size = 18.dp) },
                            trailing = { Chevron() },
                        )
                    }
                }
            }
        }
    }
}

private val SettingsPane.glyph: PixelGlyph
    get() = when (this) {
        SettingsPane.Game -> PixelGlyph.Grass
        SettingsPane.Controller -> PixelGlyph.Cmd
        SettingsPane.Accounts -> PixelGlyph.Head
        SettingsPane.CurseForge -> PixelGlyph.Key
        SettingsPane.Storage -> PixelGlyph.Chest
        SettingsPane.Logs -> PixelGlyph.Paper
        SettingsPane.About -> PixelGlyph.Book
        SettingsPane.Licenses -> PixelGlyph.Shield
        SettingsPane.Gallery -> PixelGlyph.Ore
    }

@Composable
private fun SettingsPaneContent(graph: AppGraph, pane: SettingsPane) {
    if (pane == SettingsPane.Gallery) {
        DesignGallery()
        return
    }
    Column(Modifier.fillMaxSize()) {
        ColumnHeader(stringResource(pane.title))
        when (pane) {
            SettingsPane.Logs -> LogsPane(graph)
            else -> PaneScroll(readable = true) {
                when (pane) {
                    SettingsPane.Game -> GamePane(graph)
                    SettingsPane.Controller -> ControllerPane(graph)
                    SettingsPane.Accounts -> AccountsPanel(graph.accounts)
                    SettingsPane.CurseForge -> CurseForgePane(graph)
                    SettingsPane.Storage -> StoragePane(graph)
                    SettingsPane.About -> AboutPane(graph)
                    SettingsPane.Licenses -> LicensesPane()
                }
            }
        }
    }
}

@Composable
private fun GamePane(graph: AppGraph) {
    val settings = graph.settings.value
    val auto = JavaHeap.autoMB(graph.physicalMB)
    ListSection(label = stringResource(R.string.game_memory)) {
        ToggleRow(
            stringResource(R.string.game_auto_memory),
            settings.autoMemory,
            { on -> graph.settings.update { it.copy(autoMemory = on) } },
            subtitle = stringResource(R.string.game_auto_memory_note, Fmt.memory(auto), Fmt.memory(graph.physicalMB)),
        )
        if (!settings.autoMemory) {
            BlockSlider(
                stringResource(R.string.game_memory_limit),
                settings.memoryMB.toFloat(),
                { mb -> graph.settings.update { it.copy(memoryMB = mb.toInt()) } },
                valueRange = 1024f..maxHeap(graph.physicalMB).toFloat(),
                valueText = { Fmt.memory(it.toInt()) },
                step = 512f,
                note = stringResource(R.string.game_memory_note),
                defaultValue = auto.toFloat(),
            )
        }
    }
    ListSection(label = stringResource(R.string.game_display)) {
        ToggleRow(
            stringResource(R.string.game_immersive),
            settings.immersive,
            { on -> graph.settings.update { it.copy(immersive = on) } },
            subtitle = stringResource(R.string.game_immersive_note),
        )
    }
    ListSection(label = stringResource(R.string.game_downloads)) {
        ToggleRow(
            stringResource(R.string.game_metered),
            settings.allowMetered,
            { on -> graph.settings.update { it.copy(allowMetered = on) } },
            subtitle = stringResource(R.string.game_metered_note),
        )
    }
    Note(stringResource(R.string.game_in_game_note))
}

/** The biggest heap worth offering: physical RAM minus room for Android, in 512 MiB steps. */
fun maxHeap(physicalMB: Int): Int = ((physicalMB * 3 / 4) / 512 * 512).coerceAtLeast(2048)

@Composable
private fun ControllerPane(graph: AppGraph) {
    val settings = graph.settings.value
    ListSection {
        ToggleRow(
            stringResource(R.string.controller_swap),
            settings.swapConfirmBack,
            { on -> graph.settings.update { it.copy(swapConfirmBack = on) } },
            Modifier.testTag("controller.swap"),
            subtitle = stringResource(R.string.controller_swap_note),
        )
    }
    ListSection(label = stringResource(R.string.controller_buttons)) {
        listOf(
            R.string.controller_a, R.string.controller_b, R.string.controller_shoulders, R.string.controller_triggers,
            R.string.controller_y, R.string.controller_start,
        ).forEach { BlockRow(stringResource(it)) }
    }
    ControllerHintBar(Modifier.block(), alwaysShow = true)
    Note(stringResource(R.string.controller_in_game))
}

@Composable
private fun CurseForgePane(graph: AppGraph) {
    val current by graph.curseForgeKey.collectAsStateWithLifecycle()
    val key = rememberTextFieldState(current.orEmpty())
    /** What the last Save or Clear did. */
    var done by rememberSaveable { mutableStateOf<Int?>(null) }
    val typed = key.text.toString().trim()
    val canSave = typed.isNotEmpty() && typed != current
    val save = {
        if (canSave) {
            graph.setCurseForgeKey(typed)
            done = R.string.curseforge_saved_now
        }
    }
    ListSection {
        // Enter on a hardware keyboard or controller saves, like the Save button.
        Field(
            key,
            stringResource(R.string.curseforge_key),
            Modifier.testTag("curseforge.key").onPreviewKeyEvent { e ->
                val enter = e.key == Key.Enter || e.key == Key.NumPadEnter
                if (enter && e.type == KeyEventType.KeyUp) save()
                enter
            },
            kind = FieldKind.Secure,
            placeholder = stringResource(R.string.curseforge_placeholder),
            onSubmit = save,
        )
        Note(stringResource(R.string.curseforge_note))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BlockButton(stringResource(R.string.save), save, Modifier.weight(1f).testTag("curseforge.save"), role = ButtonRole.Primary, enabled = canSave)
        BlockButton(
            stringResource(R.string.clear),
            { graph.setCurseForgeKey(null); key.edit { replace(0, length, "") }; done = R.string.curseforge_cleared },
            Modifier.weight(1f).testTag("curseforge.clear"),
            enabled = current != null,
        )
    }
    // Typing a new key hides the last answer until it's saved.
    done?.takeIf { !canSave }?.let { Banner(stringResource(it), PixelGlyph.Check, Modifier.testTag("curseforge.done"), tone = Tone.Success) }
    Meta(stringResource(if (current != null) R.string.curseforge_saved else R.string.curseforge_none), tone = if (current != null) Tone.Success else null)
}

@Composable
private fun StoragePane(graph: AppGraph) {
    val model = remember { StorageModel(graph) }
    val context = LocalContext.current
    LaunchedEffect(model) { model.refresh() }
    ListSection(label = stringResource(R.string.storage_used)) {
        model.areas.forEach { area -> BlockRow(areaName(area.name), trailing = { Meta(Fmt.bytes(context, area.bytes)) }) }
        BlockRow(stringResource(R.string.storage_free), trailing = { Meta(Fmt.bytes(context, model.free)) })
    }
    ListSection(label = stringResource(R.string.storage_cleanup)) {
        BlockRow(stringResource(R.string.storage_reclaimable), trailing = { Meta(Fmt.bytes(context, model.reclaimable)) })
        Note(stringResource(R.string.storage_cleanup_note))
    }
    model.freed?.let { Banner(stringResource(R.string.storage_freed, Fmt.bytes(context, it)), PixelGlyph.Check, tone = Tone.Success) }
    BlockButton(stringResource(R.string.storage_clear), model::clear, enabled = model.reclaimable > 0, loading = model.clearing)
}

@Composable
private fun areaName(folder: String): String = when (folder) {
    "instances" -> stringResource(R.string.storage_instances)
    "minecraft" -> stringResource(R.string.storage_game)
    "runtimes" -> stringResource(R.string.storage_java)
    "downloads" -> stringResource(R.string.storage_downloads)
    "logs" -> stringResource(R.string.settings_logs)
    "accounts" -> stringResource(R.string.settings_accounts)
    else -> folder.replaceFirstChar { it.uppercase() }
}

@Composable
private fun LogsPane(graph: AppGraph) {
    val model = remember { LogsModel(graph) }
    val query = rememberTextFieldState()
    val search = remember { FocusRequester() }
    LaunchedEffect(model) {
        snapshotFlow { query.text.toString() to model.source }.collectLatest { (text, _) ->
            while (true) {
                model.load(text)
                delay(1000)
            }
        }
    }
    Column(
        Modifier.fillMaxSize().controllerActions(ControllerAction(Pad.Y, stringResource(R.string.search)) { search.requestFocus() }),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Segmented(
                model.source,
                { model.source = it },
                listOf(LogFile.Launcher to stringResource(R.string.logs_launcher), LogFile.Game to stringResource(R.string.logs_game), LogFile.Crash to stringResource(R.string.logs_crash)),
                Modifier.padding(horizontal = 20.dp),
            )
            Field(query, stringResource(R.string.search), Modifier.padding(horizontal = 20.dp).focusRequester(search), kind = FieldKind.Search)
        }
        if (model.lines.isEmpty()) {
            Note(stringResource(R.string.logs_empty), Modifier.padding(horizontal = 20.dp))
        }
        LogView(model.lines, Modifier.padding(horizontal = 20.dp).fillMaxWidth().weight(1f).heightIn(min = 120.dp))
        BlockButton(stringResource(R.string.logs_share), model::openPreview, Modifier.padding(horizontal = 20.dp).testTag("logs.share"), icon = PixelGlyph.Paper)
    }
    model.preview?.let { ReportPreviewSheet(it, onShare = model::share, onDismiss = model::closePreview) }
}

/** What the redacted report holds (device, app, file counts, its last lines as they'll read) before it's shared. */
@Composable
private fun ReportPreviewSheet(preview: LogsModel.ReportPreview, onShare: () -> Unit, onDismiss: () -> Unit) {
    val context = preview.context
    BlockSheet(
        onDismiss,
        Modifier.testTag("report.preview"),
        scrollable = true,
        footer = {
            BlockButton(stringResource(R.string.cancel), onDismiss, Modifier.weight(1f))
            BlockButton(stringResource(R.string.report_share), onShare, Modifier.weight(1f).testTag("report.share"), role = ButtonRole.Primary, icon = PixelGlyph.Paper)
        },
    ) {
        SheetHeader(stringResource(R.string.report_preview_title), onDismiss)
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ListSection(label = stringResource(R.string.report_preview_about)) {
                ValueRow(stringResource(R.string.about_version), context.appVersion.orEmpty(), {}, chevron = false)
                ValueRow(stringResource(R.string.report_preview_device), listOfNotNull(context.device, context.android?.let { "Android $it" }).joinToString(" · "), {}, chevron = false)
            }
            ListSection(label = stringResource(R.string.report_preview_files)) {
                ValueRow("logs.txt", pluralStringResource(R.plurals.report_preview_lines, preview.logLines, preview.logLines), {}, chevron = false)
                ValueRow("crash-reports/", pluralStringResource(R.plurals.report_preview_count, preview.crashReports, preview.crashReports), {}, chevron = false)
                ValueRow("report.json", stringResource(R.string.report_preview_json), {}, chevron = false)
            }
            Banner(stringResource(R.string.report_preview_redacted), PixelGlyph.Shield, tone = Tone.Accent)
            if (preview.sample.isNotEmpty()) {
                SectionLabel(stringResource(R.string.report_preview_sample))
                Column(Modifier.fillMaxWidth().block(BlockKind.Well).padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    preview.sample.forEach { CofreText(it, CofreTheme.type.code, color = CofreTheme.colors.inkSoft, maxLines = 2) }
                }
            }
        }
    }
}

@Composable
private fun AboutPane(graph: AppGraph) {
    val uri = LocalUriHandler.current
    ListSection {
        ValueRow(stringResource(R.string.about_version), "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", {}, chevron = false)
        ValueRow(stringResource(R.string.about_target), "Minecraft 26.2 · NeoForge · Vulkan", {}, chevron = false)
        ValueRow(stringResource(R.string.about_source), "GitHub", { runCatching { uri.openUri("https://github.com/ignaciojuarez/cofre-android") } }, accent = true)
        ValueRow(stringResource(R.string.about_author), "Ignacio Juarez", { runCatching { uri.openUri("https://github.com/ignaciojuarez") } })
    }
    SoftwareUpdate(graph)
    Note(stringResource(R.string.about_note))
}

/** About › Software update: the check and its status, Download then Install when there's a release, its notes, and the daily check. */
@Composable
private fun SoftwareUpdate(graph: AppGraph) {
    val updates = graph.updates
    val state = updates.state
    val release = updates.release
    val context = LocalContext.current
    ListSection(label = stringResource(R.string.updates_title)) {
        BlockRow(
            stringResource(R.string.updates_check),
            Modifier.testTag("updates.check"),
            subtitle = when (state) {
                AppUpdates.State.Idle -> if (updates.enabled) null else stringResource(R.string.updates_release_only)
                AppUpdates.State.Checking -> stringResource(R.string.updates_checking)
                AppUpdates.State.UpToDate -> stringResource(R.string.updates_up_to_date)
                is AppUpdates.State.Available -> stringResource(R.string.updates_available, state.release.versionName)
                is AppUpdates.State.Downloading -> stringResource(R.string.updates_downloading, (state.fraction * 100).toInt())
                is AppUpdates.State.Ready -> stringResource(R.string.updates_ready)
                is AppUpdates.State.Failed -> state.message
            },
            onClick = if (updates.enabled) updates::check else null,
        )
        when (state) {
            is AppUpdates.State.Downloading -> ProgressBar(state.fraction)
            is AppUpdates.State.Ready -> {
                BlockButton(stringResource(R.string.updates_install, state.release.versionName), updates::install, Modifier.testTag("updates.install"), role = ButtonRole.Primary)
                (state.note ?: stringResource(R.string.updates_allow_note).takeIf { !updates.canInstall })?.let { Note(it) }
            }
            else -> if (release != null) {
                BlockButton(
                    stringResource(R.string.updates_download, release.versionName, Fmt.bytes(context, release.size)),
                    updates::download, Modifier.testTag("updates.download"), role = ButtonRole.Primary,
                )
            }
        }
        release?.notes?.trim()?.takeIf { it.isNotEmpty() }?.let {
            CofreText(it.take(NOTES_MAX), CofreTheme.type.caption, Modifier.fillMaxWidth().block(BlockKind.Well).padding(12.dp))
        }
        ToggleRow(
            stringResource(R.string.updates_daily),
            graph.settings.value.checkUpdates,
            { on -> graph.settings.update { it.copy(checkUpdates = on) } },
            Modifier.testTag("updates.daily"),
            subtitle = stringResource(R.string.updates_daily_note),
        )
    }
}

/** Release notes are a few lines; a long one is cut rather than pushing the pane on. */
private const val NOTES_MAX = 600

@Composable
private fun LicensesPane() {
    val resources = LocalResources.current
    val notice by produceState("") { value = runCatching { resources.assets.open("NOTICE.txt").bufferedReader().use { it.readText() } }.getOrDefault("") }
    val ofl by produceState("") { value = runCatching { resources.openRawResource(com.ignacio.cofre.design.R.raw.ofl).bufferedReader().use { it.readText() } }.getOrDefault("") }
    var showOfl by rememberSaveable { mutableStateOf(false) }
    CofreText(notice, CofreTheme.type.code, Modifier.fillMaxWidth().block(BlockKind.Well).padding(horizontal = 12.dp))
    BlockButton(stringResource(if (showOfl) R.string.licenses_hide_ofl else R.string.licenses_show_ofl), { showOfl = !showOfl }, size = ButtonSize.Small, fullWidth = false)
    if (showOfl) CofreText(ofl, CofreTheme.type.code, Modifier.fillMaxWidth().block(BlockKind.Well).padding(horizontal = 12.dp))
    // The native libraries' and the Java runtime's license texts (assets/legal, from the natives release).
    val texts by produceState(emptyList<String>()) { value = withContext(Dispatchers.IO) { runCatching { legalFiles(resources.assets, "legal") }.getOrDefault(emptyList()) } }
    var showTexts by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    if (texts.isEmpty()) return
    BlockButton(stringResource(if (showTexts) R.string.licenses_hide_texts else R.string.licenses_show_texts), { showTexts = !showTexts }, size = ButtonSize.Small, fullWidth = false)
    if (!showTexts) return
    ListSection {
        texts.forEach { path ->
            ValueRow(path.removePrefix("legal/"), "", { open = path.takeIf { open != path } }, chevron = open != path)
            if (open == path) {
                val text by produceState("", path) { value = withContext(Dispatchers.IO) { runCatching { resources.assets.open(path).bufferedReader().use { it.readText() } }.getOrDefault("") } }
                CofreText(text, CofreTheme.type.code, Modifier.fillMaxWidth().block(BlockKind.Well).padding(horizontal = 12.dp))
            }
        }
    }
}

/** Every file under [dir] in the APK's assets, depth first. */
private fun legalFiles(assets: AssetManager, dir: String): List<String> = assets.list(dir).orEmpty().sorted().flatMap { name ->
    val path = "$dir/$name"
    if (assets.list(path).isNullOrEmpty()) listOf(path) else legalFiles(assets, path)
}

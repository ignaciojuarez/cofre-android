package com.ignacio.cofre.ui.instances

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ignacio.cofre.AppGraph
import com.ignacio.cofre.R
import com.ignacio.cofre.design.Badge
import com.ignacio.cofre.design.Banner
import com.ignacio.cofre.design.BlockButton
import com.ignacio.cofre.design.BlockKind
import com.ignacio.cofre.design.BlockRow
import com.ignacio.cofre.design.BlockSheet
import com.ignacio.cofre.design.ButtonRole
import com.ignacio.cofre.design.Chevron
import com.ignacio.cofre.design.CofreText
import com.ignacio.cofre.design.CofreTheme
import com.ignacio.cofre.design.Field
import com.ignacio.cofre.design.ListSection
import com.ignacio.cofre.design.PixelGlyph
import com.ignacio.cofre.design.PixelIcon
import com.ignacio.cofre.design.SheetHeader
import com.ignacio.cofre.design.Tone
import com.ignacio.cofre.design.block
import com.ignacio.cofre.kit.compat.KnownModsCatalog
import com.ignacio.cofre.kit.instances.Instance
import com.ignacio.cofre.kit.options.CofrePreset
import com.ignacio.cofre.ui.common.Note
import com.ignacio.cofre.ui.common.PickerRow
import com.ignacio.cofre.ui.common.SceneHeader
import com.ignacio.cofre.ui.folders.rememberFirstFocus
import com.ignacio.cofre.ui.folders.uniqueName

private enum class NewPage { Chooser, Custom }

/**
 * New instance, like iOS: a chooser first (Handheld 26.2, one tap; or Custom), then the Custom form (name, NeoForge
 * build, mod folder). B on the form goes back to the chooser. Create sits in the pinned footer, so it never scrolls
 * off a short screen.
 */
@Composable
fun NewInstanceSheet(
    graph: AppGraph,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val library = graph.library
    var page by rememberSaveable { mutableStateOf(NewPage.Chooser) }
    val back = { library.clearError(); page = NewPage.Chooser }
    LaunchedEffect(Unit) { library.clearError() }
    val finish: (Instance) -> Unit = { made ->
        graph.nav.instance = made.id
        library.select(made.id)
        onDismiss()
    }
    when (page) {
        NewPage.Chooser -> BlockSheet(
            onDismiss,
            modifier.testTag("newInstance"),
            scrollable = true,
            footer = { BlockButton(stringResource(R.string.cancel), onDismiss, fullWidth = false) },
        ) {
            Chooser(graph, onDismiss, onCustom = { library.clearError(); page = NewPage.Custom }, finish)
        }
        NewPage.Custom -> CustomForm(graph, back, finish, modifier)
    }
}

@Composable
private fun ColumnScope.Chooser(
    graph: AppGraph,
    onDismiss: () -> Unit,
    onCustom: () -> Unit,
    finish: (Instance) -> Unit,
) {
    val library = graph.library
    val preset = Library.handheld
    val name = uniqueName(stringResource(R.string.new_handheld_name), library.instances.map { it.name })
    val create = rememberFirstFocus()
    SheetHeader(stringResource(R.string.new_title), onDismiss)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        library.error?.let { Banner(it, PixelGlyph.Cross, tone = Tone.Danger) }
        HandheldCard(preset) {
            BlockButton(
                stringResource(R.string.new_handheld_create),
                { library.create(name, preset.loaderVersion, preset, done = finish) },
                Modifier.focusRequester(create).testTag("newInstance.handheld"),
                role = ButtonRole.Primary,
                icon = PixelGlyph.Play,
                enabled = !library.busy,
                loading = library.busy,
            )
        }
        BlockRow(
            stringResource(R.string.new_custom),
            Modifier.testTag("newInstance.custom"),
            subtitle = stringResource(R.string.new_custom_note),
            big = true,
            onClick = onCustom,
            leading = { PixelIcon(PixelGlyph.Gear, size = 28.dp) },
            trailing = { Chevron() },
        )
    }
}

/** The recommended setup: what it runs, its pinned NeoForge build and the mods it brings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HandheldCard(preset: CofrePreset, action: @Composable ColumnScope.() -> Unit) {
    val c = CofreTheme.colors
    Column(Modifier.block(BlockKind.Raised).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SceneHeader(Math.floorMod(preset.id.hashCode(), 50), 84.dp) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Badge(stringResource(R.string.build_recommended), tone = Tone.Success)
                Badge("NeoForge ${preset.loaderVersion}", tone = Tone.NeoForge)
            }
            CofreText(stringResource(R.string.new_handheld_title), CofreTheme.type.title2, maxLines = 1)
        }
        Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CofreText(stringResource(R.string.new_target_line), CofreTheme.type.rowTitle)
            CofreText(preset.pitch, CofreTheme.type.secondary, color = c.inkSoft)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                presetModNames(preset).forEach { Badge(it) }
            }
            action()
        }
    }
}

/** "Sodium", "FerriteCore": the preset's mods by name, for the card. */
fun presetModNames(preset: CofrePreset): List<String> = preset.pinnedMods.map { mod ->
    KnownModsCatalog.name(mod.slug, mod.file)
        ?: mod.slug.split('-', '_').joinToString(" ") { w -> w.replaceFirstChar(Char::uppercase) }
}

@Composable
private fun CustomForm(
    graph: AppGraph,
    back: () -> Unit,
    finish: (Instance) -> Unit,
    modifier: Modifier = Modifier,
) {
    val library = graph.library
    val name = rememberTextFieldState(stringResource(R.string.new_default_name))
    var version by rememberSaveable { mutableStateOf(Library.handheld.loaderVersion) }
    var picking by rememberSaveable { mutableStateOf(false) }
    /** null: a new empty folder. */
    var folderId by rememberSaveable { mutableStateOf<String?>(null) }
    val fitting = rememberFolders(graph).orEmpty().filter { it.folder.playable }
    val focus = rememberFirstFocus()
    val create = { library.create(name.text.toString(), version, preset = null, folderId = folderId, done = finish) }
    val footer: @Composable RowScope.() -> Unit = {
        library.error?.let {
            CofreText(it, CofreTheme.type.caption, Modifier.weight(1f).testTag("newInstance.error"), color = CofreTheme.colors.danger, maxLines = 2)
        }
        BlockButton(stringResource(R.string.back), back, Modifier.testTag("newInstance.back"), fullWidth = false)
        BlockButton(
            stringResource(R.string.new_create),
            create,
            Modifier.testTag("newInstance.create"),
            role = ButtonRole.Primary,
            fullWidth = false,
            enabled = name.text.isNotBlank() && !library.busy,
            loading = library.busy,
        )
    }
    BlockSheet(back, modifier.testTag("newInstance"), scrollable = true, footer = footer) {
        SheetHeader(stringResource(R.string.new_custom_title), back)
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BlockRow(
                stringResource(R.string.new_target_line),
                subtitle = stringResource(R.string.new_only_target),
                leading = { PixelIcon(PixelGlyph.NeoForge, size = 24.dp) },
            )
            Field(name, stringResource(R.string.instance_name), Modifier.focusRequester(focus).testTag("newInstance.name"))
            PickerRow(
                stringResource(R.string.instance_neoforge),
                buildLabel(version),
                { picking = true },
                Modifier.testTag("newInstance.build"),
                glyph = PixelGlyph.NeoForge,
            )
            ListSection(label = stringResource(R.string.new_folder)) {
                Option(
                    stringResource(R.string.new_folder_empty),
                    stringResource(R.string.new_folder_empty_note, name.text.toString().trim()),
                    PixelGlyph.Chest,
                    folderId == null,
                    Modifier.testTag("newInstance.folder.new"),
                ) { folderId = null }
                fitting.forEach { info ->
                    Option(info.folder.name, usage(info, null), PixelGlyph.Chest, folderId == info.folder.id, Modifier.testTag("newInstance.folder.${info.folder.name}")) {
                        folderId = info.folder.id
                    }
                }
            }
            Note(stringResource(R.string.new_custom_folder_note))
        }
    }
    if (picking) NeoForgeVersionPicker(library, version, { version = it }, { picking = false })
}

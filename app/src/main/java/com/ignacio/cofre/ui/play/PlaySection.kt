package com.ignacio.cofre.ui.play

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ignacio.cofre.AppGraph
import com.ignacio.cofre.R
import com.ignacio.cofre.SettingsPane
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
import com.ignacio.cofre.design.GalleryItem
import com.ignacio.cofre.design.GalleryViewer
import com.ignacio.cofre.design.Pad
import com.ignacio.cofre.design.PaneScroll
import com.ignacio.cofre.design.PixelGlyph
import com.ignacio.cofre.design.PixelIcon
import com.ignacio.cofre.design.PixelScene
import com.ignacio.cofre.design.RemoteImage
import com.ignacio.cofre.design.BlockSheet
import com.ignacio.cofre.design.PickerOption
import com.ignacio.cofre.design.SearchablePickerSheet
import com.ignacio.cofre.design.SheetHeader
import com.ignacio.cofre.design.Spinner
import com.ignacio.cofre.design.Tone
import com.ignacio.cofre.design.controllerActions
import com.ignacio.cofre.design.cycle
import com.ignacio.cofre.design.outline
import com.ignacio.cofre.kit.instances.Instance
import com.ignacio.cofre.ui.common.Fmt
import com.ignacio.cofre.ui.common.Note
import com.ignacio.cofre.ui.common.WorldIcon
import com.ignacio.cofre.ui.common.loaderLabel
import com.ignacio.cofre.ui.common.seed
import com.ignacio.cofre.ui.downloads.DownloadsStrip
import com.ignacio.cofre.ui.worlds.WorldsList
import com.ignacio.cofre.launch.Launcher
import java.io.File

/**
 * Play (Home, "A · Dashboard"): the instance's hero, Play and where you left off on the left; six tiles on the
 * right that each answer a question you have before launching. A opens a tile in place over the grid, B closes it
 * and focus goes back to that tile. Start plays from anywhere on Home.
 */
@Composable
fun PlaySection(
    graph: AppGraph,
    modifier: Modifier = Modifier,
) {
    val library = graph.library
    LaunchedEffect(Unit) { library.refresh() }
    val active = library.active
    val playHint = stringResource(R.string.play)
    val instanceHint = stringResource(R.string.play_instance)
    // Start plays (MainActivity's Start handler); Y switches to the next instance.
    val actions = buildList {
        if (active != null) add(ControllerAction(Pad.Start, playHint))
        if (active != null && library.instances.size > 1) add(ControllerAction(Pad.Y, instanceHint) { library.select(library.instances.cycle(active, 1).id) })
    }
    Column(modifier.fillMaxSize().controllerActions(*actions.toTypedArray())) {
        ColumnHeader(stringResource(R.string.section_play)) { AccountChip(graph) }
        when {
            !library.loaded -> PaneScroll { BlockRow(stringResource(R.string.instances_loading), leading = { Spinner() }) }
            active == null -> PaneScroll {
                DownloadsStrip(graph.downloadsModel, onOpen = { graph.nav.downloads = true })
                EmptyState(stringResource(R.string.instances_empty_title), stringResource(R.string.instances_empty_body), PixelGlyph.Grass) {
                    BlockButton(stringResource(R.string.instances_new_long), { graph.nav.newInstance = true }, Modifier.testTag("play.new"), role = ButtonRole.Primary)
                }
            }
            else -> Home(graph, active)
        }
    }
}

@Composable
private fun AccountChip(graph: AppGraph) {
    val entry = graph.accounts.selected
    BlockButton(
        entry?.account?.name ?: stringResource(R.string.accounts_sign_in),
        { graph.nav.openSettings(SettingsPane.Accounts) },
        size = ButtonSize.Small,
        icon = PixelGlyph.Head,
    )
}

/** The six tiles, in grid order. */
enum class HomeTile { Ready, Folder, Performance, Server, Session, Screenshots }

@Composable
private fun Home(graph: AppGraph, active: Instance) {
    val model = remember(active.id) { HomeModel(graph, active) }
    val launcher = graph.launcher
    // Again after any library change (a link, a toggle elsewhere) and after a run ends.
    LaunchedEffect(model, graph.library.instances, launcher.run == null, launcher.stopped == null) { model.load() }
    var open by rememberSaveable(active.id) { mutableStateOf<HomeTile?>(null) }
    var returnTo by remember { mutableStateOf<HomeTile?>(null) }
    var viewing by remember { mutableStateOf<Int?>(null) }
    val requesters = remember { HomeTile.entries.associateWith { FocusRequester() } }
    LaunchedEffect(returnTo) {
        val tile = returnTo ?: return@LaunchedEffect
        withFrameNanos {}
        runCatching { requesters.getValue(tile).requestFocus() }
        returnTo = null
    }
    val close = { open?.let { returnTo = it }; open = null }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = maxHeight
        // Shrinks on short screens so Play stays visible without scrolling.
        val hero = (height * 0.36f).coerceIn(64.dp, 230.dp)
        val tiles: @Composable (Dp) -> Unit = { height ->
            val tile = open
            if (tile == null) {
                TileGrid(graph, model, requesters, height, onOpen = { open = it })
            } else {
                TilePanelFor(tile, graph, model, onClose = close, onView = { viewing = it }, modifier = Modifier.fillMaxWidth().height(height))
            }
        }
        // Always two columns (landscape only): Play stays above the fold down to about 360 dp tall, the tiles scroll.
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(0.44f).fillMaxHeight()) { PaneScroll { Left(graph, model, hero, onOpen = { open = it }) } }
            Box(Modifier.weight(0.56f).fillMaxHeight().padding(start = 4.dp, end = 20.dp, top = 6.dp, bottom = 12.dp)) {
                // Three rows that fill the column, or scroll when that would make tiles too short.
                val rows = ((height - 36.dp) / 3).coerceAtLeast(TILE_MIN)
                if (open == null) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { tiles(rows) }
                } else {
                    tiles(height - 18.dp)
                }
            }
        }
    }
    viewing?.let { start ->
        GalleryViewer(model.screenshots.map { it.galleryItem() }, start, onClose = { viewing = null })
    }
}

private val TILE_MIN = 118.dp

@Composable
private fun ColumnScope.Left(graph: AppGraph, model: HomeModel, heroHeight: Dp, onOpen: (HomeTile) -> Unit) {
    val active = model.instance
    val library = graph.library
    var switching by rememberSaveable { mutableStateOf(false) }
    var worlds by rememberSaveable(active.id) { mutableStateOf(false) }
    DownloadsStrip(graph.downloadsModel, onOpen = { graph.nav.downloads = true })
    (model.error ?: library.error)?.let { Banner(it, PixelGlyph.Cross, tone = Tone.Danger) }
    if (model.running) Banner(stringResource(R.string.home_running), PixelGlyph.Play, Modifier.testTag("play.running"), tone = Tone.Accent)
    Hero(graph, model, heroHeight)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (model.running) {
            BlockButton(stringResource(R.string.home_running_short), {}, Modifier.weight(1f), size = ButtonSize.Large, icon = PixelGlyph.Play, enabled = false)
        } else {
            BlockButton(stringResource(R.string.play), { model.play() }, Modifier.weight(1f).testTag("play.play"), role = ButtonRole.Primary, size = ButtonSize.Large, icon = PixelGlyph.Play)
        }
        BlockButton(
            active.name,
            { switching = true },
            Modifier.weight(1f).testTag("play.switch"),
            size = ButtonSize.Large,
            icon = PixelGlyph.Grass,
            enabled = library.instances.size > 1,
        )
    }
    if (model.running) Note(stringResource(R.string.home_running_note))
    ReadyCallout(graph, model, onOpen)
    model.updates?.updates?.takeIf { it.isNotEmpty() && model.folder?.folder != null }?.let { updates ->
        BlockRow(
            pluralStringResource(R.plurals.home_updates, updates.size, updates.size),
            Modifier.testTag("play.updates"),
            subtitle = model.folder?.folder?.name,
            onClick = { onOpen(HomeTile.Folder) },
            leading = { PixelIcon(PixelGlyph.Ore, size = 18.dp) },
            trailing = { CofreText(stringResource(R.string.play_review), CofreTheme.type.label, color = CofreTheme.colors.accent) },
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BlockButton(stringResource(R.string.instance_worlds), { worlds = true }, Modifier.weight(1f).testTag("play.worlds"), icon = PixelGlyph.Grass)
        BlockButton(stringResource(R.string.servers_title), { onOpen(HomeTile.Server) }, Modifier.weight(1f).testTag("play.servers"), icon = PixelGlyph.Cmd)
    }
    if (switching) InstanceSwitcher(graph, active, onDismiss = { switching = false })
    if (worlds) {
        BlockSheet({ worlds = false }, Modifier.testTag("play.worldsSheet"), scrollable = true) {
            SheetHeader(stringResource(R.string.instance_worlds), { worlds = false })
            WorldsList(graph, active, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
    // Each row is one focus target: A plays straight into that world or server.
    model.lastWorld?.let { world ->
        BlockRow(
            stringResource(R.string.home_resume, world.name),
            Modifier.testTag("play.resume"),
            subtitle = listOfNotNull(world.mode, Fmt.ago(world.lastPlayed?.toEpochMilli())).joinToString(" · "),
            dimmed = model.running,
            onClick = { model.resume(world) }.takeUnless { model.running },
            leading = { WorldIcon(world.iconPNG) },
            trailing = { PixelIcon(PixelGlyph.Play, size = 14.dp) },
        )
    }
    model.server?.let { server ->
        val ping = model.servers.pings[server.id]
        BlockRow(
            stringResource(R.string.home_join, server.record.name),
            Modifier.testTag("play.join"),
            subtitle = pingText(ping) ?: server.record.ip,
            dimmed = model.running || server.address == null,
            onClick = { model.join(server) }.takeUnless { model.running || server.address == null },
            leading = { WorldIcon((ping as? ServersModel.Ping.Online)?.status?.faviconPNG ?: server.record.iconPNG) },
            trailing = { PixelIcon(PixelGlyph.Play, size = 14.dp) },
        )
    }
}

/** Sign in, or why this device won't launch, right under Play: one tap to the fix. */
@Composable
private fun ReadyCallout(graph: AppGraph, model: HomeModel, onOpen: (HomeTile) -> Unit) {
    val check = model.ready ?: return
    when {
        check.account != Launcher.AccountState.Ready -> Banner(stringResource(R.string.play_sign_in), PixelGlyph.Head, Modifier.testTag("play.signInCallout"), tone = Tone.Warn) {
            BlockButton(stringResource(R.string.play_sign_in_short), { graph.nav.openSettings(SettingsPane.Accounts) }, Modifier.testTag("play.signIn"), role = ButtonRole.Primary, size = ButtonSize.Small)
        }
        check.blockers > 0 || check.modProblems -> Banner(
            stringResource(if (check.blockers > 0) R.string.home_cant_launch else R.string.play_check_mods),
            PixelGlyph.Shield,
            Modifier.testTag("play.readyCallout"),
            tone = if (check.blockers > 0) Tone.Danger else Tone.Warn,
        ) {
            BlockButton(stringResource(R.string.play_see_why), { onOpen(HomeTile.Ready) }, size = ButtonSize.Small)
        }
    }
}

/** Play's instance picker: search, favourites marked, the active one selected. */
@Composable
private fun InstanceSwitcher(graph: AppGraph, active: Instance, onDismiss: () -> Unit) {
    val library = graph.library
    val favorite = stringResource(R.string.play_favorite)
    SearchablePickerSheet(
        stringResource(R.string.play_switch_title),
        library.instances.sortedWith(compareByDescending<Instance> { it.favorite }.thenByDescending { it.lastPlayedAt ?: 0 }).map { instance ->
            PickerOption(
                instance.id,
                instance.name,
                listOfNotNull(instance.loaderLabel, instance.group, Fmt.ago(instance.lastPlayedAt)).joinToString(" · "),
                badge = favorite.takeIf { instance.favorite },
            )
        },
        active.id,
        onSelect = { library.select(it.id); onDismiss() },
        onDismiss = onDismiss,
        modifier = Modifier.testTag("play.switcher"),
        searchPlaceholder = stringResource(R.string.search),
        showSearch = library.instances.size > 5,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Hero(graph: AppGraph, model: HomeModel, height: Dp) {
    val active = model.instance
    val cover = model.screenshots.firstOrNull()
    Box(Modifier.fillMaxWidth().height(height).clipToBounds().outline()) {
        RemoteImage(
            cover?.uri.orEmpty(),
            Modifier.fillMaxSize(),
            ContentScale.Crop,
            placeholder = { PixelScene(active.seed, Modifier.fillMaxSize(), width = 240, height = 110) },
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f)))))
        Column(Modifier.align(Alignment.BottomStart).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CofreText(active.name, CofreTheme.type.display, maxLines = 2)
            // Wraps, so a long folder name never clips the other badges.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Badge(active.loaderLabel, tone = Tone.NeoForge)
                Badge("Vulkan", tone = if (graph.vulkan.suitable) Tone.Success else Tone.Danger)
                model.folder?.folder?.let { Badge(it.name, tone = Tone.Accent) }
            }
        }
    }
}

/** A file as a URL the image loader reads. */
internal val File.uri: String get() = toURI().toString()

internal fun File.galleryItem(): GalleryItem = GalleryItem(uri, name, full = uri, title = name)

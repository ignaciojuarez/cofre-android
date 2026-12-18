package com.ignacio.cofre.ui.mods

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ignacio.cofre.AppGraph
import com.ignacio.cofre.R
import com.ignacio.cofre.kit.common.ContentKind
import com.ignacio.cofre.kit.common.Target
import com.ignacio.cofre.kit.content.ContentStore
import com.ignacio.cofre.kit.curseforge.CurseForge
import com.ignacio.cofre.kit.downloads.DownloadProgress
import com.ignacio.cofre.kit.instances.Instance
import com.ignacio.cofre.kit.modfolders.AutoUpdate
import com.ignacio.cofre.kit.modfolders.ModFolder
import com.ignacio.cofre.kit.mods.ModCandidate
import com.ignacio.cofre.kit.mods.ModIndex
import com.ignacio.cofre.kit.mods.ModInstallFailure
import com.ignacio.cofre.kit.mods.ModInstallPlan
import com.ignacio.cofre.kit.mods.ModInstaller
import com.ignacio.cofre.kit.mods.ModUpdate
import com.ignacio.cofre.kit.mods.Snapshots
import com.ignacio.cofre.kit.pages.ProjectPage
import com.ignacio.cofre.message
import com.ignacio.cofre.onIo
import com.ignacio.cofre.ui.folders.FoldersModel
import com.ignacio.cofre.ui.folders.SnapshotRow
import com.ignacio.cofre.ui.folders.snapshotRows
import com.ignacio.cofre.ui.instances.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Detail routes. Plain strings, so the list-detail layout can save them in a Bundle. */
object ModsRoutes {
    const val INSTALLED = "installed"
    const val IMPORT = "import"
}

/** What Mods shows: browse with the folder beside it, or every folder. */
enum class ModsPage { Browse, Folders }

/** The folder Mods works on, with who uses it and how much is in it. */
@Immutable
data class FolderInfo(
    val folder: ModFolder,
    val usedBy: List<Instance>,
    val mods: Int = 0,
    /** The instance whose worlds the Data tab shows (the active one when it uses the folder). */
    val worlds: Instance? = usedBy.firstOrNull(),
) {
    val shared: Boolean get() = usedBy.size > 1
}

/** A change to a shared folder, waiting for "change both" or "copy for this instance only". */
@Immutable
data class SharedPrompt(
    val kind: SharedChange,
    val item: String,
    val folder: String,
    /** The instance a copy would be for (the active one when it uses the folder). */
    val instance: Instance,
    val others: List<String>,
    internal val run: (InstalledModel) -> Unit,
)

@Immutable
data class SnapshotSheet(val rows: List<SnapshotRow>?)

enum class SharedChange { Get, Update, UpdateAll, Remove, TurnOff, TurnOn }

/** What the folder has of a catalog project, for the browse badges: an update's version, and whether it's on. */
@Immutable
data class FolderStatus(val update: String? = null, val enabled: Boolean = true)

/**
 * The Mods section: browse, the open mod page, the Get in progress, and the mod folder it works on ([AppNav.modFolder],
 * else the active instance's). A ViewModel because it outlives section switches (the shell drops the section's composition).
 */
class ModsViewModel(private val graph: AppGraph) : ViewModel() {
    private val catalog: StateFlow<Catalog> = graph.curseForgeKey
        .map { key -> Catalog(graph.modrinth, key?.let(::CurseForge)) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Catalog(graph.modrinth, graph.curseForgeKey.value?.let(::CurseForge)))

    val browse = BrowseModel(
        viewModelScope,
        search = { query, offset, limit -> catalog.value.search(query, offset, limit) },
        sourceReady = { it.source == ProjectPage.Source.Modrinth || catalog.value.hasCurseForge },
    )


    /** The shell's current instance: where data packs go, and who a shared folder's copy is for. */
    private val mutableInstance = MutableStateFlow(graph.library.active)
    val instance: StateFlow<Instance?> = mutableInstance.asStateFlow()

    private val mutableFolder = MutableStateFlow<FolderInfo?>(null)
    val folder: StateFlow<FolderInfo?> = mutableFolder.asStateFlow()

    /** Every folder, for the "Adding to" picker. */
    private val mutableFolders = MutableStateFlow<List<ModFolder>>(emptyList())
    val folders: StateFlow<List<ModFolder>> = mutableFolders.asStateFlow()

    private val mutablePage = MutableStateFlow(ModsPage.Browse)
    val page: StateFlow<ModsPage> = mutablePage.asStateFlow()

    private val mutableRoute = MutableStateFlow<String?>(null)
    val route: StateFlow<String?> = mutableRoute.asStateFlow()

    private val mutableInstalled = MutableStateFlow<InstalledModel?>(null)
    val installed: StateFlow<InstalledModel?> = mutableInstalled.asStateFlow()

    /** [ProjectSummary.identity] → what the folder has of it, for the browse badges (Modrinth and CurseForge). */
    private val mutableInFolder = MutableStateFlow<Map<String, FolderStatus>>(emptyMap())
    val inFolder: StateFlow<Map<String, FolderStatus>> = mutableInFolder.asStateFlow()

    private val mutableInstall = MutableStateFlow<InstallModel?>(null)
    val install: StateFlow<InstallModel?> = mutableInstall.asStateFlow()

    private val mutableShared = MutableStateFlow<SharedPrompt?>(null)
    val shared: StateFlow<SharedPrompt?> = mutableShared.asStateFlow()

    /** The open Snapshots sheet (null when closed); its rows are null while they load. */
    private val mutableSnapshots = MutableStateFlow<SnapshotSheet?>(null)
    val snapshots: StateFlow<SnapshotSheet?> = mutableSnapshots.asStateFlow()

    val import = ImportModel(
        viewModelScope, graph.instances, graph.modFolders, graph.modrinth, { curseForge() }, File(graph.context.cacheDir, "mods"),
        onProgress = { name, progress -> if (progress == null) graph.downloadsModel.finish("pack:$name") else graph.downloadsModel.track("pack:$name", name, progress) },
    )

    val manage = FoldersModel(graph, viewModelScope)

    private val glScans = graph.glScans
    /** The last [MAX_PAGES] mod pages opened; an evicted page stops its work and loads again if reopened. */
    private val projects = object : LinkedHashMap<String, ProjectModel>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ProjectModel>): Boolean =
            (size > MAX_PAGES).also { if (it) eldest.value.close() }
    }
    /** Pages whose installed state is out of date (the folder changed while they weren't shown). */
    private val stale = mutableSetOf<String>()
    private val summaries = object : LinkedHashMap<String, ProjectSummary>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ProjectSummary>): Boolean = size > 64
    }
    /** Shared folders the user already said "change both" for, this session. */
    private val sharedOk = mutableSetOf<String>()
    private var watching: Job? = null

    init {
        graph.library.refresh()
        viewModelScope.launch {
            snapshotFlow { Triple(graph.library.active, graph.nav.modFolder, graph.library.instances) }.collect { (active, _, _) ->
                mutableInstance.value = active
                useFolder()
            }
        }
        // A new key searches again, so picking CurseForge before adding one recovers on its own.
        viewModelScope.launch { catalog.drop(1).collect { browse.retry() } }
    }

    fun select(route: String?) {
        mutableRoute.value = route
    }

    fun show(page: ModsPage) {
        if (page == ModsPage.Folders) manage.reload()
        mutablePage.value = page
    }

    fun open(project: ProjectSummary) {
        summaries[project.route] = project
        mutableRoute.value = project.route
    }

    fun project(route: String): ProjectModel? {
        projects[route]?.let { page ->
            if (stale.remove(route)) page.refreshInstalled()
            return page
        }
        val summary = summaries[route] ?: return null
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        stale.remove(route)
        return ProjectModel(
            scope, summary, { catalog.value }, ::installedCopy,
            preview = { project, versionId -> plan(project, versionId, emptySet()) ?: error("No mod folder") },
            includeBeta = { folder.value?.folder?.includeBeta == true },
        ).also { projects[route] = it }
    }

    /**
     * Get (or update to) [versionId] of [project] into the folder. Modpacks go through Import into a new instance, from
     * their own source and version. Everything else asks first on a shared folder and refuses while the game runs,
     * like Installed's changes; replacing an installed mod takes a snapshot first.
     */
    fun get(project: ProjectSummary, versionId: String? = null) {
        if (project.kind == ContentKind.Modpacks) {
            mutableRoute.value = ModsRoutes.IMPORT
            import.openProject(project.source, project.id, versionId)
            return
        }
        val page = projects[project.route]?.state?.value
        val update = page?.update?.takeIf { versionId == null || it.versionId == versionId }
        val row = page?.installed
        val replacing = row != null || inFolder.value.containsKey(project.identity)
        val mod = row?.mod
        if (update != null && mod != null) {
            // The page's Update is Installed's update: same snapshot, lock and rollback.
            val change = ModUpdate(row.item.urlName, row.item.name, update.projectId, mod.versionId, mod.version, update)
            guarded(SharedChange.Update, project.title, refused = { refuseGet(project, it) }) { model ->
                model.apply(change) { viewModelScope.launch { projects[project.route]?.refreshInstalled(); refreshCounts() } }
            }
            return
        }
        guarded(if (replacing) SharedChange.Update else SharedChange.Get, project.title, refused = { refuseGet(project, it) }) { model ->
            startInstall(model, project, versionId, replacing)
        }
    }

    /** Turns the page's installed (off) copy back on, through the same guards as the folder's switch. */
    fun turnOn(project: ProjectSummary) {
        viewModelScope.launch {
            val row = installedCopy(project)?.takeIf { !it.item.enabled } ?: return@launch
            guarded(SharedChange.TurnOn, row.item.name) { model ->
                model.toggle(row)
                viewModelScope.launch { projects[project.route]?.refreshInstalled() }
            }
        }
    }

    private fun startInstall(model: InstalledModel, project: ProjectSummary, versionId: String?, replacing: Boolean) {
        val dir = model.directory
        val content = model.folder
        val key = "get:${project.identity}"
        // The app's scope: leaving Mods mid-install must not cancel it halfway.
        mutableInstall.value = InstallModel(
            graph.scope, project, project.issue,
            plan = { optional -> requireNotNull(plan(project, versionId, optional)) { "No mod folder" } },
            install = { plan, onProgress ->
                val target = requireNotNull(plan.target)
                // A data pack must be a .zip and a mod a .jar, whatever the project calls itself.
                check(ModCandidate.fileFits(target.filename, project.kind)) { "${target.filename} isn't a ${if (project.kind == ContentKind.Mods) "mod (.jar)" else "pack (.zip)"}." }
                graph.downloadsModel.track(key, project.title, null)
                try {
                    val snapshot = if (replacing && project.kind == ContentKind.Mods) Snapshots.take(content, Snapshots.Reason.BeforeUpdate) else null
                    try {
                        val installer = ModInstaller(content, dir, modrinth = graph.modrinth)
                        val progress: (DownloadProgress) -> Unit = { p -> graph.downloadsModel.track(key, project.title, p); onProgress(p) }
                        when (project.kind) {
                            ContentKind.Mods -> installer.install(plan, onProgress = progress)
                            else -> installer.install(target, project.kind, newestWorld(dir), onProgress = progress)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        // The installer left the folder as it was, so the snapshot has nothing to undo; a failed rollback keeps it.
                        if (snapshot != null && failure !is ModInstallFailure.Rollback) runCatching { Snapshots.delete(content, snapshot) }
                        throw failure
                    }
                } finally {
                    graph.downloadsModel.finish(key)
                }
                installed.value?.reload()
                projects[project.route]?.refreshInstalled()
                refreshCounts()
            },
        )
    }

    /** The plan Get would follow for [versionId] (exactly that build when given); null without a folder. */
    private suspend fun plan(project: ProjectSummary, versionId: String?, optional: Set<String>): ModInstallPlan? {
        val info = folder.value ?: return null
        val content = installed.value?.folder ?: return null
        val mods = withContext(Dispatchers.IO) { ModIndex(content).installed() }
        return catalog.value.resolver(project, mods, info.folder.gameVersion, info.folder.loader).plan(project.id, versionId, optional)
    }

    /** A Get refused while the game runs: said in the Get sheet, where the user is looking. */
    private fun refuseGet(project: ProjectSummary, reason: String) {
        mutableInstall.value = InstallModel(graph.scope, project, null, plan = { throw IllegalStateException(reason) }, install = { _, _ -> })
    }

    fun closeInstall() {
        mutableInstall.value = null
    }

    /** Removes the page's installed copy through the folder pane, so dependents are warned about and undo works. */
    fun remove(project: ProjectSummary) {
        viewModelScope.launch {
            val row = installedCopy(project) ?: return@launch
            remove(row)
            projects[project.route]?.refreshInstalled()
        }
    }

    // The folder

    /** Mods works on folder [id] from now on (the picker). */
    fun selectFolder(id: String) {
        graph.nav.modFolder = id
    }

    fun toggle(row: InstalledRow) =
        guarded(if (row.item.enabled) SharedChange.TurnOff else SharedChange.TurnOn, row.item.name) { it.toggle(row) }

    fun remove(row: InstalledRow) = guarded(SharedChange.Remove, row.item.name) { it.remove(row) }

    fun update(row: InstalledRow) = guarded(SharedChange.Update, row.item.name) { it.update(row) }

    fun updateAll() = guarded(SharedChange.UpdateAll, "${installed.value?.state?.value?.updates ?: 0}") { it.updateAll() }

    fun pin(row: InstalledRow) {
        installed.value?.pin(row)
        // Pins change what a page offers as an update.
        projects.values.forEach { it.refreshInstalled() }
    }

    fun autoUpdate(value: AutoUpdate) {
        val info = folder.value ?: return
        work { graph.modFolders.save(info.folder.copy(autoUpdate = value)) }
    }

    /** "Change both": this folder doesn't ask again until Mods is recreated. */
    fun sharedBoth() {
        val prompt = mutableShared.value ?: return
        mutableShared.value = null
        folder.value?.let { sharedOk += it.folder.id }
        installed.value?.let(prompt.run)
    }

    /** "Copy folder for <instance> only": the instance gets its own copy, Mods switches to it, and the change happens there. */
    fun sharedCopy() {
        val prompt = mutableShared.value ?: return
        mutableShared.value = null
        graph.library.copyFolderFor(prompt.instance.id) { made ->
            val id = made.modFolder ?: return@copyFolderFor
            graph.nav.modFolder = id
            viewModelScope.launch {
                useFolder()
                if (folder.value?.folder?.id == id) installed.value?.let(prompt.run)
            }
        }
    }

    fun dismissShared() {
        mutableShared.value = null
    }

    fun openSnapshots() {
        val dir = installed.value?.folder ?: return
        mutableSnapshots.value = SnapshotSheet(null)
        viewModelScope.launch { mutableSnapshots.value = SnapshotSheet(runCatching { snapshotRows(dir) }.getOrDefault(emptyList())) }
    }

    fun closeSnapshots() {
        mutableSnapshots.value = null
    }

    /** Puts the mods back as they were; mods it rolls back are pinned so updates leave them alone. */
    fun restore(snapshot: Snapshots.Snapshot) {
        val model = installed.value ?: return
        if (refuseWhileRunning(model)) return
        mutableSnapshots.value = null
        viewModelScope.launch {
            runCatching { Snapshots.restore(model.folder, snapshot, pin = true) }
                .onFailure { e -> model.show(graph.context.message(e)) }
            model.reload()
            refreshCounts()
        }
    }

    /** No instance yet: make the default NeoForge 26.2 one (Library's own create) so Get has somewhere to go. */
    fun createInstance() {
        val library = graph.library
        library.create(graph.instances.uniqueName("${Target.LOADER.displayName} ${Target.GAME_VERSION}"), Library.handheld.loaderVersion, preset = null) { made ->
            library.select(made.id)
        }
    }

    /** Asks first when the folder is shared (once per folder); refuses while the game runs, through [refused]. */
    private fun guarded(kind: SharedChange, item: String, refused: ((String) -> Unit)? = null, run: (InstalledModel) -> Unit) {
        val model = installed.value ?: return
        val info = folder.value ?: return
        if (graph.launcher.gameRunning) {
            val reason = graph.context.getString(R.string.error_game_running)
            refused?.invoke(reason) ?: model.show(reason)
            return
        }
        if (!info.shared || info.folder.id in sharedOk) return run(model)
        val mine = info.usedBy.firstOrNull { it.id == instance.value?.id } ?: info.usedBy.first()
        mutableShared.value = SharedPrompt(kind, item, info.folder.name, mine, info.usedBy.filter { it.id != mine.id }.map { it.name }, run)
    }

    private fun refuseWhileRunning(model: InstalledModel): Boolean {
        if (!graph.launcher.gameRunning) return false
        model.show(graph.context.getString(R.string.error_game_running))
        return true
    }

    /** Follows [AppNav.modFolder], else the active instance's folder. A new folder gets a new pane model. */
    private suspend fun useFolder() {
        val folders = graph.onIo { runCatching { graph.modFolders.list() }.getOrDefault(emptyList()) }
        mutableFolders.value = folders
        val active = mutableInstance.value
        val id = graph.nav.modFolder?.takeIf { wanted -> folders.any { it.id == wanted } } ?: active?.modFolder
        val picked = folders.firstOrNull { it.id == id }
        if (picked == null) {
            mutableFolder.value = null
            mutableInstalled.value = null
            mutableInFolder.value = emptyMap()
            return
        }
        val usedBy = graph.modFolders.usedBy(picked.id, graph.library.instances)
        val current = mutableFolder.value
        val worlds = usedBy.firstOrNull { it.id == active?.id } ?: usedBy.firstOrNull()
        mutableFolder.value = FolderInfo(picked, usedBy, current?.takeIf { it.folder.id == picked.id }?.mods ?: 0, worlds)
        val dir = graph.modFolders.directory(picked)
        val game = worlds?.let(graph.instances::directory) ?: dir
        val model = mutableInstalled.value
        val same = model != null && model.folder == dir && model.directory == game &&
            current?.folder?.let { it.includeBeta == picked.includeBeta && it.gameVersion == picked.gameVersion && it.loader == picked.loader } == true
        if (!same) {
            // The old folder's reads, scans and checks stop; its changes in flight still finish.
            model?.close()
            mutableInstalled.value = InstalledModel(
                viewModelScope, game, graph.modrinth, glScans, folder = dir,
                gameVersion = picked.gameVersion, loader = picked.loader, includeBeta = picked.includeBeta,
            )
            browse.setQuery { it.copy(game = picked.gameVersion, loader = picked.loader) }
            watchInstalled()
            // Only the page on screen re-checks now; the others when they're shown again.
            val active = route.value
            projects.forEach { (key, page) -> if (key == active) page.refreshInstalled() else stale += key }
        }
        refreshCounts()
    }

    /** Keeps the browse badges in step with the folder's Mods tab. */
    private fun watchInstalled() {
        watching?.cancel()
        val model = installed.value ?: return
        val dir = model.folder
        mutableInFolder.value = emptyMap()
        watching = viewModelScope.launch {
            val known = graph.onIo {
                runCatching {
                    ModIndex(dir).read().map { (key, entry) -> "${entry.source}:${entry.projectId}" to FolderStatus(enabled = !File(dir, "mods/$key.disabled").exists()) }.toMap()
                }.getOrDefault(emptyMap())
            }
            mutableInFolder.value = known
            model.state.collect { state ->
                if (state.tab != InstalledTab.Mods || state.loading) return@collect
                mutableInFolder.value = state.rows.mapNotNull { row -> row.identity?.let { it to FolderStatus(row.update?.version, row.item.enabled) } }.toMap()
            }
        }
    }

    private suspend fun refreshCounts() {
        val info = mutableFolder.value ?: return
        val dir = graph.modFolders.directory(info.folder)
        val mods = graph.onIo { ModIndex(dir).jars().size }
        mutableFolder.value = mutableFolder.value?.takeIf { it.folder.id == info.folder.id }?.copy(mods = mods)
    }

    private fun work(block: () -> Unit) {
        viewModelScope.launch {
            runCatching { graph.onIo(block) }.onFailure { e -> installed.value?.show(graph.context.message(e)) }
            useFolder()
        }
    }

    private fun curseForge(): CurseForge? = graph.curseForgeKey.value?.let(::CurseForge)

    /**
     * The installed copy of [project] in the folder: by Modrinth/CurseForge id for mods (an indexed jar from the other
     * source with the same id isn't it), by name otherwise.
     */
    private suspend fun installedCopy(project: ProjectSummary): InstalledRow? = withContext(Dispatchers.IO) {
        val model = installed.value ?: return@withContext null
        val store = ContentStore(model.directory, model.folder)
        if (project.kind == ContentKind.Mods) {
            val index = ModIndex(model.folder)
            val entries = runCatching { index.read() }.getOrDefault(emptyMap())
            val source = project.source.name.lowercase()
            val mod = index.installed().firstOrNull { mod ->
                val entry = entries[ModIndex.key(mod.file)]
                if (entry != null) entry.projectId == project.id && entry.source == source else mod.matches(project.id, project.title)
            } ?: return@withContext null
            val item = store.list(ContentKind.Mods).firstOrNull { it.urlName == mod.file } ?: return@withContext null
            val entry = entries[ModIndex.key(mod.file)]
            InstalledRow(item, mod, pinned = entry?.pinned == true, source = entry?.source)
        } else if (project.kind.folderName != null && project.kind != ContentKind.DataPacks) {
            val key = project.title.lowercase().filter(Char::isLetterOrDigit)
            store.list(project.kind)
                .firstOrNull { item -> key.isNotEmpty() && item.file.lowercase().filter(Char::isLetterOrDigit).startsWith(key) }
                ?.let { InstalledRow(it) }
        } else {
            null
        }
    }

    /** An identified jar's catalog page, from the folder pane. */
    fun openInstalled(row: InstalledRow) {
        val id = row.mod?.projectId ?: return
        val source = if (row.source == "curseforge") ProjectPage.Source.CurseForge else ProjectPage.Source.Modrinth
        open(ProjectSummary(id, source, ContentKind.Mods, row.item.name, ""))
    }

    private companion object {
        const val MAX_PAGES = 8
    }

    /** Data packs go to the most recently played world. */
    private fun newestWorld(dir: File): String? =
        File(dir, "saves").listFiles()?.filter { it.isDirectory && File(it, "level.dat").isFile }?.maxByOrNull { it.lastModified() }?.name
}

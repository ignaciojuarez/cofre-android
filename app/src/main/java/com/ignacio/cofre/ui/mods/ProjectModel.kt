package com.ignacio.cofre.ui.mods

import androidx.compose.runtime.Immutable
import com.ignacio.cofre.kit.common.ContentKind
import com.ignacio.cofre.kit.common.Target
import com.ignacio.cofre.kit.mods.ModCandidate
import com.ignacio.cofre.kit.mods.ModInstallPlan
import com.ignacio.cofre.kit.mods.ModUpdates
import com.ignacio.cofre.kit.pages.ProjectPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The mod page's tabs. Gallery shows only when there's something in it. */
enum class PageTab(val title: String) { About("About"), Gallery("Gallery"), Versions("Versions"), Changelog("Changelog"), Links("Links") }

/** What the page's main button does. */
enum class PageAction { Get, Update, TurnOn, Remove, Unavailable }

/** The Versions tab's channel chips. */
enum class ChannelFilter {
    All, Release, Beta, Alpha;

    fun shows(channel: String): Boolean = this == All || name.equals(channel, ignoreCase = true)
}

/** What installing one picked version would do: its plan (dependencies, or why it can't go in), or the lookup's failure. */
@Immutable
data class VersionPreview(val versionId: String, val plan: ModInstallPlan? = null, val error: String? = null) {
    val loading: Boolean get() = plan == null && error == null
}

@Immutable
data class ProjectState(
    val summary: ProjectSummary,
    val page: ProjectPage? = null,
    val loading: Boolean = true,
    val error: String? = null,
    /** The installed copy in the current instance, if any. */
    val installed: InstalledRow? = null,
    val update: ModCandidate? = null,
    val changelogs: Map<String, ProjectPage.Body?> = emptyMap(),
    /** Changelogs whose load failed: the tab offers Retry instead of saying there's none. */
    val changelogFailed: Set<String> = emptySet(),
    val channel: ChannelFilter = ChannelFilter.All,
    /** The version the user picked in Versions; Get installs exactly it. */
    val selected: String? = null,
    val preview: VersionPreview? = null,
) {
    val tabs: List<PageTab>
        get() = PageTab.entries.filter { tab ->
            when (tab) {
                PageTab.Gallery -> page?.gallery.orEmpty().isNotEmpty() || page?.videos.orEmpty().isNotEmpty()
                PageTab.Links -> page?.links.orEmpty().isNotEmpty() || summary.pageUrl != null
                else -> true
            }
        }

    /** Builds for this instance (26.2, and NeoForge for mods), newest first. */
    val fitting: List<ProjectPage.Version> get() = page?.versions.orEmpty().filter { it.fits(summary.kind) }
    val others: List<ProjectPage.Version> get() = page?.versions.orEmpty().filterNot { it.fits(summary.kind) }

    /** [fitting] and [others] through the channel chips. */
    val shownFitting: List<ProjectPage.Version> get() = fitting.filter { channel.shows(it.channel) }
    val shownOthers: List<ProjectPage.Version> get() = others.filter { channel.shows(it.channel) }

    val selectedVersion: ProjectPage.Version? get() = selected?.let { id -> page?.versions?.firstOrNull { it.id == id } }

    /** The Changelog tab's version: the picked one, else the newest that fits. */
    val changelogVersion: ProjectPage.Version? get() = selectedVersion ?: fitting.firstOrNull() ?: page?.versions?.firstOrNull()

    val action: PageAction
        get() = when {
            update != null -> PageAction.Update
            installed?.item?.enabled == false -> PageAction.TurnOn
            installed != null -> PageAction.Remove
            page != null && fitting.isEmpty() && summary.kind != ContentKind.Modpacks -> PageAction.Unavailable
            else -> PageAction.Get
        }

    /** Installed but off, with an update also waiting: Turn on shows beside Update. */
    val canTurnOn: Boolean get() = installed?.item?.enabled == false
}

fun ProjectPage.Version.fits(kind: ContentKind): Boolean =
    Target.GAME_VERSION in gameVersions && (kind != ContentKind.Mods || loaders.isEmpty() || Target.LOADER.modrinthId in loaders)

/**
 * One mod page: the project, its versions and changelogs, and whether the current instance has it. Updates follow the
 * same policy as Installed and Home ([ModUpdates.candidate] with the folder's [includeBeta]; a pinned copy shows none).
 * [close] stops its work when the page leaves the cache.
 */
class ProjectModel(
    private val scope: CoroutineScope,
    summary: ProjectSummary,
    private val catalog: () -> Catalog,
    private val installedCopy: suspend (ProjectSummary) -> InstalledRow?,
    /** What installing a picked version would do; resolved like Get, without installing. */
    private val preview: (suspend (ProjectSummary, String) -> ModInstallPlan)? = null,
    private val includeBeta: () -> Boolean = { false },
) {
    private val mutable = MutableStateFlow(ProjectState(summary))
    val state: StateFlow<ProjectState> = mutable.asStateFlow()
    private var previewJob: Job? = null
    private var installedJob: Job? = null

    init {
        load()
    }

    fun load() {
        val summary = mutable.value.summary
        mutable.update { it.copy(loading = true, error = null) }
        scope.launch {
            try {
                val page = catalog().page(summary)
                mutable.update { it.copy(page = page, loading = false) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                mutable.update { it.copy(loading = false, error = e.message ?: e.javaClass.simpleName) }
            }
            refreshInstalled()
        }
    }

    fun close() = scope.cancel()

    fun channel(filter: ChannelFilter) = mutable.update { it.copy(channel = filter) }

    /** Picks [versionId] (null clears): its dependencies and fit are checked, and its changelog loads. */
    fun select(versionId: String?) {
        previewJob?.cancel()
        mutable.update { it.copy(selected = versionId, preview = versionId?.let(::VersionPreview)) }
        val id = versionId ?: return
        changelog(id)
        val resolve = preview ?: return
        val summary = mutable.value.summary
        previewJob = scope.launch {
            val result = try {
                VersionPreview(id, plan = resolve(summary, id))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                VersionPreview(id, error = InstallModel.reason(e))
            }
            mutable.update { if (it.selected == id) it.copy(preview = result) else it }
        }
    }

    /** After a Get, an update, a removal, a pin or a folder switch. */
    fun refreshInstalled() {
        val summary = mutable.value.summary
        installedJob?.cancel()
        installedJob = scope.launch {
            val installed = try {
                installedCopy(summary)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            mutable.update { it.copy(installed = installed, update = null) }
            val mod = installed?.mod ?: return@launch
            val versionId = mod.versionId ?: return@launch
            if (installed.pinned) return@launch
            val update = try {
                val all = catalog().candidates(summary.source, summary.id, summary.kind)
                all.firstOrNull { it.versionId == versionId }?.let { current -> ModUpdates.candidate(current.copy(channel = mod.channel), all, includeBeta()) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            mutable.update { it.copy(update = update) }
        }
    }

    /** Loads a version's changelog once; Modrinth often sends it with the version list already. */
    fun changelog(versionId: String) {
        val now = mutable.value
        if (versionId in now.changelogs) return
        now.page?.versions?.firstOrNull { it.id == versionId }?.changelog?.let { body ->
            mutable.update { it.copy(changelogs = it.changelogs + (versionId to body)) }
            return
        }
        mutable.update { it.copy(changelogFailed = it.changelogFailed - versionId) }
        scope.launch {
            try {
                val body = catalog().changelog(now.summary, versionId)
                mutable.update { it.copy(changelogs = it.changelogs + (versionId to body)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.update { it.copy(changelogFailed = it.changelogFailed + versionId) }
            }
        }
    }
}

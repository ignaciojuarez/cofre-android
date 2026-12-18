package com.ignacio.cofre.ui.mods

import androidx.compose.runtime.Immutable
import com.ignacio.cofre.kit.common.Kit
import com.ignacio.cofre.kit.common.Loader
import com.ignacio.cofre.kit.common.Target
import com.ignacio.cofre.kit.curseforge.CurseForge
import com.ignacio.cofre.kit.common.ContentKind
import com.ignacio.cofre.kit.downloads.DiskPreflight
import com.ignacio.cofre.kit.downloads.DownloadItem
import com.ignacio.cofre.kit.downloads.DownloadQueue
import com.ignacio.cofre.kit.instances.Instance
import com.ignacio.cofre.kit.instances.InstanceStore
import com.ignacio.cofre.kit.common.FileOps
import com.ignacio.cofre.kit.modfolders.ModFolderMigration
import com.ignacio.cofre.kit.modfolders.ModFolderStore
import com.ignacio.cofre.kit.modpacks.Modpack
import com.ignacio.cofre.kit.modpacks.ModpackInstallPlan
import com.ignacio.cofre.kit.modpacks.Modpacks
import com.ignacio.cofre.kit.modpacks.PackFile
import com.ignacio.cofre.kit.modpacks.PackRejected
import com.ignacio.cofre.kit.mods.safeFilename
import com.ignacio.cofre.kit.modrinth.Modrinth
import com.ignacio.cofre.kit.downloads.DownloadProgress
import com.ignacio.cofre.kit.pages.ProjectPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.UUID

/** Where an import is. */
sealed interface ImportPhase {
    data object Idle : ImportPhase

    data class Working(val title: String) : ImportPhase

    /** Inspected. [plan] is null when the pack can't run here, and [rejected] says why. */
    @Immutable
    data class Ready(val archive: File, val pack: Modpack, val plan: ModpackInstallPlan?, val rejected: String?) : ImportPhase {
        val mods: Int get() = pack.files.count { it.path.startsWith("mods/") }
        val other: Int get() = pack.files.size - mods
    }

    data class Installing(val name: String, val files: Int, val totalFiles: Int, val fraction: Float?) : ImportPhase

    /** [warnings]: optional pack files that couldn't be fetched; the pack works without them. */
    data class Done(val instance: Instance, val warnings: List<String> = emptyList()) : ImportPhase

    data class Failed(val reason: String) : ImportPhase
}

/**
 * Import pack: a file, a link or a share from another app → inspect → a new instance linked to a new mod folder. Everything lands in a
 * staged folder under the instances root first; a failure rolls the stage back, so no half instance is left.
 */
class ImportModel(
    private val scope: CoroutineScope,
    private val instances: InstanceStore,
    private val folders: ModFolderStore,
    private val modrinth: Modrinth,
    private val curseForge: () -> CurseForge?,
    private val cache: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Each running pack download, for the global Downloads sheet. */
    private val onProgress: (name: String, DownloadProgress?) -> Unit = { _, _ -> },
) {
    private val mutable = MutableStateFlow<ImportPhase>(ImportPhase.Idle)
    val phase: StateFlow<ImportPhase> = mutable.asStateFlow()
    private var job: Job? = null
    private var installJob: Job? = null

    /**
     * A local archive; [load] copies it out of a content URI first when it came from the picker or another app. The
     * file is the model's: it's deleted once the import ends, fails or is dropped.
     */
    fun open(name: String, load: () -> File) {
        if (installing()) return
        discard()
        begin("Reading $name") { inspect(withContext(io) { load() }) }
    }

    /** A pasted link: a Modrinth modpack page (with `/version/<id>` for that version), or a direct `.mrpack`/`.zip` link. */
    fun openLink(text: String) {
        if (installing()) return
        discard()
        begin("Fetching the pack") {
            val link = parseLink(text)
            val direct = when (link) {
                is PackLink.Direct -> link.url
                is PackLink.Modrinth -> modrinthFile(link.project, link.version)
            }
            inspect(fetch(direct, archiveName(direct)))
        }
    }

    /**
     * Get on a modpack from Browse or its page: the pack from its own [source], at [versionId] when one was picked
     * (else the newest fitting build), so a CurseForge pack never turns into a Modrinth lookup.
     */
    fun openProject(source: ProjectPage.Source, id: String, versionId: String? = null) {
        if (installing()) return
        discard()
        begin("Fetching the pack") {
            val direct = when (source) {
                ProjectPage.Source.Modrinth -> modrinthFile(id, versionId)
                ProjectPage.Source.CurseForge -> curseForgeFile(id.toInt(), versionId?.toInt())
            }
            inspect(fetch(direct, archiveName(direct)))
        }
    }

    private suspend fun modrinthFile(project: String, versionId: String?): String {
        if (versionId != null) {
            val version = modrinth.version(versionId)
            return requireNotNull(version.files.firstOrNull { it.filename.endsWith(".mrpack") }?.url ?: version.primaryFile?.url) { "That version has no pack file." }
        }
        val versions = modrinth.versions(project, listOf(Target.LOADER.modrinthId), listOf(Target.GAME_VERSION), includeChangelog = false)
            .ifEmpty { modrinth.versions(project, includeChangelog = false) }
        return requireNotNull(versions.firstOrNull()?.primaryFile?.url) { "That pack has no files." }
    }

    private suspend fun curseForgeFile(project: Int, fileId: Int?): String {
        val client = curseForge() ?: throw IllegalStateException("This is a CurseForge pack. Add a CurseForge key in Settings first.")
        val file = if (fileId != null) client.file(project, fileId)
        else requireNotNull(client.files(project, Target.GAME_VERSION, kind = ContentKind.Modpacks).maxByOrNull { it.fileDate.orEmpty() }) { "That pack has no ${Target.GAME_VERSION} files." }
        return when (val download = client.download(file, "https://www.curseforge.com/projects/$project")) {
            is CurseForge.Download.Available -> download.url
            is CurseForge.Download.Disabled -> throw IllegalStateException("${file.displayName} can only be downloaded on the CurseForge website.")
        }
    }

    private fun archiveName(url: String): String =
        url.substringAfterLast('/').substringBefore('?').takeIf { (it.endsWith(".mrpack") || it.endsWith(".zip")) && runCatching { safeFilename(it) }.isSuccess } ?: "pack.mrpack"

    fun install() {
        val ready = mutable.value as? ImportPhase.Ready ?: return
        val plan = ready.plan ?: return
        begin("Installing ${plan.name}") {
            try {
                val (instance, warnings) = installPack(ready.archive, ready.pack.format, plan)
                mutable.value = ImportPhase.Done(instance, warnings)
            } finally {
                delete(ready.archive)
                onProgress(plan.name, null)
            }
        }
        installJob = job
    }

    fun reset() {
        job?.cancel()
        discard()
        mutable.value = ImportPhase.Idle
    }

    /** Drops the archive of an inspected pack nobody installed. */
    private fun discard() {
        (mutable.value as? ImportPhase.Ready)?.let { delete(it.archive) }
    }

    /** Deletes an archive, and the folder [fetch] made for it. */
    private fun delete(archive: File) {
        archive.delete()
        archive.parentFile?.takeIf { it.parentFile == File(cache, "imports") }?.let(FileOps::delete)
    }

    private suspend fun inspect(archive: File) {
        val pack = try {
            withContext(io) { Modpacks.inspect(archive) }
        } catch (e: Exception) {
            delete(archive)
            throw e
        }
        val (plan, rejected) = try {
            Modpacks.plan(pack) to null
        } catch (e: PackRejected) {
            null to describe(e.reason)
        }
        mutable.value = ImportPhase.Ready(archive, pack, plan, rejected)
    }

    private suspend fun fetch(url: String, name: String): File = withContext(io) {
        val dir = File(cache, "imports/${UUID.randomUUID()}").apply { mkdirs() }
        val file = File(dir, name)
        try {
            val queue = DownloadQueue(File(dir, "queue.json"))
            queue.enqueue(DownloadItem(url, file.path, name))
            check(queue.run() == DownloadQueue.Result.Completed) { "Couldn't download the pack." }
            File(dir, "queue.json").delete()
            file
        } catch (e: Exception) {
            FileOps.delete(dir)
            throw e
        }
    }

    /**
     * Required files are all-or-nothing: one failing rolls the whole stage back. Optional ones (`required: false`, or
     * Modrinth's optional client files) that can't be resolved or downloaded are left out and returned as warnings.
     */
    private suspend fun installPack(archive: File, format: Modpack.Format, plan: ModpackInstallPlan): Pair<Instance, List<String>> = withContext(io) {
        val stage = plan.stage(instances.root)
        val journal = File(cache, "imports/${UUID.randomUUID()}.json").apply { parentFile?.mkdirs() }
        val optionalJournal = File(cache, "imports/${UUID.randomUUID()}.json")
        val warnings = mutableListOf<String>()
        try {
            val classes = if (format == Modpack.Format.CurseForge) curseForgeClasses(plan.filesToFetch) else emptyMap()
            fun folderOf(file: PackFile): String? = file.projectID?.let { classes[it] }?.let { Modpacks.curseForgeFolder(it, plan.world) }
            val required = plan.filesToFetch.filter { it.required }.map { download(it, stage.directory, folderOf(it)) }
            val optional = plan.filesToFetch.filterNot { it.required }.mapNotNull { file ->
                try {
                    download(file, stage.directory, folderOf(file))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    warnings += "${file.path.substringAfterLast('/')}: ${e.message ?: "unavailable"}"
                    null
                }
            }
            val bytes = (required + optional).sumOf { it.size ?: 0 } + plan.overrideBytes
            val room = DiskPreflight.check(bytes, stage.directory)
            check(room.hasRoom) { "Not enough space: the pack needs ${room.needBytes / MB} MB and ${room.freeBytes / MB} MB is free. Nothing was installed." }
            val result = fetchAll(plan.name, journal, required)
            check(result == DownloadQueue.Result.Completed) { "Some of the pack's files didn't download. Nothing was installed." }
            if (optional.isNotEmpty()) {
                val failed = (fetchAll(plan.name, optionalJournal, optional) as? DownloadQueue.Result.Failed)?.ids.orEmpty().toSet()
                optional.filter { it.id in failed }.forEach { item ->
                    item.part.delete()
                    warnings += "${item.title}: didn't download"
                }
            }
            plan.copyOverrides(archive, stage)
            val instance = Instance(InstanceStore.newID(plan.name), instances.uniqueName(plan.name), loader = Loader.NeoForge, loaderVersion = plan.loaderVersion)
            instances.validate(instance) // once committed, a bad cofre.json can't be rolled back
            File(stage.directory, "cofre.json").writeText(Kit.json.encodeToString(instance))
            stage.commit(File(instances.root, instance.id))
            // The pack's mods and packs move to their own folder; if that fails, the next start's migration does it.
            val made = runCatching { ModFolderMigration.adopt(instances.get(instance.id), instances, folders) }.getOrNull() ?: instances.get(instance.id)
            made to warnings.toList()
        } catch (e: Exception) {
            stage.rollback()
            throw e
        } finally {
            journal.delete()
            optionalJournal.delete()
        }
    }

    private suspend fun fetchAll(name: String, journal: File, items: List<DownloadItem>): DownloadQueue.Result = coroutineScope {
        if (items.isEmpty()) return@coroutineScope DownloadQueue.Result.Completed
        val queue = DownloadQueue(journal)
        queue.enqueue(items)
        val progress = launch {
            queue.progress.collectLatest { p ->
                val fraction = if (p.totalBytes > 0) p.bytes.toFloat() / p.totalBytes else null
                mutable.value = ImportPhase.Installing(name, p.files, p.totalFiles, fraction)
                onProgress(name, p)
            }
        }
        try { queue.run() } finally { progress.cancel() }
    }

    /** Each CurseForge project's class in one request, so resource, shader and data packs don't land in `mods/`. */
    private suspend fun curseForgeClasses(files: List<PackFile>): Map<Int, Int> {
        val ids = files.mapNotNull { it.projectID }
        if (ids.isEmpty()) return emptyMap()
        val client = curseForge() ?: throw IllegalStateException("This is a CurseForge pack. Add a CurseForge key in Settings first.")
        return client.mods(ids).mapNotNull { mod -> mod.classId?.let { mod.id to it } }.toMap()
    }

    /**
     * The hash-checked download of one pack file into [stage]. CurseForge files need the key; their name is checked
     * to be a plain file name, their SHA-1 comes from CurseForge's API, and [folder] (from the project's class) is
     * where they go: `mods` when unknown.
     */
    internal suspend fun download(file: PackFile, stage: File, folder: String? = null): DownloadItem {
        file.downloads.firstOrNull()?.let { url ->
            return DownloadItem(url, FileOps.child(stage, file.path).path, file.path.substringAfterLast('/'), file.fileSize.takeIf { it > 0 }, file.hashes["sha1"], file.hashes["sha512"])
        }
        val project = requireNotNull(file.projectID) { "A pack file has no download." }
        val client = curseForge() ?: throw IllegalStateException("This is a CurseForge pack. Add a CurseForge key in Settings first.")
        val cf = client.file(project, requireNotNull(file.fileID))
        return when (val download = client.download(cf, "https://www.curseforge.com/projects/$project")) {
            is CurseForge.Download.Available -> {
                safeFilename(cf.fileName)
                val sha1 = cf.hashes.firstOrNull { it.algo == CF_SHA1 }?.value
                require(sha1 == null || sha1.matches(Regex("[0-9a-fA-F]{40}"))) { "CurseForge sent a bad hash for ${cf.fileName}." }
                val path = "${folder ?: "mods"}/${cf.fileName}"
                FileOps.segments(path)
                DownloadItem(download.url, FileOps.child(stage, path).path, cf.fileName, cf.fileLength.takeIf { it > 0 }, sha1)
            }
            is CurseForge.Download.Disabled -> throw IllegalStateException("${cf.displayName} can only be downloaded on the CurseForge website.")
        }
    }

    /** A pack being installed keeps going: a second pack opened meanwhile would cancel it and roll it back. */
    private fun installing(): Boolean = installJob?.isActive == true

    private fun begin(title: String, block: suspend () -> Unit) {
        job?.cancel()
        mutable.value = ImportPhase.Working(title)
        job = scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                mutable.value = ImportPhase.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** What a pasted pack link points at. */
    sealed interface PackLink {
        data class Direct(val url: String) : PackLink
        data class Modrinth(val project: String, val version: String?) : PackLink
    }

    companion object {
        /** CurseForge's `HashAlgo.Sha1`. */
        private const val CF_SHA1 = 1
        private const val MB = 1024L * 1024

        /**
         * A Modrinth modpack page (`modrinth.com/modpack/<slug>[/version/<id>]`, on modrinth.com only) or a direct
         * https `.mrpack`/`.zip` link; anything else is refused with what to paste.
         */
        fun parseLink(text: String): PackLink {
            val hint = "Paste a Modrinth modpack page or an https .mrpack link."
            val url = text.trim().let { if ("://" in it) it else "https://$it" }.toHttpUrlOrNull()
            require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty()) { hint }
            if (url.encodedPath.endsWith(".mrpack") || url.encodedPath.endsWith(".zip")) return PackLink.Direct(url.toString())
            val segments = url.pathSegments.filter { it.isNotBlank() }
            val modrinth = url.host == "modrinth.com" || url.host == "www.modrinth.com"
            require(modrinth && segments.size >= 2 && segments[0] == "modpack") { hint }
            val version = segments.getOrNull(3)?.takeIf { segments[2] == "version" }
            require(segments[1].matches(SLUG) && (version == null || version.matches(SLUG))) { hint }
            return PackLink.Modrinth(segments[1], version)
        }
        private val SLUG = Regex("[A-Za-z0-9._-]{1,64}")

        fun describe(reason: PackRejected.Reason): String = when (reason) {
            is PackRejected.Reason.GameVersion -> "It's for Minecraft ${reason.actual ?: "an unknown version"}. Cofre runs ${Target.GAME_VERSION} only."
            is PackRejected.Reason.LoaderType -> "It's a ${reason.actual.displayName} pack. Cofre runs NeoForge only."
            PackRejected.Reason.LoaderVersionMissing -> "It doesn't say which NeoForge version it needs."
            is PackRejected.Reason.LoaderVersion -> "It needs NeoForge ${reason.actual}, which isn't a NeoForge ${Target.GAME_VERSION} build."
            is PackRejected.Reason.Invalid -> reason.detail
        }
    }
}

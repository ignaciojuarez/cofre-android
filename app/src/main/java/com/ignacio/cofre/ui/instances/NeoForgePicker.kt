package com.ignacio.cofre.ui.instances

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.ignacio.cofre.R
import com.ignacio.cofre.design.PickerOption
import com.ignacio.cofre.design.SearchablePickerSheet
import com.ignacio.cofre.kit.versions.NeoForgeVersion

/** The build picker's words, read from resources once so [neoForgeOptions] stays plain Kotlin. */
data class BuildLabels(
    val recommended: String,
    val latest: String,
    val current: String,
    val all: String,
    val beta: String,
    val pinNote: String,
    val latestNote: String,
    val currentNote: String,
)

/**
 * Rows for the NeoForge build picker: Recommended (the handheld [pin], and the newest stable build when it's newer),
 * Current ([current], the instance's build, when it's another one), then All builds. Betas stay hidden unless
 * [showBetas], except [selected]. The pin, [current] and [selected] are there even when [builds] (the server's list)
 * is empty or leaves them out.
 */
fun neoForgeOptions(
    builds: List<String>,
    pin: String,
    current: String?,
    selected: String?,
    showBetas: Boolean,
    labels: BuildLabels,
): List<PickerOption> {
    val all = NeoForgeVersion.merged(builds, pin, current, selected)
    val latest = NeoForgeVersion.latestStable(all, pin)
    val top = buildList {
        add(PickerOption(pin, pin, labels.pinNote, labels.recommended, labels.recommended))
        if (latest != pin) add(PickerOption(latest, latest, labels.latestNote, labels.latest, labels.recommended))
        if (current != null && current != pin && current != latest) {
            add(PickerOption(current, current, labels.currentNote, labels.beta.takeIf { NeoForgeVersion.isPrerelease(current) }, labels.current))
        }
    }
    val shown = top.map { it.id }.toSet()
    val rest = all.filter { it !in shown && (showBetas || !NeoForgeVersion.isPrerelease(it) || it == selected) }
        .map { PickerOption(it, it, badge = labels.beta.takeIf { _ -> NeoForgeVersion.isPrerelease(it) }, section = labels.all) }
    return top + rest
}

@Composable
fun buildLabels(): BuildLabels = BuildLabels(
    recommended = stringResource(R.string.build_recommended),
    latest = stringResource(R.string.build_latest),
    current = stringResource(R.string.build_current),
    all = stringResource(R.string.build_all),
    beta = stringResource(R.string.build_beta),
    pinNote = stringResource(R.string.build_pin_note),
    latestNote = stringResource(R.string.build_latest_note),
    currentNote = stringResource(R.string.build_current_note),
)

/** "Recommended (26.2.0.93)" for the handheld pin, else the build as is. */
@Composable
fun buildLabel(build: String): String =
    if (build == Library.handheld.loaderVersion) stringResource(R.string.build_recommended_value, build) else build

/**
 * One NeoForge 26.2 build picker for every screen: search, Show betas, Retry when the list failed. [extra] goes first
 * (New folder's "Any build"). Picking closes it.
 */
@Composable
fun NeoForgeBuildPicker(
    builds: List<String>,
    selected: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    current: String? = null,
    loading: Boolean = false,
    error: String? = null,
    onRetry: (() -> Unit)? = null,
    headerNote: String? = null,
    extra: List<PickerOption> = emptyList(),
) {
    var betas by rememberSaveable { mutableStateOf(false) }
    val labels = buildLabels()
    val pin = Library.handheld.loaderVersion
    val options = remember(builds, selected, current, betas, labels, extra) {
        extra + neoForgeOptions(builds, pin, current, selected?.takeIf { s -> extra.none { it.id == s } }, betas, labels)
    }
    SearchablePickerSheet(
        stringResource(R.string.build_picker_title),
        options,
        selected,
        onSelect = { onSelect(it.id); onDismiss() },
        onDismiss = onDismiss,
        modifier = modifier.testTag("buildPicker"),
        searchPlaceholder = stringResource(R.string.build_search),
        loading = loading,
        error = error,
        onRetry = onRetry,
        emptyText = stringResource(R.string.build_none),
        toggleLabel = stringResource(R.string.build_show_betas),
        toggleChecked = betas,
        onToggleChange = { betas = it },
        headerNote = headerNote,
    )
}

/** [NeoForgeBuildPicker] on the library's shared list: fetched on first open, Retry fetches again. */
@Composable
fun NeoForgeVersionPicker(
    library: Library,
    selected: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    current: String? = null,
    headerNote: String? = null,
) {
    LaunchedEffect(Unit) { library.loadNeoForgeVersions() }
    NeoForgeBuildPicker(
        library.neoForgeVersions,
        selected,
        onSelect,
        onDismiss,
        current = current,
        loading = library.loaderBuildsLoading,
        error = library.loaderBuildsError,
        onRetry = { library.loadNeoForgeVersions(retry = true) },
        headerNote = headerNote,
    )
}

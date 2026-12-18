package com.ignacio.cofre.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// A sheet for picking one of many: NeoForge builds, Minecraft versions, instances, mod folders.

/**
 * One choice in a [SearchablePickerSheet]. [id] must be unique in the list. Consecutive options with the same
 * [section] go under one header. [badge] is a short chip ("Recommended", "Latest", "Beta").
 */
@Immutable
public data class PickerOption(
    val id: String,
    val label: String,
    val subtitle: String? = null,
    val badge: String? = null,
    val section: String? = null,
    val enabled: Boolean = true,
)

/**
 * A sheet that picks one of [options]: search, a scrolling list (touch, D-pad, L2/R2) that opens on the
 * selected option, and Close pinned at the bottom next to [footerAction]. [loading] shows a spinner, [error] a
 * banner with Retry when [onRetry] is set. A [toggleLabel] with [onToggleChange] adds a switch row under the
 * search ("Show betas"); [headerNote] a line of help.
 */
@Composable
public fun SearchablePickerSheet(
    title: String,
    options: List<PickerOption>,
    selectedId: String?,
    onSelect: (PickerOption) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    searchPlaceholder: String = "Search",
    showSearch: Boolean = true,
    loading: Boolean = false,
    error: String? = null,
    onRetry: (() -> Unit)? = null,
    emptyText: String = "No matches",
    toggleLabel: String? = null,
    toggleChecked: Boolean = false,
    onToggleChange: ((Boolean) -> Unit)? = null,
    headerNote: String? = null,
    footerAction: (@Composable RowScope.() -> Unit)? = null,
) {
    BlockSheet(onDismiss, modifier, footer = { PickerFooter(onDismiss, footerAction) }) {
        PickerBody(
            title, options, selectedId, onSelect, onDismiss, searchPlaceholder, showSearch, loading, error, onRetry,
            emptyText, toggleLabel, toggleChecked, onToggleChange, headerNote,
        )
    }
}

@Composable
internal fun RowScope.PickerFooter(onDismiss: () -> Unit, footerAction: (@Composable RowScope.() -> Unit)?) {
    footerAction?.invoke(this)
    BlockButton("Close", onDismiss, size = ButtonSize.Small)
}

@Composable
internal fun ColumnScope.PickerBody(
    title: String,
    options: List<PickerOption>,
    selectedId: String?,
    onSelect: (PickerOption) -> Unit,
    onDismiss: () -> Unit,
    searchPlaceholder: String,
    showSearch: Boolean,
    loading: Boolean,
    error: String?,
    onRetry: (() -> Unit)?,
    emptyText: String,
    toggleLabel: String?,
    toggleChecked: Boolean,
    onToggleChange: ((Boolean) -> Unit)?,
    headerNote: String?,
) {
    val c = CofreTheme.colors
    val search = rememberTextFieldState()
    val query = search.text.toString().trim()
    val shown = remember(options, query) { filterPickerOptions(options, query) }
    SheetHeader(title, onDismiss)
    Column(
        Modifier.padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showSearch) Field(search, searchPlaceholder, kind = FieldKind.Search)
        if (toggleLabel != null && onToggleChange != null) ToggleRow(toggleLabel, toggleChecked, onToggleChange)
        headerNote?.let { CofreText(it, CofreTheme.type.caption, color = c.muted) }
        error?.let {
            Banner(it, PixelGlyph.Cross, tone = Tone.Danger) {
                onRetry?.let { retry -> BlockButton("Retry", retry, size = ButtonSize.Small) }
            }
        }
        if (loading) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Spinner()
                CofreText("Loading", CofreTheme.type.label, color = c.muted)
            }
        }
    }
    when {
        shown.isNotEmpty() -> PickerList(shown, selectedId, query, onSelect, Modifier.weight(1f, fill = false))
        !loading && error == null -> CofreText(
            emptyText,
            CofreTheme.type.secondary,
            Modifier.fillMaxWidth().padding(16.dp),
            color = c.muted,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun PickerList(
    options: List<PickerOption>,
    selectedId: String?,
    query: String,
    onSelect: (PickerOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    val controller = LocalController.current
    // One row above the selected one, so its section header (or neighbour) shows too.
    val start = (pickerRowIndex(options, selectedId) - 1).coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = if (query.isEmpty()) start else 0)
    val selected = remember { FocusRequester() }
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        if (!opened) {
            // Like the select menu: the sheet focuses its first item, then focus moves to the current choice.
            opened = true
            withFrameNanos {}
            withFrameNanos {}
            if (controller.lastInput == InputKind.Controller) runCatching { selected.requestFocus() }
        } else {
            state.scrollToItem(if (query.isEmpty()) start else 0)
        }
    }
    LazyColumn(
        modifier.fillMaxWidth().pageScroll(state),
        state = state,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEachIndexed { i, option ->
            if (startsSection(options, i)) {
                item(key = "\u0000section:$i", contentType = "section") { SectionLabel(option.section.orEmpty()) }
            }
            item(key = option.id, contentType = "option") {
                val on = option.id == selectedId
                BlockRow(
                    option.label,
                    if (on) Modifier.focusRequester(selected) else Modifier,
                    subtitle = option.subtitle,
                    selected = on,
                    dimmed = !option.enabled,
                    onClick = if (option.enabled) ({ onSelect(option) }) else null,
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            option.badge?.let { Badge(it, tone = Tone.Accent) }
                            if (on) PixelIcon(PixelGlyph.Check, size = 16.dp)
                        }
                    },
                )
            }
        }
    }
}

/** Options whose label, subtitle, badge or section contains [query], ignoring case. */
internal fun filterPickerOptions(options: List<PickerOption>, query: String): List<PickerOption> {
    val q = query.trim()
    if (q.isEmpty()) return options
    return options.filter { o -> listOfNotNull(o.label, o.subtitle, o.badge, o.section).any { it.contains(q, ignoreCase = true) } }
}

/** The list position of [id] with section headers counted, or -1. */
internal fun pickerRowIndex(options: List<PickerOption>, id: String?): Int {
    var row = 0
    options.forEachIndexed { i, o ->
        if (startsSection(options, i)) row++
        if (o.id == id) return row
        row++
    }
    return -1
}

private fun startsSection(options: List<PickerOption>, i: Int): Boolean =
    options[i].section != null && options[i].section != options.getOrNull(i - 1)?.section

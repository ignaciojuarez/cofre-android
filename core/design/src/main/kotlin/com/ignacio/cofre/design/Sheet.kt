package com.ignacio.cofre.design

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

// §2 #22 Sheet: a centered card (Cofre is landscape only, so no bottom sheet). Opaque panel, no glass.

/**
 * A modal sheet in its own window. It takes focus when it opens (in controller mode) and, when it closes, focus
 * is back on whatever opened it. B, system back and a tap outside the panel call [onDismissRequest].
 *
 * The panel stays inside the safe drawing area, above the keyboard. [hugsContent]: a 420 dp card instead of the
 * 560 dp one. [footer] (Create, Save, Delete) is pinned under a divider and measured before the body, so it never
 * clips. [scrollable] scrolls the body (header included) by touch, D-pad and L2/R2; leave it off when the body
 * scrolls itself.
 */
@Composable
public fun BlockSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    hugsContent: Boolean = false,
    footer: (@Composable RowScope.() -> Unit)? = null,
    scrollable: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val controller = LocalController.current
    val dismiss by rememberUpdatedState(onDismissRequest)
    Dialog(
        onDismissRequest,
        // The scrim below handles outside taps: the dialog window fills the screen, so Android never sees one.
        DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false),
    ) {
        CompositionLocalProvider(LocalController provides controller) {
            WindowInput(controller, onBack = onDismissRequest)
            Box(Modifier.fillMaxSize().controllerInput(onBack = onDismissRequest)) {
                // Scrim: a sibling under the panel, so it only gets touches that land outside it.
                Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { dismiss() } })
                BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
                    val margin = sheetMargin(maxHeight)
                    CompositionLocalProvider(LocalWidthClass provides WidthClass.Medium) {
                        SheetPanel(
                            modifier.widthIn(max = maxWidth - 32.dp),
                            hugsContent = hugsContent,
                            maxHeight = maxHeight - margin * 2,
                            footer = footer,
                            scrollable = scrollable,
                            content = content,
                        )
                    }
                }
            }
        }
    }
}

/** Space above and below a sheet: less on short landscape windows, where every row counts. */
internal fun sheetMargin(available: Dp): Dp = if (available < 480.dp) 8.dp else 24.dp

/**
 * The sheet's surface on its own, for layouts that draw it in place (the design gallery, previews). [maxHeight]
 * caps the panel; [footer] and [scrollable] need it (or a bounded parent) to know how much room the body has.
 */
@Composable
public fun SheetPanel(
    modifier: Modifier = Modifier,
    hugsContent: Boolean = false,
    maxHeight: Dp = Dp.Unspecified,
    footer: (@Composable RowScope.() -> Unit)? = null,
    scrollable: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = modifier
        .width(if (hugsContent) 420.dp else CofreSpacing.card)
        .heightIn(max = maxHeight)
        .block(lip = CofreBlock.buttonLip)
        // The panel is the hit target for touches on it, so they never reach the scrim behind.
        .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false) } }
    ScreenFocus(claim = true, shape) {
        if (footer == null && !scrollable) {
            Column(Modifier.padding(bottom = 16.dp), content = content)
        } else {
            SheetBody(footer, scrollable, content)
        }
    }
}

@Composable
private fun SheetBody(
    footer: (@Composable RowScope.() -> Unit)?,
    scrollable: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column {
        // Weighted, so the footer is measured first and the body gets what's left.
        val body = Modifier.weight(1f, fill = false)
        if (scrollable) {
            val scroll = rememberScrollState()
            Column(
                body.pageScroll(scroll).verticalScroll(scroll).padding(bottom = if (footer == null) 16.dp else 8.dp),
                content = content,
            )
        } else {
            Column(body.padding(bottom = if (footer == null) 16.dp else 8.dp), content = content)
        }
        if (footer != null) {
            Box(Modifier.fillMaxWidth().height(CofreBlock.outline).background(CofreTheme.colors.lip))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                content = footer,
            )
        }
    }
}

/** Sheet header: a close button ("‹"), the title, and trailing actions. */
@Composable
public fun SheetHeader(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BackGlyphButton("Close", onClose)
        CofreText(title, CofreTheme.type.header, Modifier.weight(1f).semantics { heading() }, maxLines = 1)
        trailing()
    }
}

/** The accent "‹" used by sheet and column headers. */
@Composable
internal fun BackGlyphButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(44.dp)
            .blockClickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.CenterStart,
    ) {
        CofreText("‹", CofreTheme.type.header, color = CofreTheme.colors.accent)
    }
}

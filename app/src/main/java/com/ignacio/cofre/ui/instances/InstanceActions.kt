package com.ignacio.cofre.ui.instances

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ignacio.cofre.AppGraph
import com.ignacio.cofre.R
import com.ignacio.cofre.design.BlockRow
import com.ignacio.cofre.design.BlockSheet
import com.ignacio.cofre.design.PixelGlyph
import com.ignacio.cofre.design.PixelIcon
import com.ignacio.cofre.design.SheetHeader
import com.ignacio.cofre.kit.instances.Instance

/**
 * Quick actions for one instance (Play, Duplicate, Export, Delete), opened from a row's More button, X, or the detail
 * header. [openFor] is the instance whose menu shows. The export picker and the delete confirmation live here, not in
 * the menu, so they outlive it.
 */
@Composable
internal fun InstanceActionsHost(
    graph: AppGraph,
    openFor: String?,
    onClose: () -> Unit,
) {
    val library = graph.library
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val id = exporting
        exporting = null
        if (uri != null && id != null) library.export(id, uri)
    }
    library.instances.firstOrNull { it.id == openFor }?.let { instance ->
        InstanceActionsSheet(
            instance,
            onPlay = { onClose(); graph.launcher.play(instance) },
            onDuplicate = { onClose(); library.duplicate(instance.id) { graph.nav.instance = it.id } },
            onExport = { onClose(); exporting = instance.id; exporter.launch("${instance.name}.zip") },
            onDelete = { onClose(); deleting = instance.id },
            onDismiss = onClose,
        )
    }
    library.instances.firstOrNull { it.id == deleting }?.let { DeleteInstanceSheet(graph, it) { deleting = null } }
}

@Composable
private fun InstanceActionsSheet(
    instance: Instance,
    onPlay: () -> Unit,
    onDuplicate: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    BlockSheet(onDismiss, Modifier.testTag("instanceActions"), hugsContent = true, scrollable = true) {
        SheetHeader(instance.name, onDismiss)
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Action(stringResource(R.string.play), PixelGlyph.Play, "play", onPlay)
            Action(stringResource(R.string.instance_duplicate), PixelGlyph.Paper, "duplicate", onDuplicate)
            Action(stringResource(R.string.instance_export), PixelGlyph.Chest, "export", onExport)
            Action(stringResource(R.string.instance_delete), PixelGlyph.Cross, "delete", onDelete)
        }
    }
}

@Composable
private fun Action(title: String, glyph: PixelGlyph, tag: String, onClick: () -> Unit) {
    BlockRow(title, Modifier.testTag("instanceActions.$tag"), onClick = onClick, leading = { PixelIcon(glyph, size = 20.dp) })
}

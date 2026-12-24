package ai.storyteller.lightcraft.ui

import ai.storyteller.lightcraft.R
import ai.storyteller.lightcraft.core.DevelopControl
import ai.storyteller.lightcraft.core.SliderTrack
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** Photo Merge over the library: its options sheet, or the running merge's progress. */
@Composable
fun MergeUi(vm: AppViewModel) {
    val merger = vm.merger
    if (merger.running != null) MergeProgress(merger)
    if (merger.open) MergeSheet(vm)
}

@Composable
private fun MergeProgress(merger: PhotoMerger) {
    // the screen stays on: a phone that sleeps may stop the app and the merge with it
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    AlertDialog(
        onDismissRequest = {},
        containerColor = Lc.bar,
        title = {
            val percent = (merger.progress * 100).roundToInt()
            val text = when {
                merger.cancelling -> stringResource(R.string.merge_cancelling)
                merger.running == true -> stringResource(R.string.merge_previewing, percent)
                else -> stringResource(R.string.merge_merging, percent)
            }
            Text(text, color = Lc.text, fontFamily = Inter, fontSize = 17.sp)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator(progress = { merger.progress }, modifier = Modifier.fillMaxWidth(), color = Lc.selected, trackColor = Lc.panelButton)
                Text(stringResource(R.string.merge_stay), color = Lc.textDim, fontFamily = Inter, fontSize = 14.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = merger::cancel, enabled = !merger.cancelling) { Text(stringResource(R.string.common_cancel), color = Lc.selected, fontFamily = Inter) }
        },
    )
}

@Composable
private fun MergeSheet(vm: AppViewModel) {
    val merger = vm.merger
    val o = merger.options
    val chosen = vm.selected.size
    LcSheet({ merger.open = false }) {
        SheetHeading(stringResource(R.string.merge_photos))
        merger.preview?.let {
            Image(it, null, Modifier.fillMaxWidth().heightIn(max = 220.dp).padding(horizontal = 16.dp), contentScale = ContentScale.Fit)
        }
        merger.note?.let { Text(it, color = Lc.caution, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
        Choices(MergeKind.entries.filter { chosen >= it.fewest }.map { it.name to stringResource(it.label) }, o.kind.name) {
            merger.change(o.copy(kind = MergeKind.valueOf(it)))
        }
        if (o.kind != MergeKind.PANORAMA) {
            SwitchRow(stringResource(R.string.merge_align), o.align) { merger.change(o.copy(align = it)) }
            Option(
                stringResource(R.string.merge_deghost),
                listOf(
                    "none" to stringResource(R.string.merge_deghost_none),
                    "low" to stringResource(R.string.merge_deghost_low),
                    "medium" to stringResource(R.string.merge_deghost_medium),
                    "high" to stringResource(R.string.merge_deghost_high),
                ),
                o.deghost,
            ) { merger.change(o.copy(deghost = it)) }
            if (o.deghost != "none") SwitchRow(stringResource(R.string.merge_deghost_overlay), o.overlay) { merger.change(o.copy(overlay = it)) }
        }
        if (o.kind == MergeKind.HDR_PANORAMA) {
            val sizes = listOf(0, 2, 3, 5, 7).map { it.toString() to if (it == 0) stringResource(R.string.merge_bracket_auto) else it.toString() }
            Option(stringResource(R.string.merge_bracket), sizes, o.bracket.toString()) { merger.change(o.copy(bracket = it.toInt())) }
        }
        if (o.kind != MergeKind.HDR) {
            Option(
                stringResource(R.string.merge_projection),
                listOf(
                    "auto" to stringResource(R.string.merge_projection_auto),
                    "spherical" to stringResource(R.string.merge_projection_spherical),
                    "cylindrical" to stringResource(R.string.merge_projection_cylindrical),
                    "perspective" to stringResource(R.string.merge_projection_perspective),
                ),
                o.projection,
            ) { merger.change(o.copy(projection = it)) }
            val warp = DevelopControl("merge.boundaryWarp", stringResource(R.string.merge_boundary_warp), "", "", 0.0, 100.0, 0.0, 1.0, 0u, o.boundaryWarp, SliderTrack.Plain)
            DevelopSlider(warp, onChange = { merger.change(merger.options.copy(boundaryWarp = it)) }, onFinished = {}, onReset = { merger.change(merger.options.copy(boundaryWarp = 0.0)) })
            SwitchRow(stringResource(R.string.merge_auto_crop), o.autoCrop) { merger.change(o.copy(autoCrop = it)) }
            SwitchRow(stringResource(R.string.merge_fill_edges), o.fillEdges) { merger.change(o.copy(fillEdges = it)) }
            val largest = listOf(0, 50, 24, 12).map { it.toString() to if (it == 0) stringResource(R.string.merge_size_full) else stringResource(R.string.merge_size_mp, it) }
            Option(stringResource(R.string.merge_size), largest, o.megapixels.toString()) { merger.change(o.copy(megapixels = it.toInt())) }
        }
        SwitchRow(stringResource(R.string.merge_auto_settings), o.autoSettings) { merger.change(o.copy(autoSettings = it)) }
        SwitchRow(stringResource(R.string.merge_stack), o.stack) { merger.options = o.copy(stack = it) }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
            val enough = chosen >= o.kind.fewest
            PanelButton(stringResource(R.string.merge_preview), enabled = enough) { merger.run(asPreview = true) }
            PanelButton(stringResource(R.string.merge_merge), active = true, enabled = enough) { merger.run(asPreview = false) }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** A named option: its name over its choices. */
@Composable
private fun Option(name: String, choices: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit) {
    Text(name, color = Lc.panelText, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.padding(start = 16.dp, top = 8.dp))
    Choices(choices, selected, onPick)
}

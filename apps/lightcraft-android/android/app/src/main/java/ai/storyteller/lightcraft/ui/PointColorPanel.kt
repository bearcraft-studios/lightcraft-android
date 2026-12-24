package ai.storyteller.lightcraft.ui

import ai.storyteller.lightcraft.R
import ai.storyteller.lightcraft.core.DevelopControl
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The engine's sliders of a sample, by the last part of their ids. */
private val sliderLabels = mapOf(
    "hueShift" to R.string.point_color_hue,
    "satShift" to R.string.point_color_saturation,
    "lumShift" to R.string.point_color_luminance,
    "variance" to R.string.point_color_variance,
    "range" to R.string.point_color_range,
    "hueRange" to R.string.point_color_hue_range,
    "satRange" to R.string.point_color_saturation_range,
    "lumRange" to R.string.point_color_luminance_range,
)

/**
 * Color › Point Color: the eyedropper (tap it, then a colour of the photo) and Done; the samples as
 * dots; then the picked one's sliders and its delete. Each change is a step of its own.
 */
@Composable
fun PointColorPanel(vm: AppViewModel, ed: EditorState) {
    val index = ed.selectedPointColor
    val sample = index?.let { ed.pointColors.getOrNull(it) }
    LazyColumn(Modifier.sheetList(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item(key = "header") {
            Row(Modifier.fillMaxWidth().hiddenWhileDragging().padding(top = 10.dp, start = 8.dp, end = 16.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                val armed = ed.picking == "point"
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .toggleable(armed, role = Role.Switch) { ed.picking = if (it) "point" else null }
                        .describedAs(stringResource(R.string.point_color_pick)),
                    contentAlignment = Alignment.Center,
                ) {
                    MdIcon(MdIcon.Colorize, null, tint = if (armed) Lc.selected else Lc.panelTextSoft, size = 22.dp)
                }
                LazyRow(Modifier.weight(1f).padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(ed.pointColors.indices.toList()) { i ->
                        SampleDot(Color(0xFF000000 or ed.pointColors[i].rgb.toLong()), i == index, stringResource(R.string.point_color_sample, i + 1)) { ed.selectedPointColor = i }
                    }
                }
                DoneButton {
                    ed.picking = null
                    ed.sub = null
                }
            }
        }
        if (sample == null) {
            item(key = "hint") {
                Text(stringResource(R.string.point_color_hint), color = Lc.panelText, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
            }
            return@LazyColumn
        }
        items(sample.controls, key = { it.id }) { c -> SampleSlider(vm, ed, index, c) }
        item(key = "delete") {
            Row(Modifier.fillMaxWidth().hiddenWhileDragging().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
                PanelButton(stringResource(R.string.point_color_delete), LcIcon.Trash) { vm.pointColor.delete() }
            }
        }
    }
}

/** A sample's swatch: a 24 dp dot, the picked one ringed. */
@Composable
private fun SampleDot(color: Color, selected: Boolean, name: String, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp, 48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick).describedAs(name),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(28.dp)) {
            drawCircle(color, 10.dp.toPx())
            if (selected) drawCircle(Color.White, 13.dp.toPx(), style = Stroke(2.dp.toPx()))
        }
    }
}

/** One of sample [index]'s sliders. */
@Composable
private fun SampleSlider(vm: AppViewModel, ed: EditorState, index: Int, control: DevelopControl) {
    val label = sliderLabels[control.id.substringAfterLast('.')]?.let { stringResource(it) } ?: control.label
    val named = control.copy(label = label)
    fun change(v: Double) {
        // shown at once, before the engine has it back
        ed.pointColors = ed.pointColors.mapIndexed { i, s ->
            if (i == index) s.copy(controls = s.controls.map { if (it.id == control.id) it.copy(value = v) else it }) else s
        }
        vm.onControlChange(named, v)
    }
    DevelopSlider(
        named,
        onChange = ::change,
        onFinished = vm::onControlChangeFinished,
        onReset = {
            change(control.defaultValue)
            vm.onControlChangeFinished()
        },
    )
}

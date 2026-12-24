package ai.storyteller.lightcraft.ui

import ai.storyteller.lightcraft.R
import ai.storyteller.lightcraft.core.DevelopControl
import ai.storyteller.lightcraft.core.RedEyeInfo
import ai.storyteller.lightcraft.core.SliderTrack
import ai.storyteller.lightcraft.core.ViewGeometry
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** A circle on the photo: its centre (0–1) and radius (a fraction of the long edge). */
data class EyeCircle(val x: Double, val y: Double, val radius: Double)

/** The circle a drag over an eye from [from] to [to] (screen points) spans: the drag is its diameter. */
fun draggedEye(map: ViewMap, from: Offset, to: Offset): EyeCircle {
    val (x, y) = map.photo((from + to) / 2f)
    return EyeCircle(x, y, ((to - from).getDistance() / 2f / map.radius(1.0)).toDouble())
}

/**
 * The corrections over the photo, one outline each: tap an eye or drag across it to correct it, tap
 * an outline to pick it.
 */
@Composable
fun RedEyeOverlay(vm: AppViewModel, ed: EditorState, geometry: ViewGeometry, imageSize: IntSize, modifier: Modifier) {
    // the drag in progress, from and to (screen pixels)
    var drag by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
    val eyes = ed.redEyes
    Canvas(
        modifier.pointerInput(geometry, imageSize, eyes) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val map = ViewMap(geometry, fittedRect(size, imageSize))
                var last = down.position
                var moved = false
                try {
                    while (true) {
                        val ev = awaitPointerEvent()
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                        // a second finger: the photo moves instead
                        if (ev.changes.count { it.pressed } > 1 || c.isConsumed) return@awaitEachGesture
                        if (!c.pressed) break
                        last = c.position
                        moved = moved || (last - down.position).getDistance() > viewConfiguration.touchSlop
                        if (moved) {
                            drag = down.position to last
                            c.consume()
                        }
                    }
                } finally {
                    drag = null
                }
                if (moved) {
                    val eye = draggedEye(map, down.position, last)
                    vm.redEye.add(eye.x, eye.y, eye.radius)
                    return@awaitEachGesture
                }
                val hit = eyes.indexOfLast { (map.screen(it.x, it.y) - down.position).getDistance() <= max(map.radius(max(it.rx, it.ry)), 24.dp.toPx()) }
                val (x, y) = map.photo(down.position)
                when {
                    hit >= 0 -> vm.redEye.select(hit)
                    x in 0.0..1.0 && y in 0.0..1.0 -> vm.redEye.add(x, y)
                }
            }
        },
    ) {
        val map = ViewMap(geometry, fittedRect(IntSize(size.width.toInt(), size.height.toInt()), imageSize))
        eyes.forEachIndexed { i, eye ->
            val selected = i == ed.selectedRedEye
            drawPath(
                outline(map, geometry, eye),
                if (selected) Color.White else Color.White.copy(alpha = 0.55f),
                style = Stroke(if (selected) 2.5.dp.toPx() else 1.5.dp.toPx()),
            )
        }
        drag?.let { (from, to) -> drawCircle(Color.White, (to - from).getDistance() / 2f, (from + to) / 2f, style = Stroke(1.5.dp.toPx())) }
    }
}

/** [eye]'s ellipse on screen: its radii lie along the photo's axes, which the view may turn or flip. */
private fun outline(map: ViewMap, geometry: ViewGeometry, eye: RedEyeInfo): Path {
    val long = max(geometry.width, geometry.height)
    return Path().apply {
        for (i in 0 until 48) {
            val t = 2 * PI * i / 48
            val p = map.screen(eye.x + eye.rx * long / geometry.width * cos(t), eye.y + eye.ry * long / geometry.height * sin(t))
            if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
        }
        close()
    }
}

/** Red Eye's panel: red or pet eyes, and the picked correction's settings and delete. Each change is a step of its own. */
@Composable
fun RedEyeSheet(vm: AppViewModel, ed: EditorState, modifier: Modifier) {
    val index = ed.selectedRedEye
    val eye = index?.let { ed.redEyes.getOrNull(it) }
    Column(modifier.padding(top = 8.dp)) {
        Tabs(listOf("red" to stringResource(R.string.red_eye_mode_red), "pet" to stringResource(R.string.red_eye_mode_pet)), if (ed.petEye) "pet" else "red") {
            vm.redEye.setPet(it == "pet")
        }
        LazyColumn(Modifier.sheetList(), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (eye == null) {
                item(key = "hint") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.red_eye_hint), color = Lc.panelText, fontFamily = Inter, fontSize = 14.sp)
                        val n = ed.redEyes.size
                        if (n > 0) Text(pluralStringResource(R.plurals.red_eye_count, n, n), color = Lc.panelTextSoft, fontFamily = Inter, fontSize = 13.sp)
                    }
                }
                return@LazyColumn
            }
            item(key = "pupil") { EyeSlider(vm, ed, index, "pupilSize", stringResource(R.string.red_eye_pupil_size), eye.pupilSize) { copy(pupilSize = it) } }
            item(key = "darken") { EyeSlider(vm, ed, index, "darken", stringResource(R.string.red_eye_darken), eye.darken) { copy(darken = it) } }
            if (eye.pet) {
                item(key = "catchlight") { SwitchRow(stringResource(R.string.red_eye_catchlight), eye.catchlight, inset = 20.dp) { vm.redEye.setCatchlight(it) } }
            }
            item(key = "delete") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    PanelButton(stringResource(R.string.common_delete), LcIcon.Trash) { vm.redEye.delete() }
                }
            }
        }
    }
}

/** A 0–100 setting of eye [index] (the engine's control `redEye.<index>.<field>`). */
@Composable
private fun EyeSlider(vm: AppViewModel, ed: EditorState, index: Int, field: String, label: String, value: Double, set: RedEyeInfo.(Double) -> RedEyeInfo) {
    val control = DevelopControl("redEye.$index.$field", label, "", "", 0.0, 100.0, 50.0, 1.0, 0u, value, SliderTrack.Plain)
    fun change(v: Double) {
        // shown at once, before the engine has it back
        ed.redEyes = ed.redEyes.mapIndexed { i, e -> if (i == index) e.set(v) else e }
        vm.onControlChange(control, v)
    }
    DevelopSlider(
        control,
        onChange = ::change,
        onFinished = vm::onControlChangeFinished,
        onReset = {
            change(control.defaultValue)
            vm.onControlChangeFinished()
        },
    )
}

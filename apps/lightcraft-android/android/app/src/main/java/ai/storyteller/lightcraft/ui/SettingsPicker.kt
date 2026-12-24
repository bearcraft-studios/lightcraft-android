package ai.storyteller.lightcraft.ui

import ai.storyteller.lightcraft.R
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A settings group as Copy Settings and Create Preset list it: [id] as the engine names it (`develop.copy`'s groups). */
data class SettingsChoice(val id: String, @StringRes val label: Int)

/** A line of the list: one group, or (more than one) a section that opens to its groups. */
data class SettingsSection(@StringRes val label: Int, val items: List<SettingsChoice>)

/** The engine's settings groups in the reference's sections and order. */
val settingsSections: List<SettingsSection> = listOf(
    SettingsSection(R.string.picker_group_profile, listOf(SettingsChoice("profile", R.string.picker_group_profile), SettingsChoice("treatment", R.string.picker_group_black_and_white))),
    SettingsSection(R.string.picker_group_light, listOf(SettingsChoice("light", R.string.picker_group_light), SettingsChoice("toneCurve", R.string.picker_group_curve))),
    SettingsSection(
        R.string.picker_group_color,
        listOf(
            SettingsChoice("whiteBalance", R.string.picker_group_white_balance),
            SettingsChoice("color", R.string.picker_group_vibrance_and_saturation),
            SettingsChoice("colorMixer", R.string.picker_group_color_mix),
            SettingsChoice("colorGrading", R.string.picker_group_color_grading),
        ),
    ),
    SettingsSection(R.string.picker_group_effects, listOf(SettingsChoice("effects", R.string.picker_group_effects), SettingsChoice("vignette", R.string.picker_group_vignette), SettingsChoice("grain", R.string.picker_group_grain))),
    SettingsSection(R.string.picker_group_detail, listOf(SettingsChoice("detail", R.string.picker_group_sharpening_and_noise_reduction))),
    SettingsSection(R.string.picker_group_optics, listOf(SettingsChoice("optics", R.string.picker_group_optics))),
    SettingsSection(R.string.picker_group_geometry, listOf(SettingsChoice("geometry", R.string.picker_group_geometry))),
    SettingsSection(R.string.picker_group_crop, listOf(SettingsChoice("crop", R.string.picker_group_crop))),
    SettingsSection(R.string.picker_group_masking, listOf(SettingsChoice("masks", R.string.picker_group_masking))),
    SettingsSection(R.string.picker_group_remove, listOf(SettingsChoice("spots", R.string.picker_group_healing), SettingsChoice("redEye", R.string.picker_group_red_eye))),
    SettingsSection(R.string.picker_group_calibration, listOf(SettingsChoice("calibration", R.string.picker_group_calibration))),
)

/** Every group id. */
val allSettingsGroups: Set<String> = settingsSections.flatMap { s -> s.items.map { it.id } }.toSet()

/** The groups copied unless chosen otherwise (the engine's `default_copy`: all but crop, masks and spot removal). */
val defaultSettingsGroups: Set<String> = allSettingsGroups - setOf("crop", "masks", "spots", "redEye")

/** How many of [section]'s groups are in [chosen], as the reference counts them (`2/4`). */
internal fun sectionCount(section: SettingsSection, chosen: Set<String>): String = "${section.items.count { it.id in chosen }}/${section.items.size}"

private val dialogFill = Color(0xFF1E1E1E)
private val optionText = Color(0xFFE8E8E8)
private val countText = Color(0xFF8A8A8A)

/**
 * The reference's settings picker (Copy Settings): a 56 dp bar with Cancel, its title (20 sp) and OK;
 * Select (All, Default, Modified, None); then each section with a check box (all, some or none of
 * its groups), its name (17 sp), how many of them are chosen and, for a section of several, a
 * chevron that opens it to its groups.
 */
@Composable
fun SettingsPickerPage(
    title: String,
    initial: Set<String>,
    modified: suspend () -> Set<String>,
    onDismiss: () -> Unit,
    header: (@Composable ColumnScope.() -> Unit)? = null,
    onDone: (Set<String>) -> Unit,
) {
    var chosen by remember { mutableStateOf(initial) }
    var open by remember { mutableStateOf<SettingsSection?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var modifiedGroups by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(Unit) { modifiedGroups = modified() }
    LcOverlay({ if (open != null) open = null else onDismiss() }, Alignment.TopCenter) {
        Column(Modifier.fillMaxSize().background(dialogFill).windowInsetsPadding(WindowInsets.systemBars)) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                val section = open
                if (section == null) {
                    BarButton(MdIcon.Close, stringResource(R.string.common_cancel), size = 56.dp, tint = Color.White, onClick = onDismiss)
                    Text(title, color = Color.White, fontFamily = Inter, fontSize = 20.sp, modifier = Modifier.padding(start = 8.dp).weight(1f))
                    BarButton(MdIcon.Check, stringResource(R.string.picker_ok), size = 56.dp, tint = Color.White) { onDone(chosen) }
                } else {
                    BarButton(MdIcon.ArrowBack, stringResource(R.string.common_back), size = 56.dp, tint = Color.White) { open = null }
                    Text(stringResource(section.label), color = Color.White, fontFamily = Inter, fontSize = 20.sp, modifier = Modifier.padding(start = 8.dp).weight(1f))
                }
            }
            val section = open
            if (section == null) {
                header?.invoke(this)
                // Select: all, the default groups, those this photo has changed, none
                Box(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp)) {
                    Row(
                        Modifier.clickable(role = Role.DropdownList) { selecting = true }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.picker_select), color = optionText, fontFamily = Inter, fontSize = 17.sp)
                        LcIcon(LcIcon.ChevronDown, null, tint = optionText, size = 18.dp, modifier = Modifier.padding(start = 6.dp))
                    }
                    LcMenu(expanded = selecting, onDismiss = { selecting = false }) {
                        listOf(
                            stringResource(R.string.picker_all) to allSettingsGroups,
                            stringResource(R.string.picker_default) to defaultSettingsGroups,
                            stringResource(R.string.picker_modified) to (modifiedGroups ?: emptySet()),
                            stringResource(R.string.picker_none) to emptySet(),
                        ).forEach { (label, groups) ->
                            MenuItem(label) {
                                selecting = false
                                chosen = groups
                            }
                        }
                    }
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(settingsSections, key = { it.label }) { s ->
                        val ids = s.items.map { it.id }.toSet()
                        val on = ids.count { it in chosen }
                        val several = s.items.size > 1
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button) { if (several) open = s else chosen = toggled(chosen, ids, on) }
                                .padding(start = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CheckBox(
                                when (on) {
                                    0 -> false
                                    ids.size -> true
                                    else -> null
                                },
                                stringResource(s.label),
                            ) { chosen = toggled(chosen, ids, on) }
                            Text(stringResource(s.label), color = optionText, fontFamily = Inter, fontSize = 17.sp, modifier = Modifier.weight(1f))
                            if (several) {
                                Text(sectionCount(s, chosen), color = countText, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 8.dp))
                                Box(Modifier.size(45.dp), contentAlignment = Alignment.Center) { MdIcon(MdIcon.ChevronRight, null, tint = countText, size = 24.dp) }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize().padding(top = 10.dp)) {
                    items(section.items, key = { it.id }) { item ->
                        val on = item.id in chosen
                        Row(
                            Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { chosen = if (on) chosen - item.id else chosen + item.id }.padding(start = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CheckBox(on, stringResource(item.label)) { chosen = if (on) chosen - item.id else chosen + item.id }
                            Text(stringResource(item.label), color = optionText, fontFamily = Inter, fontSize = 17.sp, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

/** A section's groups all chosen when some or none were, else none. */
private fun toggled(chosen: Set<String>, ids: Set<String>, on: Int): Set<String> = if (on == ids.size) chosen - ids else chosen + ids

/** A 45 dp check box: ticked, empty or (null) some of its section's groups. */
@Composable
private fun CheckBox(checked: Boolean?, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(45.dp).clickable(role = Role.Checkbox, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        MdIcon(
            when (checked) {
                true -> MdIcon.CheckBox
                false -> MdIcon.CheckBoxOutline
                null -> MdIcon.CheckBoxSome
            },
            null,
            tint = if (checked == false) countText else Lc.primary,
            size = 24.dp,
        )
    }
}

/**
 * Create Preset, as the reference's: the settings picker titled New Preset, its name (hint "Untitled
 * Preset", a clear button) and its group (the user's groups, User Presets first, or a new one) over
 * the settings.
 */
@Composable
fun CreatePresetPage(vm: AppViewModel, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    val nameLabel = stringResource(R.string.picker_preset_name)
    val untitled = stringResource(R.string.picker_untitled_preset)
    val groups = remember(vm.presets) { (listOf("User Presets") + vm.presets.filter { !it.builtin }.map { it.group }).distinct() }
    var group by remember { mutableStateOf(groups.first()) }
    var choosing by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        NameDialog(stringResource(R.string.picker_new_preset_group), stringResource(R.string.picker_create), onDismiss = { naming = false }) { g ->
            naming = false
            if (g.isNotBlank()) group = g.trim()
        }
    }
    SettingsPickerPage(
        stringResource(R.string.picker_new_preset),
        defaultSettingsGroups,
        modified = { vm.modifiedGroups() },
        onDismiss = onDismiss,
        header = {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(stringResource(R.string.picker_preset_name), color = Color(0xFF999999), fontFamily = Inter, fontSize = 15.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(
                        name,
                        { name = it },
                        singleLine = true,
                        textStyle = TextStyle(color = optionText, fontFamily = Inter, fontSize = 17.sp),
                        cursorBrush = SolidColor(Lc.primary),
                        modifier = Modifier.weight(1f).padding(vertical = 10.dp).semantics { contentDescription = nameLabel },
                        decorationBox = { inner ->
                            Box {
                                if (name.isEmpty()) Text(stringResource(R.string.picker_untitled_preset), color = countText, fontFamily = Inter, fontSize = 17.sp)
                                inner()
                            }
                        },
                    )
                    if (name.isNotEmpty()) BarButton(MdIcon.Close, stringResource(R.string.picker_clear_the_name), size = 40.dp, iconSize = 18.dp, tint = countText) { name = "" }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF393939)))
            }
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                Text(stringResource(R.string.picker_preset_group), color = Color(0xFF999999), fontFamily = Inter, fontSize = 15.sp)
                Box {
                    Row(Modifier.clickable(role = Role.DropdownList) { choosing = true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(group, color = optionText, fontFamily = Inter, fontSize = 17.sp)
                        LcIcon(LcIcon.ChevronDown, null, tint = optionText, size = 18.dp, modifier = Modifier.padding(start = 6.dp))
                    }
                    LcMenu(expanded = choosing, onDismiss = { choosing = false }) {
                        groups.forEach { g ->
                            MenuItem(g) {
                                choosing = false
                                group = g
                            }
                        }
                        MenuItem(stringResource(R.string.picker_new_preset_group)) {
                            choosing = false
                            naming = true
                        }
                    }
                }
            }
        },
    ) { chosen ->
        onDismiss()
        vm.createPreset(name.ifBlank { untitled }, group, chosen)
    }
}

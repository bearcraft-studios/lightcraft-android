package ai.storyteller.lightcraft.ui

import ai.storyteller.lightcraft.LightcraftApplication
import ai.storyteller.lightcraft.R
import ai.storyteller.lightcraft.core.AlbumInfo
import ai.storyteller.lightcraft.core.Choice
import ai.storyteller.lightcraft.core.DevelopControl
import ai.storyteller.lightcraft.core.ImageSize
import ai.storyteller.lightcraft.core.ImportReport
import ai.storyteller.lightcraft.core.LibraryOverview
import ai.storyteller.lightcraft.core.MobileSession
import ai.storyteller.lightcraft.core.PhotoFlag
import ai.storyteller.lightcraft.core.PhotoInfo
import ai.storyteller.lightcraft.core.PresetInfo
import ai.storyteller.lightcraft.core.ProfileEntry
import ai.storyteller.lightcraft.core.engineVersion
import ai.storyteller.lightcraft.core.whiteBalanceModes
import ai.storyteller.lightcraft.engine.DevicePhoto
import ai.storyteller.lightcraft.engine.Engine
import ai.storyteller.lightcraft.engine.PhotoFiles
import ai.storyteller.lightcraft.engine.toImageBitmap
import android.app.Application
import android.net.Uri
import android.os.StatFs
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Apply from previous's Basics: the basic adjustments (white balance, tone and presence), as settings groups. */
private val BASIC_GROUPS = listOf("treatment", "profile", "whiteBalance", "light", "color", "effects")

/** The long edge of a choice's preview in the Reset and Apply from previous menus (px). */
private const val CHOICE_EDGE = 180

class AppViewModel(app: Application) : AndroidViewModel(app) {
    internal val lightcraft = app as LightcraftApplication

    var engine by mutableStateOf<Engine?>(null)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    var photos by mutableStateOf<List<PhotoInfo>>(emptyList())
        private set
    var importing by mutableStateOf(false)
        internal set
    var editor by mutableStateOf<EditorState?>(null)
        private set
    var presets by mutableStateOf<List<PresetInfo>>(emptyList())
        private set
    var profiles by mutableStateOf<List<ProfileEntry>>(emptyList())
        private set
    val wbModes: List<Choice> = runCatching { whiteBalanceModes() }.getOrDefault(emptyList())

    private val prefs = app.getSharedPreferences("library", Application.MODE_PRIVATE)

    /** What the grid shows (the title's menu). */
    var view by mutableStateOf(LibraryView.ALL)
        private set

    /** The filter sheet's choices and the search words. */
    var filter by mutableStateOf(LibraryFilter())
        private set

    /** A search is being typed (its sent words are the filter's; the Gallery tab has no search). */
    var searching by mutableStateOf(false)

    /** The sort sheet's key (as the engine names it) and direction. */
    var sortKey by mutableStateOf("captureDate")
        private set
    var newestFirst by mutableStateOf(true)
        private set

    /** View options, kept between launches: a justified or a square grid, and its segments. */
    var justified by mutableStateOf(prefs.getBoolean("justified", true))
        private set
    var segmentBy by mutableStateOf(prefs.getString("segmentBy", "none") ?: "none")
        private set

    /** The profiles starred as favourites (by id), kept between launches: the reference's Favorites group. */
    var favoriteProfiles by mutableStateOf(prefs.getStringSet("favoriteProfiles", null)?.toSet() ?: setOf("lc.color", "lc.mono"))
        private set

    fun toggleFavoriteProfile(id: String) {
        val next = if (id in favoriteProfiles) favoriteProfiles - id else favoriteProfiles + id
        favoriteProfiles = next
        prefs.edit().putStringSet("favoriteProfiles", next).apply()
    }

    /** What the editor shows over the photo (its View options): `none`, `info` (where the photo is, its name and date) or `histogram`, kept between launches. */
    var viewOverlay by mutableStateOf(prefs.getString("viewOverlay", "none") ?: "none")
        private set

    fun showOverlay(overlay: String) {
        viewOverlay = overlay
        prefs.edit().putString("viewOverlay", overlay).apply()
    }

    /** Which profiles the browser shows (its More sheet): `all`, `color` or `bw`, kept between launches. */
    var profileFilter by mutableStateOf(prefs.getString("profileFilter", "all") ?: "all")
        private set

    fun filterProfiles(filter: String) {
        profileFilter = filter
        prefs.edit().putString("profileFilter", filter).apply()
    }

    /** The profile groups Manage Profiles hides from the browser, kept between launches. */
    var hiddenProfileGroups by mutableStateOf(prefs.getStringSet("hiddenProfileGroups", null)?.toSet() ?: emptySet())
        private set

    /** Preset groups hidden by Manage Presets, kept between launches. */
    var hiddenPresetGroups by mutableStateOf(prefs.getStringSet("hiddenPresetGroups", null)?.toSet() ?: emptySet())
        private set

    fun hidePresetGroups(groups: Set<String>) {
        hiddenPresetGroups = groups
        prefs.edit().putStringSet("hiddenPresetGroups", groups).apply()
    }

    fun hideProfileGroups(groups: Set<String>) {
        hiddenProfileGroups = groups
        prefs.edit().putStringSet("hiddenProfileGroups", groups).apply()
    }

    /** How large the grid's photos are: one of [GRID_SIZES] (pinched in or out a step at a time), kept between launches. */
    var gridSize by mutableIntStateOf(prefs.getInt("gridSize", 2).coerceIn(0, GRID_SIZES.lastIndex))
        private set

    fun stepGridSize(by: Int) {
        val next = (gridSize + by).coerceIn(0, GRID_SIZES.lastIndex)
        if (next == gridSize) return
        gridSize = next
        prefs.edit().putInt("gridSize", next).apply()
    }

    /** Ratings, flags and the edited mark on the grid's cells: off, clean cells, as the reference app (it has no switch for them). */
    val showBadges = false

    /** What Save a copy and Share write (the export sheet's choices). */
    var exportChoice by mutableStateOf(loadExportChoice())
        private set

    private fun loadExportChoice(): ExportChoice =
        // (an Original remembered by an earlier version starts from the default file type instead, see export)
        ExportChoice.fromPrefs(prefs.getString("export", null)).let { if (it.format == "original") it.copy(format = ExportChoice().format) else it }

    /** [ed]'s photo exported small as [choice] asks (its watermark, say), for a preview (null: it failed). */
    suspend fun exportPreview(ed: EditorState, choice: ExportChoice): ImageBitmap? {
        val e = engine ?: return null
        val options = JSONObject(choice.copy(format = "jpeg", dimensions = "custom", customEdge = 1200, quality = 85).json()).toString()
        return runCatching {
            val file = withContext(e.viewRenders) { e.session.export(ed.photoId, options) }
            withContext(Dispatchers.Default) { android.graphics.BitmapFactory.decodeByteArray(file.bytes, 0, file.bytes.size)?.asImageBitmap() }
        }.getOrNull()
    }

    /** The export presets: LightCraft's and yours (`export.presets`): name, built in, and their `app.export` params. */
    suspend fun exportPresets(): List<Triple<String, Boolean, JSONObject>> {
        val e = engine ?: return emptyList()
        return runCatching {
            val a = JSONArray(e.command { execute("export.presets", "{}") })
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i) }.map { Triple(it.optString("name"), it.optBoolean("builtin"), it.optJSONObject("params") ?: JSONObject()) }
        }.getOrDefault(emptyList())
    }

    /** Save the export page's settings as preset [name] (one of yours of that name is replaced). */
    fun saveExportPreset(name: String, choice: ExportChoice, done: () -> Unit) {
        val e = engine ?: return
        if (name.isBlank()) return
        viewModelScope.launch {
            runCatching { e.command { execute("export.savePreset", JSONObject().put("name", name.trim()).put("params", JSONObject(choice.json())).toString()) } }
                .onSuccess {
                    say(str(R.string.export_preset_saved, name.trim()))
                    done()
                }
                .onFailure { say(it.message) }
        }
    }

    fun deleteExportPreset(name: String, done: () -> Unit) {
        val e = engine ?: return
        viewModelScope.launch {
            runCatching { e.command { execute("export.deletePreset", JSONObject().put("name", name).toString()) } }
                .onSuccess { done() }
                .onFailure { say(it.message) }
        }
    }

    /** A watermark graphic from the phone, copied into the app's files; [done] gets its path. */
    fun stageWatermark(uri: Uri, done: (String) -> Unit) {
        viewModelScope.launch {
            val dir = File(getApplication<Application>().filesDir, "watermarks")
            val file = withContext(Dispatchers.IO) { PhotoFiles.stage(getApplication(), listOf(uri), dir).firstOrNull() }
            if (file == null) say(str(R.string.export_picture_unreadable)) else done(file.absolutePath)
        }
    }

    /** Counts of the library's views, the albums and what the filter can pick from. */
    var overview by mutableStateOf<LibraryOverview?>(null)
        private set

    /** The home screen's tab: `device` (the phone's gallery) or `library` (LightCraft's), kept between launches. */
    var homeTab by mutableStateOf(prefs.getString("homeTab", "library") ?: "library")
        private set

    /** Select mode (batch edit): the photos picked, by id. */
    var selecting by mutableStateOf(false)
        internal set
    var selected by mutableStateOf<Set<ULong>>(emptySet())
        private set

    /** Grid thumbnails by photo and look (an edit is a new key). */
    val thumbnails = BitmapCache(48 shl 20)

    /** Preset and profile previews of the edited photo. */
    private val looks = BitmapCache(32 shl 20)
    val messages = Channel<UiMessage>(Channel.BUFFERED)

    // the parts of the screens with work of their own
    val gallery = DeviceGallery(this, prefs)
    val masking = MaskEditor(this, prefs)
    val cropping = CropEditor(this)
    val spots = SpotEditor(this)
    val redEye = RedEyeEditor(this)
    val pointColor = PointColorEditor(this)
    val merger = PhotoMerger(this)
    val renderer = ViewRenderer(this)
    val slides = SlideshowPlayer(this, prefs)

    init {
        viewModelScope.launch {
            lightcraft.engine.await()
                .onSuccess { e ->
                    engine = e
                    e.problem?.let { say(str(R.string.library_open_failed_demo, it)) }
                    // the order the library was left in (the engine keeps it with the library)
                    runCatching { JSONObject(e.command { execute("library.state", "") }).optJSONObject("sort") }.getOrNull()?.let {
                        newestFirst = !it.optBoolean("ascending", false)
                        sortKey = it.optString("key", "captureDate").takeIf { k -> sortKeys.any { (id, _) -> id == k } } ?: "captureDate"
                    }
                    refreshPhotos()
                    runCatching { e.command { presets() to profiles() } }.onSuccess { (pr, pf) ->
                        presets = pr
                        profiles = pf
                    }
                    launch { renderer.renderDetails(e) }
                    renderer.renderViews(e)
                }
                .onFailure { loadError = it.message ?: it.toString() }
        }
    }

    internal fun say(text: String?, actionLabel: String? = null, action: (() -> Unit)? = null) {
        messages.trySend(UiMessage(text ?: str(R.string.common_something_went_wrong), actionLabel, action))
    }

    /**
     * [text] with an Undo for the step whose mark is [depth] (`historyDepth()` right after it): it
     * takes back that step, never a later one.
     */
    private fun sayUndoable(text: String, depth: ULong) {
        val e = engine ?: return
        say(text, str(R.string.common_undo)) {
            viewModelScope.launch {
                val undone = runCatching { e.command { undoAt(depth) } }.getOrDefault(false)
                if (!undone) say(str(R.string.common_cant_undo_now))
                refreshPhotos()
            }
        }
    }

    internal suspend fun refreshPhotos() {
        val e = engine ?: return
        runCatching { e.command { photos() to libraryOverview() } }.onSuccess { (p, o) ->
            photos = p
            overview = o
            // photos that left the view leave the selection
            if (selected.isNotEmpty()) selected = selected.intersect(p.map { it.id }.toSet())
        }
    }

    /** The size [ed]'s photo exports at with [choice], its crop and size applied (null: unknown). */
    suspend fun exportSize(ed: EditorState, choice: ExportChoice): ImageSize? {
        val e = engine ?: return null
        return runCatching { e.command { exportSize(ed.photoId, choice.json()) } }.getOrNull()
    }

    /** A photo by id (an album's cover, say), when the library has it. */
    suspend fun photoInfo(id: ULong): PhotoInfo? {
        val e = engine ?: return null
        return runCatching { e.command { photo(id) } }.getOrNull()
    }

    fun thumbnailKey(p: PhotoInfo) = "${p.id}:${p.settingsHash}"

    suspend fun thumbnail(photo: PhotoInfo): ImageBitmap? {
        val e = engine ?: return null
        return thumbnails.load(thumbnailKey(photo)) {
            withContext(e.thumbnails) {
                runCatching { e.session.renderThumbnail(photo.id, THUMB_EDGE.toUInt()).toImageBitmap() }.getOrNull()
            }
        }
    }

    fun presetKey(p: PhotoInfo, preset: String) = "preset:${p.id}:${p.settingsHash}:$preset"

    fun profileKey(p: PhotoInfo, profile: String) = "profile:${p.id}:${p.settingsHash}:$profile"

    fun peekLook(key: String): ImageBitmap? = looks.peek(key)

    /** The edited photo with preset [preset] applied, as the preset browser shows it. */
    suspend fun presetPreview(photo: PhotoInfo, preset: String): ImageBitmap? {
        val e = engine ?: return null
        return looks.load(presetKey(photo, preset)) {
            withContext(e.looks) {
                runCatching { e.session.renderPresetThumbnail(photo.id, preset, LOOK_EDGE.toUInt()).toImageBitmap() }.getOrNull()
            }
        }
    }

    /** The edited photo with profile [profile] instead of its own. */
    suspend fun profilePreview(photo: PhotoInfo, profile: String): ImageBitmap? {
        val e = engine ?: return null
        return looks.load(profileKey(photo, profile)) {
            withContext(e.looks) {
                runCatching { e.session.renderProfileThumbnail(photo.id, profile, LOOK_EDGE.toUInt()).toImageBitmap() }.getOrNull()
            }
        }
    }

    // ------------------------------------------------------------------ library

    /** Import picked or shared documents: copied next to the library, then moved into it. */
    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        importFiles { e -> PhotoFiles.stage(getApplication(), uris, e.stagingDir) }
    }

    /**
     * Profiles picked from the phone's files (`.cube` looks, or zips of them): copied into the
     * library's profiles (the engine's `profile.import`), each in its group, then listed.
     */
    fun importProfiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val e = lightcraft.engine.await().getOrNull() ?: return@launch
            val dir = File(getApplication<Application>().cacheDir, "profile-import")
            val result = runCatching {
                val files = withContext(Dispatchers.IO) { PhotoFiles.stage(getApplication(), uris, dir) }
                if (files.isEmpty()) error(str(R.string.import_files_unreadable))
                try {
                    JSONObject(e.command { execute("profile.import", JSONObject().put("paths", JSONArray(files.map { it.absolutePath })).toString()) })
                } finally {
                    withContext(Dispatchers.IO) { files.forEach { it.delete() } }
                }
            }
            result.onSuccess { r ->
                runCatching { e.command { profiles() } }.onSuccess { profiles = it }
                val done = r.optJSONArray("imported")?.length() ?: 0
                val failed = r.optJSONArray("failed")?.length() ?: 0
                say(
                    when {
                        done == 0 -> str(R.string.profiles_none_imported)
                        failed > 0 -> quantity(R.plurals.profiles_imported_partly, done, failed)
                        else -> quantity(R.plurals.profiles_imported, done)
                    },
                )
            }.onFailure { say(str(R.string.import_failed, it.message)) }
        }
    }

    /** Import Presets: preset files (and zips and folders of them) staged and read in, in their own groups. */
    fun importPresets(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val e = lightcraft.engine.await().getOrNull() ?: return@launch
            val dir = File(getApplication<Application>().cacheDir, "preset-import")
            val result = runCatching {
                val files = withContext(Dispatchers.IO) { PhotoFiles.stage(getApplication(), uris, dir) }
                if (files.isEmpty()) error(str(R.string.import_files_unreadable))
                try {
                    JSONObject(e.command { execute("preset.import", JSONObject().put("paths", JSONArray(files.map { it.absolutePath })).toString()) })
                } finally {
                    withContext(Dispatchers.IO) { files.forEach { it.delete() } }
                }
            }
            result.onSuccess { r ->
                runCatching { e.command { presets() } }.onSuccess { presets = it }
                val done = r.optJSONArray("imported")?.length() ?: 0
                val failed = r.optJSONArray("failed")?.length() ?: 0
                say(
                    when {
                        done == 0 -> str(R.string.presets_none_imported)
                        failed > 0 -> quantity(R.plurals.presets_imported_partly, done, failed)
                        else -> quantity(R.plurals.presets_imported, done)
                    },
                )
            }.onFailure { say(str(R.string.import_failed, it.message)) }
        }
    }

    /** A preset command (`preset.update`, `.rename`, `.move`, `.delete`), then the presets read again. */
    private fun presetCommand(command: String, params: JSONObject, done: String? = null) {
        val e = engine ?: return
        viewModelScope.launch {
            runCatching { e.command { execute(command, params.toString()); presets() } }
                .onSuccess {
                    presets = it
                    done?.let { text -> say(text) }
                }
                .onFailure { say(it.message) }
        }
    }

    fun updatePreset(id: String) = presetCommand("preset.update", JSONObject().put("id", id), str(R.string.presets_updated))

    fun renamePreset(id: String, name: String) {
        if (name.isNotBlank()) presetCommand("preset.rename", JSONObject().put("id", id).put("name", name.trim()))
    }

    fun movePreset(id: String, group: String) {
        if (group.isNotBlank()) presetCommand("preset.move", JSONObject().put("id", id).put("group", group.trim()))
    }

    fun deletePreset(id: String) = presetCommand("preset.delete", JSONObject().put("id", id), str(R.string.presets_deleted))

    /** A photo the camera app has just written to [file] (one of ours): moved into the library. */
    fun importShot(file: File) = importFiles { listOf(file) }

    /** Whether Import asks where to (the library, or an album too): only once the library has an album. */
    val importAsksAlbum: Boolean get() = overview?.albums.orEmpty().any { !it.smart && !it.folder }

    /** Open a photo picked with another app (or the system's picker) from the Gallery tab's folders, as a gallery photo. */
    fun openPickedPhoto(uri: Uri) {
        val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "photo"
        openDevicePhoto(DevicePhoto(-1L, uri, name, System.currentTimeMillis(), 1.0, ""))
    }

    /** Something to tell the person, from outside the view model (the camera couldn't open, say). */
    fun tell(text: String) = say(text)

    internal fun str(@StringRes id: Int, vararg args: Any?): String = getApplication<Application>().getString(id, *args)

    internal fun quantity(@PluralsRes id: Int, n: Int, vararg args: Any?): String = getApplication<Application>().resources.getQuantityString(id, n, n, *args)

    internal fun importFiles(album: ULong? = null, duplicates: Boolean = false, stage: (Engine) -> List<File>) {
        viewModelScope.launch {
            val e = lightcraft.engine.await().getOrNull() ?: return@launch
            importing = true
            val result = runCatching {
                val files = withContext(Dispatchers.IO) { stage(e) }
                if (files.isEmpty()) error(str(R.string.import_files_unreadable))
                try {
                    e.command { `import`(files.map { it.absolutePath }, true, duplicates) }
                } finally {
                    // duplicates and failures stay where they were copied: tidy up
                    withContext(Dispatchers.IO) { files.forEach { it.delete() } }
                }
            }
            // into the album too: the new photos and the ones the library already had
            val added = result.getOrNull()?.let { r -> (r.imported + r.existing).distinct() }.orEmpty()
            if (album != null && added.isNotEmpty()) {
                val ids = JSONArray(added.map { it.toLong() })
                runCatching {
                    e.command {
                        execute("library.select", JSONObject().put("ids", ids).toString())
                        execute("album.addPhotos", JSONObject().put("id", album.toLong()).put("ids", ids).toString())
                    }
                }.onFailure { say(it.message) }
            }
            importing = false
            refreshPhotos()
            result.onSuccess { r ->
                val name = album?.let { id -> overview?.albums?.firstOrNull { it.id == id }?.name }
                val summary = importSummary(r)
                say(name?.let { str(R.string.import_into_album, summary, it) } ?: summary)
            }.onFailure { say(str(R.string.import_failed, it.message)) }
        }
    }

    // ------------------------------------------------------------------ the phone's gallery

    fun showHomeTab(tab: String) {
        homeTab = tab
        prefs.edit().putString("homeTab", tab).apply()
        endSelecting()
        if (tab == "device") gallery.refreshDevice()
    }

    /**
     * Open a photo of the phone's gallery in the editor. LightCraft edits what's in its library, so
     * a copy goes in first (opened again, the same copy is found); left untouched, that copy is
     * taken out again, as the reference app keeps a gallery photo only once it's edited.
     */
    fun openDevicePhoto(p: DevicePhoto) {
        val e = engine ?: return
        if (importing) return
        viewModelScope.launch {
            importing = true
            val result = runCatching {
                val files = withContext(Dispatchers.IO) { PhotoFiles.stage(getApplication(), listOf(p.uri), e.stagingDir) }
                if (files.isEmpty()) error(str(R.string.import_it_unreadable))
                try {
                    e.command { `import`(files.map { it.absolutePath }, true, false) }
                } finally {
                    withContext(Dispatchers.IO) { files.forEach { it.delete() } }
                }
            }
            importing = false
            val report = result.getOrElse {
                say(str(R.string.common_cant_open, p.name, it.message))
                return@launch
            }
            val added = report.imported.firstOrNull()
            val id = added ?: report.existing.firstOrNull()
            if (id == null) {
                say(str(R.string.common_cant_open, p.name, report.failed.firstOrNull() ?: str(R.string.import_lightcraft_cant_read_it)))
                return@launch
            }
            refreshPhotos()
            val info = runCatching { e.command { photo(id) } }.getOrNull() ?: return@launch
            openEditor(info, DeviceOrigin(p, added != null))
        }
    }

    /**
     * A photo another app opened or edited with LightCraft: into the editor as a gallery photo is (a
     * copy goes into the library, taken out again if it's left untouched), once the engine is up.
     */
    fun openSharedPhoto(uri: Uri) {
        viewModelScope.launch {
            lightcraft.engine.await().getOrNull() ?: return@launch
            // the view model takes the engine a moment after it's up
            repeat(100) { if (engine == null) kotlinx.coroutines.delay(50) }
            val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "photo"
            showHomeTab("library")
            openDevicePhoto(DevicePhoto(-1L, uri, name, System.currentTimeMillis(), 1.0, ""))
        }
    }

    /** Leaving [ed]: a gallery photo's copy that this visit added and that wasn't touched goes again. */
    private suspend fun discardUntouched(ed: EditorState) {
        val origin = ed.device ?: return
        if (!origin.added) return
        val e = engine ?: return
        val info = runCatching { e.command { photo(ed.photoId) } }.getOrNull() ?: return
        if (info.edited || info.rating > 0u || info.flag != PhotoFlag.UNFLAGGED) return
        runCatching { e.command { discardPhoto(ed.photoId) } }
        refreshPhotos()
    }

    /** Show [v] (a view of the library or an album); the filter stays. */
    fun showView(v: LibraryView, afterLoad: (() -> Unit)? = null) {
        val e = engine ?: return
        view = v
        endSelecting()
        val source = JSONObject().put(
            "kind",
            when (v.kind) {
                "recentlyAdded" -> "recentlyAdded"
                "deleted" -> "recentlyDeleted"
                "album" -> "album"
                else -> "all"
            },
        )
        v.albumId?.let { source.put("id", it.toLong()) }
        viewModelScope.launch {
            runCatching { e.command { execute("library.source", source.toString()) } }.onFailure { say(it.message) }
            applyFilter()
            afterLoad?.invoke()
        }
    }

    fun updateFilter(f: LibraryFilter) {
        filter = f
        viewModelScope.launch { applyFilter() }
    }

    /** The filter sheet's choices, the search words and the view's own condition (edited or not), as one engine filter. */
    private suspend fun applyFilter() {
        val e = engine ?: return
        val f = filter
        val json = JSONObject()
        if (f.rating > 0) json.put("rating", f.rating).put("ratingOp", f.ratingOp)
        f.flag?.let { json.put("flag", it) }
        f.kind?.let { json.put("kind", it) }
        f.camera?.let { json.put("camera", it) }
        f.person?.let { json.put("person", it) }
        f.place?.let { json.put("place", it) }
        f.keyword?.let { json.put("keyword", it) }
        if (f.text.isNotBlank()) json.put("text", f.text.trim())
        val edited = f.edited ?: when (view.kind) {
            "edited" -> true
            "unedited" -> false
            else -> null
        }
        edited?.let { json.put("edited", it) }
        runCatching {
            e.command {
                execute("library.clearFilter", "{}")
                if (json.length() > 0) execute("library.filter", json.toString())
            }
        }.onFailure { say(it.message) }
        refreshPhotos()
    }

    /** Sort by [key] (the sort sheet's keys), keeping the direction. */
    fun sortBy(key: String) {
        sortKey = key
        applySort()
    }

    /** The sort sheet's Reverse order. */
    fun reverseSort() {
        newestFirst = !newestFirst
        applySort()
    }

    private fun applySort() {
        val e = engine ?: return
        val params = JSONObject().put("key", sortKey).put("ascending", !newestFirst).put("group", "none").toString()
        viewModelScope.launch {
            runCatching { e.command { execute("library.sort", params) } }.onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    fun setJustifiedGrid(on: Boolean) {
        justified = on
        prefs.edit().putBoolean("justified", on).apply()
    }

    /** `none`, `year`, `month`, `day` or `hour`. */
    fun setSegments(unit: String) {
        segmentBy = unit
        prefs.edit().putString("segmentBy", unit).apply()
    }

    /** A new album named [name], with the selected photos in it when selecting. */
    fun createAlbum(name: String) {
        val e = engine ?: return
        if (name.isBlank()) return
        val ids = selected.toList()
        viewModelScope.launch {
            runCatching {
                e.command {
                    val made = JSONObject(execute("album.create", JSONObject().put("name", name.trim()).toString()))
                    val id = made.optLong("id", -1L)
                    if (ids.isNotEmpty() && id >= 0) {
                        val list = JSONArray(ids.map { it.toLong() })
                        execute("library.select", JSONObject().put("ids", list).toString())
                        execute("album.addPhotos", JSONObject().put("id", id).put("ids", list).toString())
                    }
                }
            }.onSuccess {
                // made from the selection: done with it, as when adding to an album
                if (ids.isNotEmpty()) endSelecting()
                say(str(R.string.library_album_created, name.trim()))
            }.onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    /** Rename album [a]; the title follows when it's the album on show. */
    fun renameAlbum(a: AlbumInfo, name: String) {
        val e = engine ?: return
        val n = name.trim()
        if (n.isEmpty() || n == a.name) return
        viewModelScope.launch {
            runCatching { e.command { execute("album.rename", JSONObject().put("id", a.id.toLong()).put("name", n).toString()) } }
                .onSuccess { if (view.albumId == a.id) view = LibraryView.album(a.id, n) }
                .onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    /**
     * Delete album [a] (a folder: with everything in it): the photos stay in the library, and Undo
     * brings it all back. When the album on show goes, the view goes to all photos.
     */
    fun deleteAlbum(a: AlbumInfo) {
        val e = engine ?: return
        val gone = albumTree(a.id)
        viewModelScope.launch {
            runCatching {
                e.command {
                    execute("album.delete", JSONObject().put("id", a.id.toLong()).put("contents", a.folder).toString())
                    historyDepth()
                }
            }
                .onSuccess { depth ->
                    if (view.albumId in gone) showView(LibraryView.ALL)
                    sayUndoable(str(R.string.library_deleted_named, a.name), depth)
                }
                .onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    /** The open photo's metadata for Info and rating (null until read). */
    var photoMeta by mutableStateOf<PhotoMeta?>(null)
        private set

    /** The library's import defaults (`library.preferences ▸ import`): a raw preset, a copyright; null until read. */
    var importDefaults by mutableStateOf<JSONObject?>(null)
        private set

    fun loadImportDefaults() = importPreferences(JSONObject())

    /** Change the import defaults: [import] holds what changes (`rawPreset`: an id or `default`, `copyright`). */
    fun changeImportDefaults(import: JSONObject) = importPreferences(JSONObject().put("import", import))

    private fun importPreferences(params: JSONObject) {
        val e = engine ?: return
        viewModelScope.launch {
            runCatching { JSONObject(e.command { execute("library.preferences", params.toString()) }) }
                .onSuccess { importDefaults = it.optJSONObject("import") ?: JSONObject() }
                .onFailure { say(it.message) }
        }
    }

    /** The photo [photoMeta] is of. */
    var photoMetaOf by mutableStateOf<ULong?>(null)
        private set

    /** Which of File Info's five sets of lines shows (a tap on it goes to the next), kept between launches. */
    var fileInfoVariant by mutableStateOf(prefs.getInt("fileInfoVariant", 0).coerceIn(0, 4))
        private set

    fun nextFileInfo() {
        fileInfoVariant = (fileInfoVariant + 1) % 5
        prefs.edit().putInt("fileInfoVariant", fileInfoVariant).apply()
    }

    fun loadPhotoMeta() {
        val ed = editor ?: return
        val e = engine ?: return
        viewModelScope.launch {
            runCatching { e.command { execute("photo.inspect", JSONObject().put("id", ed.photoId.toLong()).toString()) } }
                .onSuccess { json ->
                    if (editor === ed) {
                        photoMeta = parsePhotoMeta(json)
                        photoMetaOf = ed.photoId
                    }
                }
                .onFailure { say(it.message) }
        }
    }

    /** Info and rating's metadata: the open photo's [field] (`title`, `caption` or `copyright`) set to [value]. */
    fun setPhotoMeta(field: String, value: String) = writePhotoMeta(JSONObject().put(field, value.trim()))

    /** The open photo's keywords replaced by [keywords]. */
    fun setPhotoKeywords(keywords: List<String>) = writePhotoMeta(JSONObject().put("keywords", JSONArray(keywords)))

    private fun writePhotoMeta(params: JSONObject) {
        val ed = editor ?: return
        val e = engine ?: return
        params.put("ids", JSONArray(listOf(ed.photoId.toLong())))
        viewModelScope.launch {
            runCatching { e.command { execute("photo.setMeta", params.toString()) } }
                .onSuccess { loadPhotoMeta() }
                .onFailure { say(it.message) }
        }
    }

    /** Organize: the open photo added to [album] (one undo step). */
    fun addOpenPhotoToAlbum(album: AlbumInfo) {
        val ed = editor ?: return
        val e = engine ?: return
        viewModelScope.launch {
            runCatching {
                e.command {
                    execute("album.addPhotos", JSONObject().put("id", album.id.toLong()).put("ids", JSONArray(listOf(ed.photoId.toLong()))).toString())
                    history()
                }
            }
                .onSuccess {
                    ed.history = it
                    say(str(R.string.library_added_to, album.name))
                }
                .onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    /** Organize's Move to album: the open photo out of the album on show and into [album] (one step). */
    fun moveOpenPhotoToAlbum(album: AlbumInfo) {
        val ed = editor ?: return
        val e = engine ?: return
        val from = view.albumId ?: return addOpenPhotoToAlbum(album)
        viewModelScope.launch {
            runCatching {
                e.command {
                    val ids = JSONArray(listOf(ed.photoId.toLong()))
                    beginAdjustment("Move to Album")
                    try {
                        execute("album.addPhotos", JSONObject().put("id", album.id.toLong()).put("ids", ids).toString())
                        execute("album.removePhotos", JSONObject().put("id", from.toLong()).put("ids", ids).toString())
                    } finally {
                        endAdjustment()
                    }
                    history()
                }
            }
                .onSuccess {
                    ed.history = it
                    say(str(R.string.library_moved_to, album.name))
                }
                .onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    /** Album or folder [id] and everything inside it. */
    fun albumTree(id: ULong): Set<ULong> {
        val all = overview?.albums.orEmpty()
        val tree = linkedSetOf(id)
        var i = 0
        while (i < tree.size) {
            val parent = tree.elementAt(i++)
            all.filter { it.parent == parent }.forEach { tree += it.id }
        }
        return tree
    }

    /** The photo in the editor becomes the cover of the album on show. */
    fun useAsAlbumCover() {
        val ed = editor ?: return
        val e = engine ?: return
        val album = view.albumId ?: return
        viewModelScope.launch {
            runCatching {
                e.command {
                    execute("album.setCover", JSONObject().put("id", album.toLong()).put("photo", ed.photoId.toLong()).toString())
                    history()
                }
            }
                .onSuccess {
                    ed.history = it
                    say(str(R.string.library_album_cover_set))
                }
                .onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    // select mode

    fun startSelecting(first: ULong? = null) {
        selecting = true
        selected = setOfNotNull(first)
    }

    fun endSelecting() {
        selecting = false
        selected = emptySet()
        gallery.selectNoDevice()
        addTarget = null
    }

    /** The album or folder whose menu is open (a long press in the albums), and the dialog it led to. */
    var albumMenu by mutableStateOf<AlbumInfo?>(null)
    var albumDialog by mutableStateOf<AlbumDialog?>(null)

    /** An album's Add photos: picking from All photos, then ADD puts them in this album. */
    var addTarget by mutableStateOf<AlbumInfo?>(null)
        private set

    fun startAddingTo(album: AlbumInfo) {
        showView(LibraryView.ALL)
        selecting = true
        selected = emptySet()
        addTarget = album
    }

    /** ADD: the chosen photos into the album being added to, which then shows. */
    fun addChosenToTarget() {
        val album = addTarget ?: return
        val n = selected.size
        onSelected("album.addPhotos", JSONObject().put("id", album.id.toLong())) {
            say(quantity(R.plurals.library_added_photos_to, n, album.name))
            showView(LibraryView.album(album.id, album.name))
        }
    }

    /** How the albums are listed (`time`: as made, `title`, `count`) and whether upward, kept between launches. */
    var albumSort by mutableStateOf(prefs.getString("albumSort", "title") ?: "title")
        private set
    var albumSortUp by mutableStateOf(prefs.getBoolean("albumSortUp", true))
        private set

    /** SORT BY: [by] the albums' order; chosen again, its direction turns. */
    fun sortAlbums(by: String) {
        albumSortUp = if (by == albumSort) !albumSortUp else by == "title"
        albumSort = by
        prefs.edit().putString("albumSort", by).putBoolean("albumSortUp", albumSortUp).apply()
    }

    /** A new album or ([folder]) folder named [name], in folder [parent] (none: the top level). */
    fun createAlbumIn(name: String, parent: ULong?, folder: Boolean) {
        val e = engine ?: return
        if (name.isBlank()) return
        val params = JSONObject().put("name", name.trim()).put("folder", folder)
        parent?.let { params.put("parent", it.toLong()) }
        viewModelScope.launch {
            runCatching { e.command { execute("album.create", params.toString()) } }
                .onSuccess { say(if (folder) str(R.string.library_folder_created, name.trim()) else str(R.string.library_album_created, name.trim())) }
                .onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    /** Move to: album or folder [a] into folder [parent] (none: the top level). */
    fun moveAlbum(a: AlbumInfo, parent: ULong?) {
        val e = engine ?: return
        val params = JSONObject().put("id", a.id.toLong())
        parent?.let { params.put("parent", it.toLong()) }
        viewModelScope.launch {
            runCatching { e.command { execute("album.move", params.toString()) } }.onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    /** An album's Slideshow: the album shows, then its photos play. */
    fun albumSlideshow(a: AlbumInfo) = showView(LibraryView.album(a.id, a.name)) { slides.startSlideshow() }

    fun toggleSelected(id: ULong) {
        selected = if (id in selected) selected - id else selected + id
    }

    fun selectAll() {
        selected = if (selected.size == photos.size) emptySet() else photos.map { it.id }.toSet()
    }

    /** Select mode's Select None: nothing chosen, still selecting. */
    fun selectNone() {
        selected = emptySet()
    }

    /**
     * Run [command] with the selected photos' ids added to [params], then leave select mode if [done];
     * [after] gets the step's mark (for an Undo, see [sayUndoable]).
     */
    private fun onSelected(command: String, params: JSONObject = JSONObject(), done: Boolean = true, after: ((ULong) -> Unit)? = null) {
        val e = engine ?: return
        if (selected.isEmpty()) return
        val ids = JSONArray(selected.map { it.toLong() })
        params.put("ids", ids)
        viewModelScope.launch {
            runCatching {
                e.command {
                    // the engine's selection too: its photo commands need one
                    execute("library.select", JSONObject().put("ids", ids).toString())
                    execute(command, params.toString())
                    historyDepth()
                }
            }
                .onSuccess { depth ->
                    if (done) endSelecting()
                    after?.invoke(depth)
                }
                .onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    fun rateSelected(stars: Int) = onSelected("photo.rate", JSONObject().put("rating", stars), done = false)

    /** Select mode's Share is exporting (its button waits). */
    var sharingSelected by mutableStateOf(false)
        private set

    /** Select mode's Share: the selected photos exported as the last export was, to one share sheet. */
    fun shareSelected() {
        val e = engine ?: return
        val ids = selected.toList()
        if (ids.isEmpty() || sharingSelected) return
        sharingSelected = true
        val options = exportChoice.json()
        viewModelScope.launch {
            val app = getApplication<Application>()
            val result = runCatching {
                withContext(Dispatchers.IO) { ids.map { id -> e.session.export(id, options).let { f -> PhotoFiles.shareable(app, f) to f.mimeType } } }
            }
            sharingSelected = false
            result
                .onSuccess { files -> PhotoFiles.shareMany(app, files.map { it.first }, files.map { it.second }.distinct().singleOrNull() ?: "image/*") }
                .onFailure { say(str(R.string.export_failed, it.message)) }
        }
    }

    /** Select mode's Move to: the selected photos out of the album on show and into [album]. */
    fun moveSelectedToAlbum(album: AlbumInfo) {
        val from = view.albumId ?: return addSelectedToAlbum(album)
        val n = selected.size
        onSelected("album.addPhotos", JSONObject().put("id", album.id.toLong()), done = false) {
            onSelected("album.removePhotos", JSONObject().put("id", from.toLong())) { say(quantity(R.plurals.library_moved_photos_to, n, album.name)) }
        }
    }

    /** Select mode's Set As Cover: the one selected photo becomes the album's cover. */
    fun setSelectedAsCover() {
        val album = view.albumId ?: return
        val photo = selected.singleOrNull() ?: return
        val e = engine ?: return
        viewModelScope.launch {
            runCatching { e.command { execute("album.setCover", JSONObject().put("id", album.toLong()).put("photo", photo.toLong()).toString()) } }
                .onSuccess {
                    endSelecting()
                    say(str(R.string.library_album_cover_set))
                }
                .onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    /**
     * Select mode's Edit Info: on every selected photo, the title, caption and copyright given (empty
     * clears them), the [rating] and the [flag] (`pick`, `reject`, `none`); null leaves one as it is.
     */
    fun editSelectedInfo(meta: Map<String, String>, rating: Int?, flag: String?) {
        val e = engine ?: return
        val ids = JSONArray(selected.map { it.toLong() })
        if (selected.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                e.command {
                    execute("library.select", JSONObject().put("ids", ids).toString())
                    if (meta.isNotEmpty()) execute("photo.setMeta", JSONObject(meta).put("ids", ids).toString())
                    rating?.let { execute("photo.rate", JSONObject().put("ids", ids).put("rating", it).toString()) }
                    flag?.let { execute("photo.flag", JSONObject().put("ids", ids).put("flag", it).toString()) }
                }
            }
                .onSuccess {
                    endSelecting()
                    say(str(R.string.library_info_updated))
                }
                .onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    fun flagSelected(flag: String) = onSelected("photo.flag", JSONObject().put("flag", flag), done = false)

    fun pasteToSelected() = onSelected("develop.paste") { say(str(R.string.library_settings_pasted)) }

    fun addSelectedToAlbum(album: AlbumInfo) =
        onSelected("album.addPhotos", JSONObject().put("id", album.id.toLong())) { say(str(R.string.library_added_to, album.name)) }

    /** Move the selected photos to Recently Deleted (Undo brings them back). */
    fun deleteSelected() {
        val n = selected.size
        onSelected("photo.delete") { depth -> sayUndoable(quantity(R.plurals.library_removed_photos, n), depth) }
    }

    /** An album of your own is on show (not a smart one, whose photos follow its rules): Delete asks there. */
    fun inPlainAlbum(): Boolean = view.albumId?.let { id -> overview?.albums?.find { it.id == id } }?.let { !it.smart } == true

    /** In an album: take the selected photos out of it (they stay in the library; Undo puts them back). */
    fun removeSelectedFromAlbum() {
        val album = view.albumId ?: return
        val name = view.name
        onSelected("album.removePhotos", JSONObject().put("id", album.toLong())) { depth -> sayUndoable(str(R.string.library_removed_from, name), depth) }
    }

    fun restoreSelected() = onSelected("photo.restore") { say(str(R.string.library_restored)) }

    /** Deleted's Restore All. */
    fun restoreAll() {
        selected = photos.map { it.id }.toSet()
        restoreSelected()
    }

    /** Deleted's Permanently Delete All (asked first). */
    fun deleteAllPermanently() {
        selected = photos.map { it.id }.toSet()
        deleteSelectedPermanently()
    }

    /** Deleted's Delete: the photos go for good, the library's copies of them too (nothing on the phone takes it back). */
    fun deleteSelectedPermanently() {
        val e = engine ?: return
        val ids = selected.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            runCatching { e.command { deletePermanently(ids) } }
                .onSuccess {
                    endSelecting()
                    say(str(R.string.library_deleted_permanently))
                }
                .onFailure { say(it.message) }
            refreshPhotos()
        }
    }

    private fun importSummary(r: ImportReport): String {
        var text = quantity(R.plurals.import_imported_photos, r.imported.size)
        if (r.duplicates > 0u) text = getApplication<Application>().resources.getQuantityString(R.plurals.import_already_in_library, r.duplicates.toInt(), text, r.duplicates.toInt())
        if (r.failed.isNotEmpty()) text = str(R.string.import_couldnt_import, text, r.failed.joinToString("; "))
        return text
    }

    /** Whether the engine may render on the GPU (null while it loads). */
    suspend fun gpuEnabled(): Boolean? {
        val e = engine ?: return null
        return runCatching { JSONObject(e.command { execute("app.gpu", "") }).optBoolean("enabled", true) }.getOrNull()
    }

    fun setGpu(on: Boolean) {
        val e = engine ?: return
        viewModelScope.launch { runCatching { e.command { execute("app.gpu", JSONObject().put("enabled", on).toString()) } }.onFailure { say(it.message) } }
    }

    /** The phone's space and what the library takes, for Local storage. */
    suspend fun storageInfo(): StorageInfo = withContext(Dispatchers.IO) {
        val library = engine?.libraryDir
        val stat = runCatching { StatFs(getApplication<Application>().filesDir.path) }.getOrNull()
        StorageInfo(
            deviceTotal = stat?.totalBytes ?: 0L,
            deviceFree = stat?.availableBytes ?: 0L,
            libraryBytes = library?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L,
            photos = photos.size,
            libraryPath = library?.absolutePath ?: str(R.string.drawer_demo_library),
        )
    }

    /** Engine version, GPU, memory and licences, for About. */
    suspend fun about(): String {
        val e = engine ?: return loadError ?: str(R.string.drawer_engine_loading)
        val gpu = runCatching { JSONObject(e.command { execute("app.gpu", "") }) }.getOrNull()
        val memory = runCatching { JSONObject(e.command { execute("library.memory", "") }) }.getOrNull()
        return buildString {
            appendLine(str(R.string.drawer_about_engine, engineVersion()))
            appendLine()
            if (gpu != null) {
                val adapter = gpu.optString("adapter").takeIf { it.isNotBlank() && it != "null" }
                val reason = gpu.optString("reason").takeIf { it.isNotBlank() && it != "null" }
                appendLine(
                    if (gpu.optBoolean("available")) {
                        str(R.string.drawer_gpu_rendering, adapter ?: str(R.string.drawer_gpu_on))
                    } else {
                        str(R.string.drawer_gpu_rendering_off, reason ?: str(R.string.drawer_no_gpu))
                    },
                )
            }
            memory?.let {
                val used = it.optLong("engineBytes", it.optLong("engine_bytes"))
                appendLine(str(R.string.drawer_memory, used shr 20, it.optLong("budget") shr 20))
            }
            appendLine(quantity(R.plurals.drawer_photos_in_library, photos.size))
            e.problem?.let { appendLine(str(R.string.drawer_library_problem, it)) }
            appendLine()
            append(str(R.string.drawer_licences))
        }.trim()
    }

    // ------------------------------------------------------------------ editor

    fun openEditor(p: PhotoInfo, device: DeviceOrigin? = null) {
        val e = engine ?: return
        val ed = EditorState(p.id, p, device)
        // stepping from photo to photo: same view, same tool and section
        editor?.let {
            if (it.photoId != p.id) viewModelScope.launch { discardUntouched(it) }
            ed.viewport = it.viewport
            ed.tool = it.tool.takeIf { t -> t != MainTool.CROP }
            ed.section = it.section.takeIf { s -> s != EditSection.PROFILES }
            ed.effectsTab = it.effectsTab
            ed.detailTab = it.detailTab
            ed.presetTab = it.presetTab
            ed.cropTab = it.cropTab
        }
        ed.image = thumbnails.peek(thumbnailKey(p)) // a stand-in until the view is rendered
        editor = ed
        // what the desktop loupe shows meanwhile: the last view render, a raw's embedded JPEG or a thumbnail
        viewModelScope.launch {
            val metrics = getApplication<Application>().resources.displayMetrics
            val edge = max(metrics.widthPixels, metrics.heightPixels).coerceAtMost(2560).toUInt()
            val quick = withContext(e.looks) { runCatching { e.session.renderQuickView(p.id, edge) }.getOrNull()?.let { it to it.toImageBitmap() } }
            if (quick != null && editor === ed && !ed.rendered) {
                ed.image = quick.second
                ed.histogram = quick.first.histogram
            }
        }
        viewModelScope.launch {
            runCatching {
                e.command {
                    openPhoto(p.id)
                    // its settings as opened, for Reset › To Open
                    ed.openSettings = runCatching { JSONObject(execute("photo.inspect", JSONObject().put("id", p.id.toLong()).toString())).optJSONObject("develop")?.toString() }.getOrNull()
                    Snapshot(developControls(), developState(), history(), photo(p.id))
                }
            }
                .onSuccess { ed.update(it) }
                .onFailure { say(str(R.string.common_cant_open, p.fileName, it.message)) }
            renderer.requestView()
        }
    }

    /** Back: out of Profiles, a range picker or Masking (as Cancel), out of a sub-panel, off the white balance selector, then out of the editor. */
    fun back() {
        val ed = editor ?: return
        when {
            ed.immersive -> ed.immersive = false
            ed.tool == MainTool.CROP -> cropping.cancelCrop()
            ed.rangePicker != null -> masking.cancelRangePicker()
            ed.maskingMode -> masking.cancelMasking()
            ed.section == EditSection.PROFILES && ed.tool == MainTool.EDIT -> cancelProfiles()
            ed.targeting != null -> ed.targeting = null
            ed.picking != null -> ed.picking = null
            ed.sub != null -> ed.sub = null
            else -> closeEditor()
        }
    }

    fun closeEditor() {
        val ed = editor ?: return
        editor = null
        val e = engine ?: return
        viewModelScope.launch {
            runCatching {
                e.command {
                    // the history's floor and the view first: nothing after may leave them set
                    this.closeEditor()
                    releaseView()
                    if (ed.adjusting != null) endAdjustment()
                }
            }
            discardUntouched(ed)
            refreshPhotos()
        }
    }

    /** The library photo a swipe in the editor would open (+1 next, −1 previous), for its preview; none for a gallery photo. */
    fun neighbourInfo(step: Int): PhotoInfo? {
        val ed = editor ?: return null
        if (ed.device != null) return null
        val i = photos.indexOfFirst { it.id == ed.photoId }
        return if (i < 0) null else photos.getOrNull(i + step)
    }

    /** There's a photo a swipe that way would open (+1 next, −1 previous). */
    fun hasNeighbour(step: Int): Boolean {
        val ed = editor ?: return false
        val origin = ed.device
        if (origin != null) {
            val shown = gallery.shownDevicePhotos
            val i = shown.indexOfFirst { it.id == origin.photo.id }
            return i >= 0 && shown.getOrNull(i + step) != null
        }
        return neighbourInfo(step) != null
    }

    /** Swipe in the editor: the next (+1) or previous (−1) photo of the grid (of the gallery's, for a gallery photo). */
    fun showNeighbour(step: Int) {
        val ed = editor ?: return
        val origin = ed.device
        if (origin != null) {
            val shown = gallery.shownDevicePhotos
            val i = shown.indexOfFirst { it.id == origin.photo.id }
            val next = shown.getOrNull(i + step) ?: return
            if (i < 0 || importing) return
            if (ed.adjusting != null) {
                ed.adjusting = null
                engine?.let { e -> viewModelScope.launch { runCatching { e.command { endAdjustment() } } } }
            }
            openDevicePhoto(next)
            return
        }
        val i = photos.indexOfFirst { it.id == ed.photoId }
        if (i < 0) return
        val next = photos.getOrNull(i + step) ?: return
        val e = engine ?: return
        if (ed.adjusting != null) {
            ed.adjusting = null
            viewModelScope.launch { runCatching { e.command { endAdjustment() } } }
        }
        openEditor(next)
    }

    /** A main tool: opens it, or closes it when it is open (back to just the photo and the row). Crop is a mode. */
    fun selectTool(tool: MainTool) {
        val ed = editor ?: return
        if (ed.section == EditSection.PROFILES || ed.tool == MainTool.CROP) return
        ed.sub = null
        ed.picking = null
        ed.targeting = null
        if (tool == MainTool.CROP) {
            ed.toolBeforeCrop = ed.tool
            ed.tool = tool
            markMode(ed)
            ed.zoom = 1f
            cropping.refreshCrop()
            renderer.requestView()
            return
        }
        if (tool == MainTool.MASKING) {
            ed.tool = if (ed.tool == tool) null else tool
            ed.maskPicker = null
            ed.rangePicker = null
            if (ed.tool == tool) {
                ed.maskSection = null
                ed.maskingMark = null
                ed.maskingEdited = false
                engine?.let { e -> viewModelScope.launch { runCatching { e.command { historyDepth() } }.onSuccess { ed.maskingMark = it } } }
                masking.refreshMasks()
            }
            renderer.requestView()
            return
        }
        if (tool == MainTool.REMOVE) {
            ed.tool = if (ed.tool == tool) null else tool
            ed.selectedSpot = null
            if (ed.tool == tool) {
                ed.zoom = 1f
                spots.refreshSpots()
            }
            renderer.requestView()
            return
        }
        if (tool == MainTool.RED_EYE) {
            ed.tool = if (ed.tool == tool) null else tool
            ed.selectedRedEye = null
            if (ed.tool == tool) {
                ed.zoom = 1f
                redEye.refresh()
            }
            renderer.requestView()
            return
        }
        ed.tool = if (ed.tool == tool) null else tool
    }

    // ------------------------------------------------------------------ targeted adjustment

    /** Targeted adjustment on or off ([target]: `curve`, `hue`, `sat`, `lum`; null: off). */
    fun setTargeting(target: String?) {
        val ed = editor ?: return
        ed.targeting = target
        // the view ↔ photo map, for where the finger is
        if (target != null) engine?.let { e -> viewModelScope.launch { runCatching { e.command { viewGeometry(ed.photoId) } }.onSuccess { ed.geometry = it } } }
    }

    /** A finger on the photo for targeted adjustment: what it does until it lifts is one step. */
    fun beginTargeted() {
        val ed = editor ?: return
        val e = engine ?: return
        ed.adjusting = "targeted"
        viewModelScope.launch { runCatching { e.command { beginAdjustment("Targeted Adjustment") } } }
    }

    /** [delta] slider units (point curves: output levels) at [x], [y] of the view (0–1). */
    fun targeted(x: Float, y: Float, delta: Double) {
        val ed = editor ?: return
        val e = engine ?: return
        val target = ed.targeting ?: return
        val (px, py) = ed.geometry?.let { g -> Affine.of(g.toPhoto)?.apply(x.toDouble(), y.toDouble()) } ?: (x.toDouble() to y.toDouble())
        val params = JSONObject().put("target", target).put("x", px).put("y", py).put("delta", delta)
        if (target == "curve" && ed.curveChannel != "parametric") params.put("channel", ed.curveChannel)
        viewModelScope.launch {
            runCatching { e.command { execute("develop.targeted", params.toString()) } }.onSuccess { r ->
                // the sliders follow
                runCatching { JSONObject(r) }.getOrNull()?.let { changed ->
                    ed.controls = ed.controls.map { c -> if (changed.has(c.id)) c.copy(value = changed.optDouble(c.id, c.value)) else c }
                    // Mix shows the colour the finger moves most
                    val band = changed.keys().asSequence().filter { it.startsWith("mixer.") }.maxByOrNull { abs(changed.optDouble(it, 0.0)) }?.split('.')?.getOrNull(1)
                    bandIds.indexOf(band).takeIf { it >= 0 }?.let { ed.mixerBand = it }
                }
                if (target == "curve") refreshCurve()
                renderer.requestView(draft = true)
            }
        }
    }

    fun endTargeted() {
        val ed = editor ?: return
        val e = engine ?: return
        if (ed.adjusting != "targeted") return
        ed.adjusting = null
        viewModelScope.launch {
            runCatching { e.command { endAdjustment(); snapshot(ed.photoId) } }.onSuccess { ed.update(it) }
            if (ed.targeting == "curve") refreshCurve()
            renderer.requestView()
        }
    }

    // ------------------------------------------------------------------ grading wheels

    /** A finger on a grading wheel: what it does until it lifts is one step. */
    fun beginWheel(range: String) {
        val ed = editor ?: return
        val e = engine ?: return
        ed.adjusting = "grading"
        val label = range.replaceFirstChar { it.uppercase() } + " Grading"
        viewModelScope.launch { runCatching { e.command { beginAdjustment(label) } } }
    }

    /** A grading wheel's point: [range]'s hue (degrees) and saturation (0–100) together. */
    fun dragWheel(range: String, hue: Double, sat: Double) {
        val ed = editor ?: return
        val e = engine ?: return
        val values = mapOf("grading.$range.hue" to hue, "grading.$range.sat" to sat)
        ed.controls = ed.controls.map { c -> values[c.id]?.let { c.copy(value = it) } ?: c }
        val params = JSONObject().put("values", JSONObject(values)).toString()
        viewModelScope.launch { runCatching { e.command { execute("develop.set", params) } }.onSuccess { renderer.requestView(draft = true) } }
    }

    fun endWheel() {
        val ed = editor ?: return
        val e = engine ?: return
        ed.adjusting = null
        viewModelScope.launch {
            runCatching { e.command { endAdjustment(); snapshot(ed.photoId) } }.onSuccess { ed.update(it) }
            renderer.requestView()
        }
    }

    // ------------------------------------------------------------------ curve

    /** Light › Curve: the curves over the photo, their channels and presets in the panel. */
    fun openCurve() {
        val ed = editor ?: return
        ed.sub = "curve"
        refreshCurve()
    }

    private fun refreshCurve() {
        val ed = editor ?: return
        val e = engine ?: return
        viewModelScope.launch { runCatching { e.command { toneCurve(ed.photoId) } }.onSuccess { ed.curve = it } }
    }

    fun setCurveChannel(channel: String) {
        editor?.curveChannel = channel
    }

    /** A finger takes the curve: what it does until it lifts is one step. */
    fun beginCurveDrag() {
        val ed = editor ?: return
        val e = engine ?: return
        ed.adjusting = "curve"
        viewModelScope.launch { runCatching { e.command { beginAdjustment("Tone Curve") } } }
    }

    /** The open channel's points while a finger moves one. */
    fun dragCurve(points: List<Pair<Double, Double>>) {
        val ed = editor ?: return
        val e = engine ?: return
        ed.liveCurve = points
        val params = curveParams(ed.curveChannel, points)
        viewModelScope.launch { runCatching { e.command { execute("develop.curve", params) } }.onSuccess { renderer.requestView(draft = true) } }
    }

    fun endCurveDrag() {
        val ed = editor ?: return
        val e = engine ?: return
        ed.adjusting = null
        viewModelScope.launch {
            runCatching { e.command { endAdjustment(); snapshot(ed.photoId) to toneCurve(ed.photoId) } }.onSuccess { (snap, curve) ->
                ed.update(snap)
                ed.curve = curve
            }
            ed.liveCurve = null
            renderer.requestView()
        }
    }

    /** The open channel's points set at once (a point added or taken away): one step. */
    fun setCurvePoints(points: List<Pair<Double, Double>>) {
        val ed = editor ?: return
        val params = curveParams(ed.curveChannel, points)
        edit(after = ::refreshCurve) { it.execute("develop.curve", params) }
    }

    /** A point-curve preset on all four point curves (the parametric curve stays). */
    fun applyCurvePreset(name: String) = edit(after = ::refreshCurve) { it.execute("curve.applyPreset", JSONObject().put("name", name).toString()) }

    /** The open channel back to a straight line (the parametric one: its regions and splits back to theirs). */
    fun resetCurveChannel() {
        val ed = editor ?: return
        val channel = ed.curveChannel
        edit(after = ::refreshCurve) { it.execute("curve.reset", JSONObject().put("channel", channel).toString()) }
    }

    private fun curveParams(channel: String, points: List<Pair<Double, Double>>) =
        JSONObject().put("channel", channel).put("points", JSONArray(points.map { (x, y) -> JSONArray().put(x).put(y) })).toString()

    // ------------------------------------------------------------------ actions

    /** An action of Actions' row: Auto and Fix angle apply at once (one step each), Rate opens its panel (again: closes it). */
    fun runAction(a: QuickAction) {
        val ed = editor ?: return
        when (a) {
            QuickAction.AUTO -> edit(after = { say(str(R.string.editor_auto_applied)) }) { it.execute("develop.auto", "{}") }
            // Upright's automatic correction, cropped to leave no blank corners: one step
            QuickAction.FIX_ANGLE -> edit(after = { say(str(R.string.editor_angle_fixed)) }) { s ->
                s.beginAdjustment("Fix Angle")
                try {
                    s.execute("geometry.upright", JSONObject().put("mode", "auto").toString())
                    s.execute("develop.merge", JSONObject().put("settings", JSONObject().put("geometry", JSONObject().put("constrain_crop", true))).toString())
                } finally {
                    s.endAdjustment()
                }
            }
        }
    }

    /** An Edit section: Auto applies at once, Profiles opens its mode, the others their panel (again: closes it). */
    fun selectSection(section: EditSection) {
        val ed = editor ?: return
        ed.sub = null
        ed.picking = null
        ed.targeting = null
        when (section) {
            EditSection.AUTO -> edit(after = { say(str(R.string.editor_auto_applied)) }) { it.execute("develop.auto", "{}") }
            EditSection.PROFILES -> {
                ed.profileFrom = ed.state?.profile ?: "lc.color"
                ed.section = section
                markMode(ed)
            }
            else -> ed.section = if (ed.section == section) null else section
        }
    }

    /** Leave Profiles keeping the profile chosen. */
    fun applyProfiles() {
        val ed = editor ?: return
        ed.profileFrom = null
        ed.section = null
        ed.modeMark = null
    }

    /** Leave Profiles going back to the profile it started with (the profiles tried are taken back for good). */
    fun cancelProfiles() {
        val ed = editor ?: return
        ed.profileFrom = null
        ed.section = null
        discardMode(ed)
    }

    /** Note where the history is as a mode (Crop, Profiles) opens, for its Cancel. */
    private fun markMode(ed: EditorState) {
        val e = engine ?: return
        ed.modeMark = null
        // queued before any of the mode's own commands, so it is read first
        viewModelScope.launch { runCatching { e.command { historyDepth() } }.onSuccess { ed.modeMark = it } }
    }

    /** A mode's Cancel: every step since it opened, taken back for good (not left on Redo). */
    internal fun discardMode(ed: EditorState) {
        val mark = ed.modeMark
        ed.modeMark = null
        if (mark == null) {
            renderer.requestView()
            return
        }
        edit(after = ::refreshToolState) { s -> s.discardTo(mark) }
    }

    fun toggleBlackAndWhite() = edit { it.execute("develop.treatment", "{}") }

    /** Settings were copied (the editor's Paste Settings can be used). */
    var hasCopiedSettings by mutableStateOf(false)
        private set

    /** Copy Settings: the edited photo's settings [groups] (the chosen ones are kept for next time). */
    fun copySettings(groups: Set<String> = copyGroups) {
        copyGroups = groups
        edit(render = false, after = {
            hasCopiedSettings = true
            say(str(R.string.editor_settings_copied))
        }) { it.execute("develop.copy", JSONObject().put("groups", JSONArray(groups.toList())).toString()) }
    }

    fun pasteSettings() = edit(after = ::refreshToolState) { it.execute("develop.paste", "{}") }

    /** The edited photo's versions, newest first (Versions). */
    var versions by mutableStateOf<List<VersionInfo>>(emptyList())
        private set

    fun loadVersions() {
        val ed = editor ?: return
        val e = engine ?: return
        viewModelScope.launch {
            runCatching { e.command { execute("photo.inspect", JSONObject().put("id", ed.photoId.toLong()).toString()) } }
                .onSuccess { if (editor === ed) versions = parseVersions(it) }
                .onFailure { say(it.message) }
        }
    }

    private fun versionCommand(command: String, params: JSONObject, render: Boolean = false, after: (() -> Unit)? = null) =
        edit(render = render, after = {
            loadVersions()
            after?.invoke()
        }) { it.execute(command, params.toString()) }

    fun createVersion(name: String) = versionCommand("version.create", JSONObject().put("name", name.trim().ifEmpty { str(R.string.versions_version) })) { say(str(R.string.versions_created)) }

    /** The edited photo's settings become version [index]'s (one undo step). */
    fun restoreVersion(index: Int) = versionCommand("version.restore", JSONObject().put("index", index), render = true)

    fun renameVersion(index: Int, name: String) {
        if (name.isBlank()) return
        versionCommand("version.rename", JSONObject().put("index", index).put("name", name.trim()))
    }

    fun updateVersion(index: Int) = versionCommand("version.update", JSONObject().put("index", index)) { say(str(R.string.versions_updated)) }

    fun deleteVersion(index: Int) = versionCommand("version.delete", JSONObject().put("index", index))

    /** Versions' Delete: all autosaves ([auto]) or all named versions, as one undo step each. */
    fun deleteVersions(auto: Boolean) {
        // from the last, so the earlier indexes stay right
        val doomed = versions.filter { it.auto == auto }.map { it.index }.sortedDescending()
        if (doomed.isEmpty()) return
        edit(render = false, after = { loadVersions() }) { s -> doomed.forEach { i -> s.execute("version.delete", JSONObject().put("index", i).toString()) } }
    }

    /** The edited photo with whole develop [settings] (a version's), long edge [edge]. */
    suspend fun settingsPreview(settings: String, edge: Int): ImageBitmap? {
        val ed = editor ?: return null
        val e = engine ?: return null
        return withContext(e.looks) {
            runCatching { e.session.renderResetThumbnail(ed.photoId, "import", settings, edge.toUInt()).toImageBitmap() }.getOrNull()
        }
    }

    /** The settings groups the edited photo has changed (Copy Settings' "Modified"). */
    suspend fun modifiedGroups(): Set<String> {
        val ed = editor ?: return emptySet()
        val e = engine ?: return emptySet()
        return withContext(e.looks) { runCatching { e.session.modifiedGroups(ed.photoId).toSet() }.getOrDefault(emptySet()) }
    }

    /** The groups Copy Settings chose last (the engine's default ones at first). */
    var copyGroups by mutableStateOf(defaultSettingsGroups)
        private set

    /** Apply from previous: [basics] the previous photo's basic adjustments only (white balance, tone, presence), else all it copies. */
    fun applyFromPrevious(basics: Boolean = false) = edit(after = ::refreshToolState) {
        it.execute("develop.pastePrevious", if (basics) JSONObject().put("groups", JSONArray(BASIC_GROUPS)).toString() else "{}")
    }

    /** The edited photo with Apply from previous's [basics] or all applied (null: no previous photo). */
    suspend fun previousPreview(basics: Boolean): ImageBitmap? {
        val ed = editor ?: return null
        val e = engine ?: return null
        return withContext(e.looks) {
            runCatching { e.session.renderPreviousThumbnail(ed.photoId, if (basics) BASIC_GROUPS else emptyList(), CHOICE_EDGE.toUInt()).toImageBitmap() }.getOrNull()
        }
    }

    /**
     * Reset, as the reference offers it: [to] `adjustments` (the edits, keeping the crop), `all`, `import`
     * (as the photo came in) or `open` (as the editor opened it). One undo step.
     */
    fun resetTo(to: String) {
        val ed = editor ?: return
        if (to == "open") {
            val settings = ed.openSettings ?: return
            edit(after = ::refreshToolState) { it.execute("develop.merge", JSONObject().put("settings", JSONObject(settings)).put("label", "Reset to Open").toString()) }
        } else {
            // the open tool's masks, spots or crop follow (Reset takes them too)
            edit(after = ::refreshToolState) { it.execute("develop.reset", JSONObject().put("to", if (to == "all") "default" else to).toString()) }
        }
    }

    /** The edited photo as Reset's choice [to] would leave it. */
    suspend fun resetPreview(to: String): ImageBitmap? {
        val ed = editor ?: return null
        val e = engine ?: return null
        val settings = if (to == "open") ed.openSettings ?: return null else null
        return withContext(e.looks) {
            runCatching { e.session.renderResetThumbnail(ed.photoId, if (to == "all") "default" else to, settings, CHOICE_EDGE.toUInt()).toImageBitmap() }.getOrNull()
        }
    }

    /** Save the photo's settings [groups] as the user's preset [name] in preset group [group]. */
    fun createPreset(name: String, group: String = "User Presets", groups: Set<String> = defaultSettingsGroups) {
        val e = engine ?: return
        if (name.isBlank()) return
        edit(render = false, after = {
            viewModelScope.launch { runCatching { e.command { presets() } }.onSuccess { presets = it } }
            say(str(R.string.export_preset_created, name.trim()))
        }) { it.execute("preset.create", JSONObject().put("name", name.trim()).put("group", group).put("groups", JSONArray(groups.toList())).toString()) }
    }

    fun onControlChange(control: DevelopControl, value: Double) {
        val ed = editor ?: return
        val e = engine ?: return
        ed.controls = ed.controls.map { if (it.id == control.id) it.copy(value = value) else it }
        val begin = ed.adjusting != control.id
        ed.adjusting = control.id
        val straighten = control.id == "crop.angle" && ed.tool == MainTool.CROP
        // a turn is one gesture: each move goes from the crop it started with, so the crop keeps its place
        // on the photo and grows back as the angle returns, instead of shrinking with every move
        if (straighten && begin) ed.straightenFrom = ed.crop?.let { it.rect.toDoubleArray() to it.angle }
        val from = if (straighten) ed.straightenFrom else null
        viewModelScope.launch {
            runCatching {
                e.command {
                    if (begin) beginAdjustment(control.label)
                    if (straighten) {
                        val params = JSONObject().put("angle", value)
                        from?.let { (rect, angle) -> params.put("from", JSONObject().put("rect", JSONArray(rect.toList())).put("angle", angle)) }
                        execute("crop.straighten", params.toString())
                        cropFrame(ed.photoId)
                    } else {
                        setControl(control.id, value)
                        null
                    }
                }
            }
                .onSuccess { frame ->
                    if (frame != null) ed.crop = frame
                    // the crop view doesn't change with the crop's angle
                    if (!straighten) renderer.requestView(draft = true)
                    if (ed.sub == "curve" && control.id.startsWith("curve.")) refreshCurve()
                }
                .onFailure { say(it.message) }
        }
    }

    fun onControlChangeFinished() {
        val ed = editor ?: return
        val e = engine ?: return
        if (ed.adjusting == null) return
        ed.adjusting = null
        val cropping = ed.tool == MainTool.CROP
        viewModelScope.launch {
            runCatching { e.command { endAdjustment(); snapshot(ed.photoId) to (if (cropping) cropFrame(ed.photoId) else null) } }.onSuccess { (snap, frame) ->
                ed.update(snap)
                if (frame != null) ed.crop = frame
            }
            renderer.requestView()
        }
    }

    /** Run [block] on the engine, then read back what an edit changes (and render, if [render]). */
    internal fun edit(render: Boolean = true, after: (() -> Unit)? = null, block: (MobileSession) -> Unit) {
        val ed = editor ?: return
        val e = engine ?: return
        viewModelScope.launch {
            runCatching {
                e.command {
                    block(this)
                    snapshot(ed.photoId)
                }
            }
                .onSuccess {
                    ed.update(it)
                    if (render) renderer.requestView()
                    after?.invoke()
                }
                .onFailure { say(it.message) }
        }
    }

    fun resetControl(control: DevelopControl) {
        edit(after = { refreshToolState() }) { it.resetControl(control.id) }
    }

    fun undo() = edit(after = ::refreshToolState) { it.undo() }

    fun redo() = edit(after = ::refreshToolState) { it.redo() }

    /** What the open tool shows of the photo (its masks, spots, eyes or crop), read again after an undo or redo. */
    internal fun refreshToolState() {
        if (editor?.sub == "curve") refreshCurve()
        if (editor?.sub == "point") pointColor.refresh()
        when (editor?.tool) {
            MainTool.MASKING -> masking.refreshMasks()
            MainTool.REMOVE -> spots.refreshSpots()
            MainTool.RED_EYE -> redEye.refresh()
            MainTool.CROP -> cropping.refreshCrop()
            else -> {}
        }
    }

    fun resetAll() = edit { it.execute("develop.reset", "{}") }

    /** The undo card's Reset Geometry: develop section [section] back to its defaults (one step). */
    fun resetSectionNamed(section: String) = edit { it.execute("develop.resetSection", JSONObject().put("section", section).toString()) }

    fun setWhiteBalance(mode: String) = edit { it.execute("develop.wb", JSONObject().put("mode", mode).toString()) }

    /** White balance from a neutral spot of the photo, at [x], [y] across and down it (0–1). */
    fun pickWhiteBalance(x: Float, y: Float) {
        val ed = editor ?: return
        ed.picking = null
        edit { s ->
            val (px, py) = s.viewGeometry(ed.photoId)?.let { g -> Affine.of(g.toPhoto)?.apply(x.toDouble(), y.toDouble()) } ?: (x.toDouble() to y.toDouble())
            s.execute("develop.wbPick", JSONObject().put("x", px).put("y", py).toString())
        }
    }

    fun setVignetteStyle(style: String) = edit {
        it.execute("develop.merge", JSONObject().put("settings", JSONObject().put("vignette", JSONObject().put("style", style))).put("label", "Vignette Style").toString())
    }

    /** An Optics switch: `remove_ca` or `lens_profile`. */
    fun setOptics(key: String, on: Boolean, label: String) = edit {
        it.execute("develop.merge", JSONObject().put("settings", JSONObject().put("optics", JSONObject().put(key, on))).put("label", label).toString())
    }

    fun setProfile(profile: String) = edit { it.execute("develop.profile", JSONObject().put("id", profile).toString()) }

    fun applyPreset(preset: PresetInfo) {
        val ed = editor ?: return
        ed.lastPreset = preset
        ed.presetAmount = 100f
        edit(after = { say(str(R.string.editor_preset_applied, preset.name)) }) { it.applyPreset(preset.id, 100.0) }
    }

    /** The last applied preset at [amount] percent: taken back and applied again, as the desktop does. */
    fun setPresetAmount(amount: Float) {
        val ed = editor ?: return
        val preset = ed.lastPreset ?: return
        ed.presetAmount = amount
        edit { s ->
            if (s.history().undo == "Preset: ${preset.name}") s.undo()
            s.applyPreset(preset.id, amount.toDouble())
        }
    }

    /** Speed review's swipe on Info and rating: the next (+1) or previous (−1) photo, its page still open. */
    fun infoStep(step: Int) {
        val ed = editor ?: return
        if (ed.device != null || neighbourInfo(step) == null) return
        showNeighbour(step)
        editor?.infoPage = true
    }

    private fun ids(): JSONArray = JSONArray().put(editor?.photoId?.toLong() ?: 0L)

    fun setRating(stars: Int) = edit(render = false) {
        it.execute("photo.rate", JSONObject().put("ids", ids()).put("rating", stars).toString())
    }

    fun setFlag(flag: PhotoFlag) = edit(render = false) {
        val name = when (flag) {
            PhotoFlag.PICK -> "pick"
            PhotoFlag.REJECT -> "reject"
            PhotoFlag.UNFLAGGED -> "none"
        }
        it.execute("photo.flag", JSONObject().put("flag", name).put("ids", ids()).toString())
    }

    /** Move the photo to Recently Deleted (its file stays where it is); Undo brings it back. */
    fun removePhoto() {
        val ed = editor ?: return
        val e = engine ?: return
        val params = JSONObject().put("ids", ids()).toString()
        editor = null
        viewModelScope.launch {
            val result = runCatching {
                e.command {
                    releaseView()
                    this.closeEditor()
                    execute("photo.delete", params)
                    historyDepth()
                }
            }
            refreshPhotos()
            result
                .onSuccess { depth ->
                    sayUndoable(str(R.string.editor_removed_file, ed.info.fileName), depth)
                }
                .onFailure { say(it.message) }
        }
    }

    /**
     * Render the photo with its edits as [choice] says (the choice is kept for next time) into
     * Pictures/LightCraft; with [share], to the system's share sheet instead, leaving no copy in
     * the phone's photos.
     */
    fun export(choice: ExportChoice, share: Boolean = false) {
        val ed = editor ?: return
        val e = engine ?: return
        if (ed.exporting) return
        ed.exporting = true
        // an Original export is a one-off: the next export and the quick shares start from the last
        // rendered file type again (a remembered Original quietly exported unedited photos, #14)
        val remembered = if (choice.format == "original") choice.copy(format = exportChoice.format.takeIf { it != "original" } ?: ExportChoice().format) else choice
        exportChoice = remembered
        prefs.edit().putString("export", remembered.prefs()).apply()
        val options = choice.json()
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val file = e.session.export(ed.photoId, options)
                    val app = getApplication<Application>()
                    (if (share) PhotoFiles.shareable(app, file) else PhotoFiles.saveToPictures(app, file)) to file
                }
            }
            ed.exporting = false
            result
                .onSuccess { (uri, file) ->
                    if (share) {
                        PhotoFiles.share(getApplication(), uri, file.mimeType)
                    } else {
                        say(str(R.string.export_saved_to_pictures, file.fileName, file.width.toInt(), file.height.toInt()), str(R.string.common_share)) {
                            PhotoFiles.share(getApplication(), uri, file.mimeType)
                        }
                    }
                }
                .onFailure { say(str(R.string.export_failed, it.message)) }
        }
    }

    companion object {
        /** Long edge the grid asks for (the engine caches thumbnails at 128, 256, 384 and 512 px). */
        const val THUMB_EDGE = 384

        /** The grid's photo sizes, against the middle one, as the reference's pinch steps (0.15, 0.22, 0.30, 0.45, 0.90 of its scale). */
        val GRID_SIZES = listOf(0.5f, 0.733f, 1f, 1.5f, 3f)

        /** Long edge of preset and profile previews. */
        const val LOOK_EDGE = 256
    }
}

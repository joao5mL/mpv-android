package `is`.xyz.mpv

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Premium media library (purple OLED).
 *
 * Real library only: MediaStore video + audio, plus the URIs the user picked
 * through the document picker (persisted in the "added_media" preferences).
 * Filters: All / Videos / Audios / Folders. Folders group by RELATIVE_PATH
 * (API 29+) or by the parent directory of DATA on older versions.
 */
class MediaLibraryActivity : AppCompatActivity() {

    private enum class Filter { ALL, VIDEOS, AUDIOS, FOLDERS }
    private enum class Sort { RECENT, NAME, DURATION, SIZE }

    private data class MediaItem(
        val uri: Uri,
        val name: String,
        val isVideo: Boolean,
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val sizeBytes: Long,
        val dateAddedSec: Long,
        val folderKey: String,
        val folderName: String,
        val mimeType: String?,
        val mediaStoreId: Long,
    )

    private data class FolderItem(
        val key: String,
        val name: String,
        val count: Int,
        val totalSizeBytes: Long,
        val totalDurationMs: Long,
        val latestAddedSec: Long,
    )

    private lateinit var subtitleText: TextView
    private lateinit var searchBar: View
    private lateinit var searchInput: EditText
    private lateinit var folderBar: View
    private lateinit var folderTitle: TextView
    private lateinit var folderCount: TextView
    private lateinit var mediaGrid: GridView
    private lateinit var emptyText: TextView
    private lateinit var selectMediaButton: Button
    private lateinit var addFab: Button
    private lateinit var filterButtons: Map<Filter, Button>

    private var allMedia: List<MediaItem> = emptyList()
    private var displayItems: List<Any> = emptyList() // MediaItem or FolderItem
    private var filter: Filter = Filter.ALL
    private var sort: Sort = Sort.RECENT
    private var selectedFolder: FolderItem? = null
    private var speedDialOpen = false
    private var permissionRequested = false

    private val thumbExecutor = Executors.newFixedThreadPool(3)
    private val thumbCache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = displayItems.size
        override fun getItem(position: Int): Any = displayItems[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@MediaLibraryActivity)
                .inflate(R.layout.item_media_card, parent, false)
            view.background = rounded(CARD_BG, CARD_BORDER, 16)
            view.clipToOutline = true
            val item = displayItems[position]
            when (item) {
                is MediaItem -> bindMedia(view, item)
                is FolderItem -> bindFolder(view, item)
            }
            // Toque direto no cartao: o botao de menu focavel dentro do item
            // impedia o OnItemClick do GridView de disparar.
            view.setOnClickListener {
                when (item) {
                    is MediaItem -> play(item)
                    is FolderItem -> {
                        selectedFolder = item
                        applyDisplay()
                    }
                }
            }
            view.setOnLongClickListener {
                val media = item as? MediaItem
                if (media != null) showMediaMenu(view, media)
                media != null
            }
            return view
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_media_library)

        val root = findViewById<View>(R.id.rootLayout)
        @Suppress("DEPRECATION")
        root.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }

        subtitleText = findViewById(R.id.subtitleText)
        searchBar = findViewById(R.id.searchBar)
        searchInput = findViewById(R.id.searchInput)
        folderBar = findViewById(R.id.folderBar)
        folderTitle = findViewById(R.id.folderTitle)
        folderCount = findViewById(R.id.folderCount)
        mediaGrid = findViewById(R.id.mediaGrid)
        emptyText = findViewById(R.id.emptyText)
        selectMediaButton = findViewById(R.id.selectMediaButton)
        addFab = findViewById(R.id.addFab)

        findViewById<TextView>(R.id.logoText).background = rounded(0xFF2A153F.toInt(), PURPLE_DARK, 10)
        searchInput.background = rounded(CARD_BG, CARD_BORDER, 12)
        addFab.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(PURPLE)
        }
        selectMediaButton.background = rounded(0xFF2A153F.toInt(), PURPLE, 21)

        filterButtons = mapOf(
            Filter.ALL to findViewById(R.id.filterAll),
            Filter.VIDEOS to findViewById(R.id.filterVideos),
            Filter.AUDIOS to findViewById(R.id.filterAudios),
            Filter.FOLDERS to findViewById(R.id.filterFolders),
        )
        for ((f, button) in filterButtons) {
            button.setOnClickListener {
                filter = f
                selectedFolder = null
                applyDisplay()
            }
        }

        findViewById<ImageButton>(R.id.searchButton).setOnClickListener { toggleSearch(true) }
        findViewById<ImageButton>(R.id.closeSearchButton).setOnClickListener { toggleSearch(false) }
        findViewById<ImageButton>(R.id.sortButton).setOnClickListener { showSortDialog() }
        findViewById<ImageButton>(R.id.refreshButton).setOnClickListener {
            loadLibrary()
            Toast.makeText(this, R.string.library_updated, Toast.LENGTH_SHORT).show()
        }
        findViewById<ImageButton>(R.id.backButton).setOnClickListener {
            selectedFolder = null
            applyDisplay()
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = applyDisplay()
        })

        mediaGrid.adapter = adapter
        mediaGrid.setOnItemClickListener { _, _, position, _ ->
            when (val item = displayItems.getOrNull(position)) {
                is MediaItem -> play(item)
                is FolderItem -> {
                    selectedFolder = item
                    applyDisplay()
                }
            }
        }
        mediaGrid.setOnItemLongClickListener { _, view, position, _ ->
            val item = displayItems.getOrNull(position) as? MediaItem
            if (item != null) showMediaMenu(view, item)
            item != null
        }

        addFab.setOnClickListener { toggleSpeedDial() }
        selectMediaButton.setOnClickListener {
            toggleSpeedDial(forceClose = true)
            openPicker()
        }

        PremiumNav.attach(findViewById<FrameLayout>(R.id.bottomNavContainer), this, 1)

        loadLibrary()
        requestMissingPermissions()
        if (intent.getBooleanExtra("focus_search", false)) toggleSearch(true)
    }

    override fun onDestroy() {
        thumbExecutor.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            selectedFolder != null -> {
                selectedFolder = null
                applyDisplay()
            }
            searchBar.visibility == View.VISIBLE -> toggleSearch(false)
            speedDialOpen -> toggleSpeedDial(forceClose = true)
            else -> super.onBackPressed()
        }
    }

    // ------------------------------------------------------------------ data

    private fun loadLibrary() {
        val items = mutableListOf<MediaItem>()
        if (hasPermission(videoPermission())) items += queryMediaStore(video = true)
        if (hasPermission(audioPermission())) items += queryMediaStore(video = false)
        val known = items.mapTo(HashSet()) { it.uri.toString() }
        for (item in loadAddedMedia()) {
            if (known.add(item.uri.toString())) items += item
        }
        allMedia = items
        // Keep an open folder in sync (or close it if it vanished).
        selectedFolder?.let { open ->
            val count = allMedia.count { it.folderKey == open.key }
            selectedFolder = if (count == 0) null else open.copy(count = count)
        }
        applyDisplay()
    }

    private fun queryMediaStore(video: Boolean): List<MediaItem> {
        val collection = if (video) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val idCol = MediaStore.MediaColumns._ID
        val nameCol = MediaStore.MediaColumns.DISPLAY_NAME
        val sizeCol = MediaStore.MediaColumns.SIZE
        val addedCol = MediaStore.MediaColumns.DATE_ADDED
        val mimeCol = MediaStore.MediaColumns.MIME_TYPE
        val durationCol = "duration"
        val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "relative_path"
        } else {
            "_data"
        }
        val projection = mutableListOf(idCol, nameCol, sizeCol, addedCol, mimeCol, durationCol, pathCol)
        if (video) {
            projection += MediaStore.Video.Media.WIDTH
            projection += MediaStore.Video.Media.HEIGHT
        }

        val result = mutableListOf<MediaItem>()
        try {
            contentResolver.query(collection, projection.toTypedArray(), null, null, null)?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(idCol)
                val nameIdx = c.getColumnIndexOrThrow(nameCol)
                val sizeIdx = c.getColumnIndexOrThrow(sizeCol)
                val addedIdx = c.getColumnIndexOrThrow(addedCol)
                val mimeIdx = c.getColumnIndexOrThrow(mimeCol)
                val durationIdx = c.getColumnIndexOrThrow(durationCol)
                val pathIdx = c.getColumnIndexOrThrow(pathCol)
                val widthIdx = if (video) c.getColumnIndex(MediaStore.Video.Media.WIDTH) else -1
                val heightIdx = if (video) c.getColumnIndex(MediaStore.Video.Media.HEIGHT) else -1
                while (c.moveToNext()) {
                    val id = c.getLong(idIdx)
                    val name = c.getString(nameIdx)?.takeIf { it.isNotBlank() } ?: continue
                    val rawPath = c.getString(pathIdx).orEmpty()
                    val (folderKey, folderName) = folderOf(rawPath)
                    result += MediaItem(
                        uri = Uri.withAppendedPath(collection, id.toString()),
                        name = name,
                        isVideo = video,
                        durationMs = if (c.isNull(durationIdx)) 0 else c.getLong(durationIdx),
                        width = if (widthIdx >= 0 && !c.isNull(widthIdx)) c.getInt(widthIdx) else 0,
                        height = if (heightIdx >= 0 && !c.isNull(heightIdx)) c.getInt(heightIdx) else 0,
                        sizeBytes = if (c.isNull(sizeIdx)) 0 else c.getLong(sizeIdx),
                        dateAddedSec = if (c.isNull(addedIdx)) 0 else c.getLong(addedIdx),
                        folderKey = folderKey,
                        folderName = folderName,
                        mimeType = c.getString(mimeIdx),
                        mediaStoreId = id,
                    )
                }
            }
        } catch (_: Exception) {
            // Permission revoked mid-query or provider error: show what we have.
        }
        return result
    }

    /** RELATIVE_PATH ("Movies/Clips/") or DATA ("/storage/.../Movies/Clips/a.mp4"). */
    private fun folderOf(rawPath: String): Pair<String, String> {
        val path = rawPath.trim().trimEnd('/')
        if (path.isEmpty()) return "root" to getString(R.string.folder_root)
        val isRelative = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val dir = if (isRelative) path else File(path).parent.orEmpty()
        if (dir.isEmpty()) return "root" to getString(R.string.folder_root)
        val name = dir.substringAfterLast('/').ifBlank { getString(R.string.folder_root) }
        return dir to name
    }

    private fun loadAddedMedia(): List<MediaItem> {
        val prefs = getSharedPreferences(PREFS_ADDED, MODE_PRIVATE)
        val uris = prefs.getStringSet(KEY_ADDED_URIS, emptySet()).orEmpty()
        return uris.mapNotNull { runCatching { addedItem(Uri.parse(it)) }.getOrNull() }
    }

    private fun addedItem(uri: Uri): MediaItem {
        var name: String? = null
        var size = 0L
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { c: Cursor ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        val mime = contentResolver.getType(uri)
        var duration = 0L
        var width = 0
        var height = 0
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(this, uri)
            duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
        } catch (_: Exception) {
            // Keep the item even without metadata.
        } finally {
            runCatching { retriever.release() }
        }
        return MediaItem(
            uri = uri,
            name = name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: uri.toString(),
            isVideo = mime?.startsWith("video/") != false && mime?.startsWith("audio/") != true,
            durationMs = duration,
            width = width,
            height = height,
            sizeBytes = size,
            dateAddedSec = 0,
            folderKey = "added",
            folderName = getString(R.string.folder_selected),
            mimeType = mime,
            mediaStoreId = -1,
        )
    }

    // ------------------------------------------------------------- permissions

    private fun videoPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            "android.permission.READ_MEDIA_VIDEO"
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private fun audioPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            "android.permission.READ_MEDIA_AUDIO"
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private fun hasPermission(permission: String): Boolean =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun requestMissingPermissions() {
        if (permissionRequested) return
        val missing = listOf(videoPermission(), audioPermission()).distinct()
            .filter { !hasPermission(it) }
        if (missing.isNotEmpty()) {
            permissionRequested = true
            requestPermissions(missing.toTypedArray(), REQ_PERMISSIONS)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMISSIONS) return
        loadLibrary() // denied still shows added_media
        if (grantResults.any { it != PackageManager.PERMISSION_GRANTED }) {
            Toast.makeText(this, R.string.permission_denied_media, Toast.LENGTH_LONG).show()
        }
    }

    // ---------------------------------------------------------------- picker

    private fun openPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "audio/*"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_PICK_MEDIA)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK_MEDIA || resultCode != RESULT_OK || data == null) return
        val picked = mutableListOf<Uri>()
        data.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { picked += it }
        }
        if (picked.isEmpty()) data.data?.let { picked += it }
        if (picked.isEmpty()) return

        for (uri in picked) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        val prefs = getSharedPreferences(PREFS_ADDED, MODE_PRIVATE)
        val stored = prefs.getStringSet(KEY_ADDED_URIS, emptySet()).orEmpty().toMutableSet()
        stored += picked.map { it.toString() }
        prefs.edit().putStringSet(KEY_ADDED_URIS, stored).apply()

        loadLibrary()
        Toast.makeText(this, getString(R.string.media_added_count, picked.size), Toast.LENGTH_SHORT).show()
    }

    // ---------------------------------------------------------------- display

    private fun applyDisplay() {
        val query = searchInput.text?.toString()?.trim().orEmpty()
        val searched = if (query.isEmpty()) {
            allMedia
        } else {
            allMedia.filter {
                it.name.contains(query, ignoreCase = true) ||
                    it.folderName.contains(query, ignoreCase = true)
            }
        }

        val open = selectedFolder
        displayItems = when {
            filter == Filter.FOLDERS && open == null -> {
                val folders = searched.groupBy { it.folderKey }.map { (key, items) ->
                    FolderItem(
                        key = key,
                        name = items.first().folderName,
                        count = items.size,
                        totalSizeBytes = items.sumOf { it.sizeBytes },
                        totalDurationMs = items.sumOf { it.durationMs },
                        latestAddedSec = items.maxOf { it.dateAddedSec },
                    )
                }
                sortFolders(folders)
            }
            open != null -> sortMedia(searched.filter { it.folderKey == open.key })
            filter == Filter.VIDEOS -> sortMedia(searched.filter { it.isVideo })
            filter == Filter.AUDIOS -> sortMedia(searched.filter { !it.isVideo })
            else -> sortMedia(searched)
        }

        for ((f, button) in filterButtons) {
            val selected = f == filter
            button.background = if (selected) {
                rounded(PURPLE, PURPLE, 19)
            } else {
                rounded(CARD_BG, CARD_BORDER, 19)
            }
            button.setTextColor(if (selected) Color.WHITE else 0xFFCFC7DE.toInt())
        }

        folderBar.visibility = if (open != null) View.VISIBLE else View.GONE
        if (open != null) {
            folderTitle.text = open.name
            folderCount.text = getString(R.string.items_count, displayItems.size)
        }
        subtitleText.text = if (filter == Filter.FOLDERS && open == null) {
            getString(R.string.folders_count, displayItems.size)
        } else {
            getString(R.string.items_count, displayItems.size)
        }

        emptyText.visibility = if (displayItems.isEmpty()) View.VISIBLE else View.GONE
        emptyText.text = getString(
            if (query.isNotEmpty()) R.string.no_results_found else R.string.no_media_found
        )
        adapter.notifyDataSetChanged()
    }

    private fun sortMedia(items: List<MediaItem>): List<MediaItem> = when (sort) {
        Sort.RECENT -> items.sortedByDescending { it.dateAddedSec }
        Sort.NAME -> items.sortedBy { it.name.lowercase(Locale.ROOT) }
        Sort.DURATION -> items.sortedByDescending { it.durationMs }
        Sort.SIZE -> items.sortedByDescending { it.sizeBytes }
    }

    private fun sortFolders(folders: List<FolderItem>): List<FolderItem> = when (sort) {
        Sort.RECENT -> folders.sortedByDescending { it.latestAddedSec }
        Sort.NAME -> folders.sortedBy { it.name.lowercase(Locale.ROOT) }
        Sort.DURATION -> folders.sortedByDescending { it.totalDurationMs }
        Sort.SIZE -> folders.sortedByDescending { it.totalSizeBytes }
    }

    private fun bindMedia(view: View, item: MediaItem) {
        val thumb = view.findViewById<ImageView>(R.id.thumbImage)
        val fallback = view.findViewById<TextView>(R.id.thumbFallback)
        val badge = view.findViewById<TextView>(R.id.durationBadge)
        val menuButton = view.findViewById<Button>(R.id.cardMenuButton)

        view.findViewById<TextView>(R.id.mediaName).text = item.name
        view.findViewById<TextView>(R.id.mediaMeta).text =
            listOf(qualityLabel(item), formatSize(item.sizeBytes))
                .filter { it.isNotBlank() }
                .joinToString("  •  ")
        badge.visibility = View.VISIBLE
        badge.text = formatDuration(item.durationMs)
        menuButton.visibility = View.VISIBLE
        menuButton.setOnClickListener { showMediaMenu(it, item) }

        thumb.tag = item.uri.toString()
        if (!item.isVideo) {
            thumb.setImageBitmap(null)
            fallback.text = "♫"
            fallback.visibility = View.VISIBLE
        } else {
            val cached = thumbCache.get(item.uri.toString())
            if (cached != null) {
                thumb.setImageBitmap(cached)
                fallback.visibility = View.GONE
            } else {
                thumb.setImageBitmap(null)
                fallback.text = "▶"
                fallback.visibility = View.VISIBLE
                loadThumbnail(item, thumb, fallback)
            }
        }
    }

    private fun bindFolder(view: View, folder: FolderItem) {
        val thumb = view.findViewById<ImageView>(R.id.thumbImage)
        thumb.tag = null
        thumb.setImageBitmap(null)
        val fallback = view.findViewById<TextView>(R.id.thumbFallback)
        fallback.text = "📁"
        fallback.visibility = View.VISIBLE
        view.findViewById<TextView>(R.id.durationBadge).visibility = View.GONE
        view.findViewById<Button>(R.id.cardMenuButton).visibility = View.GONE
        view.findViewById<TextView>(R.id.mediaName).text = folder.name
        view.findViewById<TextView>(R.id.mediaMeta).text =
            getString(R.string.items_count, folder.count) +
                if (folder.totalSizeBytes > 0) "  •  " + formatSize(folder.totalSizeBytes) else ""
    }

    private fun loadThumbnail(item: MediaItem, thumb: ImageView, fallback: TextView) {
        val key = item.uri.toString()
        thumbExecutor.execute {
            val bitmap = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentResolver.loadThumbnail(item.uri, Size(512, 288), null)
                } else if (item.mediaStoreId > 0) {
                    @Suppress("DEPRECATION")
                    MediaStore.Video.Thumbnails.getThumbnail(
                        contentResolver, item.mediaStoreId,
                        MediaStore.Video.Thumbnails.MINI_KIND, null,
                    )
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
            if (bitmap != null) {
                thumbCache.put(key, bitmap)
                runOnUiThread {
                    if (thumb.tag == key) {
                        thumb.setImageBitmap(bitmap)
                        fallback.visibility = View.GONE
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- actions

    private fun play(item: MediaItem) {
        Recents.save(this, item.uri.toString(), item.name)
        val intent = Intent(this, MPVActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = item.uri
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.play_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showMediaMenu(anchor: View, item: MediaItem) {
        PopupMenu(this, anchor).apply {
            menu.add(0, MENU_PLAY, 0, R.string.play_media)
            menu.add(0, MENU_PLAYLIST, 1, R.string.add_to_playlist)
            menu.add(0, MENU_DETAILS, 2, R.string.media_details)
            setOnMenuItemClickListener { entry ->
                when (entry.itemId) {
                    MENU_PLAY -> play(item)
                    MENU_PLAYLIST -> PlaylistStore.choosePlaylist(
                        this@MediaLibraryActivity, item.uri.toString(), item.name,
                    )
                    MENU_DETAILS -> showDetails(item)
                }
                true
            }
            show()
        }
    }

    private fun showDetails(item: MediaItem) {
        val unknown = getString(R.string.unknown_value)
        val resolution = if (item.width > 0 && item.height > 0) {
            "${item.width}×${item.height} (${qualityLabel(item)})"
        } else {
            unknown
        }
        val added = if (item.dateAddedSec > 0) {
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(Date(item.dateAddedSec * 1000))
        } else {
            unknown
        }
        val body = listOf(
            getString(R.string.detail_type) to getString(
                if (item.isVideo) R.string.type_video else R.string.type_audio
            ),
            getString(R.string.detail_duration) to formatDuration(item.durationMs),
            getString(R.string.detail_resolution) to resolution,
            getString(R.string.detail_size) to formatSize(item.sizeBytes).ifBlank { unknown },
            getString(R.string.detail_folder) to item.folderName,
            getString(R.string.detail_added) to added,
        ).joinToString("\n") { (label, value) -> "$label: $value" }

        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setMessage(body)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showSortDialog() {
        val labels = arrayOf(
            getString(R.string.sort_recent),
            getString(R.string.sort_name),
            getString(R.string.sort_duration),
            getString(R.string.sort_size),
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.sort_media)
            .setSingleChoiceItems(labels, sort.ordinal) { dialog, which ->
                sort = Sort.entries[which]
                applyDisplay()
                dialog.dismiss()
            }
            .show()
    }

    private fun toggleSearch(show: Boolean) {
        searchBar.visibility = if (show) View.VISIBLE else View.GONE
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        if (show) {
            searchInput.requestFocus()
            imm?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
        } else {
            searchInput.text?.clear()
            imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
        }
    }

    private fun toggleSpeedDial(forceClose: Boolean = false) {
        speedDialOpen = if (forceClose) false else !speedDialOpen
        addFab.animate().rotation(if (speedDialOpen) 45f else 0f).setDuration(150).start()
        if (speedDialOpen) {
            selectMediaButton.visibility = View.VISIBLE
            selectMediaButton.alpha = 0f
            selectMediaButton.scaleX = 0.85f
            selectMediaButton.scaleY = 0.85f
            selectMediaButton.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150).start()
        } else {
            selectMediaButton.animate().alpha(0f).scaleX(0.85f).scaleY(0.85f)
                .setDuration(120)
                .withEndAction { selectMediaButton.visibility = View.GONE }
                .start()
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun rounded(fill: Int, stroke: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * resources.displayMetrics.density
            setColor(fill)
            setStroke((1 * resources.displayMetrics.density).toInt().coerceAtLeast(1), stroke)
        }

    private fun qualityLabel(item: MediaItem): String {
        if (!item.isVideo) {
            return item.mimeType?.substringAfter('/')?.uppercase(Locale.ROOT)
                ?: getString(R.string.type_audio)
        }
        val longest = maxOf(item.width, item.height)
        return when {
            longest >= 3840 -> "4K"
            longest >= 2560 -> "1440p"
            longest >= 1920 -> "1080p"
            longest >= 1280 -> "720p"
            longest >= 854 -> "480p"
            item.width > 0 && item.height > 0 -> "${item.width}×${item.height}"
            else -> getString(R.string.type_video)
        }
    }

    private fun formatDuration(durationMs: Long): String {
        if (durationMs <= 0) return "--:--"
        val totalSec = durationMs / 1000
        val hours = totalSec / 3600
        val minutes = (totalSec % 3600) / 60
        val seconds = totalSec % 60
        return if (hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
        }
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0) return ""
        val units = arrayOf("B", "KB", "MB", "GB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        return if (unit == 0) {
            "$bytes B"
        } else {
            String.format(Locale.ROOT, "%.1f %s", value, units[unit])
        }
    }

    private companion object {
        const val PREFS_ADDED = "added_media"
        const val KEY_ADDED_URIS = "uris"
        const val REQ_PERMISSIONS = 1001
        const val REQ_PICK_MEDIA = 1002
        const val MENU_PLAY = 1
        const val MENU_PLAYLIST = 2
        const val MENU_DETAILS = 3
        val PURPLE: Int = 0xFF8B3DFF.toInt()
        val PURPLE_DARK: Int = 0xFF2A153F.toInt()
        val CARD_BG: Int = 0xFF0D0D12.toInt()
        val CARD_BORDER: Int = 0xFF2A153F.toInt()
    }
}

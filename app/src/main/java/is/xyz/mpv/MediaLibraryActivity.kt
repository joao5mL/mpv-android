package `is`.xyz.mpv

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.contract.ActivityResultContracts
import android.preference.PreferenceManager
import android.provider.OpenableColumns
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import `is`.xyz.mpv.preferences.PreferenceActivity
import java.util.Locale
import java.util.concurrent.Executors

class MediaLibraryActivity : AppCompatActivity() {
    data class Item(val uri: Uri, val title: String, val durationMs: Long, val width: Int,
                    val height: Int, val mime: String, val path: String, val audio: Boolean,
                    val modified: Long)

    private var all: List<Item> = emptyList()
    private var shown: List<Item> = emptyList()
    private var filter = 0
    private var query = ""
    private lateinit var grid: GridView
    private lateinit var empty: TextView
    private val thumbs = mutableMapOf<Uri, Bitmap?>()
    private val pool = Executors.newFixedThreadPool(3)
    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        // Fast import: only persist permission for the chosen files, no copying.
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val saved = (prefs.getStringSet("added_media", emptySet()) ?: emptySet()).toMutableSet()
        for (uri in uris) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) { }
            saved += uri.toString()
        }
        prefs.edit().putStringSet("added_media", saved).apply()
        load()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_media_library)
        Utils.handleInsetsAsPadding(findViewById(R.id.mediaRoot))
        supportActionBar?.hide()
        grid = findViewById(R.id.mediaGrid)
        empty = findViewById(R.id.mediaEmpty)

        val chips = findViewById<LinearLayout>(R.id.chips)
        val labels = listOf(R.string.filter_all, R.string.filter_videos,
            R.string.filter_downloads, R.string.filter_music)
        labels.forEachIndexed { i, res ->
            val b = Button(this).apply {
                text = getString(res); isAllCaps = false; textSize = 14f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, (40 * resources.displayMetrics.density).toInt()
                ).apply { marginEnd = (10 * resources.displayMetrics.density).toInt() }
                setPadding(36, 0, 36, 0)
                setOnClickListener { filter = i; paintChips(chips); if (i == 3 && !hasAudioPermission()) requestAudioPermission() else applyFilter() }
            }
            chips.addView(b)
        }
        paintChips(chips)

        val search = findViewById<android.widget.EditText>(R.id.searchInput)
        findViewById<View>(R.id.searchBtn).setOnClickListener {
            search.visibility = if (search.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            if (search.visibility == View.VISIBLE) search.requestFocus()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { query = s?.toString()?.lowercase(Locale.ROOT) ?: ""; applyFilter() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        findViewById<View>(R.id.homeBtn).setOnClickListener { finish() }
        findViewById<View>(R.id.filepickerBtn).setOnClickListener { }
        findViewById<View>(R.id.filepickerBtn).setOnLongClickListener {
            val i = Intent(this, FilePickerActivity::class.java)
            i.putExtra("skip", FilePickerActivity.FILE_PICKER); i.putExtra("allow_dir", true)
            startActivity(i); true
        }
        findViewById<View>(R.id.settingsBtn).setOnClickListener {
            startActivity(Intent(this, PreferenceActivity::class.java))
        }
        grid.setOnItemClickListener { _, _, pos, _ -> play(shown[pos]) }
        val selectRow = findViewById<View>(R.id.selectMediaRow)
        findViewById<View>(R.id.addMediaBtn).setOnClickListener {
            selectRow.visibility = if (selectRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        selectRow.setOnClickListener {
            selectRow.visibility = View.GONE
            picker.launch(arrayOf("video/*", "audio/*"))
        }

        if (hasPermission()) load() else requestPermission()
    }

    private fun paintChips(chips: LinearLayout) {
        for (i in 0 until chips.childCount) {
            val b = chips.getChildAt(i) as Button
            b.setBackgroundResource(if (i == filter) R.drawable.bg_chip_active else R.drawable.bg_chip)
            b.setTextColor(ContextCompat.getColor(this,
                if (i == filter) android.R.color.white else R.color.text_primary))
        }
    }

    private fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun hasAudioPermission() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    private fun requestAudioPermission() =
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_MEDIA_AUDIO), 8)

    private fun hasPermission() = permissions().any {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }
    private fun requestPermission() = ActivityCompat.requestPermissions(this, permissions(), 7)

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        load()
    }

    private fun load() {
        pool.execute {
            val items = mutableListOf<Item>()
            queryCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, false, items)
            queryCollection(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, items)
            items += addedItems()
            val seen = mutableSetOf<String>()
            items.retainAll { seen.add(it.uri.toString()) }
            items.sortByDescending { it.modified }
            runOnUiThread { all = items; applyFilter() }
        }
    }

    private fun queryCollection(collection: Uri, audio: Boolean, out: MutableList<Item>) {
        val cols = mutableListOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_MODIFIED)
        if (!audio) { cols += MediaStore.MediaColumns.WIDTH; cols += MediaStore.MediaColumns.HEIGHT }
        if (Build.VERSION.SDK_INT >= 29) cols += MediaStore.MediaColumns.RELATIVE_PATH
        @Suppress("DEPRECATION") cols += MediaStore.MediaColumns.DATA
        try {
            contentResolver.query(collection, cols.toTypedArray(), null, null,
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC")?.use { c ->
                fun idx(n: String) = c.getColumnIndex(n)
                while (c.moveToNext()) {
                    val id = c.getLong(idx(MediaStore.MediaColumns._ID))
                    val name = c.getString(idx(MediaStore.MediaColumns.DISPLAY_NAME)) ?: continue
                    val rel = if (Build.VERSION.SDK_INT >= 29)
                        c.getString(idx(MediaStore.MediaColumns.RELATIVE_PATH)) ?: "" else ""
                    @Suppress("DEPRECATION")
                    val data = c.getString(idx(MediaStore.MediaColumns.DATA)) ?: ""
                    out += Item(ContentUris.withAppendedId(collection, id), name,
                        if (idx(MediaStore.MediaColumns.DURATION) >= 0) c.getLong(idx(MediaStore.MediaColumns.DURATION)) else 0,
                        if (!audio && idx(MediaStore.MediaColumns.WIDTH) >= 0) c.getInt(idx(MediaStore.MediaColumns.WIDTH)) else 0,
                        if (!audio && idx(MediaStore.MediaColumns.HEIGHT) >= 0) c.getInt(idx(MediaStore.MediaColumns.HEIGHT)) else 0,
                        c.getString(idx(MediaStore.MediaColumns.MIME_TYPE)) ?: "",
                        (rel + data).lowercase(Locale.ROOT), audio,
                        c.getLong(idx(MediaStore.MediaColumns.DATE_MODIFIED)))
                }
            }
        } catch (_: Exception) { }
    }

    private fun addedItems(): List<Item> {
        val saved = PreferenceManager.getDefaultSharedPreferences(this)
            .getStringSet("added_media", emptySet()) ?: emptySet()
        return saved.mapNotNull { s ->
            val uri = Uri.parse(s)
            val mime = try { contentResolver.getType(uri) ?: "" } catch (_: Exception) { "" }
            var title = uri.lastPathSegment ?: return@mapNotNull null
            try {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) title = c.getString(0) ?: title
                }
            } catch (_: Exception) { }
            Item(uri, title, 0, 0, 0, mime, "", mime.startsWith("audio/"), Long.MAX_VALUE / 2)
        }
    }

    private fun applyFilter() {
        shown = all.filter { it ->
            // Todos/Videos/Downloads: videos only, never audio. Music tab: audio only.
            val f = when (filter) {
                2 -> !it.audio && it.path.contains("download")
                3 -> it.audio
                else -> !it.audio
            }
            f && (query.isEmpty() || it.title.lowercase(Locale.ROOT).contains(query))
        }
        empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        grid.adapter = Adapter()
    }

    private fun play(item: Item) {
        Recents.save(this, item.uri.toString(), item.title)
        val i = Intent(Intent.ACTION_VIEW, item.uri)
        i.setClass(this, MPVActivity::class.java)
        startActivity(i)
    }

    private fun fmtDuration(ms: Long): String {
        if (ms <= 0) return ""
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }
    private fun quality(it: Item): String = when {
        it.audio -> "♪"
        it.height >= 2000 || it.width >= 3800 -> "4K"
        it.height >= 1000 -> "1080p"
        it.height >= 700 -> "720p"
        it.height > 0 -> "${it.height}p"
        else -> ""
    }

    inner class Adapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(p: Int) = shown[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
            val v = convert ?: LayoutInflater.from(parent.context)
                .inflate(R.layout.item_media_card, parent, false)
            val it = shown[p]
            v.findViewById<TextView>(R.id.title).text = it.title
            val ext = it.title.substringAfterLast('.', "").uppercase(Locale.ROOT)
            v.findViewById<TextView>(R.id.subtitle).text =
                listOf(fmtDuration(it.durationMs), ext, quality(it)).filter { s -> s.isNotEmpty() }
                    .joinToString(" • ")
            v.findViewById<TextView>(R.id.quality).text = quality(it)
            v.findViewById<TextView>(R.id.duration).text = fmtDuration(it.durationMs)
            val img = v.findViewById<ImageView>(R.id.thumb)
            img.setImageBitmap(null); img.tag = it.uri
            val cached = thumbs[it.uri]
            if (cached != null) img.setImageBitmap(cached)
            else if (Build.VERSION.SDK_INT >= 29 && !it.audio) {
                pool.execute {
                    val bmp = try { contentResolver.loadThumbnail(it.uri, Size(480, 270), null) }
                              catch (_: Exception) { null }
                    thumbs[it.uri] = bmp
                    if (bmp != null) runOnUiThread { if (img.tag == it.uri) img.setImageBitmap(bmp) }
                }
            }
            return v
        }
    }
}

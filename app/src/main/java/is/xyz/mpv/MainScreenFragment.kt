package `is`.xyz.mpv

import `is`.xyz.filepicker.DocumentPickerFragment
import `is`.xyz.mpv.preferences.PreferenceActivity
import `is`.xyz.mpv.databinding.FragmentMainScreenBinding
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.preference.PreferenceManager
import android.util.Log
import android.view.View
import android.widget.PopupMenu
import android.os.Environment
import android.os.StatFs
import android.text.format.Formatter
import `is`.xyz.mpv.preferences.AboutActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment

class MainScreenFragment : Fragment(R.layout.fragment_main_screen) {
    private lateinit var binding: FragmentMainScreenBinding

    private lateinit var documentTreeOpener: ActivityResultLauncher<Uri?>
    private lateinit var filePickerLauncher: ActivityResultLauncher<Intent>
    private lateinit var playerLauncher: ActivityResultLauncher<Intent>

    private var firstRun = false
    private var returningFromPlayer = false

    private var prev = ""
    private var prevData: String? = null
    private var lastPath = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        firstRun = savedInstanceState == null

        documentTreeOpener = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
            it?.let { root ->
                requireContext().contentResolver.takePersistableUriPermission(
                    root, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                saveChoice("doc", root.toString())

                val i = Intent(context, FilePickerActivity::class.java)
                i.putExtra("skip", FilePickerActivity.DOC_PICKER)
                i.putExtra("root", root.toString())
                i.putExtra("allow_dir", true)
                filePickerLauncher.launch(i)
            }
        }
        filePickerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode != Activity.RESULT_OK) {
                return@registerForActivityResult
            }
            it.data?.getStringExtra("last_path")?.let { path ->
                lastPath = path
            }
            it.data?.getStringExtra("path")?.let { path ->
                playFile(path)
                return@registerForActivityResult
            }
            it.data?.getStringArrayExtra("paths")?.let { paths ->
                // need to convert to playlist at this point
                if (paths.size == 1) {
                    playFile(paths[0])
                } else {
                    val memoryUri = Utils.makeMemoryPlaylist(paths.asIterable())
                    playFile(memoryUri)
                }
            }
        }
        playerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            // we don't care about the result but remember that we've been here
            returningFromPlayer = true
            Log.v(TAG, "returned from player ($it)")
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentMainScreenBinding.bind(view)

        Utils.handleInsetsAsPadding(binding.root)

        PremiumNav.attach(binding.bottomNavContainer, requireActivity(), 0)
        val openFiles = View.OnClickListener {
            try {
                documentTreeOpener.launch(null)
            } catch (e: ActivityNotFoundException) {
                binding.heroOpenBtn.isEnabled = false
                binding.quickFilesBtn.isEnabled = false
            }
        }
        binding.heroOpenBtn.setOnClickListener(openFiles)
        binding.quickFilesBtn.setOnClickListener(openFiles)
        binding.folderBtn.setOnClickListener(openFiles)
        binding.searchBtn.setOnClickListener {
            startActivity(Intent(context, MediaLibraryActivity::class.java)
                .putExtra("focus_search", true))
        }
        binding.menuBtn.setOnClickListener { v ->
            PopupMenu(requireContext(), v).apply {
                menu.add(0, 1, 0, R.string.action_open_url)
                menu.add(0, 2, 1, R.string.nav_media)
                menu.add(0, 3, 2, R.string.action_settings)
                menu.add(0, 4, 3, R.string.about_mpv)
                setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        1 -> binding.urlBtn.callOnClick()
                        2 -> startActivity(Intent(context, MediaLibraryActivity::class.java))
                        3 -> binding.configBtn.callOnClick()
                        4 -> startActivity(Intent(context, AboutActivity::class.java))
                    }
                    true
                }
                show()
            }
        }
        binding.urlBtn.setOnClickListener {
            saveChoice("url")
            val helper = Utils.OpenUrlDialog(requireContext())
            with (helper) {
                builder.setPositiveButton(R.string.dialog_ok) { _, _ ->
                    playFile(helper.text)
                }
                builder.setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
                create().show()
            }
        }
        binding.quickFilesBtn.setOnLongClickListener {
            val i = Intent(context, FilePickerActivity::class.java)
            i.putExtra("skip", FilePickerActivity.FILE_PICKER)
            i.putExtra("allow_dir", true)
            if (lastPath != "")
                i.putExtra("default_path", lastPath)
            filePickerLauncher.launch(i)
            true
        }
        val openMedia = View.OnClickListener {
            startActivity(Intent(context, MediaLibraryActivity::class.java))
        }
        binding.seeAllBtn.setOnClickListener(openMedia)
        binding.quickSeeAllBtn.setOnClickListener(openMedia)
        binding.recentsQuickBtn.setOnClickListener(openMedia)
        renderRecents()
        renderStorage()
        binding.configBtn.setOnClickListener {
            saveChoice("") // will reset
            startActivity(Intent(context, PreferenceActivity::class.java))
        }

        if (BuildConfig.DEBUG) {
            binding.configBtn.setOnLongClickListener { showDebugMenu(); true }
        }

        onConfigurationChanged(view.resources.configuration)
    }

    private fun showDebugMenu() {
        assert(BuildConfig.DEBUG)
        val context = requireContext()
        with (AlertDialog.Builder(context)) {
            setItems(DEBUG_ACTIVITIES) { dialog, idx ->
                dialog.dismiss()
                val intent = Intent(Intent.ACTION_MAIN)
                intent.setClassName(context, "${context.packageName}.${DEBUG_ACTIVITIES[idx]}")
                startActivity(intent)
            }
            create().show()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // phone screens are too small to show the action buttons alongside the logo
        if (!Utils.isXLargeTablet(requireContext())) {
            binding.logo.isVisible = newConfig.orientation != Configuration.ORIENTATION_LANDSCAPE
        }
    }

    override fun onResume() {
        super.onResume()
        if (firstRun) {
            restoreChoice()
        } else if (returningFromPlayer) {
            restoreChoice(prev, prevData)
        }
        firstRun = false
        returningFromPlayer = false
        if (::binding.isInitialized) { renderRecents(); renderStorage() }
    }

    private fun saveChoice(type: String, data: String? = null) {
        if (prev != type)
            lastPath = ""
        prev = type
        prevData = data

        if (!binding.switch1.isChecked)
            return
        binding.switch1.isChecked = false
        with (PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()) {
            putString("MainScreenFragment_remember", type)
            if (data == null)
                remove("MainScreenFragment_remember_data")
            else
                putString("MainScreenFragment_remember_data", data)
            commit()
        }
    }

    private fun restoreChoice() {
        with (PreferenceManager.getDefaultSharedPreferences(requireContext())) {
            restoreChoice(
                getString("MainScreenFragment_remember", "") ?: "",
                getString("MainScreenFragment_remember_data", "")
            )
        }
    }

    private fun restoreChoice(type: String, data: String?) {
        when (type) {
            "doc" -> {
                val uri = Uri.parse(data)
                // check that we can still access the folder
                if (!DocumentPickerFragment.isTreeUsable(requireContext(), uri))
                    return

                saveChoice(type, data)

                val i = Intent(context, FilePickerActivity::class.java)
                i.putExtra("skip", FilePickerActivity.DOC_PICKER)
                i.putExtra("root", uri.toString())
                i.putExtra("allow_dir", true)
                if (lastPath != "")
                    i.putExtra("default_path", lastPath)
                filePickerLauncher.launch(i)
            }
            "url" -> binding.urlBtn.callOnClick()
            "file" -> startActivity(Intent(context, MediaLibraryActivity::class.java))
        }
    }

    private fun renderRecents() {
        val ctx = context ?: return
        val items = Recents.load(ctx)
        binding.recentsEmpty.isVisible = items.isEmpty()
        binding.recentsContainer.removeAllViews()
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        for (e in items) {
            val card = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_card)
                clipToOutline = true
                layoutParams = android.widget.LinearLayout.LayoutParams(dp(154),
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(12) }
                setOnClickListener { playFile(e.path) }
                setOnLongClickListener { recentMenu(e); true }
            }
            val frame = android.widget.FrameLayout(ctx).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT, dp(88))
            }
            val thumb = android.widget.ImageView(ctx).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT)
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(0xFF17111F.toInt())
                setImageResource(R.drawable.ic_play_arrow_black_24dp)
                imageTintList = android.content.res.ColorStateList.valueOf(0xFFB26BFF.toInt())
            }
            val duration = android.widget.TextView(ctx).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.BOTTOM or android.view.Gravity.END).apply {
                    setMargins(0, 0, dp(7), dp(7)) }
                setBackgroundResource(R.drawable.bg_badge)
                setPadding(dp(6), dp(2), dp(6), dp(2))
                setTextColor(0xFFFFFFFF.toInt()); textSize = 11f
            }
            val menu = android.widget.ImageButton(ctx).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(dp(36), dp(36),
                    android.view.Gravity.TOP or android.view.Gravity.END)
                setBackgroundResource(R.drawable.bg_badge)
                setImageResource(R.drawable.ic_more_vert_24dp)
                imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
                contentDescription = getString(R.string.more_options)
                setOnClickListener { recentMenu(e) }
            }
            frame.addView(thumb); frame.addView(duration); frame.addView(menu)
            Thread {
                try {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q && e.path.startsWith("content://")) {
                        val bmp = ctx.contentResolver.loadThumbnail(
                            Uri.parse(e.path), android.util.Size(480, 270), null)
                        thumb.post { thumb.setImageBitmap(bmp); thumb.imageTintList = null }
                    }
                    val retriever = android.media.MediaMetadataRetriever()
                    try {
                        if (e.path.startsWith("content://"))
                            retriever.setDataSource(ctx, Uri.parse(e.path))
                        else if (!e.path.contains("://")) retriever.setDataSource(e.path)
                        val ms = retriever.extractMetadata(
                            android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                        if (ms > 0) {
                            val sec = ms / 1000
                            val label = if (sec >= 3600) "%d:%02d:%02d".format(sec/3600, sec%3600/60, sec%60)
                                else "%d:%02d".format(sec/60, sec%60)
                            duration.post { duration.text = label }
                        }
                    } finally { retriever.release() }
                } catch (_: Exception) { }
            }.start()
            val title = android.widget.TextView(ctx).apply {
                text = e.title; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(0xFFFFFFFF.toInt()); textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(dp(11), dp(9), dp(11), 0)
            }
            val date = android.widget.TextView(ctx).apply {
                text = if (e.time > 0) android.text.format.DateUtils.getRelativeTimeSpanString(
                    e.time, System.currentTimeMillis(),
                    android.text.format.DateUtils.MINUTE_IN_MILLIS).toString() else ""
                setTextColor(0xFFA7A3B3.toInt()); textSize = 12f
                setPadding(dp(11), dp(3), dp(11), dp(11))
            }
            card.addView(frame); card.addView(title); card.addView(date)
            binding.recentsContainer.addView(card)
        }
    }


    private fun renderStorage() {
        try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val total = stat.totalBytes
            val free = stat.availableBytes
            val used = (total - free).coerceAtLeast(0)
            binding.storageUsed.text = getString(R.string.storage_used,
                Formatter.formatFileSize(requireContext(), used),
                Formatter.formatFileSize(requireContext(), total))
            binding.storageFree.text = getString(R.string.storage_free,
                Formatter.formatFileSize(requireContext(), free))
            binding.storageProgress.progress = if (total > 0) (used * 100 / total).toInt() else 0
        } catch (_: Exception) {
            binding.storageUsed.text = ""
            binding.storageFree.text = ""
        }
    }

    private fun recentMenu(e: Recents.Entry) {
        val options = arrayOf(getString(R.string.play), getString(R.string.add_to_playlist),
            getString(R.string.remove_recent))
        AlertDialog.Builder(requireContext()).setTitle(e.title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> playFile(e.path)
                    1 -> PlaylistStore.choosePlaylist(requireContext(), e.path, e.title)
                    2 -> { Recents.remove(requireContext(), e.path); renderRecents() }
                }
            }.show()
    }

    private fun playFile(filepath: String) {
        Recents.save(requireContext(), filepath,
            filepath.substringAfterLast('/').substringAfterLast("%2F").ifEmpty { filepath })
        val i: Intent
        if (filepath.startsWith("content://")) {
            i = Intent(Intent.ACTION_VIEW, Uri.parse(filepath))
        } else {
            i = Intent()
            // if we pass 'filepath' it will go directly to mpv without any processing
            i.putExtra("filepath", filepath)
        }
        i.setClass(requireContext(), MPVActivity::class.java)
        playerLauncher.launch(i)
    }

    companion object {
        private const val TAG = "mpv"

        // list of debug or testing activities that can be launched
        private val DEBUG_ACTIVITIES = arrayOf(
            "IntentTestActivity",
            "CodecInfoActivity"
        )
    }
}

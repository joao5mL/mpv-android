package `is`.xyz.mpv

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * Aba Playlists: lista as playlists reais do [PlaylistStore] e, ao tocar
 * numa, abre o detalhe na mesma tela (itens, reproduzir tudo, adicionar
 * arquivos, remover, mover, renomear, excluir). Sem dado fictício:
 * playlist vazia e lista vazia mostram o estado vazio honesto.
 */
class PlaylistsActivity : AppCompatActivity() {

    private lateinit var headerTitle: TextView
    private lateinit var createPlaylistBtn: Button
    private lateinit var backToListsBtn: Button
    private lateinit var detailActions: View
    private lateinit var playAllBtn: Button
    private lateinit var addFilesBtn: Button
    private lateinit var playlistMenuBtn: Button
    private lateinit var playlistList: ListView
    private lateinit var playlistEmpty: TextView

    private var playlists: MutableList<PlaylistStore.Playlist> = mutableListOf()

    /** null = lista de playlists; senão, id da playlist aberta no detalhe. */
    private var currentPlaylistId: String? = null

    private data class Row(val title: String, val subtitle: String)
    private val rows = mutableListOf<Row>()
    private lateinit var adapter: RowAdapter

    private val pickFiles = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val playlistId = currentPlaylistId
        if (playlistId == null || uris.isEmpty()) return@registerForActivityResult
        var added = 0
        for (uri in uris) {
            // Permissão durável, senão o arquivo some da playlist ao reiniciar.
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: SecurityException) {
                // Alguns provedores não concedem; o item entra mesmo assim.
            }
            if (PlaylistStore.add(this, playlistId, uri.toString(), displayName(uri))) {
                added++
            }
        }
        if (added > 0) {
            Toast.makeText(
                this,
                getString(R.string.playlist_items_added, added),
                Toast.LENGTH_SHORT
            ).show()
        }
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_playlists)

        val root = findViewById<View>(R.id.playlistsRoot)
        Utils.handleInsetsAsPadding(root)

        headerTitle = findViewById(R.id.headerTitle)
        createPlaylistBtn = findViewById(R.id.createPlaylistBtn)
        backToListsBtn = findViewById(R.id.backToListsBtn)
        detailActions = findViewById(R.id.detailActions)
        playAllBtn = findViewById(R.id.playAllBtn)
        addFilesBtn = findViewById(R.id.addFilesBtn)
        playlistMenuBtn = findViewById(R.id.playlistMenuBtn)
        playlistList = findViewById(R.id.playlistList)
        playlistEmpty = findViewById(R.id.playlistEmpty)

        stylePrimaryButton(createPlaylistBtn)
        stylePrimaryButton(playAllBtn)
        styleGhostButton(backToListsBtn)
        styleGhostButton(addFilesBtn)
        styleGhostButton(playlistMenuBtn)

        adapter = RowAdapter()
        playlistList.adapter = adapter
        playlistList.dividerHeight = 0

        createPlaylistBtn.setOnClickListener { promptCreatePlaylist() }
        backToListsBtn.setOnClickListener { showLists() }
        playAllBtn.setOnClickListener { currentPlaylist()?.let { playPlaylist(it) } }
        addFilesBtn.setOnClickListener {
            pickFiles.launch(arrayOf("video/*", "audio/*"))
        }
        playlistMenuBtn.setOnClickListener {
            currentPlaylist()?.let { showPlaylistMenu(it, fromDetail = true) }
        }

        playlistList.setOnItemClickListener { _, _, position, _ ->
            val current = currentPlaylist()
            if (current == null) {
                playlists.getOrNull(position)?.let { openDetail(it.id) }
            } else {
                current.items.getOrNull(position)?.let { playEntry(it) }
            }
        }
        playlistList.setOnItemLongClickListener { _, _, position, _ ->
            val current = currentPlaylist()
            if (current == null) {
                playlists.getOrNull(position)?.let {
                    showPlaylistMenu(it, fromDetail = false)
                    true
                } ?: false
            } else {
                if (position in current.items.indices) {
                    showItemMenu(current, position)
                    true
                } else {
                    false
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentPlaylistId != null) {
                    showLists()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        PremiumNav.attach(
            findViewById<FrameLayout>(R.id.bottomNavContainer), this, 2
        )
        refresh()
    }

    override fun onResume() {
        super.onResume()
        // Pode ter entrado item pelo "Adicionar à playlist" de outra tela.
        if (::adapter.isInitialized) refresh()
    }

    // ---------- estado / renderização ----------

    private fun currentPlaylist(): PlaylistStore.Playlist? =
        playlists.firstOrNull { it.id == currentPlaylistId }

    private fun refresh() {
        playlists = PlaylistStore.load(this)
        // Playlist aberta pode ter sido excluída em outra tela.
        if (currentPlaylistId != null && currentPlaylist() == null) {
            currentPlaylistId = null
        }
        val current = currentPlaylist()

        rows.clear()
        if (current == null) {
            headerTitle.setText(R.string.playlists_title)
            createPlaylistBtn.visibility = View.VISIBLE
            backToListsBtn.visibility = View.GONE
            detailActions.visibility = View.GONE
            for (playlist in playlists) {
                val count = playlist.items.size
                val subtitle = if (count == 1) {
                    getString(R.string.playlists_item_count_one)
                } else {
                    getString(R.string.playlists_item_count, count)
                }
                rows.add(Row(playlist.name, subtitle))
            }
            playlistEmpty.setText(R.string.playlists_empty)
        } else {
            headerTitle.text = current.name
            createPlaylistBtn.visibility = View.GONE
            backToListsBtn.visibility = View.VISIBLE
            detailActions.visibility = View.VISIBLE
            current.items.forEachIndexed { index, entry ->
                rows.add(Row("${index + 1}. ${entry.title}", entry.uri))
            }
            playlistEmpty.setText(R.string.playlists_detail_empty)
        }

        playlistEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        playlistList.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    private fun openDetail(playlistId: String) {
        currentPlaylistId = playlistId
        refresh()
    }

    private fun showLists() {
        currentPlaylistId = null
        refresh()
    }

    // ---------- ações ----------

    private fun promptCreatePlaylist() {
        PlaylistStore.promptName(
            this,
            R.string.playlists_create_title,
            "",
            R.string.playlist_create_action
        ) { name ->
            val created = PlaylistStore.create(this, name)
            Toast.makeText(
                this,
                getString(R.string.playlist_created, created.name),
                Toast.LENGTH_SHORT
            ).show()
            refresh()
        }
    }

    private fun playPlaylist(playlist: PlaylistStore.Playlist) {
        if (playlist.items.isEmpty()) {
            Toast.makeText(this, R.string.playlist_no_items_to_play, Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, MPVActivity::class.java).apply {
            putExtra(
                "filepath",
                Utils.makeMemoryPlaylist(playlist.items.map { it.uri }.asIterable())
            )
        }
        startActivity(intent)
    }

    private fun playEntry(entry: PlaylistStore.Entry) {
        val intent = Intent(this, MPVActivity::class.java).apply {
            putExtra("filepath", entry.uri)
        }
        startActivity(intent)
    }

    private fun showPlaylistMenu(playlist: PlaylistStore.Playlist, fromDetail: Boolean) {
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (!fromDetail) {
            options.add(getString(R.string.playlist_open) to { openDetail(playlist.id) })
        }
        options.add(getString(R.string.playlist_play) to { playPlaylist(playlist) })
        options.add(getString(R.string.playlist_rename) to { promptRename(playlist) })
        options.add(getString(R.string.playlist_delete) to { confirmDelete(playlist) })

        AlertDialog.Builder(this)
            .setTitle(playlist.name)
            .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                options[which].second()
            }
            .setNegativeButton(R.string.playlist_cancel, null)
            .show()
    }

    private fun showItemMenu(playlist: PlaylistStore.Playlist, index: Int) {
        val entry = playlist.items.getOrNull(index) ?: return
        val options = mutableListOf<Pair<String, () -> Unit>>()
        options.add(getString(R.string.playlist_play) to { playEntry(entry) })
        if (index > 0) {
            options.add(getString(R.string.playlist_item_move_up) to {
                PlaylistStore.move(this, playlist.id, index, index - 1)
                refresh()
            })
        }
        if (index < playlist.items.lastIndex) {
            options.add(getString(R.string.playlist_item_move_down) to {
                PlaylistStore.move(this, playlist.id, index, index + 1)
                refresh()
            })
        }
        options.add(getString(R.string.playlist_item_remove) to {
            if (PlaylistStore.remove(this, playlist.id, index)) {
                Toast.makeText(this, R.string.playlist_item_removed, Toast.LENGTH_SHORT).show()
            }
            refresh()
        })

        AlertDialog.Builder(this)
            .setTitle(entry.title)
            .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                options[which].second()
            }
            .setNegativeButton(R.string.playlist_cancel, null)
            .show()
    }

    private fun promptRename(playlist: PlaylistStore.Playlist) {
        PlaylistStore.promptName(
            this,
            R.string.playlist_rename,
            playlist.name,
            R.string.playlist_save_action
        ) { name ->
            if (PlaylistStore.rename(this, playlist.id, name)) {
                Toast.makeText(this, R.string.playlist_renamed, Toast.LENGTH_SHORT).show()
            }
            refresh()
        }
    }

    private fun confirmDelete(playlist: PlaylistStore.Playlist) {
        AlertDialog.Builder(this)
            .setTitle(R.string.playlist_delete)
            .setMessage(getString(R.string.playlist_delete_confirm, playlist.name))
            .setPositiveButton(R.string.playlist_delete_action) { _, _ ->
                if (PlaylistStore.delete(this, playlist.id)) {
                    Toast.makeText(this, R.string.playlist_deleted, Toast.LENGTH_SHORT).show()
                }
                if (currentPlaylistId == playlist.id) currentPlaylistId = null
                refresh()
            }
            .setNegativeButton(R.string.playlist_cancel, null)
            .show()
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    if (!name.isNullOrEmpty()) return name
                }
            }
        } catch (e: Exception) {
            // Cai para o último segmento do URI abaixo.
        }
        return uri.lastPathSegment ?: uri.toString()
    }

    // ---------- visual ----------

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun roundedBackground(fill: String, stroke: String?): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor(fill))
            if (stroke != null) setStroke(dp(1), Color.parseColor(stroke))
        }

    private fun stylePrimaryButton(button: Button) {
        button.background = roundedBackground("#8B3DFF", null)
        button.setTextColor(Color.WHITE)
    }

    private fun styleGhostButton(button: Button) {
        button.background = roundedBackground("#0D0D12", "#2A153F")
        button.setTextColor(Color.parseColor("#F5F0FF"))
    }

    private class Holder(val title: TextView, val subtitle: TextView)

    private inner class RowAdapter : BaseAdapter() {

        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Row = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val holder: Holder
            val card: LinearLayout
            if (convertView is LinearLayout && convertView.tag is Holder) {
                card = convertView
                holder = convertView.tag as Holder
            } else {
                val title = TextView(this@PlaylistsActivity).apply {
                    setTextColor(Color.parseColor("#F5F0FF"))
                    textSize = 16f
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                val subtitle = TextView(this@PlaylistsActivity).apply {
                    setTextColor(Color.parseColor("#9A93A8"))
                    textSize = 13f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                }
                card = LinearLayout(this@PlaylistsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedBackground("#0D0D12", "#2A153F")
                    setPadding(dp(16), dp(14), dp(16), dp(14))
                    layoutParams = ListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        // Respiro entre cartões sem precisar de divider.
                        topMargin = dp(4)
                        bottomMargin = dp(4)
                        marginStart = dp(8)
                        marginEnd = dp(8)
                    }
                    addView(title)
                    addView(subtitle)
                }
                holder = Holder(title, subtitle)
                card.tag = holder
            }
            val row = rows[position]
            holder.title.text = row.title
            holder.subtitle.text = row.subtitle
            holder.subtitle.visibility =
                if (row.subtitle.isEmpty()) View.GONE else View.VISIBLE
            return card
        }
    }
}

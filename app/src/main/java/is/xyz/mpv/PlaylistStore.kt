package `is`.xyz.mpv

import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Playlists do usuário, persistidas de verdade em SharedPreferences (JSON).
 *
 * Formato salvo:
 * `[{"id":"...","name":"...","items":[{"uri":"...","title":"..."}]}]`
 *
 * Toda mutação passa por [load] + [save], então a tela e o seletor
 * [choosePlaylist] sempre enxergam o mesmo estado.
 */
object PlaylistStore {

    private const val PREFS_NAME = "premium_playlists"
    private const val KEY_PLAYLISTS = "playlists_json"

    data class Entry(val uri: String, val title: String)

    data class Playlist(
        val id: String,
        var name: String,
        val items: MutableList<Entry> = mutableListOf()
    )

    fun load(ctx: Context): MutableList<Playlist> {
        val raw = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PLAYLISTS, null)
        if (raw.isNullOrEmpty()) return mutableListOf()
        return try {
            val array = JSONArray(raw)
            val result = mutableListOf<Playlist>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val items = mutableListOf<Entry>()
                val itemsArray = obj.optJSONArray("items")
                if (itemsArray != null) {
                    for (j in 0 until itemsArray.length()) {
                        val item = itemsArray.optJSONObject(j) ?: continue
                        val uri = item.optString("uri")
                        if (uri.isEmpty()) continue
                        val title = item.optString("title").ifEmpty { uri }
                        items.add(Entry(uri, title))
                    }
                }
                result.add(
                    Playlist(
                        id = obj.optString("id").ifEmpty { UUID.randomUUID().toString() },
                        name = obj.optString("name"),
                        items = items
                    )
                )
            }
            result
        } catch (e: Exception) {
            // JSON corrompido não pode derrubar a tela: começa vazio.
            mutableListOf()
        }
    }

    fun save(ctx: Context, list: List<Playlist>) {
        val array = JSONArray()
        for (playlist in list) {
            val itemsArray = JSONArray()
            for (entry in playlist.items) {
                itemsArray.put(
                    JSONObject()
                        .put("uri", entry.uri)
                        .put("title", entry.title)
                )
            }
            array.put(
                JSONObject()
                    .put("id", playlist.id)
                    .put("name", playlist.name)
                    .put("items", itemsArray)
            )
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PLAYLISTS, array.toString())
            .apply()
    }

    /** Cria, salva e devolve a playlist nova. Nome vazio vira "Nova playlist". */
    fun create(ctx: Context, name: String): Playlist {
        val list = load(ctx)
        val playlist = Playlist(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifEmpty { ctx.getString(R.string.playlists_create_title) }
        )
        list.add(playlist)
        save(ctx, list)
        return playlist
    }

    fun rename(ctx: Context, id: String, newName: String): Boolean {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return false
        val list = load(ctx)
        val playlist = list.firstOrNull { it.id == id } ?: return false
        playlist.name = trimmed
        save(ctx, list)
        return true
    }

    fun delete(ctx: Context, id: String): Boolean {
        val list = load(ctx)
        val removed = list.removeAll { it.id == id }
        if (removed) save(ctx, list)
        return removed
    }

    fun add(ctx: Context, playlistId: String, uri: String, title: String): Boolean {
        if (uri.isEmpty()) return false
        val list = load(ctx)
        val playlist = list.firstOrNull { it.id == playlistId } ?: return false
        playlist.items.add(Entry(uri, title.ifEmpty { uri }))
        save(ctx, list)
        return true
    }

    fun remove(ctx: Context, playlistId: String, index: Int): Boolean {
        val list = load(ctx)
        val playlist = list.firstOrNull { it.id == playlistId } ?: return false
        if (index !in playlist.items.indices) return false
        playlist.items.removeAt(index)
        save(ctx, list)
        return true
    }

    /** Move o item de [fromIndex] para [toIndex] (ex.: subir = from-1). */
    fun move(ctx: Context, playlistId: String, fromIndex: Int, toIndex: Int): Boolean {
        val list = load(ctx)
        val playlist = list.firstOrNull { it.id == playlistId } ?: return false
        if (fromIndex !in playlist.items.indices) return false
        if (toIndex !in playlist.items.indices) return false
        if (fromIndex == toIndex) return true
        val entry = playlist.items.removeAt(fromIndex)
        playlist.items.add(toIndex, entry)
        save(ctx, list)
        return true
    }

    /**
     * Mostra o seletor "Adicionar à playlist": playlists existentes +
     * "Criar nova playlist" (com campo de nome). Salva de verdade e
     * confirma com Toast em português.
     */
    fun choosePlaylist(ctx: Context, uri: String, title: String) {
        val playlists = load(ctx)
        val labels = playlists.map { it.name }.toMutableList()
        labels.add(ctx.getString(R.string.playlist_add_to_new))

        AlertDialog.Builder(ctx)
            .setTitle(R.string.playlist_add_to_title)
            .setItems(labels.toTypedArray()) { _, which ->
                if (which < playlists.size) {
                    val target = playlists[which]
                    if (add(ctx, target.id, uri, title)) {
                        Toast.makeText(
                            ctx,
                            ctx.getString(R.string.playlist_added_to, target.name),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } else {
                    promptNewPlaylist(ctx) { name ->
                        val created = create(ctx, name)
                        if (add(ctx, created.id, uri, title)) {
                            Toast.makeText(
                                ctx,
                                ctx.getString(R.string.playlist_added_to, created.name),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
            .setNegativeButton(R.string.playlist_cancel, null)
            .show()
    }

    /** Diálogo simples de nome, reaproveitado por criar/renomear. */
    fun promptName(
        ctx: Context,
        titleRes: Int,
        initial: String,
        positiveRes: Int,
        onConfirm: (String) -> Unit
    ) {
        val input = EditText(ctx).apply {
            setText(initial)
            setSelection(text.length)
            hint = ctx.getString(R.string.playlists_name_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
        }
        val padding = (20 * ctx.resources.displayMetrics.density).toInt()
        val container = android.widget.FrameLayout(ctx).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }
        AlertDialog.Builder(ctx)
            .setTitle(titleRes)
            .setView(container)
            .setPositiveButton(positiveRes) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(ctx, R.string.playlist_name_empty, Toast.LENGTH_SHORT).show()
                } else {
                    onConfirm(name)
                }
            }
            .setNegativeButton(R.string.playlist_cancel, null)
            .show()
    }

    private fun promptNewPlaylist(ctx: Context, onConfirm: (String) -> Unit) {
        promptName(
            ctx,
            R.string.playlists_create_title,
            "",
            R.string.playlist_create_action,
            onConfirm
        )
    }
}

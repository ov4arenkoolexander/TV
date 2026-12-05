package ua.but.tv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

data class TvChannel(val name: String, val url: String, val group: String = "Інші")

class MainActivity : Activity() {
    companion object {
        private const val UKRAINE_PLAYLIST_URL = "https://iptv-org.github.io/iptv/countries/ua.m3u"
    }
    private val channels = mutableListOf<TvChannel>()
    private val favorites = mutableSetOf<String>()
    private val autoCatalogUrls = mutableSetOf<String>()
    private val io = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var list: LinearLayout
    private lateinit var search: EditText
    private var showFavorites = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadSaved()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 20, 32, 20)
            setBackgroundColor(0xff101827.toInt())
        }
        root.addView(TextView(this).apply {
            text = "TV"
            textSize = 34f
            setTextColor(-1)
        })
        root.addView(TextView(this).apply {
            text = "Безкоштовні телеканали з легальних відкритих потоків"
            textSize = 16f
            setTextColor(0xffbdc9d9.toInt())
            setPadding(0, 0, 0, 16)
        })
        val sourceActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        sourceActions.addView(actionButton("Автопошук каналів") { discoverPublicChannels() }, weighted())
        sourceActions.addView(actionButton("Додати M3U") { choosePlaylist() }, weighted())
        root.addView(sourceActions)

        val filters = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        filters.addView(actionButton("Усі канали") { showFavorites = false; renderChannels() }, weighted())
        filters.addView(actionButton("Обране") { showFavorites = true; renderChannels() }, weighted())
        root.addView(filters)
        search = EditText(this).apply {
            hint = "Пошук каналів"
            singleLine = true
            textSize = 18f
            setTextColor(-1)
            setHintTextColor(0xff9aa9bd.toInt())
            setBackgroundColor(0xff243247.toInt())
            addTextChangedListener(SimpleTextWatcher { renderChannels() })
        }
        root.addView(search, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = 12; bottomMargin = 12
        })
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        root.isFocusableInTouchMode = true
        root.requestFocus()
        renderChannels()
    }

    private fun weighted() = LinearLayout.LayoutParams(0, 58, 1f).apply { marginEnd = 8 }
    private fun actionButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isFocusable = true
        setOnClickListener { action() }
    }

    private fun discoverPublicChannels() {
        android.widget.Toast.makeText(this, "Шукаю відкриті канали України…", android.widget.Toast.LENGTH_SHORT).show()
        io.execute {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(UKRAINE_PLAYLIST_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 25000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "TV-Android-App/1.0")
                }
                if (connection.responseCode !in 200..299) {
                    throw IllegalStateException("HTTP ${connection.responseCode}")
                }
                val playlist = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val found = parseM3u(playlist).distinctBy { it.url }
                mainHandler.post {
                    if (found.isEmpty()) {
                        android.widget.Toast.makeText(this, "У каталозі поки немає доступних каналів.", android.widget.Toast.LENGTH_LONG).show()
                    } else {
                        channels.removeAll { autoCatalogUrls.contains(it.url) }
                        autoCatalogUrls.clear()
                        autoCatalogUrls.addAll(found.map { it.url })
                        val existingUrls = channels.map { it.url }.toMutableSet()
                        found.filter { existingUrls.add(it.url) }.forEach { channels.add(it) }
                        favorites.retainAll(channels.map { it.url }.toSet())
                        saveChannels()
                        saveFavorites()
                        getSharedPreferences("tv_app", MODE_PRIVATE).edit()
                            .putString("auto_catalog_urls", JSONArray(autoCatalogUrls).toString()).apply()
                        showFavorites = false
                        renderChannels()
                        android.widget.Toast.makeText(this, "Каталог оновлено. Знайдено каналів: ${found.size}", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            } catch (_: Exception) {
                mainHandler.post {
                    android.widget.Toast.makeText(this, "Не вдалося завантажити каталог. Перевір інтернет і спробуй ще раз.", android.widget.Toast.LENGTH_LONG).show()
                }
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun choosePlaylist() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/x-mpegurl", "application/vnd.apple.mpegurl", "text/plain"))
        }
        startActivityForResult(intent, 101)
    }

    @Deprecated("Document picker compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 101 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
            val imported = parseM3u(text)
            channels.clear()
            channels.addAll(imported)
            favorites.retainAll(channels.map { it.url }.toSet())
            saveChannels()
            saveFavorites()
            showFavorites = false
            renderChannels()
            android.widget.Toast.makeText(this, "Імпортовано каналів: ${channels.size}", 1).show()
        } catch (_: Exception) {
            android.widget.Toast.makeText(this, "Не вдалося прочитати плейлист", 1).show()
        }
    }

    private fun parseM3u(text: String): List<TvChannel> {
        val output = mutableListOf<TvChannel>()
        var name = ""
        var group = "Інші"
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("#EXTINF", true)) {
                name = line.substringAfterLast(",").trim()
                group = Regex("""group-title="([^"]*)"""").find(line)?.groupValues?.get(1) ?: "Інші"
            } else if ((line.startsWith("https://") || line.startsWith("http://")) && !line.startsWith("#")) {
                output.add(TvChannel(name.ifBlank { "Канал ${output.size + 1}" }, line, group))
                name = ""
                group = "Інші"
            }
        }
        return output
    }

    private fun renderChannels() {
        if (!::list.isInitialized) return
        list.removeAllViews()
        val query = search.text.toString().trim()
        val visible = channels.filter {
            (!showFavorites || favorites.contains(it.url)) &&
                (query.isBlank() || it.name.contains(query, true) || it.group.contains(query, true))
        }
        if (visible.isEmpty()) {
            list.addView(TextView(this).apply {
                text = if (channels.isEmpty()) "Плейлист ще не додано. Натисніть «Додати M3U», щоб завантажити власний список легальних каналів."
                    else "Каналів не знайдено."
                textSize = 19f
                setTextColor(0xffd4deeb.toInt())
                setPadding(12, 28, 12, 28)
            })
            return
        }
        visible.forEach { channel ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(8, 4, 8, 4)
                setBackgroundColor(0xff1b293c.toInt())
                isFocusable = true
            }
            row.addView(TextView(this).apply {
                text = "${channel.name}\n${channel.group}"
                textSize = 18f
                setTextColor(-1)
                setPadding(12, 8, 8, 8)
            }, LinearLayout.LayoutParams(0, 66, 1f))
            row.addView(Button(this).apply {
                text = if (favorites.contains(channel.url)) "★" else "☆"
                contentDescription = "Обране"
                setOnClickListener {
                    if (!favorites.add(channel.url)) favorites.remove(channel.url)
                    saveFavorites()
                    renderChannels()
                }
            })
            row.addView(Button(this).apply {
                text = "Дивитися"
                setOnClickListener {
                    startActivity(Intent(this@MainActivity, PlayerActivity::class.java)
                        .putExtra(PlayerActivity.EXTRA_URL, channel.url)
                        .putExtra(PlayerActivity.EXTRA_NAME, channel.name))
                }
            })
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 8 })
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    private fun saveChannels() {
        val array = JSONArray()
        channels.forEach { array.put(JSONObject().put("name", it.name).put("url", it.url).put("group", it.group)) }
        getSharedPreferences("tv_app", MODE_PRIVATE).edit().putString("channels", array.toString()).apply()
    }
    private fun saveFavorites() {
        val array = JSONArray()
        favorites.forEach { array.put(it) }
        getSharedPreferences("tv_app", MODE_PRIVATE).edit().putString("favorites", array.toString()).apply()
    }
    private fun loadSaved() {
        val prefs = getSharedPreferences("tv_app", MODE_PRIVATE)
        try {
            val array = JSONArray(prefs.getString("channels", "[]"))
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                channels.add(TvChannel(item.optString("name"), item.optString("url"), item.optString("group", "Інші")))
            }
            val favs = JSONArray(prefs.getString("favorites", "[]"))
            for (i in 0 until favs.length()) favorites.add(favs.getString(i))
            val autoUrls = JSONArray(prefs.getString("auto_catalog_urls", "[]"))
            for (i in 0 until autoUrls.length()) autoCatalogUrls.add(autoUrls.getString(i))
        } catch (_: Exception) { }
    }
}

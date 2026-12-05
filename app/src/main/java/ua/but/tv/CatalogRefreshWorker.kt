package ua.but.tv

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class CatalogSource(val label: String, val url: String)

class CatalogRefreshWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("tv_app", Context.MODE_PRIVATE)
        return try {
            val sourcesJson = JSONArray(prefs.getString("catalog_sources", "[]"))
            val sourceUrls = mutableListOf<String>()
            for (i in 0 until sourcesJson.length()) {
                val url = sourcesJson.getJSONObject(i).optString("url")
                if (url.startsWith("https://iptv-org.github.io/iptv/")) sourceUrls.add(url)
            }
            if (sourceUrls.isEmpty()) {
                sourceUrls.add("https://iptv-org.github.io/iptv/countries/ua.m3u")
            }

            val downloaded = mutableListOf<TvChannel>()
            var successful = 0
            sourceUrls.forEach { source ->
                var connection: HttpURLConnection? = null
                try {
                    connection = (URL(source).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15000
                        readTimeout = 25000
                        requestMethod = "GET"
                        setRequestProperty("User-Agent", "TV-Android-App/1.0")
                    }
                    if (connection.responseCode in 200..299) {
                        val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        downloaded.addAll(parsePlaylist(text))
                        successful++
                    }
                } finally {
                    connection?.disconnect()
                }
            }
            if (successful == 0) return Result.retry()

            val autoUrls = JSONArray(prefs.getString("auto_catalog_urls", "[]"))
            val oldAuto = HashSet<String>()
            for (i in 0 until autoUrls.length()) oldAuto.add(autoUrls.getString(i))

            val channelsJson = JSONArray(prefs.getString("channels", "[]"))
            val retained = JSONArray()
            val existing = HashSet<String>()
            for (i in 0 until channelsJson.length()) {
                val item = channelsJson.getJSONObject(i)
                val url = item.optString("url")
                if (!oldAuto.contains(url) && existing.add(url)) retained.put(item)
            }

            val unique = downloaded.distinctBy { it.url }
            unique.forEach { channel ->
                if (existing.add(channel.url)) {
                    retained.put(JSONObject()
                        .put("name", channel.name)
                        .put("url", channel.url)
                        .put("group", channel.group))
                }
            }
            val newAutoUrls = JSONArray()
            unique.forEach { newAutoUrls.put(it.url) }

            val editor = prefs.edit()
                .putString("channels", retained.toString())
                .putString("auto_catalog_urls", newAutoUrls.toString())
            val favorites = JSONArray(prefs.getString("favorites", "[]"))
            val validUrls = existing
            val validFavorites = JSONArray()
            for (i in 0 until favorites.length()) {
                val favorite = favorites.optString(i)
                if (validUrls.contains(favorite)) validFavorites.put(favorite)
            }
            editor.putString("favorites", validFavorites.toString()).apply()
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private fun parsePlaylist(text: String): List<TvChannel> {
        val result = mutableListOf<TvChannel>()
        var name = ""
        var group = "Інші"
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("#EXTINF", true)) {
                name = line.substringAfterLast(",").trim()
                group = Regex("""group-title="([^"]*)"""").find(line)?.groupValues?.get(1) ?: "Інші"
            } else if (line.startsWith("https://") || line.startsWith("http://")) {
                result.add(TvChannel(name.ifBlank { "Канал ${result.size + 1}" }, line, group))
                name = ""
                group = "Інші"
            }
        }
        return result
    }
}

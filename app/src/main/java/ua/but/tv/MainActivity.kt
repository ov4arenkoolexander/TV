package ua.but.tv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.graphics.drawable.GradientDrawable
import android.widget.FrameLayout
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.widget.Button
import android.app.AlertDialog
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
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
    private var fullscreenCustomView: android.view.View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var previousSystemUiVisibility: Int = 0

    fun onShowCustomView(view: android.view.View?, callback: WebChromeClient.CustomViewCallback?) {
        if (view == null || fullscreenCustomView != null) { callback?.onCustomViewHidden(); return }
        fullscreenCustomView = view
        fullscreenCallback = callback
        previousSystemUiVisibility = window.decorView.systemUiVisibility
        val decor = window.decorView as FrameLayout
        (view.parent as? ViewGroup)?.removeView(view)
        decor.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        window.decorView.systemUiVisibility = (
            android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
            android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        )
    }

    fun onHideCustomView() {
        val view = fullscreenCustomView ?: return
        (view.parent as? ViewGroup)?.removeView(view)
        fullscreenCustomView = null
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
        window.decorView.systemUiVisibility = previousSystemUiVisibility
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        if (fullscreenCustomView != null) onHideCustomView() else super.onBackPressed()
    }
    companion object {
        private val CATALOG_SOURCES = listOf(
            CatalogSource("Україна", "https://iptv-org.github.io/iptv/countries/ua.m3u"),
            CatalogSource("Польща", "https://iptv-org.github.io/iptv/countries/pl.m3u"),
            CatalogSource("Німеччина", "https://iptv-org.github.io/iptv/countries/de.m3u"),
            CatalogSource("Велика Британія", "https://iptv-org.github.io/iptv/countries/uk.m3u"),
            CatalogSource("США", "https://iptv-org.github.io/iptv/countries/us.m3u"),
            CatalogSource("Новини", "https://iptv-org.github.io/iptv/categories/news.m3u"),
            CatalogSource("Спорт", "https://iptv-org.github.io/iptv/categories/sports.m3u"),
            CatalogSource("Фільми", "https://iptv-org.github.io/iptv/categories/movies.m3u"),
            CatalogSource("Музика", "https://iptv-org.github.io/iptv/categories/music.m3u"),
            CatalogSource("Дитячі", "https://iptv-org.github.io/iptv/categories/kids.m3u")
        )
    }
    private val channels = mutableListOf<TvChannel>()
    private val favorites = mutableSetOf<String>()
    private val autoCatalogUrls = mutableSetOf<String>()
    private val selectedSources = mutableListOf(CATALOG_SOURCES.first())
    private val io = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var list: LinearLayout
    private lateinit var search: EditText
    private var showFavorites = false
    private val channelStatus = mutableMapOf<String, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadSaved()
        scheduleCatalogRefresh()
        WorkManager.getInstance(this).cancelUniqueWork("tv_app_update_check")
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 210)
        }
        // Keep the layout predictable on phones and TVs; system bars are handled with window insets.
        val rootBaseHorizontal = (16 * resources.displayMetrics.density).toInt()
        val rootBaseVertical = (14 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(rootBaseHorizontal, rootBaseVertical, rootBaseHorizontal, rootBaseVertical)
            setBackgroundColor(0xff0b1020.toInt())
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                rootBaseHorizontal + bars.left,
                rootBaseVertical + bars.top,
                rootBaseHorizontal + bars.right,
                rootBaseVertical + bars.bottom
            )
            insets
        }
        val channelPage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sourceActions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        fun addSourceAction(label: String, action: () -> Unit) {
            val params = LinearLayout.LayoutParams(-1, 52).apply {
                bottomMargin = 7
            }
            sourceActions.addView(actionButton(label, action), params)
        }
        addSourceAction("Джерела каналів") { chooseCatalogSources() }
        addSourceAction("Оновити каталог") { discoverPublicChannels() }
        addSourceAction("Додати M3U") { choosePlaylist() }
        addSourceAction("Аналіз каналів") { analyzeChannels() }
        addSourceAction("Налаштування") { showAppSettings() }
        channelPage.addView(sourceActions)

        val filters = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        filters.addView(actionButton("Усі канали") { showFavorites = false; renderChannels() }, LinearLayout.LayoutParams(0, 48, 1f).apply { marginEnd = 5 })
        filters.addView(actionButton("Обране") { showFavorites = true; renderChannels() }, LinearLayout.LayoutParams(0, 48, 1f).apply { marginEnd = 5 })
        filters.addView(actionButton("Історія") { showHistory() }, LinearLayout.LayoutParams(0, 48, 1f))
        channelPage.addView(filters, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })

        search = EditText(this).apply {
            hint = "⌕  Пошук телеканалів"
            setSingleLine(true)
            textSize = 17f
            setTextColor(0xfff4f7ff.toInt())
            setHintTextColor(0xff8998b0.toInt())
            background = rounded(0xff18243a.toInt(), 16)
            setPadding(18, 12, 18, 12)
            addTextChangedListener(SimpleTextWatcher { renderChannels() })
        }
        channelPage.addView(search, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = 12; bottomMargin = 12
        })
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        channelPage.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pages = FrameLayout(this)
        val sitePage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(8, 12, 8, 8) }
        val torrentPage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 24, 20, 20); background = rounded(0xff111d30.toInt(), 20) }
        fun selectPage(index: Int) {
            channelPage.visibility = if (index == 0) android.view.View.VISIBLE else android.view.View.GONE
            sitePage.visibility = if (index == 1) android.view.View.VISIBLE else android.view.View.GONE
            torrentPage.visibility = if (index == 2) android.view.View.VISIBLE else android.view.View.GONE
        }
        tabs.addView(actionButton("Телеканали") { selectPage(0); sourceActions.getChildAt(0)?.requestFocus() }, LinearLayout.LayoutParams(0, 48, 1f).apply { marginEnd = 5 })
        tabs.addView(actionButton("Фільми із сайтів") { selectPage(1); sitePage.getChildAt(0)?.requestFocus() }, LinearLayout.LayoutParams(0, 48, 1f).apply { marginEnd = 5 })
        tabs.addView(actionButton("Торенти") { selectPage(2); torrentPage.getChildAt(2)?.requestFocus() }, LinearLayout.LayoutParams(0, 48, 1f))
        root.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 })
        val address = EditText(this).apply {
            hint = "Введи адресу сайту (https://...)"
            setSingleLine(true)
            textSize = 15f
            setTextColor(0xfff4f7ff.toInt())
            setHintTextColor(0xff8998b0.toInt())
            background = rounded(0xff18243a.toInt(), 14)
            setPadding(14, 10, 14, 10)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
        }
        val siteStatus = TextView(this).apply {
            text = "Введи адресу сайту. Сумісність відео залежить від самого сайту."
            textSize = 12f
            setTextColor(0xff9aabc4.toInt())
            setPadding(4, 6, 4, 6)
        }
        val browser = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            isFocusable = true
            isFocusableInTouchMode = true
            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    siteStatus.text = if (newProgress < 100) "Завантаження сайту: $newProgress%" else view?.title ?: "Сайт готовий"
                }
                override fun onShowCustomView(view: android.view.View?, callback: CustomViewCallback?) {
                    this@MainActivity.onShowCustomView(view, callback)
                }
                override fun onHideCustomView() {
                    this@MainActivity.onHideCustomView()
                }
            }
            setBackgroundColor(0xff080d18.toInt())
        }
        fun openEnteredSite() {
            var target = address.text.toString().trim()
            if (target.isBlank()) return
            if (!target.startsWith("https://") && !target.startsWith("http://")) target = "https://$target"
            address.setText(target)
            browser.loadUrl(target)
            browser.requestFocus()
        }
        address.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                openEnteredSite()
                true
            } else false
        }
        val browserActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        browserActions.addView(address, LinearLayout.LayoutParams(0, 52, 1f).apply { marginEnd = 8 })
        browserActions.addView(actionButton("Перейти") { openEnteredSite() }, LinearLayout.LayoutParams(-2, 52))
        sitePage.addView(browserActions)
        val navigation = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        navigation.addView(actionButton("Назад") { if (browser.canGoBack()) browser.goBack() }, LinearLayout.LayoutParams(0, 46, 1f).apply { marginEnd = 5 })
        navigation.addView(actionButton("Вперед") { if (browser.canGoForward()) browser.goForward() }, LinearLayout.LayoutParams(0, 46, 1f).apply { marginEnd = 5 })
        navigation.addView(actionButton("Оновити") { browser.reload() }, LinearLayout.LayoutParams(0, 46, 1f).apply { marginEnd = 5 })
        navigation.addView(actionButton("Додому") { browser.loadUrl("https://archive.org/") }, LinearLayout.LayoutParams(0, 46, 1f))
        sitePage.addView(navigation, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6 })
        sitePage.addView(siteStatus)
        sitePage.addView(browser, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = 6 })
        torrentPage.addView(TextView(this).apply { text = "Перегляд через торенти"; textSize = 23f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(0xfff4f7ff.toInt()) })
        torrentPage.addView(TextView(this).apply { text = "Окремий P2P-розділ призначений для фільмів, які правовласники дозволили поширювати через торенти. Використовуй лише легальні джерела."; textSize = 16f; setTextColor(0xffaebbd0.toInt()); setPadding(0, 12, 0, 16) })
        torrentPage.addView(actionButton("Відкрити .torrent-файл") {
            val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"; putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/x-bittorrent", "application/octet-stream")) }
            startActivityForResult(pick, 303)
        }, LinearLayout.LayoutParams(-1, 52))
        torrentPage.addView(actionButton("Відкрити magnet-посилання") {
            val field = EditText(this).apply { hint = "magnet:?xt=..." }
            AlertDialog.Builder(this).setTitle("Magnet-посилання").setView(field)
                .setPositiveButton("Відкрити") { _, _ ->
                    val link = field.text.toString().trim()
                    if (link.startsWith("magnet:?")) {
                        try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link))) }
                        catch (_: Exception) { android.widget.Toast.makeText(this, "Не знайдено сумісного торрент-застосунку.", android.widget.Toast.LENGTH_LONG).show() }
                    } else android.widget.Toast.makeText(this, "Перевір magnet-посилання.", android.widget.Toast.LENGTH_SHORT).show()
                }.setNegativeButton("Скасувати", null).show()
        }, LinearLayout.LayoutParams(-1, 52).apply { topMargin = 8 })
        torrentPage.addView(TextView(this).apply { text = "Торент-файл або magnet відкривається у встановленому сумісному застосунку. Використовуй лише матеріали, поширення яких дозволене правовласником."; textSize = 13f; setTextColor(0xff8998b0.toInt()); setPadding(0, 14, 0, 0) })
        pages.addView(channelPage, FrameLayout.LayoutParams(-1, -1))
        pages.addView(sitePage, FrameLayout.LayoutParams(-1, -1))
        pages.addView(torrentPage, FrameLayout.LayoutParams(-1, -1))
        root.addView(pages, LinearLayout.LayoutParams(-1, 0, 1f))
        selectPage(0)
        setContentView(root)
        root.isFocusableInTouchMode = true
        // Start with a visible, usable focus target for Android TV remotes.
        tabs.getChildAt(0)?.requestFocus()
        renderChannels()
        if (savedInstanceState == null) AppUpdater.checkAndPrompt(this, showNoUpdate = false)
    }

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

    private fun weighted() = LinearLayout.LayoutParams(0, 54, 1f).apply { marginEnd = 8 }
    private fun actionButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        textSize = 14f
        minHeight = 48
        minimumHeight = 48
        minWidth = 0
        minimumWidth = 0
        isAllCaps = false
        gravity = Gravity.CENTER
        setPadding(12, 0, 12, 0)
        setTextColor(0xffeaf1ff.toInt())
        background = focusableRoundedBackground()
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        setOnClickListener { action() }
    }

    private fun channelButtonBackground(): android.graphics.drawable.Drawable {
        fun shape(color: Int) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = 12 * resources.displayMetrics.density
            setStroke((2 * resources.displayMetrics.density).toInt().coerceAtLeast(1), 0xffb9d9ff.toInt())
        }
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(0xffffc857.toInt()))
            addState(intArrayOf(android.R.attr.state_pressed), shape(0xff8dc7ff.toInt()))
            addState(intArrayOf(), shape(0xff78b7ff.toInt()))
        }
    }

    private fun focusableRoundedBackground(): android.graphics.drawable.Drawable {
        fun shape(color: Int) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = 14 * resources.displayMetrics.density
        }
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(0xff3988df.toInt()))
            addState(intArrayOf(android.R.attr.state_pressed), shape(0xff2e70b8.toInt()))
            addState(intArrayOf(), shape(0xff263a5a.toInt()))
        }
    }

    private fun showAppSettings() {
        AlertDialog.Builder(this)
            .setTitle("Налаштування застосунку")
            .setItems(arrayOf("Перевірити оновлення", "Про застосунок")) { _, which ->
                when (which) {
                    0 -> AppUpdater.checkAndPrompt(this)
                    1 -> AlertDialog.Builder(this)
                        .setTitle("TV")
                        .setMessage("Версія ${packageManager.getPackageInfo(packageName, 0).versionName}\nБезкоштовний перегляд відкритих телеканалів.")
                        .setPositiveButton("Гаразд", null)
                        .show()
                }
            }
            .setNegativeButton("Закрити", null)
            .show()
    }

    private fun chooseCatalogSources() {
        val labels = CATALOG_SOURCES.map { it.label }.toTypedArray()
        val checked = BooleanArray(CATALOG_SOURCES.size) { source ->
            selectedSources.any { it.url == CATALOG_SOURCES[source].url }
        }
        AlertDialog.Builder(this)
            .setTitle("Оберіть країни та категорії")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Зберегти") { _, _ ->
                selectedSources.clear()
                CATALOG_SOURCES.forEachIndexed { index, source ->
                    if (checked[index]) selectedSources.add(source)
                }
                if (selectedSources.isEmpty()) selectedSources.add(CATALOG_SOURCES.first())
                saveSelectedSources()
                android.widget.Toast.makeText(this, "Обрано джерел: ${selectedSources.size}", android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    private fun scheduleCatalogRefresh() {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val request = PeriodicWorkRequestBuilder<CatalogRefreshWorker>(24, TimeUnit.HOURS).setConstraints(constraints).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("tv_catalog_refresh", ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun saveSelectedSources() {
        val array = JSONArray()
        selectedSources.forEach { array.put(JSONObject().put("label", it.label).put("url", it.url)) }
        getSharedPreferences("tv_app", MODE_PRIVATE).edit().putString("catalog_sources", array.toString()).apply()
    }

    private fun discoverPublicChannels() {
        if (selectedSources.isEmpty()) selectedSources.add(CATALOG_SOURCES.first())
        val sources = selectedSources.toList()
        android.widget.Toast.makeText(this, "Оновлюю каталог із джерел: ${sources.size}…", android.widget.Toast.LENGTH_SHORT).show()
        io.execute {
            try {
                val found = mutableListOf<TvChannel>()
                var successfulSources = 0
                sources.forEach { source ->
                    var connection: HttpURLConnection? = null
                    try {
                        connection = (URL(source.url).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 15000
                            readTimeout = 25000
                            requestMethod = "GET"
                            setRequestProperty("User-Agent", "TV-Android-App/1.0")
                        }
                        if (connection.responseCode in 200..299) {
                            val playlist = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                            found.addAll(parseM3u(playlist))
                            successfulSources++
                        }
                    } finally { connection?.disconnect() }
                }
                val unique = found.distinctBy { it.url }
                mainHandler.post {
                    if (successfulSources == 0) {
                        android.widget.Toast.makeText(this, "Не вдалося завантажити жодне джерело. Перевір інтернет.", android.widget.Toast.LENGTH_LONG).show()
                    } else {
                        channels.removeAll { autoCatalogUrls.contains(it.url) }
                        autoCatalogUrls.clear()
                        autoCatalogUrls.addAll(unique.map { it.url })
                        val existingUrls = channels.map { it.url }.toMutableSet()
                        unique.filter { existingUrls.add(it.url) }.forEach { channels.add(it) }
                        favorites.retainAll(channels.map { it.url }.toSet())
                        saveChannels()
                        saveFavorites()
                        getSharedPreferences("tv_app", MODE_PRIVATE).edit().putString("auto_catalog_urls", JSONArray(autoCatalogUrls).toString()).apply()
                        showFavorites = false
                        renderChannels()
                        android.widget.Toast.makeText(this, "Каталог оновлено: ${unique.size} каналів із ${successfulSources} джерел", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            } catch (_: Exception) {
                mainHandler.post { android.widget.Toast.makeText(this, "Помилка оновлення каталогу. Спробуй пізніше.", android.widget.Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun analyzeChannels() {
        if (channels.isEmpty()) {
            android.widget.Toast.makeText(this, "Спочатку завантаж плейлист або каталог.", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val snapshot = channels.toList()
        android.widget.Toast.makeText(this, "Аналізую ${snapshot.size} каналів…", android.widget.Toast.LENGTH_LONG).show()
        io.execute {
            val pool = Executors.newFixedThreadPool(8)
            try {
                val results = pool.invokeAll(snapshot.map { channel ->
                    java.util.concurrent.Callable {
                        var connection: HttpURLConnection? = null
                        try {
                            connection = (URL(channel.url).openConnection() as HttpURLConnection).apply {
                                connectTimeout = 7000
                                readTimeout = 7000
                                instanceFollowRedirects = true
                                requestMethod = "GET"
                                setRequestProperty("Range", "bytes=0-0")
                                setRequestProperty("User-Agent", "Mozilla/5.0 TV-Android-App")
                                setRequestProperty("Accept", "*/*")
                            }
                            val code = connection.responseCode
                            val status = when {
                                code in 200..399 -> "Працює"
                                code == 401 || code == 403 -> "Заборонено · HTTP $code"
                                code == 404 || code == 410 -> "Не знайдено · HTTP $code"
                                code == 429 -> "Забагато запитів · HTTP 429"
                                code in 500..599 -> "Помилка сервера · HTTP $code"
                                else -> "HTTP $code"
                            }
                            channel.url to status
                        } catch (_: Exception) {
                            channel.url to "Не вдалося перевірити"
                        } finally {
                            try { connection?.disconnect() } catch (_: Exception) {}
                        }
                    }
                })
                val checked = results.mapNotNull { try { it.get() } catch (_: Exception) { null } }.toMap()
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    channelStatus.putAll(checked)
                    saveChannelStatus()
                    renderChannels()
                    val working = checked.values.count { it == "Працює" }
                    val blocked = checked.values.count { it.startsWith("Заборонено") }
                    val server = checked.values.count { it.startsWith("Помилка сервера") }
                    val missing = checked.values.count { it.startsWith("Не знайдено") }
                    android.widget.Toast.makeText(
                        this,
                        "Аналіз завершено: працює $working · 403 $blocked · помилки сервера $server · відсутні $missing. Канали не видалено.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                pool.shutdownNow()
            }
        }
    }

    private fun saveChannelStatus() {
        val json = JSONObject()
        channelStatus.forEach { (url, status) -> json.put(url, status) }
        getSharedPreferences("tv_app", MODE_PRIVATE).edit().putString("channel_status", json.toString()).apply()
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
        if (requestCode == 303 && resultCode == RESULT_OK) {
            val torrentUri = data?.data ?: return
            val openTorrent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(torrentUri, "application/x-bittorrent")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try { startActivity(Intent.createChooser(openTorrent, "Відкрити торрент-клієнтом")) }
            catch (_: Exception) { android.widget.Toast.makeText(this, "Не знайдено сумісного торрент-застосунку.", android.widget.Toast.LENGTH_LONG).show() }
            return
        }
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

    private fun launchPlayer(channel: TvChannel) {
        saveToHistory(channel)
        val intent = Intent(this, PlayerActivity::class.java)
            .putExtra(PlayerActivity.EXTRA_URL, channel.url)
            .putExtra(PlayerActivity.EXTRA_NAME, channel.name)
            .putStringArrayListExtra(PlayerActivity.EXTRA_CHANNEL_NAMES, ArrayList(channels.map { it.name }))
            .putStringArrayListExtra(PlayerActivity.EXTRA_CHANNEL_URLS, ArrayList(channels.map { it.url }))
        startActivity(intent)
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
                background = rounded(0xff17243a.toInt(), 18)
                isFocusable = false
                isClickable = false
                descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            }
            val status = channelStatus[channel.url]
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = channel.name
                    textSize = if (resources.configuration.smallestScreenWidthDp < 600) 15f else 18f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(0xfff3f6ff.toInt())
                })
                addView(TextView(this@MainActivity).apply {
                    text = channel.group + (status?.let { "  ·  $it" } ?: "")
                    textSize = 11f
                    setTextColor(when {
                        status == "Працює" -> 0xff78d6a5.toInt()
                        status == null -> 0xff9aabc4.toInt()
                        else -> 0xffffbd75.toInt()
                    })
                    setPadding(0, 3, 0, 0)
                })
                setPadding(12, 8, 8, 8)
            }, LinearLayout.LayoutParams(0, if (resources.configuration.smallestScreenWidthDp < 600) 66 else 72, 1f))
            row.addView(Button(this).apply {
                text = if (favorites.contains(channel.url)) "★" else "☆"
                isAllCaps = false
                setTextColor(0xfff3f6ff.toInt())
                background = channelButtonBackground()
                contentDescription = "Обране"
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                minWidth = 0
                minimumWidth = 0
                setPadding(8, 0, 8, 0)
                layoutParams = LinearLayout.LayoutParams(58, 54).apply { marginEnd = 8 }
                setOnClickListener {
                    if (!favorites.add(channel.url)) favorites.remove(channel.url)
                    saveFavorites()
                    renderChannels()
                }
            })
            row.addView(Button(this).apply {
                text = "Дивитися"
                isAllCaps = false
                textSize = 14f
                setTextColor(0xff071321.toInt())
                background = channelButtonBackground()
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                minWidth = 0
                minimumWidth = 0
                setPadding(14, 0, 14, 0)
                layoutParams = LinearLayout.LayoutParams(116, 54)
                setOnClickListener { launchPlayer(channel) }
            })
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 8 })
        }
    }

    private fun saveToHistory(channel: TvChannel) {
        val prefs = getSharedPreferences("tv_app", MODE_PRIVATE)
        val old = JSONArray(prefs.getString("history", "[]"))
        val entries = mutableListOf<JSONObject>()
        for (i in 0 until old.length()) {
            val item = old.optJSONObject(i) ?: continue
            if (item.optString("url") != channel.url) entries.add(item)
        }
        entries.add(0, JSONObject().put("name", channel.name).put("url", channel.url))
        val saved = JSONArray()
        entries.take(30).forEach { saved.put(it) }
        prefs.edit().putString("history", saved.toString()).apply()
    }

    private fun showHistory() {
        val history = JSONArray(getSharedPreferences("tv_app", MODE_PRIVATE).getString("history", "[]"))
        if (history.length() == 0) {
            android.widget.Toast.makeText(this, "Історія перегляду порожня", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val entries = (0 until history.length()).map { history.getJSONObject(it) }
        AlertDialog.Builder(this).setTitle("Нещодавно переглянуті")
            .setItems(entries.map { it.optString("name", "Телеканал") }.toTypedArray()) { _, which ->
                val item = entries[which]
                val url = item.optString("url")
                val name = item.optString("name", "Телеканал")
                launchPlayer(TvChannel(name, url))
            }.setNegativeButton("Закрити", null).show()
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
            val statusJson = JSONObject(prefs.getString("channel_status", "{}"))
            statusJson.keys().forEach { key -> channelStatus[key] = statusJson.optString(key) }
            val savedSources = JSONArray(prefs.getString("catalog_sources", "[]"))
            if (savedSources.length() > 0) {
                selectedSources.clear()
                for (i in 0 until savedSources.length()) {
                    val item = savedSources.getJSONObject(i)
                    val url = item.optString("url")
                    val known = CATALOG_SOURCES.find { it.url == url }
                    if (known != null) selectedSources.add(known)
                }
                if (selectedSources.isEmpty()) selectedSources.add(CATALOG_SOURCES.first())
            }
        } catch (_: Exception) { }
    }
}

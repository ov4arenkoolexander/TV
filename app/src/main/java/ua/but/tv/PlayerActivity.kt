package ua.but.tv

import android.app.Activity
import android.app.AlertDialog
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.datasource.HttpDataSource
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

class PlayerActivity : Activity() {
    private var player: ExoPlayer? = null
    private lateinit var channelLabel: TextView
    private val timerHandler = Handler(Looper.getMainLooper())
    private var sleepTask: Runnable? = null
    private lateinit var channelNames: ArrayList<String>
    private lateinit var channelUrls: ArrayList<String>
    private var currentIndex = 0
    private val retryCounts = mutableMapOf<Int, Int>()
    private val failedChannels = mutableSetOf<Int>()
    private var recoveryTask: Runnable? = null
    private lateinit var audioManager: AudioManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)

        val firstUrl = intent.getStringExtra(EXTRA_URL)
        val firstName = intent.getStringExtra(EXTRA_NAME) ?: "Телеканал"
        if (firstUrl.isNullOrBlank()) {
            finish()
            return
        }

        channelNames = intent.getStringArrayListExtra(EXTRA_CHANNEL_NAMES) ?: arrayListOf(firstName)
        channelUrls = intent.getStringArrayListExtra(EXTRA_CHANNEL_URLS) ?: arrayListOf(firstUrl)
        if (channelNames.size != channelUrls.size || channelUrls.isEmpty()) {
            channelNames = arrayListOf(firstName)
            channelUrls = arrayListOf(firstUrl)
        }
        currentIndex = channelUrls.indexOf(firstUrl).takeIf { it >= 0 } ?: 0
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager

        val root = FrameLayout(this).apply { setBackgroundColor(0xff080d18.toInt()) }
        val view = PlayerView(this).apply {
            useController = true
            keepScreenOn = true
        }
        root.addView(view, FrameLayout.LayoutParams(-1, -1))

        channelLabel = TextView(this).apply {
            text = channelNames[currentIndex]
            textSize = 18f
            setTextColor(-1)
            setPadding(18, 12, 18, 12)
            background = rounded(0xee111d30.toInt(), 16)
        }
        root.addView(channelLabel, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val menuButton = Button(this).apply {
            text = "КЕРУВАННЯ"
            isAllCaps = false
            setTextColor(0xffedf4ff.toInt())
            background = rounded(0xff263a5a.toInt(), 14)
            isFocusable = true
            setOnClickListener { showPlayerMenu() }
        }
        root.addView(menuButton, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START
        ).apply { setMargins(24, 0, 0, 24) })

        val sleepButton = Button(this).apply {
            text = "ТАЙМЕР СНУ"
            isAllCaps = false
            setTextColor(0xff071321.toInt())
            background = rounded(0xff78b7ff.toInt(), 14)
            isFocusable = true
            setOnClickListener { showSleepTimer() }
        }
        root.addView(sleepButton, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply { setMargins(0, 0, 24, 24) })

        setContentView(root)
        try {
            val exo = ExoPlayer.Builder(this).build()
            player = exo
            view.player = exo
            exo.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    val httpError = findHttpStatusError(error)
                    val code = httpError?.first
                    val attempt = retryCounts[currentIndex] ?: 0
                    val permanent = code == 401 || code == 403 || code == 404 || code == 410
                    val retryLimit = if (code == 429) 3 else 2
                    val canRetry = !permanent && attempt < retryLimit
                    if (canRetry) {
                        val nextAttempt = attempt + 1
                        retryCounts[currentIndex] = nextAttempt
                        val delay = if (code == 429) 10000L else if (nextAttempt == 1) 2000L else 5000L
                        channelLabel.text = "${channelNames[currentIndex]}\nПомилка ${code?.let { "HTTP $it" } ?: error.errorCodeName}. Повторна спроба $nextAttempt/$retryLimit…"
                        recoveryTask?.let { timerHandler.removeCallbacks(it) }
                        val task = Runnable {
                            if (isFinishing || isDestroyed) return@Runnable
                            player?.seekTo(currentIndex, 0L)
                            player?.prepare()
                            player?.playWhenReady = true
                        }
                        recoveryTask = task
                        timerHandler.postDelayed(task, delay)
                    } else {
                        failedChannels.add(currentIndex)
                        val reason = httpError?.second ?: error.errorCodeName
                        channelLabel.text = "${channelNames[currentIndex]}\nНедоступний: $reason. Шукаю інший канал…"
                        recoveryTask?.let { timerHandler.removeCallbacks(it) }
                        val task = Runnable { skipToNextAvailable() }
                        recoveryTask = task
                        timerHandler.postDelayed(task, 900L)
                    }
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    recoveryTask?.let { timerHandler.removeCallbacks(it) }
                    recoveryTask = null
                    currentIndex = player?.currentMediaItemIndex?.coerceIn(0, channelNames.lastIndex) ?: currentIndex
                    channelLabel.text = channelNames[currentIndex]
                }
            })
            playCurrentChannel()
        } catch (error: Exception) {
            channelLabel.text = "Помилка запуску плеєра: ${error.javaClass.simpleName}"
        }
    }

    // Support channel +/- keys and common Android TV DPAD/page/media keys.
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_CHANNEL_UP,
                android.view.KeyEvent.KEYCODE_DPAD_UP,
                android.view.KeyEvent.KEYCODE_PAGE_UP,
                android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    switchChannel(-1)
                    return true
                }
                android.view.KeyEvent.KEYCODE_CHANNEL_DOWN,
                android.view.KeyEvent.KEYCODE_DPAD_DOWN,
                android.view.KeyEvent.KEYCODE_PAGE_DOWN,
                android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    switchChannel(1)
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun switchChannel(direction: Int) {
        val exo = player ?: return
        if (channelUrls.isEmpty()) return
        val next = (exo.currentMediaItemIndex + direction + channelUrls.size) % channelUrls.size
        failedChannels.remove(next)
        retryCounts.remove(next)
        currentIndex = next
        channelLabel.text = "Перемикаю на ${channelNames[next]}…"
        exo.seekTo(next, 0L)
        exo.playWhenReady = true
        android.widget.Toast.makeText(this, channelNames[next], android.widget.Toast.LENGTH_SHORT).show()
    }
    private fun playCurrentChannel() {
        val exo = player ?: return
        channelLabel.text = channelNames[currentIndex]
        val items = channelUrls.mapIndexed { index, url ->
            MediaItem.Builder()
                .setUri(url)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(channelNames[index]).build())
                .build()
        }
        // Завантажуємо список каналів як плейлист плеєра: кнопки «попередній/наступний»
        // перемикають телеканали, а не залишаються неактивними.
        exo.setMediaItems(items, currentIndex, 0L)
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

    private fun skipToNextAvailable() {
        val exo = player ?: return
        if (channelUrls.isEmpty()) return
        for (step in 1..channelUrls.size) {
            val candidate = (currentIndex + step) % channelUrls.size
            if (!failedChannels.contains(candidate)) {
                currentIndex = candidate
                channelLabel.text = "Перемикаю на ${channelNames[currentIndex]}…"
                exo.seekTo(currentIndex, 0L)
                exo.prepare()
                exo.playWhenReady = true
                return
            }
        }
        exo.pause()
        channelLabel.text = "Не вдалося відкрити канали зі списку.\nПеревір джерела або спробуй пізніше."
    }

    private fun findHttpStatusError(error: PlaybackException): Pair<Int, String>? {
        var cause: Throwable? = error
        val visited = mutableSetOf<Throwable>()
        while (cause != null && visited.add(cause)) {
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                val reason = when (cause.responseCode) {
                    401 -> "потрібна авторизація"
                    403 -> "сервер заборонив доступ"
                    404 -> "потік не знайдено"
                    408 -> "сервер не відповів вчасно"
                    410 -> "потік видалено"
                    429 -> "забагато запитів, спробуй пізніше"
                    in 500..599 -> "помилка на сервері каналу"
                    else -> "сервер повернув помилку"
                }
                return cause.responseCode to reason
            }
            cause = cause.cause
        }
        return null
    }

    private fun showPlayerMenu() {
        val items = arrayOf("Список каналів", "Телепрограма", "Яскравість", "Гучність", "Налаштування")
        AlertDialog.Builder(this)
            .setTitle("Керування плеєром")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showChannels()
                    1 -> showProgramGuide()
                    2 -> showBrightness()
                    3 -> showVolume()
                    4 -> showSettings()
                }
            }
            .setNegativeButton("Закрити", null)
            .show()
    }

    private fun showChannels() {
        AlertDialog.Builder(this)
            .setTitle("Канали")
            .setSingleChoiceItems(channelNames.toTypedArray(), currentIndex) { dialog, which ->
                currentIndex = which
                playCurrentChannel()
                dialog.dismiss()
            }
            .setNegativeButton("Назад", null)
            .show()
    }

    private fun showProgramGuide() {
        AlertDialog.Builder(this)
            .setTitle("Телепрограма")
            .setMessage("Для показу передач потрібне джерело телепрограми XMLTV (EPG). Поточний каталог каналів такого розкладу не передає. Підключення джерела EPG потрібно додати окремо.")
            .setPositiveButton("Зрозуміло", null)
            .show()
    }

    private fun showBrightness() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 12, 28, 8)
        }
        val value = TextView(this).apply { text = "Яскравість екрана" }
        val slider = SeekBar(this).apply { max = 100 }
        val current = window.attributes.screenBrightness
        val initial = if (current < 0f) 100 else (current * 100).toInt().coerceIn(1, 100)
        slider.progress = initial
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val params = window.attributes
                params.screenBrightness = (progress.coerceAtLeast(1) / 100f)
                window.attributes = params
                value.text = "Яскравість: ${progress.coerceAtLeast(1)}%"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        value.text = "Яскравість: $initial%"
        layout.addView(value)
        layout.addView(slider)
        AlertDialog.Builder(this).setTitle("Яскравість").setView(layout)
            .setPositiveButton("Готово", null).show()
    }

    private fun showVolume() {
        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 12, 28, 8)
        }
        val value = TextView(this).apply { text = "Гучність: $currentVolume / $maxVolume" }
        val slider = SeekBar(this).apply {
            max = maxVolume
            progress = currentVolume
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0)
                    value.text = "Гучність: $progress / $maxVolume"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        layout.addView(value)
        layout.addView(slider)
        AlertDialog.Builder(this).setTitle("Гучність").setView(layout)
            .setPositiveButton("Готово", null).show()
    }

    private fun showSettings() {
        val items = arrayOf("Яскравість екрана", "Гучність", "Телепрограма (EPG)", "Таймер сну")
        AlertDialog.Builder(this).setTitle("Налаштування плеєра")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showBrightness()
                    1 -> showVolume()
                    2 -> showProgramGuide()
                    3 -> showSleepTimer()
                }
            }.setNegativeButton("Закрити", null).show()
    }

    private fun showSleepTimer() {
        val options = arrayOf("Вимкнути таймер", "15 хвилин", "30 хвилин", "60 хвилин", "120 хвилин")
        val minutes = listOf(0, 15, 30, 60, 120)
        AlertDialog.Builder(this).setTitle("Таймер сну")
            .setItems(options) { _, which ->
                sleepTask?.let { timerHandler.removeCallbacks(it) }
                val selected = minutes[which]
                if (selected == 0) {
                    sleepTask = null
                    android.widget.Toast.makeText(this, "Таймер вимкнено", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    val task = Runnable { player?.pause(); finish() }
                    sleepTask = task
                    timerHandler.postDelayed(task, selected * 60_000L)
                    android.widget.Toast.makeText(this, "Відтворення зупиниться через $selected хв.", android.widget.Toast.LENGTH_SHORT).show()
                }
            }.setNegativeButton("Скасувати", null).show()
    }

    override fun onStop() {
        super.onStop()
        sleepTask?.let { timerHandler.removeCallbacks(it) }
        sleepTask = null
        recoveryTask?.let { timerHandler.removeCallbacks(it) }
        recoveryTask = null
        player?.release()
        player = null
    }

    override fun onDestroy() {
        sleepTask?.let { timerHandler.removeCallbacks(it) }
        recoveryTask?.let { timerHandler.removeCallbacks(it) }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "channel_url"
        const val EXTRA_NAME = "channel_name"
        const val EXTRA_CHANNEL_NAMES = "channel_names"
        const val EXTRA_CHANNEL_URLS = "channel_urls"
    }
}

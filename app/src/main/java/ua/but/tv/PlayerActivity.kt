package ua.but.tv

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

class PlayerActivity : Activity() {
    private var player: ExoPlayer? = null
    private val timerHandler = Handler(Looper.getMainLooper())
    private var sleepTask: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)

        val url = intent.getStringExtra(EXTRA_URL)
        val name = intent.getStringExtra(EXTRA_NAME) ?: "Телеканал"
        if (url.isNullOrBlank()) {
            finish()
            return
        }

        val root = FrameLayout(this)
        val view = PlayerView(this).apply {
            useController = true
            keepScreenOn = true
        }
        root.addView(view, FrameLayout.LayoutParams(-1, -1))

        val label = TextView(this).apply {
            text = name
            textSize = 18f
            setTextColor(-1)
            setPadding(18, 12, 18, 12)
            setBackgroundColor(0x99000000.toInt())
        }
        root.addView(label)

        val sleepButton = Button(this).apply {
            text = "Таймер сну"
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
                    val cause = generateSequence(error as Throwable?) { it.cause }
                        .take(5)
                        .map { throwable ->
                            val detail = throwable.message?.take(110).orEmpty()
                            if (detail.isBlank()) throwable.javaClass.simpleName
                            else "${throwable.javaClass.simpleName}: $detail"
                        }
                        .joinToString(" ← ")
                    label.text = "$name\nПомилка: ${error.errorCodeName} (${error.errorCode})\n$cause"
                    android.widget.Toast.makeText(
                        this@PlayerActivity,
                        "Не вдалося відтворити канал. Код: ${error.errorCodeName}",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            })
            exo.setMediaItem(MediaItem.fromUri(url))
            exo.prepare()
            exo.playWhenReady = true
        } catch (error: Exception) {
            label.text = "Не вдалося запустити плеєр: ${error.javaClass.simpleName}"
            android.widget.Toast.makeText(
                this,
                "Помилка запуску плеєра: ${error.javaClass.simpleName}",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showSleepTimer() {
        val options = arrayOf("Вимкнути таймер", "15 хвилин", "30 хвилин", "60 хвилин", "120 хвилин")
        val minutes = listOf(0, 15, 30, 60, 120)
        AlertDialog.Builder(this)
            .setTitle("Таймер сну")
            .setItems(options) { _, which ->
                sleepTask?.let { timerHandler.removeCallbacks(it) }
                val selected = minutes[which]
                if (selected == 0) {
                    sleepTask = null
                    android.widget.Toast.makeText(this, "Таймер вимкнено", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    val task = Runnable {
                        player?.pause()
                        finish()
                    }
                    sleepTask = task
                    timerHandler.postDelayed(task, selected * 60_000L)
                    android.widget.Toast.makeText(this, "Відтворення зупиниться через $selected хв.", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    override fun onStop() {
        super.onStop()
        sleepTask?.let { timerHandler.removeCallbacks(it) }
        sleepTask = null
        player?.release()
        player = null
    }

    override fun onDestroy() {
        sleepTask?.let { timerHandler.removeCallbacks(it) }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "channel_url"
        const val EXTRA_NAME = "channel_name"
    }
}

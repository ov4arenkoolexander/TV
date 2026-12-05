package ua.but.tv

import android.app.Activity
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        val url = intent.getStringExtra(EXTRA_URL)
        val name = intent.getStringExtra(EXTRA_NAME) ?: "Телеканал"
        if (url.isNullOrBlank()) { finish(); return }

        val root = FrameLayout(this)
        val view = PlayerView(this).apply { useController = true; keepScreenOn = true }
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        val label = TextView(this).apply {
            text = name
            textSize = 18f
            setTextColor(-1)
            setPadding(18, 12, 18, 12)
            setBackgroundColor(0x99000000.toInt())
        }
        root.addView(label)
        setContentView(root)

        player = ExoPlayer.Builder(this).build().also { exo ->
            view.player = exo
            exo.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    label.text = "$name — не вдалося відтворити потік"
                }
            })
            exo.setMediaItem(MediaItem.fromUri(url))
            exo.prepare()
            exo.playWhenReady = true
        }
    }

    override fun onStop() {
        super.onStop()
        player?.release()
        player = null
    }

    companion object {
        const val EXTRA_URL = "channel_url"
        const val EXTRA_NAME = "channel_name"
    }
}

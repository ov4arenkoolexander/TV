package ua.but.tv

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

data class TvUpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val changelog: String
)

object AppUpdater {
    private const val LATEST_URL = "https://raw.githubusercontent.com/ov4arenkoolexander/TV/main/latest.json"
    private const val CHANNEL_ID = "tv_app_updates"

    fun schedule(context: Context) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val request = PeriodicWorkRequestBuilder<AppUpdateWorker>(12, java.util.concurrent.TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "tv_app_update_check", ExistingPeriodicWorkPolicy.KEEP, request
        )
    }

    fun fetchLatest(): TvUpdateInfo? {
        var connection: HttpURLConnection? = null
        return try {
            // Cache-bust GitHub Raw so devices never compare against stale update metadata.
            val freshUrl = "$LATEST_URL?check=" + System.currentTimeMillis()
            connection = (URL(freshUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12000
                readTimeout = 12000
                useCaches = false
                setRequestProperty("User-Agent", "TV-Android-App")
                setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                setRequestProperty("Pragma", "no-cache")
            }
            if (connection.responseCode !in 200..299) return null
            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            TvUpdateInfo(
                json.optLong("versionCode", 0),
                json.optString("versionName", ""),
                json.optString("apkUrl", ""),
                json.optString("changelog", "")
            ).takeIf { it.versionCode > 0 && it.apkUrl.startsWith("https://") }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun compareVersionNames(remote: String, current: String): Int {
        val remoteParts = remote.split(".", "-", "+").map { it.toLongOrNull() ?: 0L }
        val currentParts = current.split(".", "-", "+").map { it.toLongOrNull() ?: 0L }
        val count = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until count) {
            val a = remoteParts.getOrElse(i) { 0L }
            val b = currentParts.getOrElse(i) { 0L }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    fun isNewer(context: Context, info: TvUpdateInfo): Boolean {
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        val currentCode = if (Build.VERSION.SDK_INT >= 28) packageInfo.longVersionCode else packageInfo.versionCode.toLong()
        val codeIsNewer = info.versionCode > currentCode
        val nameIsNewer = compareVersionNames(
            info.versionName,
            packageInfo.versionName ?: "0"
        ) > 0
        // Compare both fields: this also recovers if a previous APK was published
        // with a mismatched versionCode/versionName pair.
        return codeIsNewer || nameIsNewer
    }

    fun checkAndPrompt(activity: Activity, showNoUpdate: Boolean = true) {
        android.widget.Toast.makeText(activity, "Перевіряю оновлення…", android.widget.Toast.LENGTH_SHORT).show()
        Executors.newSingleThreadExecutor().execute {
            val info = fetchLatest()
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                when {
                    info == null -> AlertDialog.Builder(activity)
                        .setTitle("Оновлення")
                        .setMessage("Не вдалося отримати інформацію про оновлення. Перевір інтернет або спробуй пізніше.")
                        .setPositiveButton("Гаразд", null).show()
                    !isNewer(activity, info) -> if (showNoUpdate) AlertDialog.Builder(activity)
                        .setTitle("Оновлення")
                        .setMessage("У тебе встановлена остання доступна версія.")
                        .setPositiveButton("Гаразд", null).show()
                    else -> promptInstall(activity, info)
                }
            }
        }
    }

    fun promptInstall(context: Context, info: TvUpdateInfo) {
        AlertDialog.Builder(context)
            .setTitle("Доступне оновлення ${info.versionName}")
            .setMessage(info.changelog.ifBlank { "Доступна нова версія застосунку." } + "\n\nЗавантажити та встановити?")
            .setPositiveButton("Оновити") { _, _ -> downloadAndInstall(context, info) }
            .setNegativeButton("Пізніше", null)
            .show()
    }

    fun downloadAndInstall(context: Context, info: TvUpdateInfo) {
        Executors.newSingleThreadExecutor().execute {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 30000
                    setRequestProperty("User-Agent", "TV-Android-App")
                }
                if (connection.responseCode !in 200..299) error("HTTP ${connection.responseCode}")
                val installer = context.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    session.openWrite("base.apk", 0, -1L).use { output ->
                        connection.inputStream.use { input -> input.copyTo(output) }
                        session.fsync(output)
                    }
                    val callback = Intent(context, InstallResultReceiver::class.java)
                    val pending = PendingIntent.getBroadcast(
                        context, sessionId, callback,
                        PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    )
                    session.commit(pending.intentSender)
                }
            } catch (e: Exception) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(context, "Не вдалося встановити оновлення: ${e.message ?: "помилка"}", android.widget.Toast.LENGTH_LONG).show()
                }
            } finally {
                connection?.disconnect()
            }
        }
    }

    fun notifyUpdate(context: Context, info: TvUpdateInfo) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Оновлення TV", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Доступне оновлення TV ${info.versionName}")
            .setContentText("Відкрий застосунок і встанови нову версію.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(1201, notification)
    }
}

class AppUpdateWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val info = AppUpdater.fetchLatest() ?: return Result.retry()
        if (AppUpdater.isNewer(applicationContext, info)) AppUpdater.notifyUpdate(applicationContext, info)
        return Result.success()
    }
}

class InstallResultReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (confirm != null) context.startActivity(confirm)
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            android.widget.Toast.makeText(context, "Оновлення встановлено", android.widget.Toast.LENGTH_LONG).show()
        } else {
            val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "невідома помилка"
            android.widget.Toast.makeText(context, "Помилка встановлення: $message", android.widget.Toast.LENGTH_LONG).show()
        }
    }
}

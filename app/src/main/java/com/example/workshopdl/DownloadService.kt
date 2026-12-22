package com.example.workshopdl

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException

/**
 * Service au premier plan : le téléchargement continue même si l'écran est fermé
 * ou si l'app passe en arrière-plan. Une notification affiche la progression.
 */
class DownloadService : Service() {

    companion object {
        const val ACTION_START = "com.example.workshopdl.START"
        const val ACTION_CANCEL = "com.example.workshopdl.CANCEL"

        private const val EXTRA_MODE = "mode"
        private const val EXTRA_ID = "id"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_APP_ID = "appId"
        private const val EXTRA_MANIFEST = "manifest"
        private const val EXTRA_URL = "url"
        private const val EXTRA_SIZE = "size"
        private const val EXTRA_URI = "uri"

        const val MODE_DIRECT = "direct"
        const val MODE_DEPOT = "depot"

        private const val CHANNEL_ID = "downloads"
        private const val NOTIF_RUNNING = 1
        private const val NOTIF_DONE = 2
        private const val WAKE_LOCK_MS = 3L * 60 * 60 * 1000

        fun start(context: Context, item: WorkshopItem, mode: String, target: Uri) {
            val intent = Intent(context, DownloadService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_MODE, mode)
                .putExtra(EXTRA_ID, item.id)
                .putExtra(EXTRA_TITLE, item.title.ifBlank { item.id })
                .putExtra(EXTRA_APP_ID, item.appId.toIntOrNull() ?: 0)
                .putExtra(EXTRA_MANIFEST, item.hcontentFile.toLongOrNull() ?: 0L)
                .putExtra(EXTRA_URL, item.fileUrl)
                .putExtra(EXTRA_SIZE, item.fileSize)
                .putExtra(EXTRA_URI, target.toString())
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotifAt = 0L
    private var lastPercent = -2
    private var lastUiAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL_ID, "Téléchargements", NotificationManager.IMPORTANCE_LOW)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        DownloadState.init(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val i = intent ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        when (i.action) {
            ACTION_CANCEL -> {
                if (DownloadState.running) DownloadState.requestCancel() else stopSelf()
            }

            ACTION_START -> {
                val title = i.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Workshop Private" }
                goForeground(title)
                if (worker?.isAlive != true) startWorker(i, title)
            }

            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (worker?.isAlive == true) DownloadState.requestCancel()
        releaseWakeLock()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- travail

    private fun startWorker(i: Intent, title: String) {
        val mode = i.getStringExtra(EXTRA_MODE) ?: MODE_DEPOT
        val id = i.getStringExtra(EXTRA_ID).orEmpty()
        val appId = i.getIntExtra(EXTRA_APP_ID, 0)
        val manifest = i.getLongExtra(EXTRA_MANIFEST, 0L)
        val url = i.getStringExtra(EXTRA_URL).orEmpty()
        val size = i.getLongExtra(EXTRA_SIZE, 0L)
        val uri = Uri.parse(i.getStringExtra(EXTRA_URI).orEmpty())

        acquireWakeLock()
        DownloadState.begin(title)
        DownloadState.log("=== Téléchargement en arrière-plan : $title ===")

        worker = Thread({
            var message: String
            var isError = false
            try {
                message = if (mode == MODE_DIRECT) runDirect(url, size, uri) else runDepot(id, appId, manifest, uri)
            } catch (t: Throwable) {
                if (DownloadState.cancel) {
                    message = "Téléchargement annulé"
                } else {
                    isError = true
                    message = "Erreur : ${t.message ?: t.javaClass.simpleName}"
                    Log.getStackTraceString(t).lines().take(8).forEach { DownloadState.log(it) }
                }
                // Évite de laisser un fichier vide dans le dossier choisi.
                try {
                    DocumentsContract.deleteDocument(contentResolver, uri)
                } catch (_: Throwable) {
                }
            }
            DownloadState.log(message)
            DownloadState.finish(message, isError)
            releaseWakeLock()
            Handler(Looper.getMainLooper()).post {
                stopForeground(STOP_FOREGROUND_REMOVE)
                notifyDone(title, message)
                stopSelf()
            }
        }, "workshop-download").also { it.start() }
    }

    private fun runDirect(url: String, size: Long, target: Uri): String {
        update("Téléchargement (lien direct)", -1, "")
        var lastLoggedMb = 0L
        val total = contentResolver.openOutputStream(target)?.use { out ->
            WorkshopApi.downloadDirect(url, out) { bytes ->
                if (DownloadState.cancel) throw IOException("Annulé")
                val pct = if (size > 0) (bytes * 100 / size).toInt().coerceIn(0, 100) else -1
                val mb = bytes / 1_000_000
                update("Téléchargement (lien direct)", pct, if (size > 0) "$mb / ${size / 1_000_000} Mo" else "$mb Mo")
                if (mb - lastLoggedMb >= 5) {
                    lastLoggedMb = mb
                    DownloadState.log("  $mb Mo reçus")
                }
            }
        } ?: error("Impossible d'écrire dans ce fichier")
        return "Terminé : ${total / 1_000_000} Mo reçus. Les dossiers du zip ont été corrigés (scripts, prefabs…)."
    }

    private fun runDepot(id: String, appId: Int, manifestId: Long, target: Uri): String {
        if (appId == 0 || manifestId == 0L) error("appid ou ID de contenu invalide")
        val workDir = File(getExternalFilesDir(null) ?: filesDir, "workshop/$id")
        try {
            workDir.deleteRecursively()
            workDir.mkdirs()
            update("Préparation (Steam)", -1, "")

            DepotFetcher.downloadWorkshopItem(
                appId, manifestId, workDir,
                log = { DownloadState.log(it) },
                onProgress = { pct, mb -> update("Téléchargement depuis Steam", pct, "$mb Mo") },
                isCancelled = { DownloadState.cancel },
            )

            update("Création du zip", -1, "")
            DownloadState.log("Création du zip…")
            val count = contentResolver.openOutputStream(target)?.use { out ->
                DepotFetcher.zipDirectory(workDir, out)
            } ?: error("Impossible d'écrire dans ce fichier")
            if (count == 0) error("Aucun fichier n'a été téléchargé : le zip est vide.")
            return "Terminé : $count fichiers dans le zip."
        } finally {
            workDir.deleteRecursively()
        }
    }

    /** Met à jour l'écran et la notification, sans les inonder à chaque morceau reçu. */
    private fun update(phase: String, pct: Int, detail: String) {
        val now = SystemClock.elapsedRealtime()
        if (pct == lastPercent && now - lastUiAt < 300) return
        lastUiAt = now
        DownloadState.progress(phase, pct, detail)
        if (pct != lastPercent || now - lastNotifAt >= 1500) {
            lastPercent = pct
            lastNotifAt = now
            val text = if (pct >= 0) "$phase · $pct %" else phase
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIF_RUNNING, buildRunningNotification(DownloadState.title, text, pct))
        }
    }

    // ----------------------------------------------------------- notifications

    private fun goForeground(title: String) {
        val notification = buildRunningNotification(title, "Préparation", -1)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_RUNNING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_RUNNING, notification)
        }
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun buildRunningNotification(title: String, text: String, pct: Int): Notification {
        val cancel = PendingIntent.getService(
            this, 1,
            Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_w)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .addAction(0, "Annuler", cancel)
            .build()
    }

    private fun notifyDone(title: String, message: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_w)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_DONE, notification)
    }

    // ---------------------------------------------------------------- verrou CPU

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "workshopprivate:download").apply {
                acquire(WAKE_LOCK_MS)
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null
    }
}

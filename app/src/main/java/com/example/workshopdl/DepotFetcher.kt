package com.example.workshopdl

import `in`.dragonbra.javasteam.depotdownloader.DepotDownloader
import `in`.dragonbra.javasteam.depotdownloader.IDownloadListener
import `in`.dragonbra.javasteam.depotdownloader.data.DownloadItem
import `in`.dragonbra.javasteam.depotdownloader.data.UgcItem
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.handlers.steamapps.License
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback
import `in`.dragonbra.javasteam.util.log.LogListener
import `in`.dragonbra.javasteam.util.log.LogManager
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Télécharge un item du Workshop de type "depot" (sans lien direct) avec le module
 * javasteam-depotdownloader, en login anonyme.
 */
object DepotFetcher {

    private const val MAX_WAIT_HOURS = 2L
    private const val STALL_MS = 120_000L
    private const val ERROR_QUIET_MS = 30_000L
    private const val MAX_DEBUG_LINES = 400

    /** Envoie les journaux internes de JavaSteam vers l'écran, avec une limite pour ne pas tout noyer. */
    private class UiLogListener(
        private val log: (String) -> Unit,
        private val onActivity: () -> Unit,
        private val onDownloaderError: (String) -> Unit,
    ) : LogListener {
        private val lines = AtomicInteger(0)

        override fun onLog(clazz: Class<*>, message: String?, throwable: Throwable?) {
            forward("", clazz, message, throwable, always = false)
        }

        override fun onError(clazz: Class<*>, message: String?, throwable: Throwable?) {
            // Le téléchargeur signale certaines erreurs seulement dans ses journaux, sans notifier la fin.
            // Cette erreur est attendue en login anonyme et ne gêne pas le téléchargement.
            if (message != null && !message.contains("anonymous account")) {
                onDownloaderError(message)
            }
            forward("ERREUR ", clazz, message, throwable, always = true)
        }

        private fun forward(prefix: String, clazz: Class<*>, message: String?, t: Throwable?, always: Boolean) {
            onActivity()
            if (!always && lines.incrementAndGet() > MAX_DEBUG_LINES) return
            val line = buildString {
                append("[").append(prefix).append(clazz.simpleName).append("] ")
                if (message != null) append(message)
                if (t != null) append(" (").append(t.javaClass.simpleName).append(": ").append(t.message).append(")")
            }
            log(line)
        }
    }

    /** Vérifie que les bibliothèques utilisées par le téléchargeur sont bien présentes dans l'APK. */
    private fun checkClasspath(log: (String) -> Unit) {
        val classes = listOf(
            "okhttp3.OkHttpClient",
            "okhttp3.coroutines.ExecuteAsyncKt",
            "okio.FileSystem",
            "io.ktor.client.HttpClient",
            "com.github.luben.zstd.Zstd",
            "org.tukaani.xz.LZMAInputStream",
            "org.bouncycastle.jce.provider.BouncyCastleProvider",
            "org.apache.commons.lang3.SystemUtils",
        )
        for (name in classes) {
            try {
                Class.forName(name)
                log("Bibliothèque OK : $name")
            } catch (t: Throwable) {
                log("Bibliothèque ABSENTE : $name (${t.javaClass.simpleName})")
            }
        }
        try {
            val version = Class.forName("okhttp3.OkHttp").getField("VERSION").get(null)
            log("Version d'OkHttp : $version")
        } catch (_: Throwable) {
        }
        try {
            MessageDigest.getInstance("SHA-1", "BC")
            log("Chiffrement : SHA-1 disponible via BC")
        } catch (t: Throwable) {
            log("Chiffrement : SHA-1 INDISPONIBLE via BC (${t.message})")
        }
    }

    /**
     * Bloquant : à appeler hors du thread principal.
     * Les fichiers du mod arrivent dans [targetDir]. Lance une exception si ça échoue.
     */
    fun downloadWorkshopItem(
        appId: Int,
        manifestId: Long,
        targetDir: File,
        log: (String) -> Unit,
        onProgress: (percent: Int, megabytes: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ) {
        CryptoSetup.ensure()
        checkClasspath(log)
        val client = SteamClient()
        val manager = CallbackManager(client)
        val user = client.getHandler(SteamUser::class.java)
            ?: error("Gestionnaire SteamUser introuvable")

        val running = AtomicBoolean(true)
        val loginResult = AtomicReference<EResult?>(null)
        val loginDone = CountDownLatch(1)
        val lastActivity = AtomicLong(System.currentTimeMillis())
        val touch = { lastActivity.set(System.currentTimeMillis()) }

        val errorHint = AtomicReference<String?>(null)
        val logListener = UiLogListener(log, touch) { errorHint.set(it) }
        LogManager.addListener(logListener)

        manager.subscribe(ConnectedCallback::class.java) {
            log("Connecté aux serveurs Steam, login anonyme…")
            user.logOnAnonymous()
        }
        manager.subscribe(LoggedOnCallback::class.java) { callback ->
            loginResult.set(callback.result)
            loginDone.countDown()
        }
        manager.subscribe(DisconnectedCallback::class.java) { callback ->
            log("Déconnecté de Steam (demandé par l'app : ${callback.isUserInitiated})")
            running.set(false)
            loginDone.countDown()
        }

        // Le client Steam doit continuer à traiter ses callbacks pendant tout le téléchargement.
        val pump = Thread {
            while (running.get()) {
                manager.runWaitCallbacks(250L)
            }
        }
        pump.isDaemon = true
        pump.start()

        var downloader: DepotDownloader? = null
        try {
            log("Connexion à Steam…")
            client.connect()

            if (!loginDone.await(30, TimeUnit.SECONDS)) error("Pas de réponse de Steam (30 s)")
            val result = loginResult.get() ?: error("Connexion perdue avant le login")
            if (result != EResult.OK) error("Login anonyme refusé : $result")
            touch()
            log("Connecté (anonyme).")

            val finished = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>(null)
            val lastPercent = AtomicInteger(-10)

            val listener = object : IDownloadListener {
                override fun onStatusUpdate(message: String) {
                    touch()
                    log(message)
                }

                override fun onChunkCompleted(
                    depotId: Int,
                    depotPercentComplete: Float,
                    compressedBytes: Long,
                    uncompressedBytes: Long,
                ) {
                    touch()
                    val pct = (depotPercentComplete * 100).toInt().coerceIn(0, 100)
                    onProgress(pct, uncompressedBytes / 1_000_000)
                    if (pct >= lastPercent.get() + 5) {
                        lastPercent.set(pct)
                        log("  $pct % (${uncompressedBytes / 1_000_000} Mo)")
                    }
                }

                override fun onDownloadCompleted(item: DownloadItem) {
                    finished.countDown()
                }

                override fun onDownloadFailed(item: DownloadItem, error: Throwable) {
                    failure.set(error)
                    finished.countDown()
                }
            }

            targetDir.mkdirs()
            val licenses: List<License> = emptyList()
            val dl = DepotDownloader(client, licenses, debug = true)
            downloader = dl
            dl.addListener(listener)

            // JavaSteam 1.8.0 rejette les items Workshop normaux passés par PubFileItem (bug du type "First").
            // On donne donc directement l'ID de contenu (hcontent_file) via UgcItem.
            log("Téléchargement du contenu $manifestId (jeu $appId)…")
            dl.add(UgcItem(appId, manifestId, installDirectory = targetDir.absolutePath))

            val startedAt = System.currentTimeMillis()
            val deadline = startedAt + TimeUnit.HOURS.toMillis(MAX_WAIT_HOURS)
            var lastBeat = startedAt
            while (!finished.await(1, TimeUnit.SECONDS)) {
                val now = System.currentTimeMillis()
                if (isCancelled()) error("Annulé")
                if (!running.get()) error("Connexion Steam perdue pendant le téléchargement")
                if (now > deadline) error("Délai dépassé")
                val hint = errorHint.get()
                if (hint != null && now - lastActivity.get() > ERROR_QUIET_MS) {
                    error("Le téléchargement s'est arrêté après l'erreur : $hint")
                }
                if (now - lastActivity.get() > STALL_MS) {
                    error("Plus aucune activité de Steam depuis 2 minutes, arrêt")
                }
                // Signal de vie seulement quand Steam est vraiment silencieux (et non pendant un téléchargement actif).
                if (now - lastActivity.get() >= 20_000 && now - lastBeat >= 20_000) {
                    lastBeat = now
                    log("… en attente de Steam (${(now - lastActivity.get()) / 1000} s sans activité)")
                }
            }

            failure.get()?.let { throw friendly(it) }
        } finally {
            LogManager.removeListener(logListener)
            try {
                downloader?.close()
            } catch (_: Throwable) {
            }
            running.set(false)
            try {
                client.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun friendly(e: Throwable): Throwable {
        val msg = e.message ?: ""
        return if (msg.contains("is not available from this account")) {
            IllegalStateException(
                "Ce jeu refuse le login anonyme ($msg). Il faut un compte Steam qui possède le jeu."
            )
        } else {
            e
        }
    }

    /**
     * Zippe [root] vers [out] avec de vrais séparateurs "/", sans les dossiers de travail du téléchargeur.
     * Retourne le nombre de fichiers ajoutés.
     */
    fun zipDirectory(root: File, out: OutputStream): Int {
        var count = 0
        val buffer = ByteArray(64 * 1024)
        ZipOutputStream(out).use { zip ->
            root.walkTopDown().filter { it.isFile }.forEach { file ->
                val rel = file.relativeTo(root).path.replace(File.separatorChar, '/')
                if (rel.startsWith(".DepotDownloader/") || rel.startsWith("staging/")) return@forEach
                zip.putNextEntry(ZipEntry(rel))
                file.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        zip.write(buffer, 0, n)
                    }
                }
                zip.closeEntry()
                count++
            }
        }
        return count
    }
}

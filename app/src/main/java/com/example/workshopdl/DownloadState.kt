package com.example.workshopdl

import android.content.Context
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * État partagé entre le service de téléchargement et l'écran.
 * Tout vit dans le processus de l'app : si l'écran est fermé, le service continue
 * et l'écran retrouve l'état en se rouvrant.
 */
object DownloadState {

    interface Listener {
        fun onLog(line: String)
        fun onState()
    }

    @Volatile var running = false
        private set
    @Volatile var cancel = false
        private set

    @Volatile var title = ""
        private set
    @Volatile var phase = ""
        private set
    @Volatile var detail = ""
        private set
    /** 0..100, ou -1 quand le pourcentage est inconnu. */
    @Volatile var percent = -1
        private set

    /** Résultat du dernier téléchargement (vide si aucun). */
    @Volatile var message = ""
    @Volatile var messageIsError = false

    private const val MAX_CHARS = 150_000
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val buffer = StringBuilder()
    private var logFile: File? = null

    fun init(context: Context) {
        if (logFile == null) logFile = File(context.filesDir, "session.log")
    }

    fun addListener(l: Listener) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    fun snapshot(): String = synchronized(buffer) { buffer.toString() }

    /** Peut être appelé depuis n'importe quel thread. */
    fun log(line: String) {
        synchronized(buffer) {
            buffer.append(line).append('\n')
            if (buffer.length > MAX_CHARS) {
                val cut = buffer.indexOf("\n", buffer.length - MAX_CHARS * 3 / 4)
                buffer.delete(0, if (cut < 0) buffer.length else cut + 1)
            }
        }
        try {
            logFile?.appendText(line + "\n")
        } catch (_: Throwable) {
        }
        for (l in listeners) l.onLog(line)
    }

    fun begin(title: String) {
        this.title = title
        phase = "Préparation"
        detail = ""
        percent = -1
        message = ""
        messageIsError = false
        cancel = false
        running = true
        notifyState()
    }

    fun progress(phase: String, percent: Int, detail: String) {
        this.phase = phase
        this.percent = percent
        this.detail = detail
        notifyState()
    }

    fun requestCancel() {
        if (!running) return
        cancel = true
        phase = "Annulation…"
        percent = -1
        detail = ""
        notifyState()
    }

    fun finish(message: String, isError: Boolean) {
        this.message = message
        messageIsError = isError
        running = false
        notifyState()
    }

    private fun notifyState() {
        for (l in listeners) l.onState()
    }
}

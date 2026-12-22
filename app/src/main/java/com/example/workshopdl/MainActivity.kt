package com.example.workshopdl

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity(), DownloadState.Listener {

    private lateinit var scroll: ScrollView
    private lateinit var input: TextInputEditText
    private lateinit var btnRead: MaterialButton
    private lateinit var btnDirect: MaterialButton
    private lateinit var btnDepot: MaterialButton
    private lateinit var btnTest: MaterialButton
    private lateinit var btnLog: MaterialButton
    private lateinit var btnCopy: MaterialButton
    private lateinit var btnCancel: MaterialButton
    private lateinit var messageView: TextView
    private lateinit var infoCard: MaterialCardView
    private lateinit var infoTitle: TextView
    private lateinit var infoDetail: TextView
    private lateinit var progressCard: MaterialCardView
    private lateinit var progressTitle: TextView
    private lateinit var progressPercent: TextView
    private lateinit var progressPhase: TextView
    private lateinit var progressBar: LinearProgressIndicator
    private lateinit var logCard: MaterialCardView
    private lateinit var logView: TextView

    private var currentItem: WorkshopItem? = null
    private var pendingMode = DownloadService.MODE_DEPOT
    private var testing = false
    private var logVisible = false

    private val sessionLog by lazy { File(filesDir, "session.log") }
    private val crashFile by lazy { File(filesDir, "crash.txt") }

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* sans la permission, le téléchargement marche quand même, seule la notification est masquée */ }

    private val saveLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val item = currentItem
        if (item == null || uri == null) {
            showMessage("Enregistrement annulé", false)
            return@registerForActivityResult
        }
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Throwable) {
        }
        startDownload(item, pendingMode, uri)
    }

    // ------------------------------------------------------------ plantages

    /** Si l'app plante, la raison est écrite dans un fichier et affichée au prochain lancement. */
    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                crashFile.writeText("Thread : ${thread.name}\n" + android.util.Log.getStackTraceString(throwable))
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** Retourne true si un rapport de plantage a été ajouté au log. */
    private fun showPreviousCrash(): Boolean {
        try {
            if (crashFile.exists()) {
                val tail = if (sessionLog.exists()) sessionLog.readLines().takeLast(25) else emptyList()
                val crash = crashFile.readText().lines().take(25)
                crashFile.delete()
                sessionLog.delete()
                DownloadState.log("=== L'app a planté au dernier lancement ===")
                tail.forEach { DownloadState.log("avant : $it") }
                crash.forEach { DownloadState.log(it) }
                DownloadState.log("=== fin du rapport de plantage ===")
                return true
            }
            if (!DownloadState.running) sessionLog.delete()
        } catch (_: Throwable) {
        }
        return false
    }

    // ------------------------------------------------------------ cycle de vie

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLogger()
        CryptoSetup.ensure()
        DownloadState.init(applicationContext)
        setContentView(R.layout.activity_main)

        scroll = findViewById(R.id.scroll)
        input = findViewById(R.id.input)
        btnRead = findViewById(R.id.btnRead)
        btnDirect = findViewById(R.id.btnDirect)
        btnDepot = findViewById(R.id.btnDepot)
        btnTest = findViewById(R.id.btnTest)
        btnLog = findViewById(R.id.btnLog)
        btnCopy = findViewById(R.id.btnCopy)
        btnCancel = findViewById(R.id.btnCancel)
        messageView = findViewById(R.id.message)
        infoCard = findViewById(R.id.infoCard)
        infoTitle = findViewById(R.id.infoTitle)
        infoDetail = findViewById(R.id.infoDetail)
        progressCard = findViewById(R.id.progressCard)
        progressTitle = findViewById(R.id.progressTitle)
        progressPercent = findViewById(R.id.progressPercent)
        progressPhase = findViewById(R.id.progressPhase)
        progressBar = findViewById(R.id.progressBar)
        logCard = findViewById(R.id.logCard)
        logView = findViewById(R.id.logView)

        btnRead.setOnClickListener { readInfo() }
        btnDirect.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            pendingMode = DownloadService.MODE_DIRECT
            val name = item.fileName.substringAfterLast('/').ifBlank { "${item.id}.zip" }
            saveLauncher.launch(name)
        }
        btnDepot.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            pendingMode = DownloadService.MODE_DEPOT
            saveLauncher.launch(safeName(item.title, item.id) + ".zip")
        }
        btnTest.setOnClickListener { testSteam() }
        btnLog.setOnClickListener { setLogVisible(!logVisible) }
        btnCopy.setOnClickListener { copyLog() }
        btnCancel.setOnClickListener { DownloadState.requestCancel() }

        if (showPreviousCrash()) setLogVisible(true)
        askNotificationPermission()
        updateButtons()
        refreshState()
    }

    override fun onStart() {
        super.onStart()
        DownloadState.addListener(this)
        if (logVisible) logView.text = DownloadState.snapshot()
        refreshState()
        updateButtons()
    }

    override fun onStop() {
        DownloadState.removeListener(this)
        super.onStop()
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // ------------------------------------------------------------ état du service

    override fun onLog(line: String) {
        runOnUiThread { if (logVisible) appendLog(line) }
    }

    override fun onState() {
        runOnUiThread {
            refreshState()
            updateButtons()
        }
    }

    private fun refreshState() {
        if (DownloadState.running) {
            progressCard.isVisible = true
            progressTitle.text = DownloadState.title
            val p = DownloadState.percent
            progressPercent.text = if (p >= 0) "$p %" else "…"
            progressPhase.text = listOf(DownloadState.phase, DownloadState.detail)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (p >= 0) {
                if (progressBar.isIndeterminate) progressBar.isIndeterminate = false
                progressBar.setProgressCompat(p, true)
            } else if (!progressBar.isIndeterminate) {
                progressBar.isIndeterminate = true
            }
            btnCancel.isEnabled = !DownloadState.cancel
        } else {
            progressCard.isVisible = false
            if (DownloadState.message.isNotBlank()) {
                showMessage(DownloadState.message, DownloadState.messageIsError)
            }
        }
    }

    private fun updateButtons() {
        val busy = DownloadState.running || testing
        btnRead.isEnabled = !busy
        btnTest.isEnabled = !busy

        val item = currentItem
        val directOk = item != null && item.fileUrl.isNotBlank()
        val depotOk = item != null &&
            (item.hcontentFile.toLongOrNull() ?: 0L) != 0L &&
            item.appId.toIntOrNull() != null
        setShown(btnDirect, directOk)
        setShown(btnDepot, depotOk)
        btnDirect.isEnabled = !busy
        btnDepot.isEnabled = !busy
    }

    /** Affiche ou masque un bouton avec un léger fondu. */
    private fun setShown(view: View, shown: Boolean) {
        if (shown && !view.isVisible) {
            view.alpha = 0f
            view.visibility = View.VISIBLE
            view.animate().alpha(1f).setDuration(200).start()
        } else if (!shown && view.isVisible) {
            view.visibility = View.GONE
        }
    }

    private fun showMessage(text: String, isError: Boolean) {
        messageView.isVisible = text.isNotBlank()
        messageView.text = text
        val attr = if (isError) com.google.android.material.R.attr.colorError
        else com.google.android.material.R.attr.colorOnSurfaceVariant
        messageView.setTextColor(MaterialColors.getColor(messageView, attr))
    }

    // ------------------------------------------------------------ log

    private fun setLogVisible(visible: Boolean) {
        logVisible = visible
        logCard.isVisible = visible
        btnLog.text = if (visible) "Masquer le log" else "Afficher le log"
        if (visible) {
            logView.text = DownloadState.snapshot()
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun appendLog(line: String) {
        val content = scroll.getChildAt(0)
        val nearBottom = content.bottom - (scroll.height + scroll.scrollY) < 300
        if (logView.length() > 200_000) {
            logView.text = DownloadState.snapshot()
        } else {
            logView.append(line + "\n")
        }
        if (nearBottom) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun copyLog() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("log", DownloadState.snapshot()))
        Toast.makeText(this, "Log copié", Toast.LENGTH_SHORT).show()
    }

    private fun log(message: String) = DownloadState.log(message)

    // ------------------------------------------------------------ actions

    private fun readInfo() {
        val id = WorkshopApi.parseId(input.text?.toString().orEmpty())
        if (id == null) {
            showMessage("ID ou lien invalide", true)
            return
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)

        currentItem = null
        DownloadState.message = ""
        infoCard.isVisible = false
        updateButtons()
        showMessage("Lecture de l'item $id…", false)
        log("Lecture de l'item $id…")

        testing = true
        updateButtons()
        lifecycleScope.launch {
            try {
                val item = withContext(Dispatchers.IO) { WorkshopApi.fetchItem(id) }
                currentItem = item
                log("Titre : ${item.title}")
                log("Jeu (appid) : ${item.appId}")
                log("Taille : ${item.fileSize / 1_000_000} Mo")

                val manifest = item.hcontentFile.toLongOrNull() ?: 0L
                val depotOk = manifest != 0L && item.appId.toIntOrNull() != null
                val directOk = item.fileUrl.isNotBlank()
                log(if (directOk) "Lien direct : disponible" else "Lien direct : aucun")
                if (depotOk) log("Contenu depot (manifest ${item.hcontentFile}) : disponible")

                infoTitle.text = item.title.ifBlank { id }
                infoDetail.text = buildString {
                    append("Jeu (appid) : ").append(item.appId)
                    if (item.fileSize > 0) append("\nTaille : ").append(item.fileSize / 1_000_000).append(" Mo")
                    if (directOk) append("\n• Lien direct disponible")
                    if (depotOk) append("\n• Contenu Steam (depot) disponible")
                }
                infoCard.isVisible = true

                if (!directOk && !depotOk) {
                    showMessage("Rien de téléchargeable trouvé (collection ou item vide ?)", true)
                } else {
                    showMessage("", false)
                }
            } catch (e: Exception) {
                showMessage("Erreur : ${e.message}", true)
                log("Erreur : ${e.message}")
            } finally {
                testing = false
                updateButtons()
            }
        }
    }

    private fun startDownload(item: WorkshopItem, mode: String, uri: Uri) {
        showMessage("", false)
        DownloadState.message = ""
        try {
            DownloadService.start(this, item, mode, uri)
        } catch (e: Throwable) {
            showMessage("Impossible de lancer le téléchargement : ${e.message}", true)
            log("Impossible de lancer le service : ${e.javaClass.simpleName} ${e.message}")
        }
    }

    private fun testSteam() {
        testing = true
        updateButtons()
        showMessage("Test de connexion à Steam…", false)
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    SteamProbe.anonymousLogin { msg -> log(msg) }
                }
                log(result)
                showMessage(result, false)
            } catch (e: Throwable) {
                val text = "Erreur Steam : ${e.javaClass.simpleName} ${e.message}"
                log(text)
                showMessage(text, true)
            } finally {
                testing = false
                updateButtons()
            }
        }
    }

    private fun safeName(title: String, id: String): String {
        val clean = title.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').take(40)
        return if (clean.isBlank()) id else "${clean}_$id"
    }
}

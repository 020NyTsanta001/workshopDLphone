package com.example.workshopdl

import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private enum class Mode { DIRECT, DEPOT }

    private lateinit var input: EditText
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var infoButton: Button
    private lateinit var directButton: Button
    private lateinit var depotButton: Button
    private lateinit var testButton: Button

    private var currentItem: WorkshopItem? = null
    private var pendingMode = Mode.DIRECT

    private val saveLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val item = currentItem
        if (item == null || uri == null) {
            log("Enregistrement annulé")
            return@registerForActivityResult
        }
        when (pendingMode) {
            Mode.DIRECT -> startDirect(item, uri)
            Mode.DEPOT -> startDepot(item, uri)
        }
    }

    private val sessionLog by lazy { File(filesDir, "session.log") }
    private val crashFile by lazy { File(filesDir, "crash.txt") }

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

    private fun showPreviousCrash() {
        try {
            if (crashFile.exists()) {
                val tail = if (sessionLog.exists()) sessionLog.readLines().takeLast(25) else emptyList()
                val crash = crashFile.readText().lines().take(25)
                crashFile.delete()
                sessionLog.delete()
                log("=== L'app a planté au dernier lancement ===")
                tail.forEach { log("avant : $it") }
                crash.forEach { log(it) }
                log("=== fin du rapport de plantage ===")
            } else {
                sessionLog.delete()
            }
        } catch (_: Throwable) {
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLogger()
        CryptoSetup.ensure()

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }

        input = EditText(this).apply {
            hint = "ID ou URL du mod Workshop"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }

        infoButton = Button(this).apply { text = "1. Lire les infos du mod" }
        directButton = Button(this).apply {
            text = "2. Télécharger (lien direct)"
            isEnabled = false
        }
        depotButton = Button(this).apply {
            text = "3. Télécharger via Steam (depot, anonyme)"
            isEnabled = false
        }
        testButton = Button(this).apply { text = "4. Tester la connexion Steam (anonyme)" }

        logView = TextView(this).apply {
            textSize = 14f
            setTextIsSelectable(true)
        }
        scroll = ScrollView(this).apply {
            addView(logView)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        root.addView(input)
        root.addView(infoButton)
        root.addView(directButton)
        root.addView(depotButton)
        root.addView(testButton)
        root.addView(scroll)
        setContentView(root)

        infoButton.setOnClickListener { readInfo() }
        directButton.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            pendingMode = Mode.DIRECT
            val name = item.fileName.substringAfterLast('/').ifBlank { "${item.id}.zip" }
            saveLauncher.launch(name)
        }
        depotButton.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            pendingMode = Mode.DEPOT
            saveLauncher.launch(safeName(item.title, item.id) + ".zip")
        }
        testButton.setOnClickListener { testSteam() }

        showPreviousCrash()
        log("Colle un ID ou une URL de mod, puis appuie sur 1.")
    }

    private fun readInfo() {
        val id = WorkshopApi.parseId(input.text.toString())
        if (id == null) {
            log("ID invalide")
            return
        }
        directButton.isEnabled = false
        depotButton.isEnabled = false
        currentItem = null
        log("Lecture de l'item $id…")
        lifecycleScope.launch {
            try {
                val item = withContext(Dispatchers.IO) { WorkshopApi.fetchItem(id) }
                currentItem = item
                log("Titre : ${item.title}")
                log("Jeu (appid) : ${item.appId}")
                log("Taille : ${item.fileSize / 1_000_000} Mo")

                if (item.fileUrl.isNotBlank()) {
                    log("Lien direct : disponible, bouton 2 actif")
                    directButton.isEnabled = true
                } else {
                    log("Lien direct : aucun")
                }

                val manifest = item.hcontentFile.toLongOrNull() ?: 0L
                if (manifest != 0L && item.appId.toIntOrNull() != null) {
                    log("Contenu depot (manifest ${item.hcontentFile}) : bouton 3 actif")
                    depotButton.isEnabled = true
                } else if (item.fileUrl.isBlank()) {
                    log("Rien de téléchargeable trouvé pour cet item (collection ou item vide ?)")
                }
            } catch (e: Exception) {
                log("Erreur : ${e.message}")
            }
        }
    }

    private fun startDirect(item: WorkshopItem, uri: Uri) {
        setBusy(true)
        lifecycleScope.launch {
            log("Téléchargement en cours…")
            try {
                val total = withContext(Dispatchers.IO) {
                    val out = contentResolver.openOutputStream(uri) ?: error("Impossible d'écrire dans ce fichier")
                    out.use {
                        var lastShown = 0L
                        WorkshopApi.downloadDirect(item.fileUrl, it) { bytes ->
                            if (bytes - lastShown >= 1_000_000) {
                                lastShown = bytes
                                log("  ${bytes / 1_000_000} Mo reçus")
                            }
                        }
                    }
                }
                log("Terminé : $total octets reçus. Si c'est un zip, les dossiers ont été corrigés (scripts/prefabs...).")
            } catch (e: Throwable) {
                log("Erreur : ${e.message}")
            } finally {
                setBusy(false)
            }
        }
    }

    private fun startDepot(item: WorkshopItem, uri: Uri) {
        val appId = item.appId.toIntOrNull()
        val manifestId = item.hcontentFile.toLongOrNull()
        if (appId == null || manifestId == null || manifestId == 0L) {
            log("Erreur : appid ou ID de contenu invalide")
            return
        }
        setBusy(true)
        lifecycleScope.launch {
            try {
                val workDir = File(getExternalFilesDir(null) ?: filesDir, "workshop/${item.id}")
                val files = withContext(Dispatchers.IO) {
                    workDir.deleteRecursively()
                    workDir.mkdirs()

                    DepotFetcher.downloadWorkshopItem(appId, manifestId, workDir) { log(it) }

                    log("Création du zip…")
                    val count = contentResolver.openOutputStream(uri)?.use { out ->
                        DepotFetcher.zipDirectory(workDir, out)
                    } ?: error("Impossible d'écrire dans ce fichier")
                    workDir.deleteRecursively()
                    count
                }
                if (files == 0) {
                    log("Aucun fichier n'a été téléchargé : le zip est vide.")
                } else {
                    log("Terminé : $files fichiers dans le zip.")
                }
            } catch (e: Throwable) {
                log("Erreur : ${e.message}")
            } finally {
                setBusy(false)
            }
        }
    }

    private fun testSteam() {
        setBusy(true)
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    SteamProbe.anonymousLogin { msg -> log(msg) }
                }
                log(result)
            } catch (e: Throwable) {
                log("Erreur Steam : ${e.javaClass.simpleName} ${e.message}")
            } finally {
                setBusy(false)
            }
        }
    }

    /** Garde l'écran allumé et bloque les boutons pendant une opération longue. */
    private fun setBusy(busy: Boolean) {
        runOnUiThread {
            if (busy) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            infoButton.isEnabled = !busy
            testButton.isEnabled = !busy
            val item = currentItem
            directButton.isEnabled = !busy && item != null && item.fileUrl.isNotBlank()
            depotButton.isEnabled = !busy && item != null &&
                (item.hcontentFile.toLongOrNull() ?: 0L) != 0L &&
                item.appId.toIntOrNull() != null
        }
    }

    private fun safeName(title: String, id: String): String {
        val clean = title.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').take(40)
        return if (clean.isBlank()) id else "${clean}_$id"
    }

    /** Peut être appelé depuis n'importe quel thread. */
    private fun log(message: String) {
        try {
            sessionLog.appendText(message + "\n")
        } catch (_: Throwable) {
        }
        runOnUiThread {
            logView.append(message + "\n")
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }
}

package com.example.workshopdl

import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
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

class MainActivity : AppCompatActivity() {

    private lateinit var input: EditText
    private lateinit var logView: TextView
    private lateinit var downloadButton: Button

    private var currentItem: WorkshopItem? = null

    private val saveLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val item = currentItem ?: return@registerForActivityResult
        if (uri == null) {
            log("Enregistrement annulé")
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            log("Téléchargement en cours…")
            try {
                val total = withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)!!.use { out ->
                        var lastShown = 0L
                        WorkshopApi.downloadDirect(item.fileUrl, out) { bytes ->
                            if (bytes - lastShown >= 1_000_000) {
                                lastShown = bytes
                                runOnUiThread { log("  ${bytes / 1_000_000} Mo reçus") }
                            }
                        }
                    }
                }
                log("Terminé : $total octets reçus. Si c'est un zip, les dossiers ont été corrigés (scripts/prefabs...). Dézippe-le pour voir l'arborescence.")
            } catch (e: Exception) {
                log("Erreur : ${e.message}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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

        val infoButton = Button(this).apply { text = "1. Lire les infos du mod" }
        downloadButton = Button(this).apply {
            text = "2. Télécharger (lien direct)"
            isEnabled = false
        }
        val steamButton = Button(this).apply { text = "3. Tester la connexion Steam (anonyme)" }

        logView = TextView(this).apply {
            textSize = 14f
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply {
            addView(logView)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        root.addView(input)
        root.addView(infoButton)
        root.addView(downloadButton)
        root.addView(steamButton)
        root.addView(scroll)
        setContentView(root)

        infoButton.setOnClickListener { readInfo() }
        downloadButton.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            val name = item.fileName.substringAfterLast('/').ifBlank { "${item.id}.bin" }
            saveLauncher.launch(name)
        }
        steamButton.setOnClickListener { testSteam() }

        log("Colle un ID ou une URL de mod, puis appuie sur 1.")
    }

    private fun readInfo() {
        val id = WorkshopApi.parseId(input.text.toString())
        if (id == null) {
            log("ID invalide")
            return
        }
        downloadButton.isEnabled = false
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
                    downloadButton.isEnabled = true
                } else {
                    log("Lien direct : aucun")
                    log("Mod de type depot (manifest ${item.hcontentFile}) : il faudra le client Steam, étape suivante.")
                }
            } catch (e: Exception) {
                log("Erreur : ${e.message}")
            }
        }
    }

    private fun testSteam() {
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    SteamProbe.anonymousLogin { msg -> runOnUiThread { log(msg) } }
                }
                log(result)
            } catch (e: Throwable) {
                log("Erreur Steam : ${e.javaClass.simpleName} ${e.message}")
            }
        }
    }

    private fun log(message: String) {
        logView.append(message + "\n")
    }
}

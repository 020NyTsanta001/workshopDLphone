package com.example.workshopdl

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class WorkshopItem(
    val id: String,
    val title: String,
    val appId: String,
    val fileSize: Long,
    val fileUrl: String,
    val fileName: String,
    val hcontentFile: String,
)

object WorkshopApi {

    /** Accepte un ID seul ou une URL du type ...steamcommunity.com/sharedfiles/filedetails/?id=123 */
    fun parseId(input: String): String? {
        val text = input.trim()
        if (text.matches(Regex("\\d+"))) return text
        return Regex("[?&]id=(\\d+)").find(text)?.groupValues?.get(1)
    }

    /** Appel public de l'API Steam, aucune clé nécessaire. À appeler hors du thread principal. */
    fun fetchItem(id: String): WorkshopItem {
        val url = URL("https://api.steampowered.com/ISteamRemoteStorage/GetPublishedFileDetails/v1/")
        val body = "itemcount=1&" + URLEncoder.encode("publishedfileids[0]", "UTF-8") + "=" + id

        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        conn.outputStream.use { it.write(body.toByteArray()) }

        if (conn.responseCode != 200) error("HTTP ${conn.responseCode} depuis l'API Steam")
        val json = conn.inputStream.bufferedReader().use { it.readText() }

        val details = JSONObject(json)
            .getJSONObject("response")
            .getJSONArray("publishedfiledetails")
            .getJSONObject(0)

        if (details.optInt("result") != 1) error("Item introuvable ou privé (result=${details.optInt("result")})")

        return WorkshopItem(
            id = id,
            title = details.optString("title"),
            appId = details.optString("consumer_app_id"),
            fileSize = details.optString("file_size", "0").toLongOrNull() ?: 0L,
            fileUrl = details.optString("file_url"),
            fileName = details.optString("filename"),
            hcontentFile = details.optString("hcontent_file"),
        )
    }

    /** Copie le fichier distant vers [out]. Retourne le nombre d'octets copiés. */
    fun downloadDirect(fileUrl: String, out: OutputStream, onProgress: (Long) -> Unit): Long {
        val conn = URL(fileUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        if (conn.responseCode != 200) error("HTTP ${conn.responseCode} sur le lien direct")

        val input = BufferedInputStream(conn.inputStream)
        input.mark(4)
        val head = ByteArray(4)
        val read = input.read(head)
        input.reset()
        val isZip = read == 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() &&
            head[2] == 3.toByte() && head[3] == 4.toByte()

        // Les zips du Workshop sont souvent créés sous Windows avec des "\" comme séparateurs.
        // On les réécrit avec des "/" pour retrouver les vrais dossiers (scripts/prefabs/...).
        return if (isZip) copyZipNormalized(input, out, onProgress) else copy(input, out, onProgress)
    }

    private fun copyZipNormalized(input: InputStream, out: OutputStream, onProgress: (Long) -> Unit): Long {
        var total = 0L
        val counting = object : FilterInputStream(input) {
            override fun read(): Int {
                val b = super.read()
                if (b >= 0) { total++; onProgress(total) }
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) { total += n; onProgress(total) }
                return n
            }
        }

        val seen = HashSet<String>()
        val buffer = ByteArray(64 * 1024)
        ZipInputStream(counting).use { zin ->
            val zout = ZipOutputStream(out)
            while (true) {
                val entry = zin.nextEntry ?: break
                val name = entry.name.replace('\\', '/').trimStart('/')
                // Protection contre les chemins du type ../../
                if (name.isEmpty() || name.split('/').any { it == ".." }) continue
                if (!seen.add(name)) continue

                zout.putNextEntry(ZipEntry(name))
                if (!name.endsWith("/")) {
                    while (true) {
                        val n = zin.read(buffer)
                        if (n < 0) break
                        zout.write(buffer, 0, n)
                    }
                }
                zout.closeEntry()
            }
            zout.finish()
            zout.flush()
        }
        return total
    }

    private fun copy(input: InputStream, out: OutputStream, onProgress: (Long) -> Unit): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        input.use { src ->
            while (true) {
                val n = src.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                total += n
                onProgress(total)
            }
        }
        out.flush()
        return total
    }
}

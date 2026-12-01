package com.example.workshopdl

import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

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
        return copy(conn.inputStream, out, onProgress)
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

package de.ble1st.appstore.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import javax.net.ssl.HttpsURLConnection

/**
 * Kleiner, strenger HTTPS-Abruf für Katalog und Signatur:
 * - nur `https://` – auch jede Weiterleitung wird selbst verfolgt und erneut geprüft (höchstens
 *   [MAX_REDIRECTS]), statt sie HttpURLConnection zu überlassen;
 * - Timeouts, kein HTTP-Cache;
 * - harte Größengrenze beim Lesen, unabhängig von einem (fälschbaren) Content-Length.
 *
 * Zertifikatsprüfung über den normalen System-Vertrauensspeicher (Punkt 8 der Konzept-KDoc in
 * [CatalogRepository]) – kein eigener TrustManager.
 */
internal object HttpsFetcher {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 3

    fun fetch(url: String, maxBytes: Int): ByteArray {
        var current = requireHttps(url)
        repeat(MAX_REDIRECTS + 1) {
            val connection = current.toURL().openConnection() as? HttpsURLConnection
                ?: throw CatalogTransportException("Keine HTTPS-Verbindung für $current")
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty("Cache-Control", "no-cache")
                val code = connection.responseCode
                when (code) {
                    HttpURLConnection.HTTP_OK -> {
                        val announced = connection.contentLengthLong
                        if (announced > maxBytes) {
                            throw CatalogTransportException("$current: Antwort zu groß ($announced Bytes)")
                        }
                        return connection.inputStream.use { readLimited(it, maxBytes) }
                    }
                    HttpURLConnection.HTTP_MOVED_PERM, HttpURLConnection.HTTP_MOVED_TEMP,
                    HttpURLConnection.HTTP_SEE_OTHER, 307, 308 -> {
                        val location = connection.getHeaderField("Location")
                            ?: throw CatalogTransportException("$current: Weiterleitung ohne Ziel")
                        current = requireHttps(current.resolve(location).toString())
                    }
                    else -> throw CatalogTransportException("$current: HTTP $code")
                }
            } catch (e: CatalogException) {
                throw e
            } catch (e: IOException) {
                throw CatalogTransportException("$current: ${e.message ?: e.javaClass.simpleName}", e)
            } finally {
                connection.disconnect()
            }
        }
        throw CatalogTransportException("Zu viele Weiterleitungen für $url")
    }

    /** Liest höchstens [maxBytes]; mehr ⇒ Abbruch statt Speicher füllen. */
    fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (out.size() + read > maxBytes) {
                throw CatalogTransportException("Antwort überschreitet $maxBytes Bytes")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun requireHttps(url: String): URI = try {
        ApkVerification.requireHttpsUrl(url)
    } catch (e: SecurityException) {
        throw CatalogTransportException(e.message ?: "Nur https:// erlaubt")
    }
}

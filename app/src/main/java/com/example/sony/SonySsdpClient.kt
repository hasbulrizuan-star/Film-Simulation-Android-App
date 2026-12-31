package com.example.sony

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL

data class SonyRemoteMediaItem(
    val id: String,
    val title: String,
    val mimeType: String,
    val isRaw: Boolean,
    val sizeBytes: Long,
    val originalUrl: String,
    val dateTaken: String,
)

/**
 * Sony a6400 Wi-Fi SSDP / UPnP ContentDirectory:1 SOAP client.
 * Prefers unvalidated (no-internet) Wi-Fi networks, acquires WifiManager.MulticastLock
 * during SSDP discovery, and streams FULL-RESOLUTION originals directly to OutputStream.
 */
class SonySsdpClient(private val context: Context) {
    private val appContext = context.applicationContext
    private val connectivityManager = appContext.getSystemService(ConnectivityManager::class.java)
    private val wifiManager = appContext.getSystemService(WifiManager::class.java)

    @Suppress("DEPRECATION")
    fun findCameraWifiNetwork(): Network? {
        val cm = connectivityManager ?: return null
        val networks = runCatching { cm.allNetworks }.getOrDefault(emptyArray())
        // Prefer a Wi-Fi network without validated internet (typical Sony camera hotspot)
        val unvalidatedWifi = networks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        if (unvalidatedWifi != null) return unvalidatedWifi
        return networks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
    }

    suspend fun discoverContentDirectoryUrl(timeoutMs: Int = 2500): Result<String> = withContext(Dispatchers.IO) {
        val multicastLock = runCatching {
            wifiManager?.createMulticastLock("FilmSimPocket:SSDP")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        try {
            val wifiNet = findCameraWifiNetwork()
            val searchPayload = buildString {
                append("M-SEARCH * HTTP/1.1\r\n")
                append("HOST: 239.255.255.250:1900\r\n")
                append("MAN: \"ssdp:discover\"\r\n")
                append("MX: 2\r\n")
                append("ST: urn:schemas-upnp-org:service:ContentDirectory:1\r\n\r\n")
            }.toByteArray()

            DatagramSocket().use { socket ->
                wifiNet?.let { runCatching { it.bindSocket(socket) } }
                socket.soTimeout = timeoutMs
                val group = InetAddress.getByName("239.255.255.250")
                socket.send(DatagramPacket(searchPayload, searchPayload.size, group, 1900))
                val recvBuf = ByteArray(4096)
                val packet = DatagramPacket(recvBuf, recvBuf.size)
                socket.receive(packet)
                val response = String(packet.data, 0, packet.length)
                val locationLine = response.lines().firstOrNull {
                    it.startsWith("LOCATION:", ignoreCase = true)
                } ?: return@withContext Result.failure(IllegalStateException("No UPnP LOCATION header from camera"))
                Result.success(locationLine.substringAfter(":").trim())
            }
        } catch (_: SocketTimeoutException) {
            Result.failure(IllegalStateException("Timed out waiting for Sony camera SSDP reply"))
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching {
                if (multicastLock?.isHeld == true) multicastLock.release()
            }
        }
    }

    suspend fun browseFullResMedia(controlUrl: String): Result<List<SonyRemoteMediaItem>> =
        withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                val wifiNet = findCameraWifiNetwork()
                val soapBody = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:Browse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1">
      <ObjectID>0</ObjectID>
      <BrowseFlag>BrowseDirectChildren</BrowseFlag>
      <Filter>*</Filter>
      <StartingIndex>0</StartingIndex>
      <RequestedCount>100</RequestedCount>
      <SortCriteria></SortCriteria>
    </u:Browse>
  </s:Body>
</s:Envelope>"""
                val url = URL(controlUrl)
                conn = (wifiNet?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 4000
                conn.readTimeout = 6000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                conn.setRequestProperty("SOAPAction", "\"urn:schemas-upnp-org:service:ContentDirectory:1#Browse\"")
                conn.outputStream.use { it.write(soapBody.toByteArray()) }

                val code = conn.responseCode
                if (code !in 200..299) {
                    return@withContext Result.failure(IllegalStateException("Camera returned HTTP $code"))
                }
                val xml = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                Result.success(parseDidlOriginalItems(xml))
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                runCatching { conn?.disconnect() }
            }
        }

    private fun parseDidlOriginalItems(xml: String): List<SonyRemoteMediaItem> {
        val items = ArrayList<SonyRemoteMediaItem>()
        val itemRegex = Regex("<item[^>]*id=\"([^\"]+)\"[^>]*>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
        val titleRegex = Regex("<dc:title>(.*?)</dc:title>")
        val resRegex = Regex("<res[^>]*protocolInfo=\"([^\"]*)\"[^>]*size=\"?(\\d*)\"?[^>]*>(.*?)</res>")
        val dateRegex = Regex("<dc:date>(.*?)</dc:date>")

        for (match in itemRegex.findAll(xml)) {
            val id = match.groupValues[1]
            val body = match.groupValues[2]
            val title = titleRegex.find(body)?.groupValues?.get(1) ?: "DSC_$id"
            val date = dateRegex.find(body)?.groupValues?.get(1) ?: ""
            // Strictly pull FULL-RESOLUTION original resource — never fall back to LRG_TN/SM_TN/JPEG_TN thumbnails
            val resources = resRegex.findAll(body).toList()
            val best = resources
                .filterNot { res ->
                    val proto = res.groupValues[1]
                    proto.contains("LRG_TN", true) ||
                        proto.contains("SM_TN", true) ||
                        proto.contains("MED_TN", true) ||
                        proto.contains("JPEG_TN", true) ||
                        proto.contains("THUMB", true)
                }
                .maxByOrNull { it.groupValues[2].toLongOrNull() ?: 0L }
                ?: continue
            val url = best.groupValues[3].replace("&amp;", "&").trim()
            val size = best.groupValues[2].toLongOrNull() ?: 0L
            val isRaw = title.endsWith(".ARW", true) || url.contains(".ARW", true)
            items.add(
                SonyRemoteMediaItem(
                    id = id,
                    title = title,
                    mimeType = if (isRaw) "image/x-sony-arw" else "image/jpeg",
                    isRaw = isRaw,
                    sizeBytes = size,
                    originalUrl = url,
                    dateTaken = date,
                ),
            )
        }
        return items
    }

    suspend fun downloadFullResOriginalToStream(
        item: SonyRemoteMediaItem,
        output: OutputStream,
    ): Result<Long> = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val wifiNet = findCameraWifiNetwork()
            val url = URL(item.originalUrl)
            conn = (wifiNet?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 25000
            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException("HTTP $code downloading ${item.title}"))
            }
            val buf = ByteArray(16 * 1024)
            var total = 0L
            conn.inputStream.use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    total += read
                }
            }
            output.flush()
            Result.success(total)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}

package com.example.sony

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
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
 * Binds sockets directly to the camera's local Wi-Fi Network via ConnectivityManager
 * so transfers work even when the camera hotspot provides zero internet connectivity.
 * Always pulls FULL-RESOLUTION originals (never low-res preview thumbnails).
 */
class SonySsdpClient(private val context: Context) {
    private val connectivityManager = context.getSystemService(ConnectivityManager::class.java)

    @Suppress("DEPRECATION")
    fun findCameraWifiNetwork(): Network? {
        val cm = connectivityManager ?: return null
        return cm.allNetworks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
    }

    suspend fun discoverContentDirectoryUrl(timeoutMs: Int = 2500): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val wifiNet = findCameraWifiNetwork()
            val searchPayload = buildString {
                append("M-SEARCH * HTTP/1.1\r\n")
                append("HOST: 239.255.255.250:1900\r\n")
                append("MAN: \"ssdp:discover\"\r\n")
                append("MX: 2\r\n")
                append("ST: urn:schemas-upnp-org:service:ContentDirectory:1\r\n\r\n")
            }.toByteArray()

            DatagramSocket().use { socket ->
                wifiNet?.bindSocket(socket)
                socket.soTimeout = timeoutMs
                val group = InetAddress.getByName("239.255.255.250")
                socket.send(DatagramPacket(searchPayload, searchPayload.size, group, 1900))
                val recvBuf = ByteArray(4096)
                val packet = DatagramPacket(recvBuf, recvBuf.size)
                socket.receive(packet)
                val response = String(packet.data, 0, packet.length)
                val locationLine = response.lines().firstOrNull {
                    it.startsWith("LOCATION:", ignoreCase = true)
                } ?: error("No UPnP LOCATION header from camera")
                locationLine.substringAfter(":").trim()
            }
        }
    }

    suspend fun browseFullResMedia(controlUrl: String): Result<List<SonyRemoteMediaItem>> =
        withContext(Dispatchers.IO) {
            runCatching {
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
                val conn = (wifiNet?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 4000
                conn.readTimeout = 6000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                conn.setRequestProperty("SOAPAction", "\"urn:schemas-upnp-org:service:ContentDirectory:1#Browse\"")
                conn.outputStream.use { it.write(soapBody.toByteArray()) }

                val xml = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                conn.disconnect()
                parseDidlOriginalItems(xml)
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
            // Prefer FULL-RESOLUTION original resource (largest byte size / never LRJ/TN thumbnail)
            val resources = resRegex.findAll(body).toList()
            val best = resources
                .filterNot { it.groupValues[1].contains("LRG_TN", true) || it.groupValues[1].contains("SM_TN", true) }
                .maxByOrNull { it.groupValues[2].toLongOrNull() ?: 0L }
                ?: resources.maxByOrNull { it.groupValues[2].toLongOrNull() ?: 0L }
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

    suspend fun downloadFullResOriginal(item: SonyRemoteMediaItem): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            runCatching {
                val wifiNet = findCameraWifiNetwork()
                val url = URL(item.originalUrl)
                val conn = (wifiNet?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 20000
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                bytes
            }
        }
}

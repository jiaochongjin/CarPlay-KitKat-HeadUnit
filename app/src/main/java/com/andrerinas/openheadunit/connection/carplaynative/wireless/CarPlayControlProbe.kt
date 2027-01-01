package com.andrerinas.openheadunit.connection.carplaynative.wireless

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 参考 DiPlay 的 CarPlayBonjour `/ctrl-int/1/connect` 探测：发现 iPhone 在 Wi-Fi 上广播的
 * `_carplay-ctrl._tcp` 控制服务后，车机主动向它的 HTTP 控制端口发一次 `GET /ctrl-int/1/connect`，
 * 带上 AirPlay-Receiver-Device-ID，促使 iPhone 立即向本机 AirPlay 端口建立会话。
 * 原 open-headunit 只解析了 iPhone 服务并记录日志，从不主动连接；部分 iOS 版本在收到
 * Wi-Fi 信息后不会主动连回来，界面就停在「iPhone 已加入网络，正在建立 AirPlay 连接」。
 *
 * 探测参数与 DiPlay 一致：最多 7 次、间隔 1.5 秒、连接 3 秒超时、读取 3 秒超时；失败只记录，
 * 不打断 CarPlay 监听。
 */
object CarPlayControlProbe {

    const val MAX_ATTEMPTS = 7
    const val RETRY_DELAY_MS = 1500L
    const val CONNECT_TIMEOUT_MS = 3000
    const val READ_TIMEOUT_MS = 3000
    private const val MAX_STATUS_LINE_BYTES = 8 * 1024

    data class Outcome(
        val statusLine: String?,
        val attempts: Int,
        val errorClass: String? = null,
    ) {
        val httpStatus: Int?
            get() = statusLine?.let { STATUS_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        val ok: Boolean get() = httpStatus?.let { it in 200..299 } == true
    }

    private val STATUS_REGEX = Regex("^HTTP/\\d(?:\\.\\d)? (\\d{3})(?: |$)")

    /** Builds the HTTP/1.1 connect probe request; pure so it can be unit tested. */
    fun connectRequest(host: String, port: Int, sourceVersion: String, deviceId: String): String {
        val cleanHost = host.removeSurrounding("[", "]")
        val receiverId = deviceId.replace(":", "").replace("-", "").uppercase()
        val hostHeader = if (':' in cleanHost) "[$cleanHost]:$port" else "$cleanHost:$port"
        return "GET /ctrl-int/1/connect HTTP/1.1\r\n" +
            "Host: $hostHeader\r\n" +
            "User-Agent: AirPlay/$sourceVersion\r\n" +
            "AirPlay-Receiver-Device-ID: $receiverId\r\n" +
            "Connection: close\r\n" +
            "\r\n"
    }

    /**
     * Blocking probe with retries. [sourceAddress] pins the socket to the hotspot IPv4 interface so
     * the request leaves through the same network the iPhone joined. [isCancelled] is checked
     * before every attempt and during retry pauses.
     */
    fun probe(
        address: InetAddress,
        port: Int,
        sourceAddress: Inet4Address?,
        deviceId: String,
        sourceVersion: String = "950.7.1",
        maxAttempts: Int = MAX_ATTEMPTS,
        retryDelayMs: Long = RETRY_DELAY_MS,
        isCancelled: () -> Boolean = { false },
        onAttemptFailed: (attempt: Int, errorClass: String) -> Unit = { _, _ -> },
    ): Outcome {
        var lastError: String? = null
        val host = address.hostAddress ?: return Outcome(null, 0, "no-address")
        val request = connectRequest(host, port, sourceVersion, deviceId).toByteArray(Charsets.US_ASCII)
        val attempts = maxAttempts.coerceAtLeast(1)
        for (attempt in 1..attempts) {
            if (isCancelled()) return Outcome(null, attempt - 1, "cancelled")
            val socket = Socket()
            try {
                if (sourceAddress != null) socket.bind(InetSocketAddress(sourceAddress, 0))
                socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = READ_TIMEOUT_MS
                val out = socket.getOutputStream()
                out.write(request)
                out.flush()
                val line = readStatusLine(socket)
                    ?: throw IOException("no status line")
                return Outcome(line, attempt)
            } catch (e: Exception) {
                lastError = e.javaClass.simpleName
                onAttemptFailed(attempt, lastError)
            } finally {
                runCatching { socket.close() }
            }
            if (attempt < attempts) {
                try {
                    Thread.sleep(retryDelayMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return Outcome(null, attempt, "interrupted")
                }
            }
        }
        return Outcome(null, attempts, lastError)
    }

    private fun readStatusLine(socket: Socket): String? {
        val input = BufferedInputStream(socket.getInputStream())
        val line = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0) return if (line.size() == 0) null else line.toString("US-ASCII")
            if (next == '\n'.code) break
            if (line.size() >= MAX_STATUS_LINE_BYTES) throw IOException("status line too long")
            line.write(next)
        }
        return line.toString("US-ASCII").removeSuffix("\r")
    }
}

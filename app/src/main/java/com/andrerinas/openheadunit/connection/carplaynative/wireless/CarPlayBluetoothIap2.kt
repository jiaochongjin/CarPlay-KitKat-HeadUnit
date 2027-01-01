package com.andrerinas.openheadunit.connection.carplaynative.wireless

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import com.andrerinas.openheadunit.connection.carplaynative.usb.BlockingDuplexByteStream
import com.andrerinas.openheadunit.utils.AppLog
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Bluetooth RFCOMM transport for Wireless CarPlay iAP2 handshakes.
 *
 * Reference: DiPlay `orchestration/CarPlayController.kt` + `transport/BluetoothRfcommDuplexStream.kt`
 * + `transport/BluetoothLinkCheck.kt`. The accessory dials the paired iPhone's iAP2 Device UUID
 * (`00000000-deca-fade-deca-deafdecacafe`, `…cafe`) directly, bounds the connect wait (15 s), gets both
 * stream handles before starting the reader, tolerates vendor `flush()` ioctl refusals, reports typed
 * stream failures, and calls out adapters whose RFCOMM connects "instantly" but never carries a byte.
 *
 * The inbound service records (`…caff` iAP2 accessory, `ec884348…` CarPlay control) are kept as a
 * fallback: the same hardened stream is used for whoever opens the link.
 */
class CarPlayBluetoothIap2(
    private val adapter: BluetoothAdapter,
    private val isBusy: () -> Boolean = { false },
    private val onIap2Connected: (BluetoothDevice, BlockingDuplexByteStream) -> Unit,
    private val context: Context? = null,
    private val onUnusable: (String) -> Unit = {},
) : Closeable {

    private val running = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val btUnusable = AtomicBoolean(false)
    private val checkingLink = AtomicBoolean(false)
    @Volatile private var iap2Server: BluetoothServerSocket? = null
    @Volatile private var carPlayServer: BluetoothServerSocket? = null
    @Volatile private var pendingDialSocket: BluetoothSocket? = null
    @Volatile private var pendingDialMillis: Long = -1L
    private val activeLink = LinkChooser<BluetoothSocket>(
        open = { socket ->
            // Acquire both handles up front; a vendor socket may return null after connect() "succeeds".
            val input: InputStream? = socket.inputStream
            val output: OutputStream? = socket.outputStream
            (input ?: throw IOException("Bluetooth RFCOMM input stream unavailable")) to
                (output ?: throw IOException("Bluetooth RFCOMM output stream unavailable"))
        },
        closeLink = { runCatching { it.close() } },
        onLink = { sock, stream ->
            if (sock === pendingDialSocket) {
                val millis = pendingDialMillis
                pendingDialSocket = null
                pendingDialMillis = -1L
                watchUnrealLink(sock.remoteDevice, stream as? BluetoothDuplexStream, millis)
            }
            onIap2Connected(sock.remoteDevice, stream)
        },
        isBusy = isBusy,
        log = { AppLog.i("CarPlayWireless: Bluetooth iAP2 $it") },
        onFirstByte = { recordAdapterProof() },
    )
    private val carPlayChannelSockets = ArrayList<BluetoothSocket>()

    val isIap2Connected: Boolean
        get() = activeLink.current?.isConnected == true

    /** True when this adapter was found to accept RFCOMM connections that carry nothing (no point retrying). */
    val isUnusable: Boolean
        get() = btUnusable.get()

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (closed.get() || !running.compareAndSet(false, true)) return false
        val enabled = try { adapter.isEnabled } catch (_: SecurityException) { false }
        if (!enabled) {
            AppLog.i("CarPlayWireless: Bluetooth adapter is off; waiting for Bluetooth")
            running.set(false)
            return false
        }
        return try {
            val iap2 = adapter.listenUsingRfcommWithServiceRecord("iAP2Link", UUID_IAP2_ACCESSORY)
            val cp = adapter.listenUsingRfcommWithServiceRecord("CarPlay", UUID_CARPLAY_SERVICE)
            iap2Server = iap2
            carPlayServer = cp
            Thread({ acceptLoop(iap2, isIap2 = true) }, "carplay-bt-iap2").apply { isDaemon = true; start() }
            Thread({ acceptLoop(cp, isIap2 = false) }, "carplay-bt-ctrl").apply { isDaemon = true; start() }
            AppLog.i("CarPlayWireless: Bluetooth iAP2 and CarPlay RFCOMM services registered")
            true
        } catch (e: Exception) {
            AppLog.w("CarPlayWireless: failed to register Bluetooth RFCOMM services (${e.javaClass.simpleName}: ${e.message})")
            close()
            false
        }
    }

    /**
     * Actively dials a paired iPhone's iAP2 Device UUID (`…cafe`), the way DiPlay does. Blocking: call off main thread.
     * The connect itself is bounded by [RFCOMM_CONNECT_TIMEOUT_MILLIS]; an instant, silent link is put to the
     * control test in the background so the caller is never blocked for 12 s.
     */
    @SuppressLint("MissingPermission")
    fun connectTo(device: BluetoothDevice): Boolean {
        if (closed.get() || isIap2Connected) return isIap2Connected
        if (btUnusable.get()) {
            AppLog.i("CarPlayWireless: Bluetooth marked unusable ($UNREAL_LOG_MARK); skipping dial to ${device.address}")
            return false
        }
        var sock: BluetoothSocket? = null
        return try {
            AppLog.i("CarPlayWireless: wireless RFCOMM connecting address=${device.address} uuid=$UUID_IAP2_DEVICE")
            logBluetoothSnapshot(device, "before-connect")
            runCatching { adapter.cancelDiscovery() }
            val socket = device.createRfcommSocketToServiceRecord(UUID_IAP2_DEVICE)
            sock = socket
            val connectMillis = connectSocketWithTimeout(socket, device.address)
            AppLog.i(
                "CarPlayWireless: Bluetooth connect completed elapsedMs=$connectMillis " +
                    "socketReportedConnected=${runCatching { socket.isConnected }.getOrNull() ?: "unknown"}",
            )
            pendingDialSocket = socket
            pendingDialMillis = connectMillis
            val refusal = activeLink.offer(socket, dial = true)
            if (refusal != null) {
                pendingDialSocket = null
                pendingDialMillis = -1L
                AppLog.i("CarPlayWireless: Bluetooth iAP2 dial to ${device.address} dropped (${refusal.reason})")
                return false
            }
            logBluetoothSnapshot(device, "after-connect")
            AppLog.i("CarPlayWireless: Bluetooth iAP2 connected to ${device.address}")
            true
        } catch (e: Exception) {
            pendingDialSocket = null
            pendingDialMillis = -1L
            val failure = CarPlayBluetoothLinkCheck.connectFailure(e, device.address)
            AppLog.w(
                "CarPlayWireless: Bluetooth iAP2 connect to ${device.address} failed " +
                    "(${failure.javaClass.simpleName}: ${failure.message})",
            )
            logBluetoothSnapshot(device, "after-failure")
            runCatching { sock?.close() }
            false
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        running.set(false)
        activeLink.close()
        runCatching { iap2Server?.close() }
        iap2Server = null
        runCatching { carPlayServer?.close() }
        carPlayServer = null
        synchronized(carPlayChannelSockets) {
            carPlayChannelSockets.forEach { runCatching { it.close() } }
            carPlayChannelSockets.clear()
        }
    }

    @SuppressLint("MissingPermission")
    private fun acceptLoop(server: BluetoothServerSocket, isIap2: Boolean) {
        while (running.get()) {
            val sock = try {
                server.accept()
            } catch (e: IOException) {
                if (running.get()) AppLog.w("CarPlayWireless: BT accept ended (${e.message})")
                return
            }
            val remote = sock.remoteDevice
            if (isBusy()) {
                AppLog.i("CarPlayWireless: BT ${remote?.address} refused (CarPlay session already active)")
                runCatching { sock.close() }
                continue
            }
            if (isIap2) {
                AppLog.i("CarPlayWireless: BT iAP2 accepted from ${remote?.address}")
                activeLink.offer(sock, dial = false)?.let {
                    AppLog.i("CarPlayWireless: Bluetooth iAP2 accept from ${remote?.address} dropped (${it.reason})")
                }
            } else {
                AppLog.i("CarPlayWireless: BT CarPlay channel accepted from ${remote?.address}")
                synchronized(carPlayChannelSockets) { carPlayChannelSockets += sock }
            }
        }
    }

    /**
     * Connect with the same 15 s bound DiPlay uses (`connectBluetoothSocket`): the blocking `connect()` runs on a
     * helper thread, and a timeout closes the socket to unblock it. Returns how long the connect took in ms.
     */
    private fun connectSocketWithTimeout(socket: BluetoothSocket, address: String): Long {
        val result = AtomicReference<Throwable?>()
        val connected = CountDownLatch(1)
        val started = System.nanoTime()
        Thread({
            try {
                socket.connect()
            } catch (error: Throwable) {
                result.set(error)
            } finally {
                connected.countDown()
            }
        }, "wireless-rfcomm-connect").apply { isDaemon = true; start() }
        val completed = try {
            connected.await(RFCOMM_CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { socket.close() }
            throw IOException("Interrupted while connecting RFCOMM to $address", error)
        }
        if (!completed) {
            AppLog.w("CarPlayWireless: wireless RFCOMM connect timed out after ${RFCOMM_CONNECT_TIMEOUT_MILLIS}ms address=$address")
            runCatching { socket.close() }
            throw IOException("Timed out after ${RFCOMM_CONNECT_TIMEOUT_MILLIS}ms connecting RFCOMM to $address")
        }
        val failure = result.get() ?: return (System.nanoTime() - started) / 1_000_000L
        if (CarPlayBluetoothLinkCheck.socketServiceMissing(failure)) {
            AppLog.w(
                "CarPlayWireless: Bluetooth socket manager missing failureClass=${failure.javaClass.simpleName} " +
                    "(${CarPlayBluetoothLinkCheck.NO_SOCKETS_MARK})",
            )
        }
        throw failure
    }

    /**
     * DiPlay's `unrealBluetoothFailure`: when the dial returned in under 50 ms, wait up to 12 s for the first byte.
     * If none arrives, connect to a random service UUID that no phone offers; if that also "succeeds" at once on an
     * adapter that never carried a byte, the stack is not real and retries stop. On a proven adapter the silent
     * link is closed so the normal dial loop retries.
     */
    private fun watchUnrealLink(device: BluetoothDevice?, stream: BluetoothDuplexStream?, connectMillis: Long) {
        if (stream == null || device == null) return
        if (!CarPlayBluetoothLinkCheck.looksUnreal(connectMillis, stream.bytesReceived)) return
        Thread({
            val deadline = System.nanoTime() + CarPlayBluetoothLinkCheck.SILENCE_MILLIS * 1_000_000L
            while (System.nanoTime() < deadline) {
                if (stream.bytesReceived > 0L || stream.isEnded || stream.isClosed) break
                try {
                    Thread.sleep(200L)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
            if (stream.bytesReceived > 0L) return@Thread
            if (!checkingLink.compareAndSet(false, true)) return@Thread
            try {
                val trigger = if (stream.isEnded || stream.isClosed) {
                    CarPlayBluetoothLinkCheck.Trigger.FAILURE
                } else {
                    CarPlayBluetoothLinkCheck.Trigger.SILENCE
                }
                val control = controlConnect(device)
                val adapterProven = isAdapterProven()
                val verdict = CarPlayBluetoothLinkCheck.verdict(control.first, control.second, adapterProven)
                AppLog.w(
                    "CarPlayWireless: Bluetooth link check trigger=${trigger.label} connectMs=$connectMillis " +
                        "receivedBytes=${stream.bytesReceived} controlConnect=${if (control.first) "succeeded" else "failed"} " +
                        "controlMs=${control.second} unreal=${verdict == CarPlayBluetoothLinkCheck.Verdict.UNREAL} " +
                        "adapterProven=$adapterProven verdict=$verdict",
                )
                val failure = CarPlayBluetoothLinkCheck.failure(verdict, trigger, control.second)
                when (verdict) {
                    CarPlayBluetoothLinkCheck.Verdict.UNREAL -> {
                        btUnusable.set(true)
                        runCatching { stream.close() }
                        AppLog.e("CarPlayWireless: ${failure?.message}")
                        onUnusable(failure?.message ?: "Android Bluetooth connections are not real")
                    }
                    CarPlayBluetoothLinkCheck.Verdict.ADAPTER_PROVEN -> {
                        if (trigger == CarPlayBluetoothLinkCheck.Trigger.SILENCE) runCatching { stream.close() }
                    }
                    CarPlayBluetoothLinkCheck.Verdict.PASSED -> Unit
                }
            } finally {
                checkingLink.set(false)
            }
        }, "carplay-bt-link-check").apply { isDaemon = true; start() }
    }

    /** Control experiment: a connect to a random service UUID no phone offers. Returns (connected, elapsedMs). */
    private fun controlConnect(device: BluetoothDevice): Pair<Boolean, Long> {
        val started = System.nanoTime()
        var socket: BluetoothSocket? = null
        return try {
            socket = device.createRfcommSocketToServiceRecord(UUID.randomUUID())
            socket.connect()
            true to ((System.nanoTime() - started) / 1_000_000L)
        } catch (_: Throwable) {
            false to ((System.nanoTime() - started) / 1_000_000L)
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun logBluetoothSnapshot(device: BluetoothDevice, point: String) {
        try {
            val cachedServices = runCatching { device.uuids }
            val uuids = cachedServices.getOrNull()
            val hasIap2 = uuids?.any { it.uuid == UUID_IAP2_DEVICE } == true
            AppLog.i(
                "CarPlayWireless: Bluetooth snapshot point=$point bondState=${device.bondState} " +
                    "cachedServicesReadable=${cachedServices.isSuccess} cachedServiceCount=${uuids?.size} " +
                    "cachedIap2Service=$hasIap2",
            )
        } catch (e: RuntimeException) {
            AppLog.i("CarPlayWireless: Bluetooth snapshot point=$point unavailable failureClass=${e.javaClass.simpleName}")
        }
    }

    private fun adapterProofKey(): String {
        val address = runCatching {
            adapter.javaClass.getMethod("getAddress").invoke(adapter) as? String
        }.getOrNull().orEmpty()
        return "${Build.BOARD}|$address"
    }

    private fun isAdapterProven(): Boolean {
        val ctx = context ?: return false
        return runCatching {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_PROVEN_BT_ADAPTER, null)
        }.getOrNull() == adapterProofKey()
    }

    private fun recordAdapterProof() {
        val ctx = context ?: return
        runCatching {
            val key = adapterProofKey()
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getString(KEY_PROVEN_BT_ADAPTER, null) != key) {
                prefs.edit().putString(KEY_PROVEN_BT_ADAPTER, key).apply()
                AppLog.i("CarPlayWireless: Bluetooth adapter carried RFCOMM data; the link check will not call it unreal")
            }
        }
    }

    companion object {
        /** Apple iAP2 Accessory RFCOMM UUID (head unit listens on this). */
        val UUID_IAP2_ACCESSORY: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacaff")

        /** Apple iAP2 Device RFCOMM UUID (iPhone listens on this). */
        val UUID_IAP2_DEVICE: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacafe")

        /** Apple Wireless CarPlay Bluetooth RFCOMM service UUID. */
        val UUID_CARPLAY_SERVICE: UUID = UUID.fromString("ec884348-cd41-40a2-9727-575d50bf1fd3")

        private const val RFCOMM_CONNECT_TIMEOUT_MILLIS = 15_000L
        private const val PREFS_NAME = "carplay_wireless"
        private const val KEY_PROVEN_BT_ADAPTER = "proven_bluetooth_adapter"
        private const val UNREAL_LOG_MARK = CarPlayBluetoothLinkCheck.UNREAL_MARK
    }
}

/**
 * Wraps an RFCOMM socket's streams in [BlockingDuplexByteStream] so Iap2Pump can drive it.
 * Follows DiPlay's `BluetoothRfcommDuplexStream`: bounded read queue (64 KiB), one daemon reader,
 * typed failure logs, flush-refusal tolerance, and [onFirstByte] for the adapter-proof record.
 * When the read side ends, it closes the socket: `isConnected` stays true until then. [onEnded] runs once.
 */
internal class BluetoothDuplexStream(
    private val input: InputStream,
    private val output: OutputStream,
    private val closeSocket: () -> Unit,
    private val onEnded: () -> Unit,
    private val onData: () -> Unit,
    private val onFirstByte: () -> Unit = {},
    private val log: (String) -> Unit = {},
) : BlockingDuplexByteStream {
    private val closed = AtomicBoolean(false)
    private val ended = AtomicBoolean(false)
    private val sendLock = Any()
    @Volatile private var failure: IOException? = null
    @Volatile private var flushAllowed = true
    private val received = AtomicLong(0L)
    private val readCalls = AtomicLong(0L)
    private val rxQueue = LinkedBlockingQueue<ByteArray>(64)
    private val reader = Thread({ readLoop() }, "carplay-bt-iap2-rx").apply { isDaemon = true; start() }

    /** Bytes the peer has delivered so far; zero for as long as nothing answers. */
    val bytesReceived: Long get() = received.get()
    val isEnded: Boolean get() = ended.get()
    val isClosed: Boolean get() = closed.get()

    private fun readLoop() {
        val buf = ByteArray(8 * 1024)
        var failureClass: String? = null
        try {
            while (!closed.get()) {
                val n = input.read(buf)
                readCalls.incrementAndGet()
                if (n < 0) break
                if (n > 0) {
                    val first = received.getAndAdd(n.toLong()) == 0L
                    onData()
                    rxQueue.put(buf.copyOf(n))
                    if (first) runCatching { onFirstByte() }
                }
            }
        } catch (e: IOException) {
            if (!closed.get()) {
                failure = e
                failureClass = e.javaClass.simpleName
            }
        } catch (_: InterruptedException) {
            // Closed
        } finally {
            ended.set(true)
            closed.set(true)
            runCatching { closeSocket() }
            if (failureClass != null || readCalls.get() > 0L) {
                runCatching {
                    log(
                        "Bluetooth RFCOMM reader result=${if (failureClass != null) "FAILED" else "ENDED"} " +
                            "beforeFirstByte=${received.get() == 0L} readCalls=${readCalls.get()} " +
                            "receivedBytes=${received.get()}${if (failureClass != null) " failureClass=$failureClass" else ""}",
                    )
                }
            }
            onEnded()
        }
    }

    override fun send(data: ByteArray) {
        synchronized(sendLock) {
            failure?.let { throw it }
            if (closed.get()) throw IOException("Bluetooth iAP2 stream closed")
            try {
                output.write(data)
                if (flushAllowed) flushOutput()
            } catch (e: IOException) {
                failure = e
                runCatching { closeSocket() }
                throw e
            }
        }
    }

    /**
     * Android's socket flush polls the TIOCOUTQ ioctl. Some head units refuse that ioctl with EACCES
     * although the write itself succeeded; the bytes are already queued, so stop flushing instead of failing.
     */
    private fun flushOutput() {
        try {
            output.flush()
        } catch (e: IOException) {
            if (!CarPlayBluetoothLinkCheck.refusedIoctl(e)) throw e
            flushAllowed = false
            runCatching { log("Bluetooth RFCOMM flush refused by the head unit; sending without flush") }
        }
    }

    // An empty array is the end of the stream; null means a quiet timeout.
    override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray? {
        if (closed.get() && rxQueue.isEmpty()) return ByteArray(0)
        return try {
            rxQueue.poll(timeoutMillis.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { closeSocket() }
        reader.interrupt()
        if (Thread.currentThread() !== reader) {
            runCatching { reader.join(1_000L) }
        }
    }
}

/** Why a new iAP2 link is refused. */
internal object LateDialPolicy {
    enum class Refusal(val reason: String) {
        CLOSED("manager closed"),
        BUSY("session active"),
        LINKED("active link answered"),
        FAILED("link setup failed"),
    }

    fun refusal(closed: Boolean, busy: Boolean): Refusal? = when {
        closed -> Refusal.CLOSED
        busy -> Refusal.BUSY
        else -> null
    }
}

/**
 * Both sides may open an iAP2 link, and the phone serves only one. A new link waits up to [limitMs] for bytes on the active one.
 * Bytes refuse the new link; an end or silence hands over. An accept replaces an older answered link: the phone calls again after a loss.
 */
internal class LinkChooser<S : Any>(
    private val open: (S) -> Pair<InputStream, OutputStream>,
    private val closeLink: (S) -> Unit,
    private val onLink: (S, BlockingDuplexByteStream) -> Unit,
    private val isBusy: () -> Boolean,
    private val log: (String) -> Unit,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val limitMs: Long = 3000L,
    private val pollMs: Long = 100L,
    private val onFirstByte: (S) -> Unit = {},
) {
    @Volatile var current: S? = null
        private set
    @Volatile private var closed = false
    private var heard = false
    private var since = 0L
    private val handOff = Any()

    private fun wake() = (this as Object).notifyAll()

    @Synchronized fun replace(link: S): S? =
        current.also { current = link; heard = false; since = clock(); wake() }

    @Synchronized fun take(): S? = current.also { current = null; heard = false; wake() }

    @Synchronized fun clearIf(link: S) {
        if (current === link) take()
    }

    @Synchronized fun markHeard(link: S) {
        if (current === link) { heard = true; wake() }
    }

    fun close() {
        closed = true
        take()?.let(closeLink)
    }

    /** Returns null when [sock] is now the active link, or why it was refused (and closed). */
    fun offer(sock: S, dial: Boolean): LateDialPolicy.Refusal? {
        claim(sock, dial)?.let { closeLink(sock); return it }
        synchronized(handOff) {
            if (current !== sock) { // Displaced by a newer offer, or taken by close().
                closeLink(sock)
                return LateDialPolicy.refusal(closed, false) ?: LateDialPolicy.Refusal.LINKED
            }
            try {
                // Acquire both stream handles before any reader or iAP2 protocol thread starts (DiPlay does the same):
                // some vendor sockets return null or throw from inputStream/outputStream after a "successful" connect.
                val (input, output) = open(sock)
                val stream = BluetoothDuplexStream(
                    input, output, { closeLink(sock) }, { clearIf(sock) }, { markHeard(sock) },
                    onFirstByte = { onFirstByte(sock) },
                    log = { log("$it") },
                )
                onLink(sock, stream)
                if (!closed) return null
                stream.close()
                return LateDialPolicy.Refusal.CLOSED
            } catch (e: Exception) {
                log("link setup failed (${e.javaClass.simpleName}: ${e.message})")
                clearIf(sock)
                closeLink(sock)
                return LateDialPolicy.Refusal.FAILED
            }
        }
    }

    // Checks, decides and takes the slot in one step. A newer link restarts its own wait; the whole wait is bounded.
    private fun claim(sock: S, dial: Boolean): LateDialPolicy.Refusal? {
        val start = clock()
        var waited = false
        while (true) {
            var old: S? = null
            val claimed = synchronized(this) {
                LateDialPolicy.refusal(closed, isBusy())?.let { return it }
                val now = clock()
                val left = maxOf(since, start) + limitMs - now
                when {
                    current == null -> true
                    heard && (dial || waited || now - since < limitMs) -> return LateDialPolicy.Refusal.LINKED
                    heard || left <= 0 -> true
                    now - start >= 2 * limitMs -> return LateDialPolicy.Refusal.LINKED
                    else -> { waited = true; (this as Object).wait(minOf(left, pollMs)); false }
                }.also { if (it) old = replace(sock) }
            }
            if (claimed) {
                old?.let { log("link replaced"); closeLink(it) }
                return null
            }
        }
    }
}

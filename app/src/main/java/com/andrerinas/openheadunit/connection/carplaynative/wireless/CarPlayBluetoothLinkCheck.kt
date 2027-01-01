package com.andrerinas.openheadunit.connection.carplaynative.wireless

import java.io.IOException

/**
 * 移植自 DiPlay `transport/BluetoothLinkCheck.kt`：区分“真的 RFCOMM 链路”和“车机只是声称连上了”。
 *
 * 连到一台手机至少要经过寻呼、服务查询和信道建立，正常在数百毫秒以上；部分老车机把通话/音乐放在
 * 厂商自己的蓝牙模块上，留给 Android 的适配器一调 `connect()` 就立刻返回成功，却一个字节也收不到
 * （等待 iAP2 只会一直干等，重试也无法改变）。仅凭速度快不能定罪：真实协议栈也可能很快，所以
 * 曾经真正收到过数据的适配器（[BluetoothAdapterProof]）永远不会被判定为假链路。
 */
object CarPlayBluetoothLinkCheck {
    const val INSTANT_CONNECT_MILLIS = 50L
    const val SILENCE_MILLIS = 12_000L
    const val UNREAL_MARK = "connections that are not real"
    const val NO_SOCKETS_MARK = "cannot open connections for apps"

    enum class Verdict { PASSED, UNREAL, ADAPTER_PROVEN }
    enum class Trigger(val label: String) { SILENCE("silence"), FAILURE("failure") }

    fun looksUnreal(connectMillis: Long, bytesReceived: Long): Boolean =
        connectMillis < INSTANT_CONNECT_MILLIS && bytesReceived == 0L

    fun controlProvesUnreal(controlConnected: Boolean, controlMillis: Long): Boolean =
        controlConnected && controlMillis < INSTANT_CONNECT_MILLIS

    fun verdict(controlConnected: Boolean, controlMillis: Long, adapterProven: Boolean): Verdict = when {
        !controlProvesUnreal(controlConnected, controlMillis) -> Verdict.PASSED
        adapterProven -> Verdict.ADAPTER_PROVEN
        else -> Verdict.UNREAL
    }

    /** How the attempt ends after [verdict], or null when the check adds nothing. */
    fun failure(verdict: Verdict, trigger: Trigger, controlMillis: Long): IOException? = when (verdict) {
        Verdict.PASSED -> null
        Verdict.UNREAL -> IOException(
            "Android Bluetooth on this head unit reports $UNREAL_MARK: " +
                "a connection to a service no phone offers also succeeded in ${controlMillis}ms",
        )
        Verdict.ADAPTER_PROVEN -> when (trigger) {
            Trigger.FAILURE -> null
            Trigger.SILENCE -> IOException(
                "Bluetooth RFCOMM link to the iPhone stayed silent for ${SILENCE_MILLIS}ms; " +
                    "an earlier link on this adapter carried data, so the attempt is retried",
            )
        }
    }

    /** 车机蓝牙服务没有 socket manager（#709 类问题）：任何应用都打不开 RFCOMM，重试无意义。 */
    fun socketServiceMissing(failure: Throwable): Boolean =
        generateSequence(failure) { it.cause }.take(4).any {
            val message = it.message.orEmpty()
            (it is NullPointerException && "IBluetoothSocketManager" in message) ||
                (it is IOException && "get socket manager failed" in message)
        }

    fun connectFailure(failure: Throwable, address: String): IOException = when {
        socketServiceMissing(failure) -> IOException(
            "Android Bluetooth on this head unit $NO_SOCKETS_MARK: its Bluetooth service has no socket manager",
            failure,
        )
        failure is IOException -> failure
        else -> IOException("Could not connect RFCOMM to $address", failure)
    }

    private val PERMISSION_ERRNO = Regex("\\bE(ACCES|PERM)\\b")

    /** Android 的 socket flush 会调 TIOCOUTQ，有些车机（如 Ford SYNC+）拒绝该 ioctl 但数据实际已入队。 */
    fun refusedIoctl(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.take(8).any { it.message?.contains(PERMISSION_ERRNO) == true }
}

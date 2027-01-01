package com.andrerinas.openheadunit.connection.carplaynative

import android.os.Handler
import android.os.Looper

/**
 * 车机版魔改：高频率触控移动事件合帧发送。
 *
 * 老车机触屏上报频率不稳定，滑动一次可能产生上百个 MOVE；每个都单独打包发给 iPhone 会占满
 * AirPlay 事件队列并拖慢点击响应。这里在按下 / 抬起 / 取消时立即发送，MOVE 只保留最新位置，
 * 按 [intervalMs]（默认 24ms，约合流畅模式的一帧）发送一次。所有方法都应在主线程调用。
 */
class CarPlayTouchCoalescer(
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    private val scheduler: Scheduler = MainThreadScheduler(),
    private val send: (List<CarPlayNativeTouch.Point>) -> Unit,
) {
    /** 仅抽象出定时与取消，纯 JVM 单元测试可用假实现验证逻辑。 */
    interface Scheduler {
        fun postDelayed(runnable: Runnable, delayMs: Long)
        fun remove(runnable: Runnable)
    }

    private class MainThreadScheduler : Scheduler {
        private val handler by lazy { Handler(Looper.getMainLooper()) }
        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            handler.postDelayed(runnable, delayMs)
        }

        override fun remove(runnable: Runnable) {
            handler.removeCallbacks(runnable)
        }
    }

    private var pending: List<CarPlayNativeTouch.Point>? = null
    private var scheduled = false
    private val flush = Runnable {
        scheduled = false
        val points = pending ?: return@Runnable
        pending = null
        send(points)
    }

    /** [urgent] 为 true 时立即发送（按下、抬起、取消）；普通 MOVE 合帧发送，只保留最新位置。 */
    fun submit(points: List<CarPlayNativeTouch.Point>, urgent: Boolean) {
        if (urgent) {
            pending = null
            if (scheduled) {
                scheduler.remove(flush)
                scheduled = false
            }
            send(points)
            return
        }
        pending = points
        if (!scheduled) {
            scheduled = true
            scheduler.postDelayed(flush, intervalMs)
        }
    }

    /** 结束会话或剩余移动事件不再有意义时调用，丢弃尚未发出的移动。 */
    fun reset() {
        pending = null
        if (scheduled) {
            scheduler.remove(flush)
            scheduled = false
        }
    }

    companion object {
        /** 约一帧（24 帧/秒）的间隔：比这更密的移动点车机端也来不及显示。 */
        const val DEFAULT_INTERVAL_MS = 24L
    }
}

package com.andrerinas.openheadunit.connection.carplaynative

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.main.ExitActionPolicy
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.connection.CarPlayScreenActivity
import com.andrerinas.openheadunit.connection.carplaynative.airplay.CarPlayHidInput
import com.andrerinas.openheadunit.contract.KeyIntent
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.IntentFilters
import com.andrerinas.openheadunit.utils.Settings
import kotlinx.coroutines.launch

/** Shows a native CarPlay session full screen. It follows the native session and holds no session state. */
class CarPlayNativeActivity : CarPlayScreenActivity() {

    private val wiredManager: CarPlayNativeManager? get() = AapService.instance?.carPlayNativeManagerIfMade
    private val wirelessManager: com.andrerinas.openheadunit.connection.carplaynative.wireless.CarPlayWirelessManager?
        get() = AapService.instance?.carPlayWirelessManagerIfMade
    private var usingWireless = false
    private val touch = CarPlayNativeTouch()
    /** 车机版魔改：滑动中的 MOVE 合帧发送（按下/抬起立即发），减轻老车机点击迟滞。 */
    private val touchCoalescer: CarPlayTouchCoalescer by lazy {
        CarPlayTouchCoalescer(send = { points -> sendTouchPoints(points) })
    }
    private var loadingOverlay: android.view.View? = null
    private var isKeyEventReceiverRegistered = false

    /**
     * 车机版魔改：CarPlay 界面只允许右上角 X 关闭。其他路径若把界面 finish 掉（既不是 X，
     * 也不是手机会话自然结束/加载页取消），在 onDestroy 里按异常退出写 ERROR 日志。
     */
    private var normalExitReason: String? = null

    private fun finishNormally(reason: String) {
        if (normalExitReason == null) normalExitReason = reason
        AppLog.i("CarPlayNativeActivity: exit screen normally ($reason)")
        finish()
    }

    private fun closeByUser() {
        AppLog.i("CarPlayNativeActivity: close X tapped -> user exit")
        if (usingWireless) {
            wirelessManager?.stopSession(CarPlayNativeManager.USER_EXIT)
        } else {
            wiredManager?.stop(CarPlayNativeManager.USER_EXIT)
        }
        finishNormally("close X tapped")
    }

    override fun finishByHost(reason: String) {
        finishNormally(reason)
    }

    private val keyEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val event = IntentCompat.getParcelableExtra(intent, KeyIntent.extraEvent, KeyEvent::class.java) ?: return
            if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) {
                AppLog.i("CarPlayNativeActivity: broadcast key=${event.keyCode} action=${event.action}")
                dispatchCarPlayKey(event.keyCode, event.action == KeyEvent.ACTION_DOWN)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUpScreen()
        loadingOverlay = findViewById(R.id.carplay_loading_overlay)
        findViewById<android.view.View>(R.id.carplay_loading_cancel)?.setOnClickListener {
            if (usingWireless) {
                wirelessManager?.stopSession(CarPlayNativeManager.USER_EXIT)
            } else {
                wiredManager?.stop(CarPlayNativeManager.USER_EXIT)
            }
            finishNormally("loading cancelled by user")
        }
        // 右上角 X 是唯一退出按钮；原先的左边缘返回按钮会误触退出，已从布局移除。
        setCloseButtonListener { closeByUser() }
        val wired = wiredManager
        val wireless = wirelessManager
        usingWireless = wired?.isLive != true && wireless?.isLive == true
        // Read before the live check, so an end between the two still moves the counter past this value.
        val startEnds = if (usingWireless) wireless?.ends?.value ?: 0 else wired?.ends?.value ?: 0
        val startUiRequests = if (usingWireless) wireless?.hostUiRequests?.value ?: 0 else wired?.hostUiRequests?.value ?: 0
        val live = if (usingWireless) wireless?.isLive == true else wired?.isLive == true
        if (!live) {
            AppLog.i("CarPlayNativeActivity: no live native session, closing")
            finishNormally("no live session")
            return
        }
        val initialSize = if (usingWireless) wireless?.videoSize?.value else wired?.videoSize?.value
        loadingOverlay?.visibility = if (initialSize == null) android.view.View.VISIBLE else android.view.View.GONE

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // 车机版魔改：返回键/边缘返回都不再退出 CarPlay，只允许右上角 X 关闭。
                // 若其他路径仍把界面退掉，onDestroy 会按异常退出记录 ERROR。
                AppLog.w("CarPlayNativeActivity: back key ignored (exit only via close X)")
            }
        })
        setTouchListener { onTouch(it) }
        attachSurface()

        if (usingWireless && wireless != null) {
            lifecycleScope.launch {
                wireless.phase.collect { if (CarPlayNativeScreenPolicy.finish(it, wireless.isLive)) finishNormally("session phase ended") }
            }
            lifecycleScope.launch {
                wireless.ends.collect { if (CarPlayNativeScreenPolicy.finishOnEnds(startEnds, it)) finishNormally("session ended by phone") }
            }
            lifecycleScope.launch {
                wireless.hostUiRequests.collect { if (it > startUiRequests) handleOemReturn() }
            }
            lifecycleScope.launch {
                wireless.videoSize.collect { size ->
                    if (size != null) {
                        fitView(size.first, size.second)
                        hideLoadingOverlay()
                    }
                }
            }
        } else if (wired != null) {
            lifecycleScope.launch {
                wired.phase.collect { if (CarPlayNativeScreenPolicy.finish(it, wired.isLive)) finishNormally("session phase ended") }
            }
            lifecycleScope.launch {
                wired.ends.collect { if (CarPlayNativeScreenPolicy.finishOnEnds(startEnds, it)) finishNormally("session ended by phone") }
            }
            lifecycleScope.launch {
                wired.hostUiRequests.collect { if (it > startUiRequests) handleOemReturn() }
            }
            lifecycleScope.launch {
                wired.videoSize.collect { size ->
                    if (size != null) {
                        fitView(size.first, size.second)
                        hideLoadingOverlay()
                    }
                }
            }
        }
    }

    private data class ExitOption(val titleResId: Int, val iconResId: Int, val iconColor: Int)

    override fun endSession() {
        if (usingWireless) {
            wirelessManager?.stopSession(CarPlayNativeManager.USER_EXIT)
        } else {
            wiredManager?.stop(CarPlayNativeManager.USER_EXIT)
        }
    }

    override fun currentVideoSize(): Pair<Int, Int>? =
        if (usingWireless) wirelessManager?.videoSize?.value else wiredManager?.videoSize?.value

    override fun onSurfaceReady(width: Int, height: Int) {
        if (usingWireless) wirelessManager?.onSurfaceReady(width, height) else wiredManager?.onSurfaceReady(width, height)
    }

    private fun showExitDialog() {
        val exitScale = settings.uiScaleExitDialogPercent / 100f
        val dialogContext = if (exitScale != 1f && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.JELLY_BEAN_MR1) {
            androidx.appcompat.view.ContextThemeWrapper(this, theme).apply {
                val configuration = android.content.res.Configuration(this@CarPlayNativeActivity.resources.configuration)
                configuration.densityDpi = (this@CarPlayNativeActivity.resources.displayMetrics.densityDpi * exitScale).toInt()
                applyOverrideConfiguration(configuration)
            }
        } else {
            this
        }
        val builder = com.google.android.material.dialog.MaterialAlertDialogBuilder(dialogContext, R.style.DarkAlertDialog)
        val dialogInflater = android.view.LayoutInflater.from(builder.context)
        val options = buildList {
            add(ExitOption(R.string.exit_dialog_stop, R.drawable.ic_stop, android.graphics.Color.RED))
            if (usingWireless && settings.showsWifi()) {
                add(ExitOption(R.string.switch_driver, R.drawable.ic_phone, android.graphics.Color.LTGRAY))
            }
            add(ExitOption(R.string.exit_dialog_background, R.drawable.ic_home, android.graphics.Color.LTGRAY))
        }
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount(): Int = options.size
            override fun getItem(position: Int): Any = options[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                val view = convertView ?: dialogInflater.inflate(R.layout.dialog_exit_item, parent, false)
                val option = options[position]
                view.findViewById<android.widget.TextView>(R.id.text).setText(option.titleResId)
                view.findViewById<android.widget.ImageView>(R.id.icon).apply {
                    setImageResource(option.iconResId)
                    setColorFilter(option.iconColor)
                }
                return view
            }
        }
        builder
            .setTitle(R.string.exit_dialog_title_carplay)
            .setAdapter(adapter) { _, which ->
                when (options[which].titleResId) {
                    R.string.exit_dialog_stop -> {
                        if (usingWireless) {
                            wirelessManager?.stopSession(CarPlayNativeManager.USER_EXIT)
                        } else {
                            wiredManager?.stop(CarPlayNativeManager.USER_EXIT)
                        }
                        if (ExitActionPolicy.dialogStop(settings.exitStopsEverything) == ExitActionPolicy.Action.STOP_SERVICE) {
                            ContextCompat.startForegroundService(this, Intent(this, AapService::class.java).apply {
                                action = AapService.ACTION_STOP_SERVICE
                            })
                        }
                        finishNormally("OEM exit dialog: stop")
                    }
                    R.string.switch_driver -> {
                        val switchIntent = Intent(this, AapService::class.java).apply {
                            action = AapService.ACTION_NATIVE_AA_SWITCH_DEVICE
                        }
                        androidx.core.content.ContextCompat.startForegroundService(this, switchIntent)
                        finishNormally("OEM exit dialog: switch driver")
                    }
                    R.string.exit_dialog_background -> {
                        // Leave the session running and return to the app home screen.
                        finishNormally("OEM exit dialog: background")
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun hideLoadingOverlay() {
        val overlay = loadingOverlay ?: return
        if (overlay.visibility != android.view.View.VISIBLE) return
        overlay.animate()
            .alpha(0f)
            .setDuration(200L)
            .withEndAction {
                overlay.visibility = android.view.View.GONE
                overlay.alpha = 1f
            }
            .start()
    }

    private fun onTouch(event: MotionEvent): Boolean {
        val size = if (usingWireless) wirelessManager?.videoSize?.value else wiredManager?.videoSize?.value
        if (size == null) return true
        val action = event.actionMasked
        val ending = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        val pressing = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN
        val lifting = if (action == MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
        val points = (0 until event.pointerCount).map { i ->
            val (x, y) = toContent(event.getX(i), event.getY(i))
            CarPlayNativeTouch.Point(event.getPointerId(i), x, y, down = !ending && i != lifting)
        }
        // 车机版魔改：按下/抬起/取消立即发送；滑动中的 MOVE 合帧发送，只保留最新位置。
        touchCoalescer.submit(points, urgent = ending || pressing)
        return true
    }

    /** Maps one (possibly coalesced) batch of touch points and hands it to the live session. */
    private fun sendTouchPoints(points: List<CarPlayNativeTouch.Point>) {
        val size = (if (usingWireless) wirelessManager?.videoSize?.value else wiredManager?.videoSize?.value) ?: return
        val (cw, ch) = contentSize()
        val contacts = touch.contacts(points, cw.toFloat(), ch.toFloat(), size.first, size.second, settings.videoFitMode)
        if (contacts.isNotEmpty()) {
            if (usingWireless) wirelessManager?.sendTouch(contacts) else wiredManager?.sendTouch(contacts)
        }
        if (points.none { it.down }) touch.reset()
    }

    override fun onDestroy() {
        if (isFinishing && normalExitReason == null) {
            AppLog.e("CarPlayNativeActivity: abnormal exit: screen finished without close X or session end (wireless=$usingWireless)")
        }
        touchCoalescer.reset()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) {
            if (handleLocalVolumeKey(event)) return true
            AppLog.i("CarPlayNativeActivity: key=${event.keyCode} action=${event.action}")
            if (dispatchCarPlayKey(event.keyCode, event.action == KeyEvent.ACTION_DOWN)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Volume keys are handled on the head unit and consumed: CarPlay has no volume command, and
     * letting them fall through to the default dispatch chain made the phone pause its music on
     * real units. Adjust the same stream the media sink plays on ([Settings.mediaAudioStream]).
     */
    private fun handleLocalVolumeKey(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN &&
            keyCode != KeyEvent.KEYCODE_VOLUME_MUTE
        ) return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val stream = settings.mediaAudioStream
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            KeyEvent.KEYCODE_VOLUME_DOWN -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            KeyEvent.KEYCODE_VOLUME_MUTE -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                audio.adjustStreamVolume(stream, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            } else {
                @Suppress("DEPRECATION")
                audio.setStreamMute(stream, audio.getStreamVolume(stream) > 0)
            }
        }
        AppLog.i(
            "CarPlayNativeActivity: local volume key=$keyCode stream=$stream " +
                "volume=${audio.getStreamVolume(stream)}/${audio.getStreamMaxVolume(stream)}",
        )
        return true
    }

    private fun dispatchCarPlayKey(keyCode: Int, isDown: Boolean): Boolean {
        val btLink = App.provide(this).commManager.btMediaLinkForKeys()
        val report = CarPlayHidInput.reportForKey(
            keyCode, isDown, settings.mediaKeyRouting, btLink, settings.keyBindings,
        ) ?: return false
        AppLog.i("CarPlayNativeActivity: HID key=$keyCode down=$isDown uid=${report.uid} data=${report.bytes.joinToString(",")}")
        return if (usingWireless) {
            wirelessManager?.sendHidReport(report.uid, report.bytes) == true
        } else {
            wiredManager?.sendHidReport(report.uid, report.bytes) == true
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isKeyEventReceiverRegistered) {
            ContextCompat.registerReceiver(this, keyEventReceiver, IntentFilters.keyEvent, ContextCompat.RECEIVER_EXPORTED)
            isKeyEventReceiverRegistered = true
        }
    }

    override fun onPause() {
        if (isKeyEventReceiverRegistered) {
            runCatching { unregisterReceiver(keyEventReceiver) }
            isKeyEventReceiverRegistered = false
        }
        super.onPause()
    }

    companion object {
        fun intent(context: Context): Intent =
            Intent(context, CarPlayNativeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

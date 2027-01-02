package com.andrerinas.openheadunit.main

import android.content.res.Configuration
import android.media.AudioManager
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.aap.protocol.AudioConfigs
import com.andrerinas.openheadunit.aap.protocol.Channel
import com.andrerinas.openheadunit.app.BaseActivity
import com.andrerinas.openheadunit.connection.carplaybox.AndroidBoxAudioFocus
import com.andrerinas.openheadunit.decoder.audio.AudioOutputPolicy
import com.andrerinas.openheadunit.decoder.audio.AudioOutputTester
import com.andrerinas.openheadunit.decoder.video.preflight.VideoPreflightNote
import com.andrerinas.openheadunit.decoder.video.preflight.VideoPreflightProgress
import com.andrerinas.openheadunit.decoder.video.preflight.VideoPreflightRunner
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.OnboardingDisplayPolicy
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.utils.SystemOptimizer
import com.andrerinas.openheadunit.utils.TsMainUiAudioChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 车机版魔改：音视频测试页。
 *
 * 音频：一键强制接管声音（MainUI 功放交还 work mode 0、解除静音、音量至少提到 60%、
 * 申请 AUDIOFOCUS_GAIN），然后用当前输出后端播放约 3 秒测试音，直接确认车机喇叭是否出声。
 * 视频：复用投屏使用的解码器与渲染视图，播放内置 H.264 720p/480p 测试片段并汇总每个后端的画面结果。
 */
class AvTestActivity : BaseActivity() {

    private lateinit var settings: Settings
    private lateinit var audioStatus: TextView
    private lateinit var videoStatus: TextView
    private lateinit var videoPreview: FrameLayout
    private lateinit var toneButton: Button
    private lateinit var videoButton: Button
    private val boxAudioFocus by lazy { AndroidBoxAudioFocus(applicationContext) }
    private var audioJob: Job? = null
    private var videoJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_av_test)
        settings = Settings(this)
        audioStatus = findViewById(R.id.av_audio_status)
        videoStatus = findViewById(R.id.av_video_status)
        videoPreview = findViewById(R.id.av_video_preview)
        toneButton = findViewById(R.id.av_audio_tone)
        videoButton = findViewById(R.id.av_video_run)
        findViewById<Button>(R.id.av_close).setOnClickListener { finish() }
        findViewById<Button>(R.id.av_audio_takeover).setOnClickListener { forceTakeOverAudio() }
        toneButton.setOnClickListener { forceTakeOverAndPlayTone() }
        videoButton.setOnClickListener { runVideoTest() }
        videoStatus.text = getString(R.string.av_test_video_idle)
        refreshAudioStatus()
    }

    override fun onPause() {
        super.onPause()
        audioJob?.cancel()
        audioJob = null
        toneButton.isEnabled = true
        videoJob?.cancel()
        videoJob = null
        videoPreview.removeAllViews()
        videoButton.isEnabled = true
        videoPartialReset()
    }

    private fun currentMediaStream(): Int = AudioConfigs.stream(Channel.ID_AUD, settings)

    private fun refreshAudioStatus() {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager
        val stream = currentMediaStream()
        val current = runCatching { am?.getStreamVolume(stream) }.getOrNull() ?: -1
        val max = runCatching { am?.getStreamMaxVolume(stream) }.getOrNull() ?: -1
        val muted = runCatching { am?.isStreamMute(stream) ?: false }.getOrDefault(false)
        val mainUi = TsMainUiAudioChannel.isPresent(this)
        val backend = if (AudioOutputPolicy.useAAudio(
                android.os.Build.VERSION.SDK_INT,
                settings.mediaAudioStream,
                settings.attachHwDspEqualizer,
                settings.useAAudioOutput,
            )
        ) "AAudio" else "AudioTrack"
        audioStatus.text = getString(
            R.string.av_test_audio_state,
            current,
            max,
            getString(if (muted) R.string.av_test_muted else R.string.av_test_unmuted),
            getString(if (mainUi) R.string.av_test_mainui_present else R.string.av_test_mainui_absent),
            backend,
        )
    }

    /** 立即执行与 CarPlay 会话开始时相同的强制接管，不依赖 CarPlay 是否连接。 */
    private fun forceTakeOverAudio(): Boolean {
        return try {
            val stream = currentMediaStream()
            boxAudioFocus.takeOver(stream)
            AppLog.i("AvTest: force audio takeover requested stream=$stream")
            refreshAudioStatus()
            val summary = audioStatus.text.toString()
            audioStatus.text = getString(R.string.av_test_takeover_done, summary)
            Toast.makeText(this, R.string.av_test_takeover_done_short, Toast.LENGTH_SHORT).show()
            true
        } catch (e: Exception) {
            AppLog.e("AvTest: force audio takeover failed", e)
            audioStatus.text = getString(R.string.av_test_takeover_failed, e.message ?: e.javaClass.simpleName)
            false
        }
    }

    private fun forceTakeOverAndPlayTone() {
        if (audioJob?.isActive == true) return
        forceTakeOverAudio()
        toneButton.isEnabled = false
        audioStatus.text = getString(R.string.av_test_audio_playing)
        audioJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { AudioOutputTester.play(settings, seconds = 3.0) }
                val backend = if (result.backend == AudioOutputTester.Backend.AAUDIO) "AAudio" else "AudioTrack"
                val extra = result.fallbackReason?.let { getString(R.string.av_test_tone_fallback, it) } ?: ""
                audioStatus.text = getString(R.string.av_test_tone_done, backend, result.underruns, extra)
                AppLog.i("AvTest: tone played backend=$backend underruns=${result.underruns} fallback=${result.fallbackReason}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("AvTest: tone playback failed", e)
                audioStatus.text = getString(R.string.av_test_tone_failed, e.message ?: e.javaClass.simpleName)
            } finally {
                toneButton.isEnabled = true
            }
        }
    }

    private fun videoPartialReset() {
        videoButton.isEnabled = true
        videoPreview.visibility = View.GONE
        videoPreview.removeAllViews()
    }

    private fun runVideoTest() {
        if (videoJob?.isActive == true) return
        videoJob?.cancel()
        videoButton.isEnabled = false
        videoPreview.visibility = View.VISIBLE
        videoPreview.removeAllViews()
        videoStatus.text = getString(R.string.av_test_video_preparing)
        val metrics = resources.displayMetrics
        val estimated = OnboardingDisplayPolicy.estimatePreset(
            metrics.widthPixels,
            metrics.heightPixels,
            metrics.xdpi,
            metrics.ydpi,
            metrics.densityDpi,
        )
        val preset = OnboardingDisplayPolicy.initialPreset(settings.displaySizePreset, estimated)
        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val runner = VideoPreflightRunner(
            context = this,
            settings = settings,
            sizePreset = preset,
            portrait = portrait,
            container = videoPreview,
            onProgress = { progress -> runOnUiThread { showVideoProgress(progress) } },
        )
        videoJob = lifecycleScope.launch {
            try {
                val run = runner.run()
                videoPreview.visibility = View.GONE
                videoPreview.removeAllViews()
                val passed = VideoPreflightNote.NOT_TESTED !in run.recommendation.notes
                val header = if (passed) {
                    getString(
                        R.string.av_test_video_summary_pass,
                        run.recommendation.codec.settingsValue,
                        run.recommendation.resolution.resName,
                        viewModeLabel(run.recommendation.viewMode),
                    )
                } else {
                    getString(R.string.av_test_video_summary_fail)
                }
                val details = run.backends.joinToString("\n") { backend ->
                    val clipText = backend.clips.joinToString("，") { clip ->
                        val outcome = if (clip.passed) getString(R.string.av_test_video_ok)
                        else getString(R.string.av_test_video_failure, clip.failure.name)
                        "${clip.clip.label} $outcome"
                    }
                    getString(R.string.av_test_video_row, viewModeLabel(backend.viewMode), clipText)
                }
                videoStatus.text = if (details.isEmpty()) header else "$header\n$details"
                AppLog.i("AvTest: video test done passed=$passed backends=${run.backends.size}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                videoPreview.visibility = View.GONE
                videoPreview.removeAllViews()
                videoStatus.text = getString(R.string.av_test_video_failed, e.message ?: e.javaClass.simpleName)
                AppLog.e("AvTest: video test failed", e)
            } finally {
                videoButton.isEnabled = true
            }
        }
    }

    private fun showVideoProgress(progress: VideoPreflightProgress) {
        videoStatus.text = getString(
            R.string.av_test_video_running,
            progress.clip.label,
            viewModeLabel(progress.backend),
        )
    }

    private fun viewModeLabel(mode: Settings.ViewMode): String = getString(
        when (mode) {
            Settings.ViewMode.SURFACE -> R.string.surface_view
            Settings.ViewMode.TEXTURE -> R.string.texture_view
            Settings.ViewMode.GLES -> R.string.gles_view
        }
    )
}

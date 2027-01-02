package com.andrerinas.openheadunit.connection.carplaynative.airplay

import com.andrerinas.openheadunit.utils.AppLog
import org.concentus.OpusDecoder

/**
 * Software Opus decoder for the CarPlay wireless audio streams (type 100/101 Opus payloads).
 * Android 4.4 has no MediaCodec Opus decoder, so Concentus (pure Java Opus port, BSD licence in
 * `org/concentus/LICENSE`) decodes each RTP payload to 48 kHz mono PCM16 little-endian for the sink.
 * Follows DiPlay's wireless offer, which includes Opus bits; the iPhone refuses a PCM-only wireless
 * audio offer and then opens no audio stream at all.
 */
internal class OpusPcmDecoder(
    private val sampleRate: Int = AirPlayAudioRouting.Format.OPUS_DECODE_RATE,
    private val channels: Int = AirPlayAudioRouting.Format.OPUS_DECODE_CHANNELS,
) {
    private val decoder: OpusDecoder? = try {
        OpusDecoder(sampleRate, channels)
    } catch (e: Throwable) {
        AppLog.e("CarPlayNative: software Opus decoder unavailable", e)
        null
    }
    private val pcm = ShortArray(MAX_SAMPLES_PER_CHANNEL * channels)
    private var failureLogged = false
    private var firstLogged = false

    /** Decodes one RTP Opus payload to PCM16 LE. Null when the decoder is unavailable or the packet is invalid. */
    fun decodeToPcm16Le(payload: ByteArray, length: Int): ByteArray? {
        val dec = decoder ?: return null
        // DiPlay drops packets shorter than 4 bytes (Opus DTX/keep-alive), which carry no playable audio.
        if (length < MIN_PACKET_BYTES) return null
        return try {
            val samples = dec.decode(payload, 0, length, pcm, 0, MAX_SAMPLES_PER_CHANNEL, false)
            if (samples <= 0) return null
            if (!firstLogged) {
                firstLogged = true
                AppLog.i("CarPlayNative: Opus software decode ${sampleRate}Hz/${channels}ch first packet ${length}B -> $samples samples")
            }
            val out = ByteArray(samples * channels * 2)
            var i = 0
            for (s in 0 until samples * channels) {
                val v = pcm[s].toInt()
                out[i++] = (v and 0xff).toByte()
                out[i++] = ((v shr 8) and 0xff).toByte()
            }
            out
        } catch (e: Throwable) {
            if (!failureLogged) {
                failureLogged = true
                AppLog.w("CarPlayNative: Opus packet decode failed (${e.javaClass.simpleName}: ${e.message}); dropped")
            }
            null
        }
    }

    private companion object {
        /** Opus packets are at most 120 ms: 5760 samples per channel at 48 kHz. */
        const val MAX_SAMPLES_PER_CHANNEL = 5760
        const val MIN_PACKET_BYTES = 4
    }
}

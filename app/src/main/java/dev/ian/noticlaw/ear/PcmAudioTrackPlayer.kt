package dev.ian.noticlaw.ear

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max

/**
 * Streams raw Float32 mono PCM directly to Android [AudioTrack] (`MODE_STREAM`) for
 * deterministic 300ms Bluetooth A2DP wake-up lead-in silence and <10ms headphone-unplug stop.
 */
class PcmAudioTrackPlayer {
    private val stateLock = Any()
    private val activeTrack = AtomicReference<AudioTrack?>(null)
    private val stopped = AtomicBoolean(false)
    @Volatile
    private var writeInFlight = false
    private var pendingReleaseTrack: AudioTrack? = null

    fun beginSession(
        sampleRate: Int,
        audioAttributes: AudioAttributes,
        leadInSilenceMillis: Int = BLUETOOTH_WAKE_PADDING_MILLIS
    ): Boolean {
        stopImmediate()
        stopped.set(false)

        val minBufBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        if (minBufBytes <= 0) {
            Timber.w("event=ear_audiotrack_invalid_buffer sampleRate=%d minBuf=%d", sampleRate, minBufBytes)
            return false
        }
        val targetBufBytes = max(minBufBytes * 2, sampleRate * Float.SIZE_BYTES / 4)
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(audioAttributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(targetBufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.onFailure {
            Timber.w(it, "event=ear_audiotrack_build_failed sampleRate=%d", sampleRate)
        }.getOrNull() ?: return false

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            Timber.w("event=ear_audiotrack_uninitialized")
            return false
        }

        activeTrack.set(track)
        return runCatching {
            track.play()
            if (leadInSilenceMillis > 0 && !stopped.get()) {
                val silenceSamples = (sampleRate.toLong() * leadInSilenceMillis / 1000L).toInt()
                if (silenceSamples > 0) {
                    writePcm(FloatArray(silenceSamples)) { !stopped.get() }
                }
            }
            !stopped.get()
        }.onFailure {
            Timber.w(it, "event=ear_audiotrack_play_failed")
            activeTrack.compareAndSet(track, null)
            releaseTrackSafely(track)
        }.getOrDefault(false)
    }

    /**
     * Writes [samples] in short slices (~40ms) so [stopImmediate] or [shouldContinue]
     * halts audio output within <10ms on headphone unplug or focus loss.
     */
    fun writePcm(
        samples: FloatArray,
        shouldContinue: () -> Boolean
    ): Boolean {
        val track = activeTrack.get() ?: return false
        if (samples.isEmpty()) return !stopped.get() && shouldContinue()

        val sliceSize = WRITE_SLICE_SAMPLES
        var offset = 0
        while (offset < samples.size) {
            if (stopped.get() || !shouldContinue()) {
                stopImmediate()
                return false
            }
            val count = minOf(sliceSize, samples.size - offset)
            val written = writeSliceGuarded(track, samples, offset, count)
            if (written < 0) {
                Timber.w("event=ear_audiotrack_write_error code=%d", written)
                stopImmediate()
                return false
            }
            offset += count
        }
        return !stopped.get() && shouldContinue()
    }

    private fun writeSliceGuarded(
        track: AudioTrack,
        samples: FloatArray,
        offset: Int,
        count: Int
    ): Int {
        synchronized(stateLock) {
            if (stopped.get() || activeTrack.get() !== track) {
                return AudioTrack.ERROR_INVALID_OPERATION
            }
            writeInFlight = true
        }
        return try {
            runCatching {
                track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
            }.getOrElse { failure ->
                Timber.w(failure, "event=ear_audiotrack_write_failed")
                AudioTrack.ERROR
            }
        } finally {
            val toRelease = synchronized(stateLock) {
                writeInFlight = false
                val pending = pendingReleaseTrack
                if (pending === track) {
                    pendingReleaseTrack = null
                    pending
                } else {
                    null
                }
            }
            if (toRelease != null) {
                runCatching { toRelease.release() }
            }
        }
    }

    fun finishSession() {
        val track = activeTrack.getAndSet(null) ?: return
        runCatching {
            if (!stopped.get() && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                // Allow the final streamed PCM frames to finish draining out to the DAC.
                track.stop()
            }
        }
        releaseTrackSafely(track)
    }

    /**
     * Immediately halts AudioTrack output (<10ms) and flushes queued PCM buffers.
     * Safe to invoke from any thread (AudioDeviceCallback, BroadcastReceiver, AudioFocusListener).
     * Defers native [AudioTrack.release] if a blocking write is concurrently unwinding.
     */
    fun stopImmediate() {
        stopped.set(true)
        val track = activeTrack.getAndSet(null) ?: return
        haltTrackOutput(track)
        releaseTrackSafely(track)
    }

    private fun haltTrackOutput(track: AudioTrack) {
        runCatching {
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                track.pause()
                track.flush()
                track.stop()
            }
        }
    }

    private fun releaseTrackSafely(track: AudioTrack) {
        val releaseNow = synchronized(stateLock) {
            if (writeInFlight) {
                pendingReleaseTrack = track
                false
            } else {
                true
            }
        }
        if (releaseNow) {
            runCatching { track.release() }
        }
    }

    companion object {
        const val BLUETOOTH_WAKE_PADDING_MILLIS = 300
        private const val WRITE_SLICE_SAMPLES = 960 // ~40ms at 24kHz
    }
}

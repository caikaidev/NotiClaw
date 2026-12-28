package dev.ian.noticlaw.ear

import android.content.ComponentName
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import dev.ian.noticlaw.domain.ear.AudioEnvironmentStatus
import dev.ian.noticlaw.service.NotiGatewayService
import timber.log.Timber

/**
 * Abstraction for reading current call, navigation, and media playback state.
 * Implementations must fail closed by returning [AudioEnvironmentStatus.UNVERIFIABLE]
 * when playback status cannot be reliably determined.
 */
interface AudioEnvironmentSource {
    fun currentStatus(isSelfSpeaking: Boolean): AudioEnvironmentStatus
}

class AndroidAudioEnvironmentSource(context: Context) : AudioEnvironmentSource {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val mediaSessionManager = appContext.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(appContext, NotiGatewayService::class.java)

    override fun currentStatus(isSelfSpeaking: Boolean): AudioEnvironmentStatus {
        val manager = audioManager ?: return AudioEnvironmentStatus.UNVERIFIABLE

        // 1. Phone call / VoIP / ringtone check.
        val mode = runCatching { manager.mode }.getOrElse {
            Timber.w(it, "event=ear_env_mode_failed")
            return AudioEnvironmentStatus.UNVERIFIABLE
        }
        if (isCallOrRingtoneMode(mode)) {
            return AudioEnvironmentStatus.ACTIVE_CALL
        }

        // 2. Active audio playback configurations (API 26+): detects navigation, calls, and media/video.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val configs = runCatching { manager.activePlaybackConfigurations }.getOrElse {
                Timber.w(it, "event=ear_env_playback_configs_failed")
                return AudioEnvironmentStatus.UNVERIFIABLE
            }
            for (config in configs) {
                val attrs = config.audioAttributes ?: continue
                when (attrs.usage) {
                    AudioAttributes.USAGE_VOICE_COMMUNICATION,
                    AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
                    AudioAttributes.USAGE_NOTIFICATION_RINGTONE ->
                        return AudioEnvironmentStatus.ACTIVE_CALL

                    AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE ->
                        return AudioEnvironmentStatus.ACTIVE_NAVIGATION

                    AudioAttributes.USAGE_MEDIA,
                    AudioAttributes.USAGE_GAME,
                    AudioAttributes.USAGE_ALARM ->
                        return AudioEnvironmentStatus.ACTIVE_MEDIA

                    AudioAttributes.USAGE_ASSISTANT -> {
                        if (!isSelfSpeaking) {
                            return AudioEnvironmentStatus.ACTIVE_MEDIA
                        }
                    }

                    else -> {
                        val contentType = attrs.contentType
                        if (
                            !isSelfSpeaking && (
                                contentType == AudioAttributes.CONTENT_TYPE_MUSIC ||
                                    contentType == AudioAttributes.CONTENT_TYPE_MOVIE ||
                                    contentType == AudioAttributes.CONTENT_TYPE_SPEECH
                                )
                        ) {
                            return AudioEnvironmentStatus.ACTIVE_MEDIA
                        }
                    }
                }
            }
        }

        // 3. Classic AudioManager.isMusicActive signal (catches players without active MediaSession).
        val musicActive = runCatching { manager.isMusicActive }.getOrElse {
            Timber.w(it, "event=ear_env_music_active_failed")
            return AudioEnvironmentStatus.UNVERIFIABLE
        }
        if (musicActive && !isSelfSpeaking) {
            return AudioEnvironmentStatus.ACTIVE_MEDIA
        }

        // 4. Active MediaSession playback state check via NotiClaw's NotificationListenerService.
        // Fail closed if we cannot inspect active media sessions (e.g. listener permission missing).
        val sessionManager = mediaSessionManager ?: return AudioEnvironmentStatus.UNVERIFIABLE
        val controllers = runCatching {
            sessionManager.getActiveSessions(listenerComponent)
        }.getOrElse { failure ->
            Timber.d(failure, "event=ear_env_media_sessions_unverifiable")
            return AudioEnvironmentStatus.UNVERIFIABLE
        }
        for (controller in controllers) {
            if (controller.packageName == appContext.packageName) continue
            val state = controller.playbackState?.state ?: continue
            if (state in ACTIVE_SESSION_STATES) {
                return AudioEnvironmentStatus.ACTIVE_MEDIA
            }
        }

        return AudioEnvironmentStatus.IDLE
    }

    private fun isCallOrRingtoneMode(mode: Int): Boolean {
        if (
            mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
        ) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mode == AudioManager.MODE_CALL_SCREENING) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && mode == AudioManager.MODE_COMMUNICATION_REDIRECT) {
            return true
        }
        return false
    }

    private companion object {
        val ACTIVE_SESSION_STATES = setOf(
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_REWINDING,
            PlaybackState.STATE_CONNECTING
        )
    }
}

class AudioEnvironmentGuard(
    private val source: AudioEnvironmentSource
) {
    fun check(isSelfSpeaking: Boolean = false): AudioEnvironmentStatus =
        source.currentStatus(isSelfSpeaking)
}

package com.nhs.callcapture.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.PowerManager
import com.nhs.callcapture.SavedRecording
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlaybackState(
    val recordingId: String? = null,
    val title: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val error: String? = null
)

/**
 * Shared singleton audio playback controller backed by MediaPlayer + PlaybackService
 * so playback continues seamlessly with the screen off.
 */
object AudioPlayerController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null

    fun togglePlay(context: Context, recording: SavedRecording) {
        val current = _state.value
        if (current.recordingId == recording.id && mediaPlayer != null) {
            val mp = mediaPlayer ?: return
            if (mp.isPlaying) {
                mp.pause()
                _state.value = current.copy(isPlaying = false, positionMs = mp.currentPosition.toLong())
                PlaybackService.updateNotification(context, recording.callerName.ifBlank { recording.appLabel }, false)
            } else {
                mp.start()
                _state.value = current.copy(isPlaying = true)
                PlaybackService.startOrUpdate(context, recording.callerName.ifBlank { recording.appLabel }, true)
                startProgressLoop()
            }
            return
        }

        startNew(context, recording)
    }

    private fun startNew(context: Context, recording: SavedRecording) {
        releasePlayerOnly()
        val appCtx = context.applicationContext
        val title = recording.callerName.ifBlank { recording.appLabel }

        runCatching {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setWakeMode(appCtx, PowerManager.PARTIAL_WAKE_LOCK)
                setDataSource(appCtx, Uri.parse(recording.contentUri))
                setOnCompletionListener {
                    _state.value = _state.value.copy(isPlaying = false, positionMs = 0L)
                    progressJob?.cancel()
                    PlaybackService.stop(appCtx)
                }
                setOnErrorListener { _, what, extra ->
                    _state.value = _state.value.copy(
                        isPlaying = false,
                        error = "Playback error ($what/$extra)"
                    )
                    releasePlayerOnly()
                    PlaybackService.stop(appCtx)
                    true
                }
                prepare()
                start()
            }
            mediaPlayer = mp
            _state.value = PlaybackState(
                recordingId = recording.id,
                title = title,
                isPlaying = true,
                positionMs = 0L,
                durationMs = mp.duration.toLong().coerceAtLeast(recording.durationMs),
                error = null
            )
            PlaybackService.startOrUpdate(appCtx, title, true)
            startProgressLoop()
        }.onFailure { err ->
            _state.value = PlaybackState(
                recordingId = recording.id,
                title = title,
                isPlaying = false,
                error = err.message ?: "Unable to play recording"
            )
            releasePlayerOnly()
        }
    }

    fun toggleCurrentPauseResume(context: Context) {
        val mp = mediaPlayer ?: return
        val current = _state.value
        if (mp.isPlaying) {
            mp.pause()
            _state.value = current.copy(isPlaying = false, positionMs = mp.currentPosition.toLong())
            PlaybackService.updateNotification(context, current.title, false)
        } else {
            mp.start()
            _state.value = current.copy(isPlaying = true)
            PlaybackService.startOrUpdate(context, current.title, true)
            startProgressLoop()
        }
    }

    fun seekTo(positionMs: Long) {
        val mp = mediaPlayer ?: return
        val clamped = positionMs.coerceIn(0L, _state.value.durationMs.coerceAtLeast(0L))
        runCatching {
            mp.seekTo(clamped.toInt())
            _state.value = _state.value.copy(positionMs = clamped)
        }
    }

    fun stop(context: Context) {
        releasePlayerOnly()
        _state.value = PlaybackState()
        PlaybackService.stop(context.applicationContext)
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                val mp = mediaPlayer
                if (mp != null && mp.isPlaying) {
                    _state.value = _state.value.copy(
                        isPlaying = true,
                        positionMs = mp.currentPosition.toLong(),
                        durationMs = mp.duration.toLong().coerceAtLeast(_state.value.durationMs)
                    )
                } else {
                    break
                }
                delay(250L)
            }
        }
    }

    private fun releasePlayerOnly() {
        progressJob?.cancel()
        progressJob = null
        mediaPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        mediaPlayer = null
    }
}

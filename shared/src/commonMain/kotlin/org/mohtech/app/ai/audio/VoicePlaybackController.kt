package org.mohtech.app.ai.audio

/**
 * VoicePlaybackController:
 * Manages temporary session voice audio caching (16kHz Mono 16-bit PCM) and
 * on-device playback for ExpenseReviewSheet verification.
 *
 * Security & Privacy Contract:
 * - Temporary audio files are strictly ephemeral and MUST be deleted on confirm, dismiss, or ViewModel clear.
 * - Stale temp files from crashed sessions MUST be cleaned up on startup.
 */
interface VoicePlaybackController {
    val isPlaying: Boolean
    val hasSessionAudio: Boolean

    fun cacheSessionAudio(pcm16kMono: ShortArray)
    fun togglePlayPause(
        onPlaybackStateChanged: (Boolean) -> Unit = {},
        onPlaybackCompleted: () -> Unit = {}
    )
    fun stop()
    fun clearSessionAudio()
    fun cleanupStaleTempFiles()
    fun release()
}

expect fun createVoicePlaybackController(context: Any? = null): VoicePlaybackController


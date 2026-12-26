package org.mohtech.app.ai.audio

/**
 * Desktop JVM stub for VoicePlaybackController.
 */
class JvmVoicePlaybackController : VoicePlaybackController {
    override val isPlaying: Boolean = false
    override val hasSessionAudio: Boolean = false

    override fun cacheSessionAudio(pcm16kMono: ShortArray) {}
    override fun togglePlayPause(
        onPlaybackStateChanged: (Boolean) -> Unit,
        onPlaybackCompleted: () -> Unit
    ) {
        onPlaybackStateChanged(false)
    }

    override fun stop() {}
    override fun clearSessionAudio() {}
    override fun cleanupStaleTempFiles() {}
    override fun release() {}
}

actual fun createVoicePlaybackController(context: Any?): VoicePlaybackController =
    JvmVoicePlaybackController()


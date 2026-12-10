package app.amethyst.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/**
 * Holds audio focus while Amber listens, so music, podcasts and videos pause instead of
 * playing into the microphone - and releases it as soon as listening ends (the stop tap, a
 * silence stop, a cancel), which is what tells a player that honored the loss to resume where
 * it was. Transcription and cleanup need no microphone, so they do not hold the focus.
 *
 * [AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE] is the request Android documents for
 * speech recognition: nothing else should play during it. It is always given back at the end
 * of the run, also on a cancel or a failure. A player that ignores audio focus keeps playing;
 * this class never sends a play key, so a pause the user made themselves is not undone.
 */
class DictationAudioFocus(context: Context) {

    private val manager = context.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null

    /** Whether this instance currently holds focus. */
    val held: Boolean get() = request != null

    /**
     * Asks for focus, once. False when the system refused or there is no audio service; a
     * dictation goes on either way, only without the pause.
     */
    fun request(): Boolean {
        if (request != null) return true
        val manager = manager ?: return false
        val attributes = AudioAttributes.Builder()
            // Amber itself plays nothing; the attributes describe why the others must stop.
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attributes)
            .build()
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        this.request = request
        return true
    }

    /** Gives the focus back, if it is still held; safe to call more than once. */
    fun release() {
        val request = request ?: return
        this.request = null
        manager?.abandonAudioFocusRequest(request)
    }
}

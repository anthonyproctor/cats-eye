package me.proctor.shieldplayer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent

/**
 * Voice search through the system speech recognizer (RecognizerIntent). The recognizer app does the recording,
 * so Cats Eye needs no microphone permission. Some devices (often Fire TV) have no handler: then the mic is hidden.
 */
object Voice {
    fun intent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
        .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a channel, movie or show")
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)

    fun available(ctx: Context): Boolean = ctx.packageManager.queryIntentActivities(intent(), 0).isNotEmpty()

    fun result(code: Int, data: Intent?): String? =
        if (code != Activity.RESULT_OK) null else data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
}

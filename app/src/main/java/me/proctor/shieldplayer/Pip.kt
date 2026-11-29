package me.proctor.shieldplayer

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Picture-in-picture for live TV (1.12). */
object Pip {
    /** True while the app is a small window over something else. Overlays hide. */
    var inPip by mutableStateOf(false)

    /** Set by the live player while it can go into a small window (playing, no error). */
    @Volatile var liveAspect: Pair<Int, Int>? = null

    fun supported(ctx: Context) = Build.VERSION.SDK_INT >= 26 && ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    /** Android takes aspect ratios between 1:2.39 and 2.39:1. */
    fun aspect(w: Int, h: Int): Rational {
        if (w <= 0 || h <= 0) return Rational(16, 9)
        val r = w.toDouble() / h
        return when { r > 2.39 -> Rational(239, 100); r < 1 / 2.39 -> Rational(100, 239); else -> Rational(w, h) }
    }

    fun enter(activity: Activity, w: Int, h: Int): Boolean {
        if (!supported(activity) || Build.VERSION.SDK_INT < 26) return false
        return runCatching { activity.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(aspect(w, h)).build()) }.getOrDefault(false)
    }
}

/** A nudge for screens that hold their own focus: an overlay from outside (a reminder) just closed. */
object FocusNudge {
    var n by mutableIntStateOf(0)
    fun bump() { n++ }
}

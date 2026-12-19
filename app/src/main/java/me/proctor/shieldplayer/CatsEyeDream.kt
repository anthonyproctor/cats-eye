package me.proctor.shieldplayer

import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * Cats Eye screen saver: large artwork already on this TV (the image cache: backdrops from your library and
 * TMDB), drifting slowly, with the time. No network, nothing played, no provider contact.
 * Choose it in the TV's screen saver settings where the system allows a third-party screen saver.
 */
class CatsEyeDream : DreamService() {
    // 1.37 (review N5): in a preview process the screen saver reads the preview's own art cache, never the real one.
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(if (me.proctor.shieldplayer.preview.Preview.active) me.proctor.shieldplayer.preview.PreviewContext(newBase, newBase.applicationContext) else newBase)
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var image: ImageView
    private lateinit var clock: TextView
    private var files: List<File> = emptyList()
    private var i = 0

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false; isFullscreen = true
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        clock = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 34f; setShadowLayer(12f, 0f, 2f, Color.BLACK)
            setPadding(64, 0, 64, 48)
        }
        root.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(clock, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))
        setContentView(root)
    }

    /** Decoding happens here, never on the main thread. */
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var stopped = false
    private var shown: android.graphics.Bitmap? = null

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        stopped = false
        worker.execute { val list = artwork(); main.post { files = list; next() } }
    }

    override fun onDreamingStopped() { stopped = true; main.removeCallbacksAndMessages(null); super.onDreamingStopped() }

    override fun onDetachedFromWindow() { worker.shutdownNow(); image.setImageDrawable(null); shown?.recycle(); shown = null; super.onDetachedFromWindow() }

    /** Wide images only (backdrops), newest first. Reads only the headers. */
    private fun artwork(): List<File> {
        val dir = File(cacheDir, "img")
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        return dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }.take(400).filter { f ->
            BitmapFactory.decodeFile(f.path, o); o.outWidth >= 900 && o.outWidth > o.outHeight * 1.4
        }.take(60).shuffled()
    }

    /** Decoded no larger than the screen needs (sampled to the display width, RGB_565). */
    private fun decode(f: File): android.graphics.Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) return null
        val screen = resources.displayMetrics.widthPixels.coerceIn(960, 1920)
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
            inSampleSize = Images.sampleFor(o.outWidth, o.outHeight, screen); inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        })
    }

    private fun next() {
        if (stopped) return
        clock.text = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
        val f = files.getOrNull(i++ % files.size.coerceAtLeast(1))
        if (f != null) worker.execute {
            val bmp = runCatching { decode(f) }.getOrNull() ?: return@execute
            main.post {
                if (stopped) { bmp.recycle(); return@post }
                val old = shown
                image.setImageBitmap(bmp); shown = bmp
                old?.takeIf { it !== bmp }?.recycle()
                image.alpha = 0f; image.scaleX = 1.02f; image.scaleY = 1.02f; image.translationX = 0f
                image.animate().alpha(1f).setDuration(1500).start()
                image.animate().scaleX(1.12f).scaleY(1.12f).translationX(-40f).setDuration(18_000).start()
            }
        }
        main.postDelayed({ next() }, 18_000)
    }
}

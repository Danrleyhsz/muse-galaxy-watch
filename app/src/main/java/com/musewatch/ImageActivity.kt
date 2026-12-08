package com.musewatch

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.ImageView

/** A picture from Muse (display.show_image), full screen until its time is up or a tap. */
class ImageActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val close = Runnable { finish() }
    private lateinit var image: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true) // Muse may send it with the screen off
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        image = ImageView(this).apply {
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnClickListener { finish() }
        }
        setContentView(image)
        show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show()
    }

    private fun show() {
        val (bitmap, ms) = synchronized(Companion) { pending } ?: return finish()
        image.setImageBitmap(bitmap)
        handler.removeCallbacks(close)
        if (ms > 0) handler.postDelayed(close, ms.toLong())
    }

    override fun onDestroy() {
        handler.removeCallbacks(close)
        super.onDestroy()
    }

    companion object {
        private var pending: Pair<Bitmap, Int>? = null

        /** Decodes [data] (scaled down to about the screen) and opens it; "WxH" of the image, or "" if it isn't one. */
        fun open(context: Context, data: ByteArray, ms: Int): String {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return ""
            val screen = context.resources.displayMetrics.let { maxOf(it.widthPixels, it.heightPixels) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= screen) sample *= 2
            val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size,
                BitmapFactory.Options().apply { inSampleSize = sample }) ?: return ""
            synchronized(Companion) { pending = bitmap to ms }
            context.startActivity(Intent(context, ImageActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            return "${bounds.outWidth}x${bounds.outHeight}"
        }
    }
}

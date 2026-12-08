package com.musewatch

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Where Muse is in a request; drives the buttons, the avatar clip and the "Ouvindo…" bubble. */
enum class Mode { IDLE, LISTENING, THINKING, SPEAKING, PAIRING }

/** Sizes measured on the 480 px round screen, scaled to the screen in use. */
class Px(private val screen: Int) {
    operator fun invoke(v: Int) = v * screen / 480
    fun f(v: Float) = v * screen / 480f
}

// Colours measured on the screenshots of Meta's own watch app.
const val BLUE = 0xFF0074E8.toInt()
const val GREY_BUBBLE = 0xFF1F1F1F.toInt()
const val GREY_TEXT = 0xFF919499.toInt()
const val BUTTON = 0xAA1F1F1F.toInt() // translucent: the avatar shows through
const val LISTENING_TEXT = 0xB3FFFFFF.toInt()

enum class Icon { CHAT, MIC, KEYBOARD, CLOSE, SEND, DOWN }

/** A round translucent button with a white outline icon. */
class RoundButton(context: Context, icon: Icon, private val px: Px) : View(context) {
    var icon = icon
        set(value) { if (field != value) { field = value; invalidate() } }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BUTTON }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }

    init {
        isClickable = true
        isFocusable = false
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy)
        c.drawCircle(cx, cy, r, fill)
        line.strokeWidth = px.f(3f)
        val u = r / 34f // icons are drawn on a 68 px button, like the original
        when (icon) {
            Icon.MIC -> {
                c.drawRoundRect(RectF(cx - 6 * u, cy - 16 * u, cx + 6 * u, cy + 3 * u), 6 * u, 6 * u, line)
                c.drawArc(RectF(cx - 11 * u, cy - 9 * u, cx + 11 * u, cy + 9 * u), 0f, 180f, false, line)
                c.drawLine(cx, cy + 9 * u, cx, cy + 15 * u, line)
            }
            Icon.CHAT -> {
                // A round speech bubble with its tail at the bottom left.
                val p = Path()
                p.addArc(RectF(cx - 13 * u, cy - 12 * u, cx + 13 * u, cy + 12 * u), 120f, 330f)
                p.lineTo(cx - 13 * u, cy + 13 * u)
                p.close()
                c.drawPath(p, line)
            }
            Icon.KEYBOARD -> {
                c.drawRoundRect(RectF(cx - 15 * u, cy - 11 * u, cx + 15 * u, cy + 11 * u), 3 * u, 3 * u, line)
                for (row in 0..1) for (col in 0..4) {
                    c.drawCircle(cx + (col - 2) * 5.5f * u, cy - 5 * u + row * 5 * u, 1.4f * u, dot)
                }
                c.drawLine(cx - 7 * u, cy + 6 * u, cx + 7 * u, cy + 6 * u, line)
            }
            Icon.CLOSE -> {
                c.drawLine(cx - 9 * u, cy - 9 * u, cx + 9 * u, cy + 9 * u, line)
                c.drawLine(cx + 9 * u, cy - 9 * u, cx - 9 * u, cy + 9 * u, line)
            }
            Icon.SEND, Icon.DOWN -> {
                val s = if (icon == Icon.SEND) 1 else -1
                c.drawLine(cx, cy - 12 * u * s, cx, cy + 12 * u * s, line)
                c.drawLine(cx, cy - 12 * u * s, cx - 9 * u, cy - 3 * u * s, line)
                c.drawLine(cx, cy - 12 * u * s, cx + 9 * u, cy - 3 * u * s, line)
            }
        }
    }
}

/** One row of the conversation, as Meta's app draws it. */
object Bubbles {
    enum class Kind { ME, MUSE, ACTION, LISTENING }

    fun make(context: Context, kind: Kind, text: String, px: Px): TextView {
        val view = TextView(context).apply {
            this.text = text
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px.f(29f))
            setLineSpacing(px.f(7f), 1f)
            setTextColor(when (kind) {
                Kind.ACTION -> GREY_TEXT
                Kind.LISTENING -> LISTENING_TEXT
                else -> 0xFFFFFFFF.toInt()
            })
            if (kind != Kind.ACTION) {
                setPadding(px(22), px(9), px(22), px(11))
                background = GradientDrawable().apply {
                    cornerRadius = px.f(30f)
                    setColor(if (kind == Kind.MUSE) GREY_BUBBLE else BLUE)
                }
                maxWidth = px(375)
            }
        }
        return view.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = if (kind == Kind.ME || kind == Kind.LISTENING) Gravity.END else Gravity.START
                topMargin = px(if (kind == Kind.ACTION) 14 else 18)
                if (kind == Kind.ACTION) leftMargin = px(56)
            }
        }
    }
}

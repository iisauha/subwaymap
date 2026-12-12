package com.isaiah.kewtransit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.LruCache
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Draws the whole board on a fixed 1080x1920 portrait canvas, rotated and scaled
 * to fit the Firestick's landscape output, for a monitor mounted on its side.
 * Redraws ~30 times a second so rows can glide, fade, and count down smoothly.
 */
class BoardView(context: Context) : View(context) {

    enum class Style { SUBWAY, LIRR, BUS }

    /** One block on the board (subway / LIRR / bus) plus the animation state of its rows. */
    class Section(
        val style: Style, val logo: Bitmap, val logoSrc: Rect, val title: String, val station: String,
        val rows: Int, val noun: String, val walkMin: Int,
    ) {
        var list: List<Arrival>? = null
        var updated = 0L
        val anims = LinkedHashMap<String, RowAnim>()
    }

    class RowAnim(var arrival: Arrival, var y: Float) {
        var target = y
        var alpha = 0f
        var targetAlpha = 1f
        var slideX = 1f            // 1 = fully off to the right, 0 = in place
        var shownMins = -1L
        var prevMins = -1L
        var changedAt = 0L         // uptime ms when the minute number last changed
    }

    private fun bmp(id: Int) = BitmapFactory.decodeResource(resources, id)
    private val subwayLogo = bmp(R.drawable.logo_subway)
    private val lirrLogo = bmp(R.drawable.logo_lirr)
    // The bus image holds two logos stacked; only the lower "New York City Bus" one is drawn.
    private val busLogo = bmp(R.drawable.logo_bus)

    val subway = Section(Style.SUBWAY, subwayLogo, Rect(0, 0, subwayLogo.width, subwayLogo.height),
        "To Manhattan", "Jay St–MetroTech", 3, "trains", walkMin = 6)
    val lirr = Section(Style.LIRR, lirrLogo, Rect(0, 0, lirrLogo.width, lirrLogo.height),
        "To Penn & Grand Central", "Woodside", 3, "trains", walkMin = 8)
    val bus = Section(Style.BUS, busLogo,
        Rect(0, (busLogo.height * 0.505f).toInt(), busLogo.width, busLogo.height),
        "Eastbound on Fulton St", "Fulton St / Hoyt St", 4, "buses", walkMin = 4)
    private val layout = listOf(subway to 310f, lirr to 812f, bus to 1312f)

    /** Flips the picture 180° so it works whichever way the monitor is turned. */
    var flipped = false

    // ── Look ────────────────────────────────────────────────────────────────
    private val bold = Typeface.create("sans-serif", Typeface.BOLD)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val regular = Typeface.create("sans-serif", Typeface.NORMAL)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hourFmt = SimpleDateFormat("h", Locale.US)
    private val minFmt = SimpleDateFormat("mm", Locale.US)
    private val ampmFmt = SimpleDateFormat("a", Locale.US)
    private val dateFmt = SimpleDateFormat("EEEE, MMMM d", Locale.US)
    private val timeFmt = SimpleDateFormat("h:mm a", Locale.US)

    private val white = Color.WHITE
    // Winter palette: navy cards, icy light-blue text and accents.
    private val text2 = 0xFFA9C8EC.toInt()
    private val text3 = 0xFF6487B3.toInt()
    private val card = 0xFF0E2242.toInt()
    private val cardEdge = 0xFF2A4C7C.toInt()
    private val live = 0xFF7FE3FF.toInt()
    private val amber = 0xFFFFB020.toInt()
    private val coral = 0xFFFF6B5E.toInt()

    // Official MTA colours (from the MTA's own GTFS route data).
    private val routeColor = mapOf(
        "A" to 0xFF0062CF.toInt(), "C" to 0xFF0062CF.toInt(), "F" to 0xFFEB6800.toInt(),
        "B25" to 0xFF006CB7.toInt(), "B26" to 0xFF006CB7.toInt(), "B38" to 0xFF006CB7.toInt(), "B52" to 0xFF006CB7.toInt(),
        Transit.PENN to 0xFF3B82F6.toInt(), Transit.GCT to 0xFFE2A93B.toInt(),
    )
    // Logos are drawn in white so they read on the dark background.
    private val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
    }
    private val logoDst = RectF()

    /** A soft colour glow that drifts slowly behind everything. */
    private class Glow(color: Int, val x: Float, val y: Float, val speed: Float, val phase: Float) {
        val shader = RadialGradient(0f, 0f, 750f, color, 0x00000000, Shader.TileMode.CLAMP)
        val m = Matrix()
    }
    private val glows = listOf(
        Glow(0x3D4A9EFF, 250f, 450f, 0.011f, 0.0f),
        Glow(0x332A5FD8, 850f, 1000f, 0.008f, 2.1f),
        Glow(0x3390D8FF, 300f, 1600f, 0.009f, 4.2f),
    )
    private val bgShader = LinearGradient(0f, 0f, 0f, H, 0xFF0C2347.toInt(), 0xFF040B1C.toInt(),
        Shader.TileMode.CLAMP)

    /** A falling snowflake. Back-layer flakes sit behind the cards, front ones drift over them. */
    private class Flake(val front: Boolean) {
        var x = 0f; var y = 0f; var r = 0f; var speed = 0f; var sway = 0f; var phase = 0f
        var spin = 0f; var a = 0f
        fun reset(rnd: java.util.Random, anywhere: Boolean) {
            x = rnd.nextFloat() * W
            y = if (anywhere) rnd.nextFloat() * H else -20f - rnd.nextFloat() * 60f
            r = if (front) 7f + rnd.nextFloat() * 7f else 2f + rnd.nextFloat() * 3.5f
            speed = (if (front) 70f else 35f) + rnd.nextFloat() * 45f
            sway = 15f + rnd.nextFloat() * 30f
            phase = rnd.nextFloat() * 6.28f
            spin = (rnd.nextFloat() - 0.5f) * 1.2f
            a = if (front) 0.35f + rnd.nextFloat() * 0.25f else 0.45f + rnd.nextFloat() * 0.45f
        }
    }
    private val rnd = java.util.Random()
    private val backFlakes = List(110) { Flake(false).apply { reset(rnd, true) } }
    private val frontFlakes = List(18) { Flake(true).apply { reset(rnd, true) } }
    private val snowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFEAF4FF.toInt(); strokeCap = Paint.Cap.ROUND
    }

    private fun drawSnow(c: Canvas, flakes: List<Flake>, t: Float, dt: Float) {
        for (f in flakes) {
            f.y += f.speed * dt
            if (f.y > H + 30f) f.reset(rnd, false)
            val x = f.x + f.sway * sin(t * 0.6f + f.phase)
            snowPaint.alpha = (f.a * 255).toInt()
            if (!f.front) {
                snowPaint.style = Paint.Style.FILL
                c.drawCircle(x, f.y, f.r, snowPaint)
            } else { // six-armed crystal
                snowPaint.style = Paint.Style.STROKE; snowPaint.strokeWidth = 2.2f
                val rot = f.phase + t * f.spin
                for (k in 0 until 6) {
                    val ang = rot + k * PI.toFloat() / 3f
                    val dx = kotlin.math.cos(ang); val dy = sin(ang)
                    c.drawLine(x, f.y, x + dx * f.r, f.y + dy * f.r, snowPaint)
                    // little side branches
                    val bx = x + dx * f.r * 0.55f; val by = f.y + dy * f.r * 0.55f
                    for (side in listOf(-1f, 1f)) {
                        val b = ang + side * 0.8f
                        c.drawLine(bx, by, bx + kotlin.math.cos(b) * f.r * 0.35f,
                            by + sin(b) * f.r * 0.35f, snowPaint)
                    }
                }
                snowPaint.style = Paint.Style.FILL
            }
        }
    }

    private val startMs = SystemClock.uptimeMillis()
    private var lastFrame = 0L

    fun setData(s: Section, list: List<Arrival>, updated: Long) {
        s.list = list; s.updated = updated
    }

    override fun onDraw(c: Canvas) {
        val ms = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 0f else min((ms - lastFrame) / 1000f, 0.1f)
        lastFrame = ms
        val t = (ms - startMs) / 1000f

        c.drawColor(Color.BLACK)
        // The Firestick always outputs landscape, so draw a portrait board rotated 90°.
        c.save()
        if (flipped) { c.translate(width.toFloat(), 0f); c.rotate(90f) }
        else { c.translate(0f, height.toFloat()); c.rotate(-90f) }
        val s = min(height / W, width / H)
        c.translate((height - W * s) / 2, (width - H * s) / 2)
        c.scale(s, s)
        textScale = s
        c.clipRect(0f, 0f, W, H)

        drawBackground(c, t)
        drawSnow(c, backFlakes, t, dt)
        val now = MainActivity.now()
        drawHeader(c, t)
        for ((sec, top) in layout) drawSection(c, sec, top, now, ms, t, dt)
        drawSnow(c, frontFlakes, t, dt)

        c.restore()
        postInvalidateDelayed(FRAME_MS)
    }

    // ── Background ──────────────────────────────────────────────────────────
    private fun drawBackground(c: Canvas, t: Float) {
        p.shader = bgShader
        c.drawRect(0f, 0f, W, H, p)
        val tau = 2 * PI.toFloat()
        for (g in glows) {
            g.m.setTranslate(
                g.x + 160f * sin(t * g.speed * tau + g.phase),
                g.y + 120f * sin(t * g.speed * 1.3f * tau + g.phase * 1.7f),
            )
            g.shader.setLocalMatrix(g.m)
            p.shader = g.shader
            c.drawRect(0f, 0f, W, H, p)
        }
        p.shader = null
    }

    // ── Header: station + date on the left, clock with a breathing colon on the right ──
    private fun drawHeader(c: Canvas, t: Float) {
        val d = Date()
        text(c, "New York City", M, 118f, 66f, bold, white)
        text(c, dateFmt.format(d), M, 166f, 30f, regular, text2)

        val hh = hourFmt.format(d); val mm = minFmt.format(d); val ap = ampmFmt.format(d)
        val wMm = measure(mm, 96f, bold); val wColon = measure(":", 96f, bold)
        val wAp = measure(ap, 32f, medium)
        var x = W - M - wAp
        text(c, ap, x, 128f, 32f, medium, text2)
        x -= 12f + wMm
        text(c, mm, x, 128f, 96f, bold, white)
        x -= wColon
        val colon = 0.35f + 0.65f * (0.5f + 0.5f * sin(t * PI.toFloat())) // gentle 2s pulse
        text(c, ":", x, 122f, 96f, bold, white, alpha = colon)
        text(c, hh, x, 128f, 96f, bold, white, Paint.Align.RIGHT)
    }

    // ── A section: header, then animated rows ───────────────────────────────
    private fun drawSection(c: Canvas, s: Section, top: Float, now: Long, ms: Long, t: Float, dt: Float) {
        val right = W - M
        // MTA logo + station on the first line, big title + live status on the second.
        val lh = 80f
        logoDst.set(M, top, M + lh * s.logoSrc.width() / s.logoSrc.height(), top + lh)
        c.drawBitmap(s.logo, s.logoSrc, logoDst, logoPaint)
        text(c, s.station, right, top + 52, 28f, regular, text2, Paint.Align.RIGHT)
        val walk = when (s.style) {
            Style.SUBWAY -> "${s.walkMin} min walk to platform"
            Style.LIRR -> "${s.walkMin} min walk to station"
            Style.BUS -> "${s.walkMin} min walk to stop"
        }
        text(c, walk, right, top + 88, 24f, regular, text3, Paint.Align.RIGHT)
        text(c, s.title, M, top + 136, 50f, bold, text2)

        val stale = s.updated > 0 && now - s.updated > 180
        if (s.list != null) {
            val label = if (stale) "Delayed · ${(now - s.updated) / 60}m old" else "Live"
            val col = if (stale) amber else live
            val lw = measure(label, 26f, medium)
            text(c, label, right, top + 132, 26f, medium, col, Paint.Align.RIGHT)
            val dx = right - lw - 22f; val dy = top + 123f
            if (!stale) { // ripple ring
                val ph = (t % 2f) / 2f
                p.color = col; p.style = Paint.Style.STROKE; p.strokeWidth = 3f
                p.alpha = ((1 - ph) * 160).toInt()
                c.drawCircle(dx, dy, 8f + ph * 18f, p)
                p.style = Paint.Style.FILL
            }
            p.color = col
            c.drawCircle(dx, dy, 8f, p)
        }

        val rowsTop = top + 154
        // Hide the ones you can't make (more than 3 min short after the walk).
        val upcoming = s.list?.filter { it.epochSec - now - s.walkMin * 60L >= -180 }?.take(s.rows)

        // Animate rows: new ones slide in from the right, departed ones fade out,
        // and everything glides to its new slot when the list shifts.
        val k = 1f - exp(-dt * 7f)
        val ids = HashSet<String>()
        upcoming?.forEachIndexed { i, a ->
            ids += a.id
            val anim = s.anims.getOrPut(a.id) { RowAnim(a, i.toFloat()) }
            anim.arrival = a; anim.target = i.toFloat(); anim.targetAlpha = 1f
        }
        val iter = s.anims.values.iterator()
        while (iter.hasNext()) {
            val a = iter.next()
            if (a.arrival.id !in ids) { a.targetAlpha = 0f; a.target = -0.4f }
            a.y += (a.target - a.y) * k
            a.alpha += (a.targetAlpha - a.alpha) * min(1f, k * 1.4f)
            a.slideX *= (1f - k)
            if (a.targetAlpha == 0f && a.alpha < 0.02f) iter.remove()
        }

        if (upcoming.isNullOrEmpty() && s.anims.isEmpty()) {
            val msg = if (upcoming == null) "Loading…" else "No ${s.noun} coming up"
            val pulse = if (upcoming == null) 0.5f + 0.5f * sin(t * 3f) else 1f
            text(c, msg, M + 8, rowsTop + 70, 40f, medium, text3, alpha = 0.4f + 0.6f * pulse)
            return
        }

        c.save()
        c.clipRect(0f, rowsTop - 6, W, rowsTop + s.rows * ROW_H)
        for (a in s.anims.values.sortedBy { it.y }) drawRow(c, s, a, rowsTop, now, ms, t)
        c.restore()
    }

    private fun drawRow(c: Canvas, s: Section, a: RowAnim, rowsTop: Float, now: Long, ms: Long, t: Float) {
        val arr = a.arrival
        val color = routeColor[arr.route] ?: Color.GRAY
        val secs = arr.epochSec - now
        val mins = max(0L, secs / 60)
        if (mins != a.shownMins) {
            if (a.shownMins >= 0) { a.prevMins = a.shownMins; a.changedAt = ms }
            a.shownMins = mins
        }

        val x0 = M + a.slideX * 140f
        val x1 = W - M + a.slideX * 140f
        val top = rowsTop + a.y * ROW_H
        val bottom = top + ROW_H - 14f
        val cy = (top + bottom) / 2
        // Can you walk there in time? slack = seconds to spare after the walk.
        val slack = secs - s.walkMin * 60L
        // >=0 walk is enough · -2..0 min: run for it · -3..-2: probably not (rows past that are hidden).
        val alpha = a.alpha.coerceIn(0f, 1f)
        val pulse = 0.5f + 0.5f * sin(t * 2f * PI.toFloat() / 1.2f)

        // Card
        val r = RectF(x0, top, x1, bottom)
        p.color = card; p.alpha = (alpha * 235).toInt()
        c.drawRoundRect(r, 22f, 22f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f
        p.color = cardEdge
        p.alpha = (alpha * 255).toInt()
        c.drawRoundRect(r, 22f, 22f, p)
        p.style = Paint.Style.FILL
        // Badge
        val bx = x0 + 28
        val textX: Float
        when (s.style) {
            Style.SUBWAY -> {
                p.color = color; p.alpha = (alpha * 255).toInt()
                c.drawCircle(bx + 38, cy, 38f, p)
                text(c, arr.route, bx + 38, cy + 19, 52f, bold, white, Paint.Align.CENTER, alpha)
                textX = bx + 76 + 28
            }
            Style.BUS -> {
                p.color = color; p.alpha = (alpha * 255).toInt()
                c.drawRoundRect(RectF(bx, cy - 32, bx + 120, cy + 32), 14f, 14f, p)
                text(c, arr.route, bx + 60, cy + 15, 42f, bold, white, Paint.Align.CENTER, alpha)
                textX = bx + 120 + 28
            }
            Style.LIRR -> {
                val tag = if (arr.route == Transit.PENN) "PENN" else "GCM"
                p.color = color; p.alpha = (alpha * 255).toInt()
                c.drawRoundRect(RectF(bx, cy - 32, bx + 120, cy + 32), 14f, 14f, p)
                val tagColor = if (arr.route == Transit.GCT) 0xFF1A1405.toInt() else white
                text(c, tag, bx + 60, cy + 13, 34f, bold, tagColor, Paint.Align.CENTER, alpha, spacing = 0.06f)
                textX = bx + 120 + 28
            }
        }

        // Destination, then a second line: (LIRR branch + time ·) walking advice.
        text(c, arr.destination, textX, cy - 2, 44f, medium, white, alpha = alpha)
        var lx = textX
        if (s.style == Style.LIRR) {
            val dep = timeFmt.format(Date(arr.epochSec * 1000))
            val detail = (if (arr.detail.isNotEmpty()) "${arr.detail} · $dep" else dep) + " · "
            text(c, detail, lx, cy + 36, 27f, regular, text2, alpha = alpha)
            lx += measure(detail, 27f, regular)
        }
        val fastPulse = 0.5f + 0.5f * sin(t * 2f * PI.toFloat() / 0.6f)
        when {
            slack < -120 -> text(c, "Probably can't make it", lx, cy + 36, 27f, medium, text2, alpha = alpha)
            slack < 0 -> text(c, "Run for it!", lx, cy + 36, 27f, bold, coral,
                alpha = alpha * (0.5f + 0.5f * fastPulse))
            slack < 120 -> text(c, "Leave now", lx, cy + 36, 27f, bold, amber,
                alpha = alpha * (0.55f + 0.45f * pulse))
            else -> text(c, "Leave in ${slack / 60} min", lx, cy + 36, 27f, medium, live, alpha = alpha)
        }

        // Countdown: the number rolls up when it changes.
        val rx = x1 - 32
        if (mins == 0L) {
            text(c, "Now", rx, cy + 24, 66f, bold, white, Paint.Align.RIGHT, alpha)
        } else {
            text(c, "min", rx, cy + 24, 30f, medium, text2, Paint.Align.RIGHT, alpha)
            val nx = rx - 66
            val prog = if (a.prevMins >= 0) ((ms - a.changedAt) / 500f).coerceIn(0f, 1f) else 1f
            val e = 1 - (1 - prog) * (1 - prog) * (1 - prog) // ease-out cubic
            c.save()
            c.clipRect(nx - 160, top + 4, nx + 4, bottom - 4)
            if (prog < 1f) {
                text(c, a.prevMins.toString(), nx, cy + 26 - e * 50, 70f, bold, white, Paint.Align.RIGHT, alpha * (1 - e))
            }
            text(c, mins.toString(), nx, cy + 26 + (1 - e) * 50, 70f, bold, white, Paint.Align.RIGHT, alpha * e)
            c.restore()
        }
    }

    private fun text(
        c: Canvas, s: String, x: Float, y: Float, size: Float, tf: Typeface,
        color: Int, align: Paint.Align = Paint.Align.LEFT, alpha: Float = 1f, spacing: Float = 0f,
    ) {
        val g = glyph(s, size, tf, color, spacing)
        val left = when (align) {
            Paint.Align.LEFT -> x
            Paint.Align.CENTER -> x - g.advance / 2
            else -> x - g.advance
        }
        textDst.set(left + g.left, y + g.top, left + g.left + g.w, y + g.top + g.h)
        glyphPaint.alpha = (alpha.coerceIn(0f, 1f) * Color.alpha(color)).toInt()
        c.drawBitmap(g.bmp, null, textDst, glyphPaint)
    }

    private fun measure(s: String, size: Float, tf: Typeface, spacing: Float = 0f) =
        glyph(s, size, tf, white, spacing).advance

    // ── Text cache ──────────────────────────────────────────────────────────
    // Each piece of text is laid out once into a bitmap and reused on every frame. Drawing text
    // directly ~30 times a second made Android 9's text-layout code (libminikin) overflow an
    // internal counter after a few days and abort the whole app (crash of 2026-12-10).
    private class Glyph(val bmp: Bitmap, val advance: Float, val left: Float, val top: Float,
                        val w: Float, val h: Float)

    private var textScale = 1f
    private val textDst = RectF()
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glyphTextPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyphs = object : LruCache<String, Glyph>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Glyph) = value.bmp.byteCount
        override fun entryRemoved(evicted: Boolean, key: String, old: Glyph, new: Glyph?) {
            if (evicted) old.bmp.recycle()
        }
    }

    private fun glyph(s: String, size: Float, tf: Typeface, color: Int, spacing: Float): Glyph {
        val sc = textScale
        val key = "$s\u0000$size\u0000${System.identityHashCode(tf)}\u0000$color\u0000$spacing\u0000$sc"
        glyphs.get(key)?.let { return it }
        // Rendered at screen resolution (size × board scale) so it stays as sharp as drawText.
        val tp = glyphTextPaint
        tp.typeface = tf; tp.textSize = size * sc; tp.letterSpacing = spacing
        tp.color = color or 0xFF000000.toInt(); tp.textAlign = Paint.Align.LEFT
        val adv = tp.measureText(s)
        val fm = tp.fontMetrics
        val pad = ceil(tp.textSize * 0.2f)
        val bw = max(1, ceil(adv + 2 * pad).toInt())
        val bh = max(1, ceil(fm.bottom - fm.top + 2 * pad).toInt())
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawText(s, pad, pad - fm.top, tp)
        val g = Glyph(bmp, adv / sc, -pad / sc, (fm.top - pad) / sc, bw / sc, bh / sc)
        glyphs.put(key, g)
        return g
    }

    companion object {
        const val W = 1080f   // portrait board
        const val H = 1920f
        const val M = 56f     // side margin
        const val ROW_H = 110f
        const val FRAME_MS = 33L
    }
}

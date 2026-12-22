package com.example.wlauncher.hsc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Loads the HSC user-saved watchface (custom_config.customprofile.def_dialpath)
 * and draws a subset of dial.json (TEXT_* + PICTURE_* including pointers).
 * Returns false when the dial cannot be read so the caller falls back to the
 * minimal built-in face.
 */
object HscDialHolder {
    private data class Cached(val path: String, val mtime: Long, val dial: HscDial, val dir: File)
    @Volatile private var cache: Cached? = null

    fun draw(canvas: Canvas, context: Context, now: Long, batteryPercent: Int): Boolean {
        val load = HscConfigLoader.load(context)
        val cfg = load.config ?: return false
        val raw = cfg.profile.defDialPath?.trim().orEmpty()
        if (raw.isBlank()) return false
        val file = resolveDialFile(raw, cfg.sourcePath) ?: return false
        val cached = cache
        val dial = if (cached != null && cached.path == file.absolutePath && cached.mtime == file.lastModified()) cached.dial else {
            val parsed = runCatching { HscDialCodec.parse(file.readText()) }.getOrNull() ?: return false
            if (parsed.points.isEmpty()) return false
            cache = Cached(file.absolutePath, file.lastModified(), parsed, file.parentFile ?: File("/"))
            parsed
        }
        val dir = cache?.takeIf { it.path == file.absolutePath }?.dir ?: file.parentFile ?: File("/")
        drawDial(canvas, dial, dir, now, batteryPercent)
        return true
    }

    private fun resolveDialFile(raw: String, sourcePath: String): File? {
        var p = raw.trim().removePrefix("file://")
        if (p.isBlank()) return null
        val candidates = ArrayList<String>()
        fun add(v: String) { if (v.isNotBlank()) candidates += v }
        val variants = if (p.endsWith(".json")) listOf(p) else listOf(p, "$p/dial.json")
        for (v in variants) {
            add(v)
            add("/custom/hsclauncher/$v")
            add("/system/hsclauncher/$v")
            add("/sdcard/Download/$v")
            add("/sdcard/Download/HSC/$v")
            add("/sdcard/Download/DSH-Go/Flue-HSC/$v")
            if (sourcePath.isNotBlank()) {
                val parent = File(sourcePath).parent
                if (parent != null) add(File(parent, v).absolutePath)
                add("/custom/hsclauncher/${File(v).name}")
                add("/system/hsclauncher/${File(v).name}")
            }
        }
        return candidates.map(::File).firstOrNull { it.isFile && it.canRead() && it.length() > 0L }
    }

    private fun drawDial(canvas: Canvas, dial: HscDial, dir: File, now: Long, battery: Int) {
        canvas.drawColor(Color.BLACK)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val calendar = java.util.Calendar.getInstance().apply { timeInMillis = now }
        val hour = calendar.get(java.util.Calendar.HOUR_OF_DAY)
        val minute = calendar.get(java.util.Calendar.MINUTE)
        val second = calendar.get(java.util.Calendar.SECOND)
        for (p in dial.points.sortedBy { it.drawOrder }) {
            when {
                p.pointType.startsWith("TEXT") -> drawText(canvas, paint, p, now, battery, hour, minute, second, calendar)
                p.pointType.startsWith("PICTURE") -> drawPicture(canvas, p, dir, hour, minute, second)
            }
        }
    }

    private fun textValue(p: HscDrawPoint, now: Long, battery: Int, hour: Int, minute: Int, second: Int, cal: java.util.Calendar): String? {
        fun two(v: Int) = v.toString().padStart(2, '0')
        return when (p.pointType) {
            "TEXT_TIME_HHMMSS" -> "${two(hour)}:${two(minute)}:${two(second)}"
            "TEXT_TIME_HHMM" -> "${two(hour)}:${two(minute)}"
            "TEXT_TIME_HH" -> two(hour)
            "TEXT_TIME_MM" -> two(minute)
            "TEXT_TIME_SS" -> two(second)
            "TEXT_TIME", "TEXT_TIME_24JQ" -> "${two(hour)}:${two(minute)}"
            "TEXT_DATE", "TEXT_DATE_CHINA" -> "${cal.get(java.util.Calendar.MONTH) + 1}月${cal.get(java.util.Calendar.DAY_OF_MONTH)}日"
            "TEXT_WEEK", "TEXT_WEEKX" -> SimpleDateFormat("EEE", Locale.getDefault()).format(Date(now))
            "TEXT_STEP" -> "0"
            "TEXT_CHARGE" -> "$battery%"
            "TEXT_HEARTRATE" -> "--"
            "TEXT_TEMPERATURE" -> "--°"
            "TEXT_WEATHER" -> "--"
            "TEXT_NORMAL" -> if (p.text.isNotBlank()) p.text else null
            else -> if (p.text.isNotBlank()) p.text else null
        }
    }

    private fun drawText(canvas: Canvas, paint: Paint, p: HscDrawPoint, now: Long, battery: Int, hour: Int, minute: Int, second: Int, cal: java.util.Calendar) {
        val text = textValue(p, now, battery, hour, minute, second, cal) ?: return
        paint.reset(); paint.isAntiAlias = true; paint.color = p.textColor
        paint.textSize = p.textSize.toFloat().coerceAtLeast(6f)
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        val hBits = p.gravity and 0x07
        val vBits = p.gravity and 0x70
        val centerH = hBits == 1
        val centerV = vBits == 16
        paint.textAlign = when (hBits) { 5 -> Paint.Align.RIGHT; 1 -> Paint.Align.CENTER; else -> Paint.Align.LEFT }
        val boxW = if (p.width > 0) p.width.toFloat() else 0f
        val boxH = if (p.height > 0) p.height.toFloat() else 0f
        val cx = when (hBits) { 5 -> p.startX + boxW; 1 -> p.startX + boxW / 2f; else -> p.startX }
        val baseline = when {
            boxH > 0f && (centerV || p.gravity == 17) -> p.startY + boxH / 2f + p.textSize * 0.35f
            boxH > 0f -> p.startY + p.textSize
            else -> p.startY + p.textSize
        }
        canvas.drawText(text, if (boxW > 0f) cx else p.startX, baseline, paint)
    }

    private fun drawPicture(canvas: Canvas, p: HscDrawPoint, dir: File, hour: Int, minute: Int, second: Int) {
        val rel = p.pices.firstOrNull() ?: return
        val file = sequenceOf(File(dir, rel), File(dir, rel.substringAfterLast('/'))).firstOrNull { it.isFile } ?: return
        val bmp = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() ?: return
        val w = if (p.width > 0) p.width else bmp.width
        val h = if (p.height > 0) p.height else bmp.height
        val angle = when (p.pointType) {
            "PICTURE_POINTER_HOUR" -> (hour % 12) * 30f + minute * 0.5f
            "PICTURE_POINTER_MINUTE" -> minute * 6f + second * 0.1f
            "PICTURE_POINTER_SEC", "PICTURE_POINTER_SEC_1S" -> second * 6f
            else -> 0f
        }
        val cx = p.startX + w / 2f; val cy = p.startY + h / 2f
        val save = canvas.save()
        if (angle != 0f) canvas.rotate(angle, cx, cy)
        runCatching { canvas.drawBitmap(bmp, null, android.graphics.RectF(p.startX, p.startY, p.startX + w, p.startY + h), Paint(Paint.FILTER_BITMAP_FLAG)) }
        canvas.restoreToCount(save)
    }
}

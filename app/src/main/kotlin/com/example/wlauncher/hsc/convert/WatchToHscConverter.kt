package com.example.wlauncher.hsc.convert

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.example.wlauncher.hsc.HscDial
import com.example.wlauncher.hsc.HscDialCodec
import com.example.wlauncher.hsc.HscDrawPoint
import com.flue.launcher.watchface.standard.WatchArchiveValidator
import com.flue.launcher.watchface.standard.WatchmakerDefinitionParser
import com.flue.launcher.watchface.standard.WatchmakerLayer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

data class ConversionResult(
    val ok: Boolean,
    val outputZip: File?,
    val outputDir: File?,
    val report: List<String>,
)

/**
 * Converts a WatchMaker `.watch` archive to the HSC/叮叮猫 dial format:
 * `<name>_叮叮猫表盘.zip` containing `dial.json`, referenced images, `thumb.png`, `thumb_only.png`.
 * Uses the existing WatchArchiveValidator/Watchmaker parser. Only reliably mappable layers
 * are converted; everything else is reported, never silently dropped.
 */
object WatchToHscConverter {
    private const val TARGET_W = 368
    private const val TARGET_H = 448
    private const val DESIGN = 512f

    private data class Box(val x: Float, val y: Float, val w: Int, val h: Int)

    fun convert(watchFile: File, outputRoot: File, displayName: String = watchFile.name, targetWidth: Int = TARGET_W, targetHeight: Int = TARGET_H): ConversionResult {
        val report = ArrayList<String>()
        return try {
            val manifest = WatchArchiveValidator().inspect(watchFile)
            if (manifest.protected) {
                return ConversionResult(false, null, null, listOf("该 .watch 使用受保护定义（watch.pxml），当前转换器只支持明文 watch.xml"))
            }
            val watchXmlEntry = manifest.watchXmlEntry
            val watchDir = watchXmlEntry.normalizedName.substringBeforeLast('/', "")
            val xmlBytes = ZipFile(watchFile).use { z ->
                val e = z.getEntry(watchXmlEntry.zipName) ?: error("watch.xml 不存在")
                z.getInputStream(e).readBytes()
            }
            val def = WatchmakerDefinitionParser().parse(ByteArrayInputStream(xmlBytes), xmlBytes.size.toLong())
            val baseName = displayName.removeSuffix(".watch").ifBlank { "watchface" }.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60)
            val outDir = File(outputRoot, baseName).apply { deleteRecursively(); mkdirs() }
            val name = def.name.ifBlank { baseName }
            val layers = def.layers
            report += "源：${watchFile.name}，表盘名：$name，图层 ${layers.size} 个"

            val assets = LinkedHashMap<String, String>()
            var assetSeq = 0
            val points = ArrayList<HscDrawPoint>()
            var drawOrder = 0
            var skipped = 0

            fun entryBytes(nameRaw: String): ByteArray? {
                val clean = nameRaw.replace('\\', '/').trimStart('/')
                val candidates = listOf(
                    if (watchDir.isNotBlank()) "$watchDir/$clean" else clean,
                    clean,
                    "images/$clean",
                    "images/${clean.substringAfterLast('/')}",
                    clean.substringAfterLast('/'),
                ).distinct()
                return runCatching {
                    ZipFile(watchFile).use { z ->
                        for (c in candidates) { z.getEntry(c)?.let { e -> return@use z.getInputStream(e).readBytes() } }
                        null
                    }
                }.getOrNull()
            }

            fun saveImage(nameRaw: String, targetW: Int, targetH: Int): Pair<String, Pair<Int, Int>>? {
                val bytes = entryBytes(nameRaw) ?: return null
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                val nativeW = opts.outWidth.takeIf { it > 0 } ?: targetW.takeIf { it > 0 } ?: 1
                val nativeH = opts.outHeight.takeIf { it > 0 } ?: targetH.takeIf { it > 0 } ?: 1
                val outW = if (targetW > 0) targetW else nativeW
                val outH = if (targetH > 0) targetH else nativeH
                val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() ?: return null
                val scaled = if (bmp.width == outW && bmp.height == outH) bmp else Bitmap.createScaledBitmap(bmp, outW.coerceAtLeast(1), outH.coerceAtLeast(1), true)
                val safeBase = nameRaw.substringAfterLast('/').substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_.-]"), "_").ifBlank { "img" }
                val outName = "images/${safeBase}_${assetSeq++}.png"
                val baos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.PNG, 100, baos)
                File(outDir, outName).apply { parentFile?.mkdirs() }.writeBytes(baos.toByteArray())
                if (scaled !== bmp) runCatching { bmp.recycle() }
                runCatching { scaled.recycle() }
                assets[nameRaw] = outName
                return outName to (nativeW to nativeH)
            }

            layers.filterNot { it.type.equals("group", ignoreCase = true) }.forEach { layer ->
                when (layer.type.lowercase(Locale.ROOT)) {
                    "image", "image_cond", "image_gif", "gif" -> {
                        val imgAttr = listOf("path", "image", "src", "file").mapNotNull { layer.attributes[it] }.firstOrNull { it.isNotBlank() }
                            ?: run { report += "跳过 image（无 path 属性，id=${layer.id ?: "?"}）"; skipped++; return@forEach }
                        val rot = layer.attributes["rotate"].orEmpty()
                        val pointer = when {
                            rot.contains("{drh") -> "PICTURE_POINTER_HOUR"
                            rot.contains("{drm") -> "PICTURE_POINTER_MINUTE"
                            rot.contains("{drss}") -> "PICTURE_POINTER_SEC_1S"
                            rot.contains("{drs}") -> "PICTURE_POINTER_SEC"
                            rot.isBlank() -> "PICTURE_NORMAL"
                            else -> {
                                report += "跳过 image：不支持的旋转表达式 $rot（id=${layer.id ?: "?"}）"; skipped++; return@forEach
                            }
                        }
                        if (layer.type.equals("gif", true) || layer.type.equals("image_gif", true) || layer.type.equals("image_cond", true)) {
                            report += "image 动画/条件层仅取首帧（默认态）：${layer.id ?: imgAttr}"
                        }
                        val rawBytes = entryBytes(imgAttr)
                        val o = rawBytes?.let { b -> BitmapFactory.Options().apply { inJustDecodeBounds = true; BitmapFactory.decodeByteArray(b, 0, b.size, this) } }
                        val nativeW = o?.outWidth?.takeIf { it > 0 } ?: 0
                        val nativeH = o?.outHeight?.takeIf { it > 0 } ?: 0
                        val wAttr = layer.attributes["width"]?.toFloatOrNull()
                        val hAttr = layer.attributes["height"]?.toFloatOrNull()
                        val sAttr = layer.attributes["size"]?.toFloatOrNull()
                        val boxW = (wAttr ?: sAttr ?: nativeW.toFloat()).takeIf { it > 0f } ?: 1f
                        val boxH = (hAttr ?: sAttr ?: nativeH.toFloat()).takeIf { it > 0f } ?: 1f
                        val box = layerBox(layer, boxW, boxH, targetWidth, targetHeight)
                        val saved = saveImage(imgAttr, box.w, box.h)
                        if (saved == null) {
                            report += "跳过 image：资源缺失或无法解码 $imgAttr"; skipped++; return@forEach
                        }
                        points += HscDrawPoint(
                            pointType = pointer, startX = box.x, startY = box.y, width = box.w, height = box.h,
                            pices = listOf(saved.first), drawOrder = drawOrder++, gravity = 3,
                        )
                    }
                    "text", "text_curved", "text_ring" -> {
                        if (layer.type.lowercase(Locale.ROOT) != "text") {
                            report += "跳过 ${layer.type}（id=${layer.id ?: "?"}）：HSC 映射未支持"; skipped++; return@forEach
                        }
                        val raw = layer.attributes["text"].orEmpty()
                        val mapped = mapText(raw)
                        if (mapped == null) {
                            report += "跳过 text：不支持的模板 \"$raw\"（id=${layer.id ?: "?"}）"; skipped++; return@forEach
                        }
                        val wAttr = layer.attributes["width"]?.toFloatOrNull() ?: 0f
                        val hAttr = layer.attributes["height"]?.toFloatOrNull() ?: 0f
                        val box = layerBox(layer, wAttr, hAttr, targetWidth, targetHeight, textBox = true)
                        val color = parseColor(layer.attributes["color"]) ?: -1
                        val rawSize = layer.attributes["text_size"]?.toFloatOrNull() ?: layer.attributes["size"]?.toFloatOrNull() ?: 24f
                        val size = (rawSize * minOf(targetWidth / DESIGN, targetHeight / DESIGN)).roundToInt().coerceAtLeast(6)
                        val gravity = gravityFor(layer.attributes["alignment"])
                        points += HscDrawPoint(
                            pointType = mapped.first, startX = box.x, startY = box.y, width = box.w, height = box.h,
                            color = color, textColor = color, textSize = size, gravity = gravity,
                            text = mapped.second, drawOrder = drawOrder++,
                        )
                        if (layer.attributes["font"].orEmpty().isNotBlank()) report += "text 自定义字体未嵌入，使用默认字体：${layer.id ?: "?"}"
                    }
                    else -> {
                        report += "跳过 ${layer.type}（id=${layer.id ?: "?"}）：HSC 映射未支持"; skipped++
                    }
                }
            }
            if (points.isEmpty()) {
                return ConversionResult(false, null, null, report + "没有可转换的图层")
            }
            val dial = HscDial(name, points)
            val dialJson = HscDialCodec.encode(dial)
            File(outDir, "dial.json").writeText(dialJson, Charsets.UTF_8)
            writeThumb(File(outDir, "thumb.png"), outDir, dial, targetWidth, targetHeight, transparent = false)
            writeThumb(File(outDir, "thumb_only.png"), outDir, dial, targetWidth, targetHeight, transparent = true)
            val zip = File(outputRoot, "${baseName}_叮叮猫表盘.zip")
            if (zip.exists()) zip.delete()
            ZipOutputStream(zip.outputStream().buffered()).use { zos ->
                zos.putNextEntry(ZipEntry("dial.json")); zos.write(dialJson.toByteArray(Charsets.UTF_8)); zos.closeEntry()
                val all = outDir.walkTopDown().filter { it.isFile && it.name != "dial.json" }.toList()
                all.forEach { f ->
                    val rel = f.relativeTo(outDir).path.replace('\\', '/')
                    zos.putNextEntry(ZipEntry(rel)); f.inputStream().use { it.copyTo(zos) }; zos.closeEntry()
                }
            }
            report += "已生成：${points.size} 个绘制点，跳过 $skipped 个不支持的图层"
            report += "输出：${zip.absolutePath}"
            ConversionResult(true, zip, outDir, report)
        } catch (t: Throwable) {
            ConversionResult(false, null, null, report + "转换失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    /**
     * WatchMaker x/y is the layer anchor, alignment defaults to "cc"; HSC uses a top-left box.
     * Scale the 512 design square into the target rect preserving aspect ratio.
     */
    private fun layerBox(layer: WatchmakerLayer, boxW: Float, boxH: Float, tw: Int, th: Int, textBox: Boolean = false): Box {
        val a = layer.attributes
        val scale = minOf(tw / DESIGN, th / DESIGN)
        val offX = (tw - DESIGN * scale) / 2f
        val offY = (th - DESIGN * scale) / 2f
        val align = a["alignment"]?.trim().orEmpty().ifBlank { "cc" }
        val hAlign = align.getOrElse(0) { 'c' }
        val vAlign = align.getOrElse(1) { 'c' }
        var x = a["x"]?.toFloatOrNull() ?: 0f
        var y = a["y"]?.toFloatOrNull() ?: 0f
        var w = boxW
        var h = boxH
        // WatchMaker may use 0..1 normalized positions/sizes in some exports.
        if (x in 0f..1f && y in 0f..1f) { x *= DESIGN; y *= DESIGN }
        if (textBox) {
            if (w in 0f..1f && w > 0f) w *= DESIGN
            if (h in 0f..1f && h > 0f) h *= DESIGN
        }
        val dx = when (hAlign) { 'l' -> 0f; 'r' -> -w; else -> -w / 2f }
        val dy = when (vAlign) { 't' -> 0f; 'b' -> -h; else -> -h / 2f }
        val startX = offX + (x + dx) * scale
        val startY = offY + (y + dy) * scale
        return Box(startX, startY, (w * scale).roundToInt().coerceAtLeast(if (w > 0f) 1 else 0), (h * scale).roundToInt().coerceAtLeast(if (h > 0f) 1 else 0))
    }

    /** Maps WatchMaker text templates to HSC text point types; null means unsupported. */
    internal fun mapText(raw: String): Pair<String, String>? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        val tags = Regex("\\{([^{}]+)\\}").findAll(t).map { it.groupValues[1] }.toList()
        if (tags.isEmpty()) return "TEXT_NORMAL" to t
        val single = tags.size == 1 && t == "{${tags[0]}}"
        if (!single) {
            val n = t.replace("{dh24}", "{dh}").replace("{dh}", "{dh}")
            return when (n) {
                "{dh}:{dm}" -> "TEXT_TIME_HHMM" to ""
                "{dh}:{dm}:{ds}" -> "TEXT_TIME_HHMMSS" to ""
                else -> null
            }
        }
        return when (tags[0]) {
            "dh", "dh24" -> "TEXT_TIME_HH" to ""
            "dh11", "dh12" -> "TEXT_TIME_HH" to ""
            "dm" -> "TEXT_TIME_MM" to ""
            "ds" -> "TEXT_TIME_SS" to ""
            "ddw" -> "TEXT_WEEK" to ""
            "ssc", "steps" -> "TEXT_STEP" to ""
            "bl", "batt", "battery" -> "TEXT_CHARGE" to ""
            "shr", "heart", "heart_rate" -> "TEXT_HEARTRATE" to ""
            "wt", "wtemp" -> "TEXT_TEMPERATURE" to ""
            "wcond" -> "TEXT_WEATHER" to ""
            else -> null
        }
    }

    private fun gravityFor(alignment: String?): Int {
        val a = alignment?.trim().orEmpty().ifBlank { "cc" }
        val h = when (a.getOrElse(0) { 'c' }) { 'l' -> 3; 'r' -> 5; else -> 1 }
        val v = when (a.getOrElse(1) { 'c' }) { 't' -> 48; 'b' -> 80; else -> 16 }
        return h or v
    }

    private fun parseColor(raw: String?): Int? {
        val s = raw?.trim().orEmpty(); if (s.isEmpty()) return null
        return runCatching { Color.parseColor(if (s.startsWith("#")) s else "#$s") }.getOrNull()
    }

    private fun writeThumb(file: File, dir: File, dial: HscDial, tw: Int, th: Int, transparent: Boolean) {
        val size = 200
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (!transparent) c.drawColor(Color.BLACK) else c.drawColor(Color.TRANSPARENT)
        val scale = minOf(size.toFloat() / tw, size.toFloat() / th)
        c.save(); c.scale(scale, scale)
        dial.points.sortedBy { it.drawOrder }.forEach { p ->
            if (p.pointType.startsWith("PICTURE") && p.pices.isNotEmpty()) {
                val f = File(dir, p.pices[0])
                val b = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
                if (b != null) {
                    val save = c.save()
                    if (p.pointType.startsWith("PICTURE_POINTER")) {
                        c.rotate(when { p.pointType.contains("HOUR") -> 120f; p.pointType.contains("MINUTE") -> 180f; else -> 240f }, p.startX + p.width / 2f, p.startY + p.height / 2f)
                    }
                    c.drawBitmap(b, null, android.graphics.RectF(p.startX, p.startY, p.startX + p.width, p.startY + p.height), Paint(Paint.FILTER_BITMAP_FLAG))
                    c.restoreToCount(save)
                }
            } else if (p.pointType.startsWith("TEXT")) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.textColor; textSize = p.textSize.toFloat(); textAlign = Paint.Align.CENTER }
                val label = when {
                    p.pointType.contains("HHMMSS") -> "12:34:56"
                    p.pointType.contains("HHMM") -> "12:34"
                    p.pointType.contains("DATE") -> "2026-12-22"
                    p.pointType.contains("WEEK") -> "Mon"
                    p.pointType.contains("CHARGE") -> "88%"
                    p.text.isNotBlank() -> p.text
                    else -> "Flue hsc"
                }
                c.drawText(label, p.startX + p.width / 2f, p.startY + p.height / 2f, paint)
            }
        }
        c.restore()
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }
}

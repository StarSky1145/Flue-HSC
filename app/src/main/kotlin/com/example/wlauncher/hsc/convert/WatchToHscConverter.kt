package com.example.wlauncher.hsc.convert

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.example.wlauncher.hsc.HscDial
import com.example.wlauncher.hsc.HscDialCodec
import com.example.wlauncher.hsc.HscDrawPoint
import com.flue.launcher.watchface.standard.WatchmakerDefinitionParser
import com.flue.launcher.watchface.standard.WatchmakerLayer
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class ConversionResult(
    val ok: Boolean,
    val outputZip: File?,
    val outputDir: File?,
    val report: List<String>,
)

/**
 * Converts a WatchMaker `.watch` archive to the HSC/叮叮猫 dial format:
 * `<name>_叮叮猫表盘.zip` containing `dial.json`, referenced images, `thumb.png`, `thumb_only.png`.
 * Only reliably mappable layers are converted; everything else is reported, never silently dropped.
 */
object WatchToHscConverter {
    private const val TARGET_W = 368
    private const val TARGET_H = 448
    private const val DESIGN = 512f

    fun convert(watchFile: File, outputRoot: File, displayName: String = watchFile.name, targetWidth: Int = TARGET_W, targetHeight: Int = TARGET_H): ConversionResult {
        val report = ArrayList<String>()
        return try {
            val def = WatchmakerDefinitionParser().parse(watchFile)
            val baseName = displayName.removeSuffix(".watch").ifBlank { "watchface" }.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60)
            val outDir = File(outputRoot, baseName).apply { deleteRecursively(); mkdirs() }
            val name = def.name.ifBlank { baseName }
            val layers = def.layers
            report += "源：${watchFile.name}，表盘名：$name，图层 ${layers.size} 个"

            val assets = LinkedHashMap<String, String>() // original archive name -> output relative path
            var assetSeq = 0
            val points = ArrayList<HscDrawPoint>()
            var drawOrder = 0
            var skipped = 0

            fun archiveEntry(entryName: String): ByteArray? = runCatching {
                ZipFile(watchFile).use { z -> z.getEntry(entryName)?.let { e -> z.getInputStream(e).readBytes() } }
            }.getOrNull()

            fun mapAsset(nameRaw: String): String? {
                if (nameRaw.isBlank()) return null
                assets[nameRaw]?.let { return it }
                val clean = nameRaw.replace('\\', '/').trimStart('/')
                val bytes = archiveEntry(clean) ?: archiveEntry(clean.substringAfterLast('/')) ?: return null
                val ext = clean.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val safeBase = clean.substringAfterLast('/').substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_.-]"), "_").ifBlank { "img" }
                var outExt = if (ext in setOf("png", "jpg", "jpeg", "webp")) ext else "png"
                var outName = "images/${safeBase}_${assetSeq++}.$outExt"
                var finalBytes = bytes
                if (ext == "gif" || ext == "webp" || ext == "bmp") {
                    val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                    if (bmp != null) {
                        val baos = java.io.ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
                        finalBytes = baos.toByteArray(); outName = outName.substringBeforeLast('.') + ".png"
                    } else return null
                }
                val target = File(outDir, outName).apply { parentFile?.mkdirs() }
                target.writeBytes(finalBytes)
                assets[nameRaw] = outName
                return outName
            }

            layers.filterNot { it.type.equals("group", ignoreCase = true) }.forEach { layer ->
                when (layer.type.lowercase(Locale.ROOT)) {
                    "image", "image_cond", "image_gif", "gif" -> {
                        val imgAttr = listOf("image", "src", "path", "file").mapNotNull { layer.attributes[it] }.firstOrNull { it.isNotBlank() }
                            ?: run { report += "跳过 image（无 image 属性，id=${layer.id ?: "?"}）"; skipped++; return@forEach }
                        val asset = mapAsset(imgAttr) ?: run { report += "跳过 image：资源缺失 $imgAttr"; skipped++; return@forEach }
                        val rot = layer.attributes["rotate"].orEmpty()
                        val pointer = when {
                            Regex("\\{drh}|\\{dH\\}").containsMatchIn(rot) && !rot.contains("{drm}") && !rot.contains("{drs}") -> "PICTURE_POINTER_HOUR"
                            Regex("\\{drm}").containsMatchIn(rot) && !rot.contains("{drs}") -> "PICTURE_POINTER_MINUTE"
                            Regex("\\{drs}").containsMatchIn(rot) -> "PICTURE_POINTER_SEC"
                            rot.isBlank() -> "PICTURE_NORMAL"
                            else -> {
                                report += "跳过 image：不支持的旋转表达式 $rot（id=${layer.id ?: "?"}）"; skipped++; return@forEach
                            }
                        }
                        if (layer.type.equals("gif", true) || layer.type.equals("image_gif", true)) report += "image 动画层仅取首帧：${layer.id ?: imgAttr}"
                        val (x, y, w, h) = scaledRect(layer, targetWidth, targetHeight)
                        points += HscDrawPoint(pointType = pointer, startX = x, startY = y, width = w, height = h, pices = listOf(asset), drawOrder = drawOrder++)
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
                        val (x, y, w, h) = scaledRect(layer, targetWidth, targetHeight)
                        val color = parseColor(layer.attributes["color"]) ?: -1
                        val size = layer.attributes["size"]?.toFloatOrNull()?.let { (it * targetWidth / DESIGN).toInt().coerceAtLeast(6) } ?: 24
                        val align = layer.attributes["align"].orEmpty().lowercase(Locale.ROOT)
                        val gravity = when {
                            align.contains("left") || align == "1" -> 3
                            align.contains("right") || align == "3" -> 5
                            else -> 17
                        }
                        val textHint = mapped.second
                        points += HscDrawPoint(
                            pointType = mapped.first, startX = x, startY = y, width = w, height = h,
                            color = color, textColor = color, textSize = size, gravity = gravity,
                            text = textHint, drawOrder = drawOrder++,
                        )
                        if (layer.attributes["font"].orEmpty().isNotBlank()) report += "text 自定义字体未嵌入，使用默认字体：${layer.id ?: "?"}"
                    }
                    "group" -> Unit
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
            writeThumb(File(outDir, "thumb.png"), dial, targetWidth, targetHeight, transparent = false)
            writeThumb(File(outDir, "thumb_only.png"), dial, targetWidth, targetHeight, transparent = true)
            val zip = File(outputRoot, "${baseName}_叮叮猫表盘.zip")
            if (zip.exists()) zip.delete()
            ZipOutputStream(zip.outputStream().buffered()).use { zos ->
                zos.putNextEntry(ZipEntry("dial.json")); zos.write(dialJson.toByteArray(Charsets.UTF_8)); zos.closeEntry()
                outDir.listFiles()?.filter { it.isFile && it.name != "dial.json" }?.forEach { f ->
                    zos.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(zos) }; zos.closeEntry()
                }
                val images = File(outDir, "images")
                images.listFiles()?.forEach { f ->
                    zos.putNextEntry(ZipEntry("images/${f.name}")); f.inputStream().use { it.copyTo(zos) }; zos.closeEntry()
                }
            }
            report += "已生成：${points.size} 个绘制点，跳过 $skipped 个不支持的图层"
            report += "输出：${zip.absolutePath}"
            ConversionResult(true, zip, outDir, report)
        } catch (t: Throwable) {
            ConversionResult(false, null, null, report + "转换失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    /** Maps WatchMaker text templates to HSC text point types; null means unsupported. */
    internal fun mapText(raw: String): Pair<String, String>? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        val tags = Regex("\\{([^{}]+)\\}").findAll(t).map { it.groupValues[1] }.toList()
        if (tags.isEmpty()) return "TEXT_NORMAL" to t
        val single = tags.size == 1 && t == "{${tags[0]}}"
        if (!single) {
            // Time with separators: {dh}:{dm}, {dH}:{dm}, {dh}:{dm}:{ds}, {dH}:{dm}:{ds}
            val normalized = t.replace("{dH}", "{dh}")
            return when (normalized) {
                "{dh}:{dm}" -> "TEXT_TIME_HHMM" to ""
                "{dh}:{dm}:{ds}" -> "TEXT_TIME_HHMMSS" to ""
                else -> null
            }
        }
        return when (tags[0]) {
            "dh", "dH" -> "TEXT_TIME_HH" to ""
            "dm" -> "TEXT_TIME_MM" to ""
            "ds" -> "TEXT_TIME_SS" to ""
            "dd" -> "TEXT_DATE" to ""
            "dow", "ddw" -> "TEXT_WEEK" to ""
            "step" -> "TEXT_STEP" to ""
            "db", "batt", "battery" -> "TEXT_CHARGE" to ""
            "hr", "heart" -> "TEXT_HEARTRATE" to ""
            "temp", "temperature" -> "TEXT_TEMPERATURE" to ""
            "weather", "wttr" -> "TEXT_WEATHER" to ""
            else -> null
        }
    }

    private fun scaledRect(layer: WatchmakerLayer, tw: Int, th: Int): RectF4 {
        val a = layer.attributes
        val d = designSize(layer)
        fun num(key: String): Float? = a[key]?.trim()?.toFloatOrNull()
        var x = num("x") ?: 0f; var y = num("y") ?: 0f
        var w = num("width") ?: 0f; var h = num("height") ?: 0f
        // WatchMaker may store normalized 0..1 coordinates; detect and scale to design.
        if (x in 0f..1f && y in 0f..1f && w in 0f..1f && h in 0f..1f && (w > 0f || h > 0f)) {
            x *= d; y *= d; w *= d; h *= d
        }
        // Fit design square into target preserving aspect ratio.
        val scale = minOf(tw / DESIGN, th / DESIGN)
        val offX = (tw - DESIGN * scale) / 2f
        val offY = (th - DESIGN * scale) / 2f
        fun sx(v: Float) = offX + v * scale
        fun sy(v: Float) = offY + v * scale
        return RectF4(sx(x), sy(y), (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
    }

    private fun designSize(layer: WatchmakerLayer): Float {
        // x/y are always design pixels; width/height are only scaled when they look normalized.
        return DESIGN
    }

    private fun parseColor(raw: String?): Int? {
        val s = raw?.trim().orEmpty(); if (s.isEmpty()) return null
        return runCatching { Color.parseColor(if (s.startsWith("#")) s else "#$s") }.getOrNull()
    }

    private fun writeThumb(file: File, dial: HscDial, tw: Int, th: Int, transparent: Boolean) {
        val size = 200
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (!transparent) c.drawColor(Color.BLACK)
        val scale = minOf(size.toFloat() / tw, size.toFloat() / th)
        c.save(); c.scale(scale, scale)
        dial.points.sortedBy { it.drawOrder }.forEach { p ->
            if (p.pointType.startsWith("TEXT")) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.textColor; textSize = p.textSize.toFloat(); textAlign = Paint.Align.CENTER }
                val label = when {
                    p.pointType.contains("HHMMSS") -> "12:34:56"
                    p.pointType.contains("HHMM") -> "12:34"
                    p.pointType.contains("DATE") -> "12月22日"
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

private data class RectF4(val x: Float, val y: Float, val w: Int, val h: Int)

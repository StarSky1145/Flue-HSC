package com.example.wlauncher.hsc

import org.json.JSONArray
import org.json.JSONObject

/** Minimal HSC/叮叮猫 dial model (subset of com.w.dialsdk.obj.Drawpoint). */
data class HscDrawPoint(
    val pointType: String,
    val startX: Float = 0f,
    val startY: Float = 0f,
    val width: Int = 0,
    val height: Int = 0,
    val rotate: Int = 0,
    val color: Int = 0xFFFFFFFF.toInt(),
    val textColor: Int = color,
    val textSize: Int = 24,
    val gravity: Int = 17,
    val text: String = "",
    val pices: List<String> = emptyList(),
    val drawOrder: Int = 0,
    val currentShowPicIndex: Int = 0,
)

data class HscDial(val title: String = "WatchFace", val points: List<HscDrawPoint> = emptyList())

object HscDialCodec {
    fun encode(dial: HscDial): String {
        val root = JSONObject()
        root.put("title", dial.title)
        val arr = JSONArray()
        dial.points.sortedBy { it.drawOrder }.forEach { p ->
            arr.put(JSONObject().apply {
                put("pointType", p.pointType)
                put("startX", p.startX)
                put("startY", p.startY)
                put("width", p.width)
                put("height", p.height)
                put("rotate", p.rotate)
                put("color", p.color)
                put("gravity", p.gravity)
                put("text", p.text)
                put("nextText", "")
                put("startValue", "")
                put("isDrawBorder", false)
                put("splitWidth", 0)
                put("duaution", 0)
                put("currentShowPicIndex", p.currentShowPicIndex)
                put("drawOrder", p.drawOrder)
                put("font", JSONObject().put("color", p.textColor).put("textSize", p.textSize))
                put("pices", JSONArray(p.pices))
            })
        }
        root.put("drawpoints", arr)
        return root.toString(2)
    }

    fun parse(json: String): HscDial {
        val root = JSONObject(json)
        val arr = root.optJSONArray("drawpoints") ?: JSONArray()
        val points = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val font = o.optJSONObject("font")
                val picesArr = o.optJSONArray("pices")
                val pices = buildList {
                    if (picesArr != null) for (j in 0 until picesArr.length()) {
                        val v = picesArr.opt(j)
                        when (v) {
                            is String -> if (v.isNotBlank()) add(v)
                            is JSONObject -> v.optString("picPath").ifBlank { v.optString("path") }.takeIf { it.isNotBlank() }?.let(::add)
                        }
                    }
                }
                add(HscDrawPoint(
                    pointType = o.optString("pointType", "TEXT_NORMAL"),
                    startX = o.optDouble("startX", 0.0).toFloat(),
                    startY = o.optDouble("startY", 0.0).toFloat(),
                    width = o.optInt("width", 0),
                    height = o.optInt("height", 0),
                    rotate = o.optInt("rotate", 0),
                    color = o.optInt("color", 0xFFFFFFFF.toInt()),
                    textColor = font?.optInt("color", o.optInt("color", 0xFFFFFFFF.toInt())) ?: o.optInt("color", 0xFFFFFFFF.toInt()),
                    textSize = font?.optInt("textSize", o.optInt("textSize", 24)) ?: o.optInt("textSize", 24),
                    gravity = o.optInt("gravity", 17),
                    text = o.optString("text", ""),
                    pices = pices,
                    drawOrder = o.optInt("drawOrder", i),
                    currentShowPicIndex = o.optInt("currentShowPicIndex", 0),
                ))
            }
        }
        return HscDial(root.optString("title", "WatchFace"), points)
    }
}

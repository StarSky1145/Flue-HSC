package com.example.wlauncher.hsc

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.example.wlauncher.hsc.bridge.WeatherBridgeClient
import com.flue.launcher.service.FlueAccessibilityService
import com.flue.launcher.service.ShadeTakeover
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** HSC control center: permissions, super power, user-saved config, .watch conversion, app links. */
class HscCenterActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var configView: TextView
    private lateinit var powerView: TextView
    private lateinit var bridgeView: TextView
    private lateinit var convertView: TextView
    private val scope = CoroutineScope(Dispatchers.Main)
    private val bg = Color.parseColor("#0B0F14")
    private val card = Color.parseColor("#141A22")
    private val textColor = Color.parseColor("#F5F7FA")
    private val dim = Color.parseColor("#9AA4B2")
    private val accent = Color.parseColor("#6EF2D6")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(28))
            setBackgroundColor(bg)
        }
        val title = TextView(this).apply {
            text = "Flue hsc"
            setTextColor(textColor)
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
        }
        root.addView(title)
        root.addView(label("HSC 与叮叮猫 · 适配与表盘转换", dim, 11f))
        root.addView(space(8))

        statusView = cardText()
        root.addView(statusView)
        root.addView(space(8))
        root.addView(button("打开使用情况访问设置") {
            openIntent(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        })
        root.addView(button("打开“显示在其他应用上层”设置") {
            openIntent(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(space(12))

        root.addView(section("超级省电"))
        powerView = cardText()
        root.addView(powerView)
        root.addView(space(4))
        root.addView(button("进入超级省电（表盘）", accent = true) {
            SuperPowerController.enter(this@HscCenterActivity, manual = true)
            toast(if (SuperPowerController.canDrawOverlays(this@HscCenterActivity)) "已进入超级省电；四角各点一次退出" else "未授予悬浮窗权限：将只在 Flue 前台显示表盘")
        })
        root.addView(button("手动退出超级省电") {
            SuperPowerController.exit(this@HscCenterActivity, goHome = false)
            toast("已退出超级省电")
        })
        root.addView(label("进入后只显示纯表盘：黑底、低亮度、无动画/网络/通知；四角各点一次（顺序任意，10 秒内）退出并回到桌面。不依赖无障碍；自动识别使用情况访问，未授权时可手动进入。", dim, 10f))
        root.addView(space(12))

        root.addView(section("系统通知栏接管"))
        root.addView(label("Flue 自带通知中心。开启后，用无障碍检测系统通知栏/快捷设置弹出，立即关闭并打开 Flue 自己的通知中心。非 root 无法真正阻止系统下拉手势，只能自动关闭并替换；需开启 Flue 无障碍服务。", dim, 10f))
        root.addView(space(4))
        root.addView(button("接管系统通知栏：${if (ShadeTakeover.isEnabled(this)) "已开启（点击关闭）" else "已关闭（点击开启）"}") {
            val next = !ShadeTakeover.isEnabled(this)
            ShadeTakeover.setEnabled(this, next)
            toast(if (next) "已开启接管；请确认 Flue 无障碍服务已启用" else "已关闭接管")
            refresh()
        })
        root.addView(button("打开无障碍设置") { openIntent(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        root.addView(label("无障碍服务状态：${if (FlueAccessibilityService.isEnabled(this)) "已启用" else "未启用"}；实现为“检测系统通知栏弹出 → 返回键关闭 → 打开 Flue 通知中心”，不是 root hook，无法阻止下拉动画。", dim, 10f))
        root.addView(space(12))

        root.addView(section("HSC 保存配置 → 应用排序 / 文件夹"))
        configView = cardText()
        root.addView(configView)
        root.addView(space(4))
        root.addView(button("重新读取并应用 HSC 配置", accent = true) { applyHsc(force = true) })
        root.addView(button("导入 custom_config.xml") { pickConfig() })
        root.addView(button("清除 HSC 排序与托管文件夹") {
            scope.launch {
                val msg = HscOrderApplier.clear(this@HscCenterActivity)
                toast(msg)
                refresh()
            }
        })
        root.addView(label("只读用户修改后保存的配置（导入快照 > /sdcard/Download/ > /custom > /system），不读 APK 自带 assets。含文件夹时自动开启 Flue 文件夹并刷新布局；hash 不变不覆盖手动排序。", dim, 10f))
        root.addView(space(12))

        root.addView(section(".watch → 叮叮猫表盘"))
        convertView = cardText()
        root.addView(convertView)
        root.addView(space(4))
        root.addView(button("选择 .watch 并转换", accent = true) { pickWatch() })
        root.addView(label("转换输出到 Download/DSH-Go/Flue-HSC/叮叮猫表盘/；同时在 HscCenter 目录保留 zip。支持静态图/文字/时秒指针，其余图层跳过并在报告中列出；不修改叮叮猫 APK。", dim, 10f))
        root.addView(space(12))

        root.addView(section("音乐 / 天气联动"))
        bridgeView = cardText()
        root.addView(bridgeView)
        root.addView(space(4))
        root.addView(button("打开 Music Wear") { openApp("com.sky.musicwear") })
        root.addView(button("打开 Weather Wear") { openApp("com.sky.weatherwear") })
        root.addView(label("Music Wear：Flue 负一屏/控制中心的音乐卡片通过系统 MediaSession 显示与控制（需通知使用权）。Weather Wear：通过只读 ContentProvider 读取最近一次天气；点击上方按钮刷新。", dim, 10f))
        root.addView(space(12))

        root.addView(label("Flue hsc ${appVersion()} · 基于 Flue-next (GPL-3.0) · 不依赖 root / 不修改 HSC 与叮叮猫", dim, 9f))

        setContentView(ScrollView(this).apply { addView(root); setBackgroundColor(bg) })
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val usage = SuperPowerController.isUsageAccessGranted(this)
        val overlay = SuperPowerController.canDrawOverlays(this)
        val hsc = SuperPowerController.isHscInstalled(this)
        statusView.text = buildString {
            append("HSC 超级省电：${if (hsc) "已安装" else "未安装"}\n")
            append("使用情况访问：${if (usage) "已授权（可自动识别）" else "未授权（手动进入可用）"}\n")
            append("悬浮窗（显示在其他应用上层）：${if (overlay) "已授权" else "未授权"}\n")
            append("应用包名：$packageName")
        }
        powerView.text = buildString {
            append("状态：${if (SuperPowerController.isActive(this@HscCenterActivity)) "已锁定（激活中）" else "未激活"}\n")
            append("系统省电模式：${if (SuperPowerController.isBatterySaverOn(this@HscCenterActivity)) "开" else "关"}\n")
            append("表盘：HSC 保存表盘优先；不可读时回退 Flue 极简静态表盘")
        }
        configView.text = HscOrderApplier.appliedInfo(this) + "\n" + HscConfigLoader.describe(this)
        val w = WeatherBridgeClient.read(this)
        bridgeView.text = if (w == null) "Weather：暂无数据（打开 Weather Wear 刷新一次天气）" else "Weather：${w.city} ${w.temp} ${w.condition} ${w.highLow} ${w.updated}"
        refreshConvertInfo()
    }

    private fun refreshConvertInfo() {
        val dir = File(outputRoot(), DIAL_SUBDIR)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".zip") }?.sortedByDescending { it.lastModified() } ?: emptyList()
        convertView.text = if (files.isEmpty()) "还没有转换产物" else "最近产物：\n" + files.take(3).joinToString("\n") { it.name }
    }

    private fun applyHsc(force: Boolean) {
        scope.launch {
            configView.text = "正在读取并应用…"
            val r = withContext(Dispatchers.IO) {
                if (force) HscOrderApplier.applyNow(this@HscCenterActivity) else HscOrderApplier.applyIfNeeded(this@HscCenterActivity)
            }
            toast(r.message)
            refresh()
        }
    }

    private fun pickConfig() {
        runCatching {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_CONFIG)
        }.onFailure { toast("无法打开文件选择器：${it.message}") }
    }

    private fun pickWatch() {
        requestStorageIfNeeded()
        runCatching {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_WATCH)
        }.onFailure { toast("无法打开文件选择器：${it.message}") }
    }

    private fun requestStorageIfNeeded() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            runCatching { requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 77) }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_CONFIG -> {
                val (ok, msg) = HscConfigLoader.importFrom(this, uri)
                toast(msg)
                if (ok) applyHsc(force = true)
                refresh()
            }
            REQ_WATCH -> convertWatch(uri)
        }
    }

    private fun convertWatch(uri: Uri) = scope.launch {
        convertView.text = "正在转换 .watch…"
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val tmpDir = File(cacheDir, "watch_convert").apply { deleteRecursively(); mkdirs() }
                val tmp = File(tmpDir, "input.watch")
                contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                    ?: error("无法读取所选 .watch")
                val outRoot = File(outputRoot(), DIAL_SUBDIR).apply { mkdirs() }
                val name = inputFileName(uri) ?: tmp.name
                // Converter API (HscDial converter) is integrated below.
                com.example.wlauncher.hsc.convert.WatchToHscConverter.convert(tmp, outRoot, name)
            }
        }
        result.onSuccess { r ->
            convertView.text = if (r.ok) {
                "已转换：${r.outputZip?.absolutePath ?: r.outputDir?.absolutePath}\n" + r.report.joinToString("\n").take(1200)
            } else {
                "转换失败：${r.report.joinToString("\n").take(1000)}"
            }
            toast(if (r.ok) "转换完成" else "转换失败")
        }.onFailure {
            convertView.text = "转换失败：${it.message ?: it.javaClass.simpleName}"
            toast("转换失败")
        }
    }

    private fun inputFileName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun outputRoot(): File {
        val base = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "DSH-Go/Flue-HSC")
        val canWrite = runCatching { base.mkdirs(); base.canWrite() }.getOrDefault(false)
        return if (canWrite) base else File(getExternalFilesDir(null) ?: filesDir, "Flue-HSC").apply { mkdirs() }
    }

    private fun openIntent(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure { toast("无法打开：${it.message}") }
    }

    private fun openApp(pkg: String) {
        val i = packageManager.getLaunchIntentForPackage(pkg)
        if (i == null) toast("未安装 $pkg") else runCatching { startActivity(i) }.onFailure { toast("无法打开：${it.message}") }
    }

    private fun appVersion(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName
    }.getOrNull() ?: ""

    private fun section(t: String) = TextView(this).apply {
        text = t
        setTextColor(accent)
        textSize = 13f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun label(t: String, color: Int, size: Float) = TextView(this).apply {
        text = t
        setTextColor(color)
        textSize = size
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun cardText() = TextView(this).apply {
        setTextColor(textColor)
        textSize = 11f
        setLineSpacing(dp(2).toFloat(), 1f)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(card) }
    }

    private fun space(dpValue: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(dpValue)) }

    private fun button(t: String, accent: Boolean = false, action: () -> Unit) = Button(this).apply {
        text = t
        textSize = 12f
        isAllCaps = false
        setTextColor(if (accent) Color.parseColor("#06231E") else textColor)
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(if (accent) accentColor() else card)
        }
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(4) }
    }

    private fun accentColor() = accent

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private companion object {
        const val REQ_CONFIG = 101
        const val REQ_WATCH = 102
        const val DIAL_SUBDIR = "叮叮猫表盘"
    }
}

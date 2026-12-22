package com.example.wlauncher.hsc

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Xml
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.flue.launcher.data.repository.AppListItemStorage
import com.flue.launcher.data.repository.StoredAppListFolder
import com.flue.launcher.viewmodel.LauncherViewModel
import com.flue.launcher.viewmodel.dataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.security.MessageDigest

data class HscItem(val packageName: String, val activityName: String = "")

sealed interface HscOrderEntry {
    data class App(val item: HscItem) : HscOrderEntry
    data class Folder(val id: String) : HscOrderEntry
}

data class HscFolder(val id: String, val title: String, val items: List<HscItem>)

data class HscProfile(
    val defStyle: String? = null,
    val defDialPath: String? = null,
    val dialSort: String? = null,
    val defTheme: String? = null,
)

data class HscConfig(
    val title: String = "",
    val profile: HscProfile = HscProfile(),
    val appOrder: List<HscOrderEntry> = emptyList(),
    val folders: Map<String, HscFolder> = emptyMap(),
    val hidden: List<HscItem> = emptyList(),
    val renames: Map<String, String> = emptyMap(),
    val sourcePath: String = "",
    val sha256: String = "",
) {
    val hasOrder: Boolean get() = appOrder.isNotEmpty()
}

data class HscLoadResult(val config: HscConfig?, val status: String, val diagnostics: String)

object HscConfigLoader {
    const val IMPORTED = "imported_custom_config.xml"
    private val CANDIDATES = listOf(
        "/sdcard/Download/custom_config.xml",
        "/sdcard/Download/hsclauncher/custom_config.xml",
        "/sdcard/Download/HSC/custom_config.xml",
        "/sdcard/Download/DSH-Go/Flue-HSC/custom_config.xml",
        "/custom/hsclauncher/custom_config.xml",
        "/system/hsclauncher/custom_config.xml",
    )

    fun importedFile(context: Context): File = File(File(context.filesDir, "hsc"), IMPORTED)

    private fun allPaths(context: Context): List<File> = listOf(importedFile(context)) + CANDIDATES.map(::File)

    fun describe(context: Context): String = allPaths(context).joinToString("\n") { f ->
        val st = when {
            !f.exists() -> "不存在"
            !f.isFile -> "不是文件"
            !f.canRead() -> "无读权限"
            f.length() == 0L -> "空文件"
            else -> "可读 ${f.length()} 字节"
        }
        "${f.absolutePath}：$st"
    }

    private fun readText(file: File): String {
        val bytes = file.readBytes()
        return when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
        }
    }

    /** Import user-modified HSC config via SAF into app-private snapshot. Never reads the APK asset. */
    fun importFrom(context: Context, uri: Uri): Pair<Boolean, String> = runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return false to "无法读取所选文件"
        if (bytes.isEmpty()) return false to "所选文件为空"
        val target = importedFile(context)
        target.parentFile?.mkdirs()
        target.writeBytes(bytes)
        true to "已导入 ${bytes.size} 字节到 ${target.absolutePath}"
    }.getOrElse { false to "导入失败：${it.message ?: it.javaClass.simpleName}" }

    fun load(context: Context): HscLoadResult {
        val errors = ArrayList<String>()
        for (f in allPaths(context)) {
            if (!f.isFile || !f.canRead() || f.length() == 0L) continue
            val result = runCatching {
                val text = readText(f)
                val config = HscConfigParser.parse(text, f.absolutePath)
                if (config.hasOrder) config to "来源：${f.absolutePath}" else null
            }
            result.onSuccess { pair ->
                if (pair != null) return HscLoadResult(pair.first, pair.second, describe(context))
            }
            result.onFailure { errors.add("${f.absolutePath} 解析失败：${it.message ?: it.javaClass.simpleName}") }
        }
        val msg = if (errors.isEmpty()) {
            "未找到含 app_order 的 HSC 保存配置。把 HSC 修改后保存的 custom_config.xml 放到 /sdcard/Download/ 或点“导入”。"
        } else errors.joinToString("\n")
        return HscLoadResult(null, msg, describe(context))
    }
}

object HscConfigParser {
    fun parse(xml: String, sourcePath: String = ""): HscConfig {
        val doc = parseSecurely(xml)
        val root = doc.documentElement ?: error("XML 没有根节点")
        val title = root.getAttribute("title").orEmpty()
        val orders = ArrayList<HscOrderEntry>()
        val folders = LinkedHashMap<String, HscFolder>()
        val hidden = ArrayList<HscItem>()
        val renames = LinkedHashMap<String, String>()
        root.descendants("app_order").forEach { orderEl ->
            orderEl.childElements().forEach { el ->
                when (el.tagName.lowercase()) {
                    "item" -> el.toItem()?.let { orders += HscOrderEntry.App(it) }
                    "folder", "app_folder" -> {
                        val id = el.getAttribute("id").ifBlank { el.getAttribute("folder_id") }
                        if (id.isNotBlank()) orders += HscOrderEntry.Folder(id)
                    }
                }
            }
        }
        root.descendants("folders").forEach { foldersEl ->
            foldersEl.childElements().forEach { el ->
                if (!el.tagName.equals("folder", ignoreCase = true)) return@forEach
                val id = el.getAttribute("id").ifBlank { el.getAttribute("folder_id") }
                if (id.isBlank()) return@forEach
                val fTitle = el.getAttribute("title").ifBlank { el.getAttribute("name") }.ifBlank { "文件夹" }
                val items = el.childElements().filter { it.tagName.equals("item", ignoreCase = true) }
                    .mapNotNull { it.toItem() }
                folders[id] = HscFolder(id, fTitle, items)
            }
        }
        root.descendants("hidden_app").forEach { hiddenEl ->
            hiddenEl.childElements().forEach { el ->
                if (el.tagName.equals("item", ignoreCase = true) || el.tagName.equals("app", ignoreCase = true)) {
                    el.toItem()?.let { hidden += it }
                }
            }
        }
        root.descendants("replace_app_name").forEach { renameEl ->
            renameEl.childElements().forEach { el ->
                val pkg = el.getAttribute("package").ifBlank { el.getAttribute("packageName") }
                val name = el.getAttribute("name").ifBlank { el.getAttribute("title") }.ifBlank { el.textContent?.trim().orEmpty() }
                if (pkg.isNotBlank() && name.isNotBlank()) renames[pkg] = name
            }
        }
        var profile = HscProfile()
        root.descendants("customprofile").firstOrNull()?.let { p ->
            fun v(tag: String): String? {
                val attr = p.getAttribute(tag).takeIf { it.isNotBlank() }
                return attr ?: p.descendants(tag).firstOrNull()?.getAttribute("value")?.takeIf { it.isNotBlank() }
                    ?: p.descendants(tag).firstOrNull()?.textContent?.trim()?.takeIf { it.isNotBlank() }
            }
            profile = HscProfile(
                defStyle = v("def_style"),
                defDialPath = v("def_dialpath"),
                dialSort = v("dialsort"),
                defTheme = v("def_theme"),
            )
        }
        return HscConfig(title, profile, orders, folders, hidden, renames, sourcePath, sha256(xml))
    }

    private fun parseSecurely(xml: String): org.w3c.dom.Document {
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        runCatching { factory.isNamespaceAware = false }
        for (feature in listOf(
            "http://apache.org/xml/features/disallow-doctype-decl",
            "http://xml.org/sax/features/external-general-entities",
            "http://xml.org/sax/features/external-parameter-entities",
            "http://apache.org/xml/features/nonvalidating/load-external-dtd",
        )) { runCatching { factory.setFeature(feature, false) } }
        runCatching { factory.isXIncludeAware = false }
        runCatching { factory.isExpandEntityReferences = false }
        return factory.newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))
    }

    fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

private fun Element.toItem(): HscItem? {
    val pkg = getAttribute("package").ifBlank { getAttribute("packageName") }.takeIf { it.isNotBlank() } ?: return null
    return HscItem(pkg, getAttribute("activity").ifBlank { getAttribute("activityName") }.ifBlank { getAttribute("class") })
}

private fun Element.childElements(): List<Element> = buildList {
    val nodes = childNodes
    for (i in 0 until nodes.length) {
        val n = nodes.item(i)
        if (n.nodeType == Node.ELEMENT_NODE) add(n as Element)
    }
}

private fun Element.descendants(tag: String): List<Element> = buildList {
    val nodes = getElementsByTagName("*")
    for (i in 0 until nodes.length) {
        val e = nodes.item(i) as? Element ?: continue
        if (e.tagName.equals(tag, ignoreCase = true)) add(e)
    }
}

data class HscApplyResult(
    val applied: Boolean,
    val source: String?,
    val message: String,
    val orderCount: Int = 0,
    val folderCount: Int = 0,
    val skipped: Int = 0,
)

/** Applies HSC's user-saved app order/folders to Flue. Hash-gated; never overwrites same-hash manual changes. */
object HscOrderApplier {
    private const val PREFS = "hsc_config"
    private const val KEY_HASH = "applied_hash"
    private const val KEY_SOURCE = "applied_source"
    private const val KEY_APPLIED_AT = "applied_at"
    private const val MANAGED_PREFIX = "hsc_"

    private val foldersEnabledKey = booleanPreferencesKey("app_list_folders_enabled")

    suspend fun applyIfNeeded(context: Context): HscApplyResult {
        val load = HscConfigLoader.load(context)
        val config = load.config ?: return HscApplyResult(false, null, load.status)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_HASH, null) == config.sha256) {
            return HscApplyResult(false, config.sourcePath, "HSC 配置未变化，保留当前排序（来源：${config.sourcePath}）")
        }
        return apply(context, config)
    }

    suspend fun applyNow(context: Context): HscApplyResult {
        val load = HscConfigLoader.load(context)
        val config = load.config ?: return HscApplyResult(false, null, load.status)
        return apply(context, config)
    }

    suspend fun clear(context: Context): String {
        withContext(Dispatchers.IO) {
            context.dataStore.edit { prefs ->
                prefs[LauncherViewModel.KEY_APP_ORDER] = ""
                prefs[foldersEnabledKey] = false
            }
            AppListItemStorage(context).importManagedFolders(MANAGED_PREFIX, emptyList())
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_HASH).remove(KEY_SOURCE).remove(KEY_APPLIED_AT).apply()
        }
        return "已清除 HSC 排序和托管文件夹"
    }

    private suspend fun apply(context: Context, config: HscConfig): HscApplyResult = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val installed = launchableKeys(pm)
        val installedSet = installed.toSet()
        val current = currentOrder(context)
        val indexByPkg = installed.groupBy { it.substringBefore('/') }
        val out = LinkedHashSet<String>()
        val folders = ArrayList<StoredAppListFolder>()
        var skipped = 0

        fun resolve(item: HscItem): String? {
            if (item.activityName.isNotBlank()) {
                val exact = "${item.packageName}/${item.activityName}"
                if (exact in installedSet) return exact
                val dot = if (item.activityName.startsWith(".")) item.packageName + item.activityName else item.activityName
                val exact2 = "${item.packageName}/$dot"
                if (exact2 in installedSet) return exact2
            }
            val candidates = indexByPkg[item.packageName].orEmpty()
            return candidates.singleOrNull()
        }

        for (entry in config.appOrder) {
            when (entry) {
                is HscOrderEntry.App -> {
                    val key = resolve(entry.item)
                    if (key != null) out += key else skipped++
                }
                is HscOrderEntry.Folder -> {
                    val folder = config.folders[entry.id]
                    if (folder == null) { skipped++; continue }
                    val childKeys = folder.items.mapNotNull { resolve(it) }
                    if (childKeys.isEmpty()) { skipped++; continue }
                    if (childKeys.size == 1) {
                        out += childKeys.first()
                    } else {
                        val id = "$MANAGED_PREFIX${sanitizeId(folder.id)}"
                        folders += StoredAppListFolder(id = id, name = folder.title, itemKeys = childKeys)
                        out += "folder:$id"
                    }
                }
            }
        }
        // Keep unlisted apps in their current Flue order, then append any new ones.
        for (key in current) if (key in installedSet && key !in out) out += key
        for (key in installed) if (key !in out) out += key

        val enableFolders = folders.isNotEmpty()
        context.dataStore.edit { prefs ->
            prefs[LauncherViewModel.KEY_APP_ORDER] = out.joinToString(",")
            if (enableFolders) prefs[foldersEnabledKey] = true
        }
        AppListItemStorage(context).importManagedFolders(MANAGED_PREFIX, folders)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_HASH, config.sha256)
            .putString(KEY_SOURCE, config.sourcePath)
            .putLong(KEY_APPLIED_AT, System.currentTimeMillis())
            .apply()
        val extra = buildList {
            if (config.hidden.isNotEmpty()) add("hidden_app ${config.hidden.size} 项未应用")
            if (config.renames.isNotEmpty()) add("replace_app_name ${config.renames.size} 项未应用")
        }.joinToString("；")
        HscApplyResult(
            applied = true,
            source = config.sourcePath,
            message = "已应用 HSC 排序：${out.size} 项，${folders.size} 个文件夹，跳过 $skipped 项" +
                (if (extra.isNotBlank()) "（$extra）" else "") + "，来源：${config.sourcePath}",
            orderCount = out.size,
            folderCount = folders.size,
            skipped = skipped,
        )
    }

    fun appliedInfo(context: Context): String {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hash = p.getString(KEY_HASH, null) ?: return "尚未应用 HSC 配置"
        val at = p.getLong(KEY_APPLIED_AT, 0L)
        val src = p.getString(KEY_SOURCE, null).orEmpty()
        return "已应用 ${if (at > 0) java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(at)) else "?"} · ${hash.take(8)} · $src"
    }

    private fun sanitizeId(raw: String): String = raw.replace(Regex("[^A-Za-z0-9_.-]"), "_")

    private fun currentOrder(context: Context): List<String> = runCatching {
        java.io.File(File(context.filesDir, "hsc"), "noop").let { _ ->
            // DataStore's first read is safe on IO; this helper is only called off the main thread.
            kotlinx.coroutines.runBlocking { context.dataStore.data.first() }.let { p ->
                p[LauncherViewModel.KEY_APP_ORDER]?.takeIf { it.isNotBlank() }?.split(",") ?: emptyList()
            }
        }
    }.getOrDefault(emptyList())

    private fun launchableKeys(pm: PackageManager): List<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
        return list.mapNotNull { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
            val cls = ri.activityInfo?.name ?: return@mapNotNull null
            "$pkg/$cls"
        }.distinct().sorted()
    }
}

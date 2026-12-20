package com.zve10.szcheck

import android.content.Context

data class BootGuardStatus(
    val present: Boolean,
    val magicOk: Boolean = false,
    val version: Int = 0,
    val failCount: Int = 0,
    val tripCount: Int = 0
) {
    val tripped: Boolean get() = present && magicOk && tripCount > 0
}

data class CameraPluginState(
    val firmware: String,
    val firmwareRaw: String,
    val target: String, // "file", "absent", "unknown"
    val sha256: String,
    val configured: Boolean?, // true, false, or null (indeterminate)
    val dmode: String,
    val warmMode: String,
    val preloadState: String,
    val summary: String,
    val anchorOk: Boolean? = null,
    val anchorDetail: String? = null,
    val ssbootState: String? = null,
    val cmdlineWarm: String? = null,
    val bootGuard: BootGuardStatus? = null,
    val preloadRaw: String? = null
)

/** Recognizes plugin bytes already on the camera. Never authorizes a download or write. */
internal class VersionCatalog private constructor(private val rows: Map<String, List<Entry>>) {
    private data class Entry(val tag: String, val edition: String)

    fun identify(sha: String, current: PluginRelease? = null): String? {
        if (!hash.matches(sha)) return null
        val known = rows[sha].orEmpty()
        val live = if (current?.sha256 == sha) listOf(Entry(current.tag, current.edition.shortLabel)) else emptyList()
        val group = (known + live).distinct().groupBy { it.edition }
        if (group.isEmpty()) return null
        return group.entries.joinToString("，") { (edition, items) ->
            items.joinToString(" / ") { it.tag } + " " + edition
        }
    }

    fun describe(camera: CameraPluginState, current: PluginRelease?): String {
        return when (camera.target) {
            "absent" -> "未检测到插件"
            "file" -> {
                val version = identify(camera.sha256, current)
                val state = if (camera.configured == true) "已安装" else "文件存在"
                when {
                    version != null -> "$state · $version"
                    camera.sha256.isEmpty() -> "$state · 无法读取版本"
                    else -> "$state · 版本未知"
                }
            }
            else -> "无法确认是否已安装"
        }
    }

    companion object {
        private val hash = Regex("[a-f0-9]{64}")
        private val releaseTag = Regex("[vV]?[0-9]+(?:[.][0-9]+){1,3}(?:[-+][A-Za-z0-9._-]+)?")
        private val languages = mapOf(
            "zh" to "中文", "ja" to "日文", "en" to "英文", "vi" to "越南文", "th" to "泰文"
        )
        private val builds = mapOf("full" to "完整版", "lite" to "精简版")
        private const val HISTORY = "verified_plugin_labels"

        internal fun parse(data: String, history: Map<String, *> = emptyMap<String, String>()): VersionCatalog {
            val rows = mutableMapOf<String, MutableList<Entry>>()
            fun add(sha: String, tag: String, edition: String) {
                if (hash.matches(sha) && tag.length <= 60 && releaseTag.matches(tag)) {
                    rows.getOrPut(sha) { mutableListOf() }.add(Entry(tag, edition))
                }
            }
            for (line in data.lineSequence()) {
                val fields = line.split(',')
                if (fields.size != 4) continue
                val language = languages[fields[3]] ?: continue
                val build = builds[fields[2]] ?: continue
                add(fields[0], fields[1], language + build)
            }
            for ((sha, raw) in history) {
                if (raw is String) {
                    val parts = raw.split('|', limit = 2)
                    val tag = parts[0]
                    val ed = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "中文完整版"
                    add(sha, tag, ed)
                }
            }
            return VersionCatalog(rows)
        }

        fun load(context: Context): VersionCatalog {
            val csv = runCatching {
                context.resources.openRawResource(R.raw.plugin_releases)
                    .bufferedReader(Charsets.US_ASCII).use { it.readText() }
            }.getOrDefault("")
            val history = runCatching {
                context.getSharedPreferences(HISTORY, Context.MODE_PRIVATE).all
            }.getOrNull().orEmpty()
            return parse(csv, history)
        }

        fun rememberVerified(context: Context, release: PluginRelease) {
            runCatching {
                context.getSharedPreferences(HISTORY, Context.MODE_PRIVATE).edit()
                    .putString(release.sha256, "${release.tag}|${release.edition.shortLabel}").apply()
            }
        }
    }
}

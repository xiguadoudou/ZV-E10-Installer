package com.zve10.szcheck

/** Bind a single public volume to the USB disk reported by StorageManagerService.
 * The caller separately verifies USB ancestry and device numbers against live sysfs.
 */
internal object MountReport {
    private val diskHeading = Regex("""  DiskInfo\{(disk:[A-Za-z0-9][A-Za-z0-9:,_-]{0,62})\}:""")
    private val volumeHeading = Regex("""  VolumeInfo\{([A-Za-z0-9:,_;-]{1,80})\}:""")
    private val publicId = Regex("""public:[A-Za-z0-9][A-Za-z0-9:,_-]{0,62}""")
    private val internalId = Regex("""(emulated|private)(?::[0-9]+,[0-9]+)?(?:;[0-9]+)?""")
    private val flagsLine = Regex("""flags=([A-Z0-9_]+(?:\|[A-Z0-9_]+)*)(?: size=[0-9]+)?(?: label=.*)?""")
    private val fields = Regex("""type=PUBLIC diskId=([A-Za-z0-9:,_-]+)(?: partGuid=[A-Za-z0-9-]*)?(?: mountFlags=[A-Z0-9_|]*)?(?: mountUserId=-?[0-9]+)? state=([A-Z_]+)""")
    private val fsLine = Regex("""fsType=(?:vfat|exfat|msdos|fat|sdfat|texfat) fsUuid=([a-fA-F0-9-]+)(?: fsLabel=.*)?""")
    private val pathLine = Regex("""path=/storage/([A-Fa-f0-9-]+) internalPath=/mnt/media_rw/([A-Fa-f0-9-]+)""")
    private val uuid = Regex("[A-Fa-f0-9]{4}-[A-Fa-f0-9]{4}|[A-Fa-f0-9]{8}-(?:[A-Fa-f0-9]{4}-){3}[A-Fa-f0-9]{12}|[A-Fa-f0-9]{8}|[A-Fa-f0-9]{16}|[A-Fa-f0-9]{32}")
    private val component = Regex("""[A-Za-z0-9_@,:+.-]{1,255}""")

    // AOSP indents pairs by four columns and wraps at 160. Join hard splits only
    // within sysPath, and whole-field splits only when a new key would not fit.
    private fun body(lines: List<String>): List<String>? {
        val result = mutableListOf<String>()
        for (raw in lines) {
            if (!raw.startsWith("    ") || raw.length < 5 || raw[4] == ' ') return null
            val value = raw.substring(4)
            val prev = result.lastOrNull()
            when {
                prev != null && prev.startsWith("sysPath=") && !prev.endsWith(' ') &&
                    prev.length % 156 == 0 && '=' !in value -> result[result.lastIndex] += value
                prev != null && prev.startsWith("type=") && prev.endsWith(' ') &&
                    prev.length + value.substringBefore(' ').length + 1 >= 156 &&
                    (value.startsWith("state=") || value.startsWith("mountUserId=") ||
                        value.startsWith("mountFlags=")) -> result[result.lastIndex] += value
                else -> result.add(value)
            }
        }
        return result.map { it.removeSuffix(" ") }
    }

    fun wholePath(text: String, target: Target): String? {
        if (!publicId.matches(target.id) || !uuid.matches(target.uuid)) return null
        val state = when (target.state) {
            "mounted" -> "MOUNTED"
            "mounted_ro" -> "MOUNTED_READ_ONLY"
            else -> return null
        }
        val lines = text.splitToSequence('\n').map { it.removeSuffix("\r") }
            .takeWhile { it != "Records:" }.filterNot { it.isEmpty() }.toList()
        if (lines.size !in 7..128 || lines.first() != "Disks:" ||
            lines.any { row -> row.any { it.isISOControl() || it == '\u2028' || it == '\u2029' } }) return null
        val split = lines.indices.singleOrNull { lines[it] == "Volumes:" } ?: return null
        if (split < 4 || split == lines.lastIndex) return null
        val disk = diskHeading.matchEntire(lines[1])?.groupValues?.get(1) ?: return null
        val diskBody = body(lines.subList(2, split)) ?: return null
        if (diskBody.size != 2 || !diskBody[1].startsWith("sysPath=")) return null
        val flags = flagsLine.matchEntire(diskBody[0])?.groupValues?.get(1)?.split('|') ?: return null
        if (flags.count { it == "USB" } != 1 || "SD" in flags) return null
        val raw = diskBody[1].removePrefix("sysPath=")
        val path = if (raw.startsWith("/devices/")) "/sys$raw" else raw
        if (!path.startsWith("/sys/devices/") || path.length > 1024) return null
        val parts = path.drop(1).split('/')
        if (parts.any { it == "." || it == ".." || !component.matches(it) } ||
            parts.none { it.matches(Regex("usb[0-9]+")) } || parts[parts.lastIndex - 1] != "block" ||
            !parts.last().matches(Regex("sd[a-z]{1,3}"))) return null

        val seen = mutableSetOf<String>()
        var index = split + 1
        while (index < lines.size) {
            val id = volumeHeading.matchEntire(lines[index])?.groupValues?.get(1) ?: return null
            if (!seen.add(id)) return null
            val start = ++index
            while (index < lines.size && lines[index].startsWith("    ")) index++
            val rows = body(lines.subList(start, index)) ?: return null
            if (id != target.id) {
                val kind = internalId.matchEntire(id)?.groupValues?.get(1) ?: return null
                if (rows.size != 3 || !rows[0].startsWith("type=" + kind.uppercase() + " diskId=null ") ||
                    !rows[1].startsWith("fsType=") || !rows[2].startsWith("path=")) return null
                continue
            }
            if (rows.size != 3) return null
            val info = fields.matchEntire(rows[0])?.groupValues ?: return null
            if (info[1] != disk || info[2] != state) return null
            val actual = fsLine.matchEntire(rows[1])?.groupValues?.get(1) ?: return null
            if (!actual.equals(target.uuid, true)) return null
            val paths = pathLine.matchEntire(rows[2])?.groupValues ?: return null
            if (!paths[1].equals(actual, true) || !paths[2].equals(actual, true)) return null
        }
        return path.takeIf { target.id in seen }
    }
}

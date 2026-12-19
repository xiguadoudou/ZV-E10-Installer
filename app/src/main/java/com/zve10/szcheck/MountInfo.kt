package com.zve10.szcheck

/** Parse only the filtered raw media mount. A /storage FUSE view has a different device. */
internal object MountInfo {
    private val id = Regex("[A-Za-z0-9:,_-]{1,80}")
    private val uuid = Regex(
        "[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}|[0-9A-Fa-f]{8}-(?:[0-9A-Fa-f]{4}-){3}[0-9A-Fa-f]{12}" +
            "|[0-9A-Fa-f]{8}|[0-9A-Fa-f]{16}|[0-9A-Fa-f]{32}"
    )
    private val mountId = Regex("[1-9][0-9]{0,19}")
    private val numbers = Regex("([1-9][0-9]{0,3}):(0|[1-9][0-9]{0,6})")
    private val optional = Regex("unbindable|(?:shared|master|propagate_from):[1-9][0-9]{0,19}")
    private val types = setOf("vfat", "msdos", "fat", "exfat", "texfat", "sdfat", "ufsd", "exfat_core")

    private fun mode(options: String): String? {
        val fields = options.split(',')
        if (fields.any { it.isEmpty() }) return null
        return fields.filter { it == "rw" || it == "ro" }.singleOrNull()
    }

    /** The caller pins the public volume ID. Only mountinfo field 3 describes the kernel address. */
    fun address(text: String, target: Target): String? {
        if (!id.matches(target.id) || !uuid.matches(target.uuid)) return null
        val access = when (target.state) {
            "mounted" -> "rw"
            "mounted_ro" -> "ro"
            else -> return null
        }
        // One record only. Reject duplicate, stacked or bind mounts, even for the same UUID.
        val line = text.removeSuffix("\n").removeSuffix("\r")
        if (line.isEmpty() || line.any { it !in ' '..'~' }) return null
        val f = line.split(' ')
        val sep = f.indexOf("-")
        if (sep < 6 || f.size != sep + 4 || f.any { it.isEmpty() }) return null
        if (!mountId.matches(f[0]) || !mountId.matches(f[1]) || f[3] != "/") return null
        val pair = numbers.matchEntire(f[2]) ?: return null
        if (pair.groupValues[1].toInt() > 4095 || pair.groupValues[2].toInt() > 1048575) return null
        if (!f[4].startsWith("/mnt/media_rw/") ||
            !f[4].removePrefix("/mnt/media_rw/").equals(target.uuid, ignoreCase = true)) return null
        if (mode(f[5]) != access || mode(f[sep + 3]) != access) return null
        if ((6 until sep).any { !optional.matches(f[it]) }) return null
        if (f[sep + 1] !in types || f[sep + 2] != "/dev/block/vold/" + target.id) return null
        return f[2]
    }
}

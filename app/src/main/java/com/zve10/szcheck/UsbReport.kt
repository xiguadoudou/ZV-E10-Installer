package com.zve10.szcheck

/** Supplementary evidence only. The caller has already verified the exact raw mount
 * and must independently recheck the whole disk and the live USB device. */
internal data class UsbReport(val verified:Boolean, val conflict:Boolean, val path:String?, val reason:String) {
    override fun toString() = "UsbReport(verified=$verified,conflict=$conflict)"

    companion object {
        private val address = Regex("""([1-9][0-9]{0,3})[:,](0|[1-9][0-9]{0,6})""")
        private val heading = Regex("""(DiskInfo|VolumeInfo)\{([A-Za-z0-9:,_;-]{1,80})\}:""")
        private val internal = Regex("""(?:emulated|private|stub|asec|obb)(?:[:;,_-][A-Za-z0-9:,;_-]{1,48})?""")
        private val uuid = Regex("""[A-Fa-f0-9]{4}-[A-Fa-f0-9]{4}|[A-Fa-f0-9]{8}-(?:[A-Fa-f0-9]{4}-){3}[A-Fa-f0-9]{12}|[A-Fa-f0-9]{8}|[A-Fa-f0-9]{16}|[A-Fa-f0-9]{32}""")
        private val keys = Regex("""[A-Za-z][A-Za-z0-9_]*""")
        private val space = Regex(" +")
        private fun reject(reason:String) = UsbReport(false,true,null,reason)
        private fun missing(reason:String) = UsbReport(false,false,null,reason)
        private fun number(s:String):String? {
            val m=address.matchEntire(s) ?: return null
            val a=m.groupValues[1].toInt()
            val b=m.groupValues[2].toInt()
            return if(a<=4095 && b<=1048575) "$a:$b" else null
        }

        // Parse only keys in the current record. A label consumes the remainder of
        // its line, including any apparent key/value pairs in a user-chosen name.
        private fun fields(rows:List<String>):Map<String,String>? {
            val map=mutableMapOf<String,String>()
            var i=0
            var afterLabel=false
            while(i<rows.size) {
                var row=rows[i++]
                val indent=row.length-row.trimStart().length
                if(row.trimStart().startsWith("sysPath=")) {
                    // Android's IndentingPrintWriter wraps a single long pair at 160.
                    while(i<rows.size && row.length>=160 && indent in 1..16 &&
                        (row.length-indent)%(160-indent)==0 && !row.endsWith(' ') &&
                        '=' !in rows[i] && rows[i].takeWhile { it==' ' }.length==indent) {
                        row+=rows[i++].drop(indent)
                    }
                }
                for(part in row.trim().split(space)) {
                    if('=' !in part) return null
                    val key=part.substringBefore('=')
                    if(!keys.matches(key) || key in map) return null
                    if(afterLabel && key !in setOf("sysPath","path","internalPath")) return null
                    if(key=="label" || key=="fsLabel") {
                        afterLabel=true
                        break
                    }
                    map[key]=part.substringAfter('=')
                }
            }
            return map
        }

        internal fun normalizeSysPath(raw: String): String {
            val trimmed = raw.removeSuffix("/")
            return when {
                // AOSP system/vold/model/Disk.cpp builds mSysPath as StringPrintf("/sys/%s", eventPath)
                // where kernel uevent eventPath already starts with "/devices/...", yielding "/sys//devices/...".
                trimmed.startsWith("/sys//devices/") -> "/sys/devices/" + trimmed.removePrefix("/sys//devices/")
                trimmed.startsWith("/devices/") -> "/sys$trimmed"
                trimmed.startsWith("devices/") -> "/sys/$trimmed"
                else -> trimmed
            }
        }

        private fun sysPathShape(raw: String, abs: String, disk: String): String {
            val prefix = when {
                raw.startsWith("/sys//devices/") -> "sys//dev"
                raw.startsWith("/sys/devices/") -> "sys/dev"
                raw.startsWith("/devices/") -> "dev"
                raw.startsWith("devices/") -> "rel-dev"
                raw.startsWith("/sys/") -> "sys/other"
                else -> "other-prefix"
            }
            val tail = when {
                abs.endsWith("/block/$disk") -> "block/$disk"
                Regex(".*/block/sd[a-z]{1,3}$").matches(abs) -> "block/other-sd"
                Regex(".*/block/sd[a-z]{1,3}/sd[a-z]{1,3}[0-9]+$").matches(abs) -> "block/part"
                "/block/" in abs -> "block/other"
                else -> "no-block"
            }
            return "$prefix · $tail"
        }

        fun inspect(text:String,target:Target,whole:String,disk:String):UsbReport {
            val expected=number(whole) ?: return missing("整盘编号格式未知")
            if(!Regex("sd[a-z]{1,3}").matches(disk) || !uuid.matches(target.uuid) ||
                !Regex("public:[A-Za-z0-9][A-Za-z0-9:,_-]{0,62}").matches(target.id))
                return missing("目标卷格式未知")
            val state=when(target.state) {
                "mounted" -> "MOUNTED"
                "mounted_ro" -> "MOUNTED_READ_ONLY"
                else -> return reject("目标卷未挂载")
            }
            if(text.isBlank() || text.length>131072) return missing("存储报告不可用")
            val rows=text.splitToSequence('\n').map { it.removeSuffix("\r") }
                .takeWhile { it.trimEnd(' ')!="Records:" }.filter { it.trim(' ').isNotEmpty() }.toList()
            if(rows.isEmpty() || rows.size>256 ||
                rows.any { row -> row.any { it.isISOControl() || it=='\u2028' || it=='\u2029' } })
                return missing("存储报告行格式未知")
            val start=rows.indices.singleOrNull { rows[it].trim()=="Disks:" }
                ?: return missing("未识别磁盘段")
            val split=rows.indices.singleOrNull { rows[it].trim()=="Volumes:" }
                ?: return missing("未识别卷段")
            if(split<=start) return missing("存储报告段顺序未知")
            val disks=mutableListOf<Pair<Int,String>>()
            val volumes=mutableListOf<Pair<Int,String>>()
            for((i,line) in rows.withIndex()) {
                val t=line.trim()
                if(!t.startsWith("DiskInfo{") && !t.startsWith("VolumeInfo{")) continue
                val m=heading.matchEntire(t) ?: return missing("存储报告标题格式未知")
                if(m.groupValues[1]=="DiskInfo") {
                    if(i<=start || i>=split) return reject("磁盘记录位置冲突")
                    disks+=i to m.groupValues[2]
                } else {
                    if(i<=split) return reject("卷记录位置冲突")
                    volumes+=i to m.groupValues[2]
                }
            }
            val external=volumes.filter { it.second.startsWith("public:") }
            if(disks.size>1 || external.size>1) return reject("报告含多个磁盘或公开卷")
            if(disks.isEmpty()) return missing("缺少磁盘记录")
            if(external.isEmpty()) return missing("缺少公开卷记录")
            if(external.single().second!=target.id) return reject("公开卷编号不同")
            val (diskAt,id)=disks.single()
            if(!id.startsWith("disk:")) return missing("磁盘标题格式未知")
            val observed=number(id.removePrefix("disk:")) ?: return missing("磁盘编号格式未知")
            if(observed!=expected) return reject("整盘编号不同")
            if(diskAt!=start+1 || volumes.first().first!=split+1) return missing("存储段含未识别字段")
            val spec=fields(rows.subList(diskAt+1,split)) ?: return missing("磁盘字段格式未知")
            val flags=spec["flags"]?.split('|') ?: return missing("缺少磁盘类型")
            if("SD" in flags || "USB" !in flags) return reject("磁盘未标为 USB")
            if(flags.count { it=="USB" }!=1) return reject("USB 标记重复")
            val raw=spec["sysPath"]
            val path=if(raw.isNullOrEmpty() || raw=="null") null else {
                val abs=normalizeSysPath(raw)
                if(!abs.startsWith("/sys/devices/") || !abs.endsWith("/block/$disk"))
                    return reject("磁盘路径与整盘不符（${sysPathShape(raw, abs, disk)}）")
                val block=UsbTree.block(abs) ?: return reject("磁盘路径未指向 USB 存储接口")
                if(block.wholePath!=abs || block.disk!=disk) return reject("磁盘路径冲突")
                abs
            }
            var unsupported=false
            for((n,entry) in volumes.withIndex()) {
                val (at,volId)=entry
                val end=volumes.getOrNull(n+1)?.first ?: rows.size
                val group=rows.subList(at+1,end)
                if(volId!=target.id) {
                    if(!internal.matches(volId)) unsupported=true
                    if(group.any { it.trimStart().startsWith("type=PUBLIC ") })
                        return reject("发现其他公开卷")
                    continue
                }
                val v=fields(group) ?: return missing("公开卷字段格式未知")
                val type=v["type"] ?: return missing("缺少公开卷类型")
                if(type!="PUBLIC") return reject("公开卷类型冲突")
                val parent=v["diskId"] ?: return missing("缺少关联磁盘号")
                if(!parent.startsWith("disk:") || number(parent.removePrefix("disk:"))!=expected)
                    return reject("公开卷指向其他磁盘")
                val status=v["state"] ?: return missing("缺少挂载状态")
                if(status!=state) return reject("挂载状态不同")
                val actual=v["fsUuid"] ?: return missing("未提供卷标识")
                if(!uuid.matches(actual) || !actual.equals(target.uuid,true)) return reject("卷标识不同")
                for((key,base) in listOf("path" to "/storage/", "internalPath" to "/mnt/media_rw/")) {
                    val value=v[key] ?: continue
                    if(!value.startsWith(base) || !value.removePrefix(base).equals(actual,true))
                        return reject("公开卷挂载点冲突")
                }
            }
            if(unsupported) return missing("含其他类型的存储卷")
            return UsbReport(true,false,path,if(path==null) "已关联 USB 磁盘，未提供设备路径" else "已关联 USB 磁盘和设备路径")
        }
    }
}

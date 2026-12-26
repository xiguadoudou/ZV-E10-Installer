package com.zve10.szcheck

/** Keep all non-primary entries, including ambiguous or not-yet-ready volumes. */
data class LocalVolume(val uuid: String?, val removable: Boolean, val state: String,
                       val emulated: Boolean=false, val primary: Boolean=false) {
    val external get() = removable && !emulated && !primary
    override fun toString() = "LocalVolume(redacted)"
}
data class Target(val id: String, val uuid: String, val state: String="mounted", val needsProof:Boolean=false) {
    override fun toString() = "Target(redacted)"
}

internal data class Diagnosis(val line:String, val reason:String, val guidance:String)

/** A match pins the exact ID, UUID (case-insensitive) and original mounted access mode. */
object Pairing {
    private val device = Regex("""public:(8|6[5-9]|7[01]|12[89]|13[0-5])[:,](0|[1-9][0-9]?|1[0-9]{2}|2[0-4][0-9]|25[0-5])""")
    // Alternate IDs are opaque arguments, never paths. The ID alone cannot authorize ejection.
    private val alternate=Regex("""public:[A-Za-z0-9][A-Za-z0-9:,_-]{0,62}""")
    private val numeric=Regex("""public:([1-9][0-9]{0,3})[:,](0|[1-9][0-9]{0,6})""")
    internal fun address(id:String):String? {
        val m=numeric.matchEntire(id) ?: return null
        val major=m.groupValues[1].toInt()
        val minor=m.groupValues[2].toInt()
        return if(major<=4095 && minor<=1048575) "$major:$minor" else null
    }
    internal fun describeId(listing:String):String {
        val id=readOne(listing)?.id ?: return "未读出"
        val prefix=if(id.startsWith("public:")) "public" else "其他"
        val address=address(id)
        if(address!=null) return "主次号 $address"
        // Preserve separators and component lengths only. No opaque ID or UUID in logs.
        val syntax=Regex("[0-9]+|[a-zA-Z]+|.").findAll(id.substringAfter(':').take(40)).joinToString("") {
            val x=it.value
            when {
                x[0] in '0'..'9' -> "N${x.length}"
                x[0] in 'A'..'Z' || x[0] in 'a'..'z' -> "A${x.length}"
                x[0] in ":,;_-.@" -> x
                else -> "?"
            }
        }
        return "$prefix · 格式 $syntax · ${id.length} 字符"
    }
    private val fat=Regex("[0-9a-fA-F]{4}-[0-9a-fA-F]{4}")
    private val longId=Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")
    private val compact=Regex("[0-9a-fA-F]{8}|[0-9a-fA-F]{16}|[0-9a-fA-F]{32}")
    private val horizontal=Regex("[ \t]+")
    private fun shape(value:String?)=when {
        value.isNullOrBlank() || value=="null" -> "缺失"
        fat.matches(value) -> "FAT"
        longId.matches(value) -> "标准"
        compact.matches(value) -> "紧凑${value.length}"
        else -> "其他(${value.length}字符)"
    }
    private fun supported(value:String?)=value!=null &&
        (fat.matches(value) || longId.matches(value) || compact.matches(value))
    private fun mounted(state:String)=state=="mounted" || state=="mounted_ro"
    private fun Target.valid()=supported(uuid) && mounted(state) &&
        (if(needsProof) !device.matches(id) && alternate.matches(id) else device.matches(id))
    internal fun validCandidate(target:Target)=target.valid()
    internal fun diskMinor(target: Target): Int {
        require(target.valid() && !target.needsProof)
        return requireNotNull(address(target.id)).substringAfter(':').toInt() and 0xf0
    }
    internal fun diskMajor(target: Target): Int {
        require(target.valid() && !target.needsProof)
        return requireNotNull(address(target.id)).substringBefore(':').toInt()
    }
    internal fun diskName(target: Target): String {
        val block=when(val major=diskMajor(target)) {
            8 -> 0
            in 65..71 -> major-64
            else -> major-120
        }
        val i = block*16 + diskMinor(target)/16
        return "sd"+(if(i>=26) ('a'+(i/26-1)).toString() else "")+('a'+i%26)
    }

    // Permit whitespace around fields. Never drop extra fields, non-empty lines or errors.
    internal fun rows(raw:String)=raw.split('\n').map { it.removeSuffix("\r").trim(' ','\t') }.filter { it.isNotEmpty() }
    private fun record(row:String):Target? {
        val f=row.split(horizontal,limit=4)
        if(f.size!=3) return null
        return Target(f[0],f[2],f[1])
    }
    private fun readOne(raw:String)=rows(raw).singleOrNull()?.let { record(it) }
    private fun sameId(a:Target,b:Target)=a.id==b.id && a.uuid.equals(b.uuid,true)
    private fun LocalVolume.matches(target:Target,required:String)=external &&
        state==required && supported(uuid) && target.uuid.equals(uuid,true)

    fun match(publicListing:String,volumes:List<LocalVolume>):Target? {
        val target=readOne(publicListing) ?: return null
        return target.takeIf { it.valid() && volumes.singleOrNull()?.matches(it,it.state)==true }
    }
    internal fun candidate(publicListing:String,volumes:List<LocalVolume>):Target? {
        match(publicListing,volumes)?.let { return it }
        val t=readOne(publicListing)?.copy(needsProof=true) ?: return null
        return t.takeIf { it.valid() && volumes.singleOrNull()?.matches(it,it.state)==true }
    }
    internal fun unsupportedMountedId(publicListing:String,volumes:List<LocalVolume>):Boolean {
        val t=readOne(publicListing) ?: return false
        return mounted(t.state) && volumes.singleOrNull()?.matches(t,t.state)==true && !alternate.matches(t.id)
    }
    fun empty(publicListing:String,volumes:List<LocalVolume>)=volumes.isEmpty() && rows(publicListing).isEmpty()
    fun unchanged(expected:Target,publicListing:String,volumes:List<LocalVolume>):Boolean {
        val current=candidate(publicListing,volumes) ?: return false
        return expected.valid() && sameId(expected,current) && expected.state==current.state
    }
    internal fun pinned(expected:Target,volumes:List<LocalVolume>)=
        expected.valid() && volumes.singleOrNull()?.matches(expected,expected.state)==true

    internal fun localGone(expected:Target,volumes:List<LocalVolume>):Boolean = expected.valid() &&
        (volumes.isEmpty() || volumes.singleOrNull()?.matches(expected,"unmounted")==true)

    fun gone(expected:Target,publicListing:String,volumes:List<LocalVolume>):Boolean {
        if(!expected.valid()) return false
        if(rows(publicListing).isNotEmpty()) {
            val current=readOne(publicListing) ?: return false
            if(current.state!="unmounted" || !sameId(expected,current)) return false
        }
        return localGone(expected,volumes)
    }

    // sm list-volumes all also includes internal/emulated/stub volumes (work profiles, dual apps,
    // Android 14+ private spaces, Samsung Secure Folder). Ignore only known non-public records.
    private val internalId=Regex("""(?:private|emulated|stub|asec|obb)(?:[:;,_-][A-Za-z0-9:,;_-]{1,48})?""")
    internal fun publicRows(raw:String):String? {
        val all=rows(raw)
        if(all.isEmpty()) return null
        val result=mutableListOf<String>()
        for(row in all) {
            val item=record(row) ?: return null
            if(item.id.startsWith("public:")) result+=row
            else if(!internalId.matches(item.id) || knownState(item.state)=="其他") return null
        }
        return result.joinToString("\n")
    }

    private fun knownState(state:String?)=when(state) {
        "mounted","mounted_ro","unmounted","checking","ejecting","removed","bad_removal",
        "shared","unknown","unmountable","nofs" -> state
        null -> "无"
        else -> "其他"
    }
    private fun ownerLabel(a:LocalVolume?)=when {
        a==null -> "无"
        a.primary -> "主卷"
        a.emulated -> "模拟卷"
        a.removable -> "可移除"
        else -> "不可移除"
    }
    private fun multiDiskKind(records:List<Target?>):String {
        if(records.size<=1) return ""
        val valid=records.filterNotNull()
        if(valid.size!=records.size) return "含异常行"
        val ids=valid.map { it.id }
        if(ids.distinct().size<ids.size) return "重复卷条目"
        val addrs=ids.mapNotNull { address(it) }
        if(addrs.size==ids.size) {
            val wholeKeys=addrs.map { addr ->
                val major=addr.substringBefore(':').toInt()
                val minor=addr.substringAfter(':').toInt()
                "$major:${minor and 0xf0}"
            }
            return if(wholeKeys.distinct().size==1) "同盘多分区" else "多盘/多LUN"
        }
        return ""
    }
    internal fun diagnose(listing:String,volumes:List<LocalVolume>):Diagnosis {
        val rows=rows(listing)
        val a=volumes.singleOrNull()
        val b=readOne(listing)
        val compatible=b?.let { device.matches(it.id) } == true
        val same=when {
            a?.uuid.isNullOrBlank() || b==null || b.uuid=="null" -> "待定"
            b.uuid.equals(a?.uuid,true) -> "一致"
            else -> "不同"
        }
        val type=when {
            b==null -> if(rows.isEmpty()) "无" else "行格式异常"
            compatible -> "SCSI"
            else -> "待核对 USB 归属"
        }
        val owner=ownerLabel(a)
        val multiRecords=if(rows.size>1) rows.map { record(it) } else emptyList()
        val multiKind=multiDiskKind(multiRecords)
        val line=if(volumes.size>1 || rows.size>1) {
            val aDesc=if(volumes.isEmpty()) "无" else volumes.take(4).joinToString(", ") {
                "${knownState(it.state)}·${ownerLabel(it)}·${shape(it.uuid)}"
            }
            val bDesc=if(rows.isEmpty()) "无" else rows.take(4).joinToString(", ") { rawRow ->
                val r=record(rawRow)
                if(r==null) "行格式异常"
                else "${knownState(r.state)}·${if(device.matches(r.id)) "SCSI" else "其他"}·${shape(r.uuid)}"
            }
            val suffix=if(multiKind.isNotEmpty()) " · $multiKind" else ""
            "Android ${volumes.size} [$aDesc] / Shizuku ${rows.size} [$bDesc]$suffix"
        } else {
            "Android ${volumes.size} · ${knownState(a?.state)} · $owner · ${shape(a?.uuid)}"+
                " / Shizuku ${rows.size} · ${knownState(b?.state)} · $type · ${shape(b?.uuid)} · UUID $same"
        }
        fun result(reason:String,tip:String)=Diagnosis(line,reason,tip)
        val noAction="未请求弹出。请复制本次日志，保留接线直到系统读写结束。"
        val multiTip=when(multiKind) {
            "同盘多分区" -> "检测到同一张 SD 卡有多个分区（如电脑/Mac 格式化带的隐藏 EFI 分区）。请备份照片后在相机内格式化 SD 卡，请勿强制弹出。"
            else -> "请拔线后在相机「设置 → USB → USB LUN 设置」从「多」改为「单」再重连；若已是「单」，请备份后在相机内格式化 SD 卡并拔掉扩展坞外设。"
        }
        return when {
            volumes.size>1 || rows.size>1 -> result("发现多条存储记录",multiTip)
            a==null && rows.isEmpty() -> result("手机和 Shizuku 都没看到外接卷","请查看手机是否显示了相机存储。不要格式化卡。")
            a==null -> result("Android 应用没有看到外接卷",noAction)
            rows.isEmpty() -> result("Shizuku 没有列出相机存储",noAction)
            b==null -> result("系统返回的卷信息格式不支持",noAction)
            !a.external -> result("Android 未将此卷标为可移动存储",noAction)
            !compatible -> result("需要核对卷与 USB 设备的对应关系",noAction)
            !mounted(a.state) || !mounted(b.state) -> result("系统尚未完成挂载",noAction)
            a.state!=b.state -> result("两边的挂载方式不一致",noAction)
            same=="待定" -> result("系统未提供完整的卷标识",noAction)
            same=="不同" -> result("两边的卷标识不同",noAction)
            !supported(a.uuid) || !supported(b.uuid) -> result("卷标识格式无法核对",noAction)
            else -> result("同一存储卷已核对","")
        }
    }
}

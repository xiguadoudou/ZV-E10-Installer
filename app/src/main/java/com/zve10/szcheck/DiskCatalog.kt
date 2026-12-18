package com.zve10.szcheck

/**
 * A successful empty sm list-disks baseline and a new, independently identified disk
 * are required when the OS hides both USB sysfs links and port attributes.
 * Missing output from a failed command is never a successful empty snapshot.
 */
internal class DiskCatalog(
    private val read:suspend (Array<String>)->String,
    private val disks:suspend ()->String?,
    private val log:(String)->Unit
) {
    private data class Table(val stats:Map<String,String>?, val partitions:Map<String,String>?)
    private var before:Table?=null
    private var androidEmpty=false
    private var prepared=false

    private fun fail(message:String):Nothing =
        throw LinkError(message,"没有弹出任何存储。请复制日志，等系统读写结束后再安全弹出。")

    private suspend fun snapshot():Table {
        suspend fun rows(stats:Boolean):Map<String,String>? {
            val path=if(stats) "/proc/diskstats" else "/proc/partitions"
            val numbers=if(stats) 2 else 3
            val pattern="^[[:space:]]*([0-9]+[[:space:]]+){$numbers}sd[a-z]{1,3}[0-9]*([[:space:]]|${'$'})"
            return ScsiTable.parse(read(arrayOf("/system/bin/grep","-E",pattern,path)),stats)
        }
        return Table(rows(true),rows(false))
    }

    suspend fun prepare() {
        check(!prepared)
        prepared=true
        val android=disks()
        if(diskRows(android).isNotEmpty()) fail("接线前系统已经列出外接磁盘")
        androidEmpty=android!=null && android.all { it in " \t\r\n" }
        before=snapshot()
        fun status(table:Map<String,String>?)=if(table==null) "不可用" else "可读"
        log("接线前 · 外接磁盘列表 ${if(androidEmpty) "为空" else "不可确认"}"+
            " · 分区表 ${status(before?.partitions)} · 读写计数表 ${status(before?.stats)}")
    }
    private fun diskRows(raw:String?)=raw?.let { Pairing.rows(it) }.orEmpty()

    data class Result(val android:Boolean,val delta:Boolean,val present:Boolean,val via:String,val liveStats:Boolean=false) {
        fun independent(usb:Boolean)=android && (delta || usb && present)
    }

    suspend fun checkDisk(candidate:ScsiDisk,verbose:Boolean):Result {
        val baseline=before ?: return Result(false,false,false,"")
        val list=diskRows(disks())
        if(list.size>1) fail("系统列出了多块外接磁盘")
        val id=list.singleOrNull()
        val whole=if(id?.startsWith("disk:")==true) Pairing.address("public:"+id.removePrefix("disk:")) else null
        if(whole!=null && whole!=candidate.whole) fail("系统整盘号与挂载分区不属于同一块盘")
        if(id!=null && whole==null) fail("不能核对系统整盘编号")
        val android=androidEmpty && whole==candidate.whole
        val now=snapshot()
        val marks=mutableListOf<String>()
        var added=false
        fun compare(label:String,old:Map<String,String>?,live:Map<String,String>?) {
            if(live==null) return
            if(!ScsiTable.confirms(live,candidate)) fail("$label 与挂载记录冲突或存在额外分区")
            if(old!=null) {
                if(!ScsiTable.newDisk(old,live,candidate)) fail("$label 未能确认只有相机磁盘新增")
                added=true
                marks.add("$label 新增匹配")
            } else marks.add("$label 当前匹配")
        }
        compare("分区表",baseline.partitions,now.partitions)
        compare("计数表",baseline.stats,now.stats)
        if(marks.isEmpty()) {
            val part=read(arrayOf("/system/bin/cat","/sys/class/block/${candidate.part}/dev")).trim()
            val disk=read(arrayOf("/system/bin/cat","/sys/class/block/${candidate.name}/dev")).trim()
            if((part.isNotEmpty() && part!=candidate.address) || (disk.isNotEmpty() && disk!=candidate.whole))
                fail("系统设备节点编号与挂载记录不一致")
            if(part.isNotEmpty() && disk.isNotEmpty()) marks.add("内核设备号匹配")
        }
        val via=marks.joinToString(" · ")
        if(verbose) log("整盘 ${candidate.whole} · 系统磁盘列表 ${if(android) "唯一新增匹配" else "未确认"}"+
            " · ${via.ifEmpty { "内核表不可确认" }}")
        return Result(android,added,marks.isNotEmpty(),via,now.stats!=null)
    }
}

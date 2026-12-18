package com.zve10.szcheck

/** Resolve the physical whole disk from system evidence. Do not calculate it from the volume ID. */
internal class DiskBinding(
    private val read:suspend (Array<String>) -> String,
    private val report:suspend () -> String,
    private val log:(String) -> Unit,
    disks:suspend () -> String? = { null }
) {
    private val catalog=DiskCatalog(read,disks,log)
    suspend fun prepare() = catalog.prepare()

    private data class Proof(val node:Node,val target:Target,val block:UsbBlock?,
                             val source:String,val partition:String?,val address:String?,val usbCheck:String,
                             val disk:String,val whole:String?,val evidence:DiskCatalog.Result?,val usbReport:Boolean,
                             val physicalUsbPath:String?) {
        override fun toString()="Proof(redacted)"
    }
    private var first:Proof?=null
    private var verified=false
    private enum class Round { ORIGINAL, REBINDING, REMOUNT, STOPPED }
    private var round=Round.ORIGINAL

    private fun fail(reason:String):Nothing =
        throw LinkError(reason,"未请求弹出。请复制日志，保持接线直到手机完成读写。")

    private suspend fun nodeProof(node:Node,block:UsbBlock,usbAddress:String):String? {
        val link=read(arrayOf("/system/bin/readlink","/sys/dev/char/$usbAddress"))
        if(link.isNotEmpty()) {
            if(!UsbTree.matches(node,link,block)) fail("存储设备与本次 USB 连接不一致")
            return "USB 设备路径"
        }
        // Only the validated port component is inserted, never the raw link or a filesystem label.
        val base="/sys/bus/usb/devices/${block.port}"
        if(!UsbTree.matches(node,block.usbPath,block)) fail("磁盘不属于相机所在 USB 总线")
        val attrs=read(arrayOf("/system/bin/cat","$base/busnum","$base/devnum",
            "$base/idVendor","$base/idProduct")).trim()
        if(attrs.isEmpty()) return null
        val fields=attrs.lines()
        if(fields.size!=4) fail("系统未提供 USB 设备路径或端口信息")
        val bus=node.path.substringAfterLast("usb/").substringBefore('/').toInt()
        val dev=node.path.substringAfterLast('/').toInt()
        if(!UsbTree.matches(node,block.usbPath,block) || fields[0]!=bus.toString() ||
            fields[1]!=dev.toString() || !fields[2].equals("054c",true) || !fields[3].equals("0d95",true))
            fail("存储端口与本次相机不一致")
        return "USB 端口与设备号"
    }

    private suspend fun inspect(node:Node,target:Target,verbose:Boolean):Proof {
        if(!Pairing.validCandidate(target)) fail("卷标识未通过复核")
        val usb=UsbTree.charAddress(node) ?: fail("Android USB 节点格式无法核对")
        val mount=read(arrayOf("/system/bin/grep","-E",
            "^[0-9]+ [0-9]+ [0-9]+:[0-9]+ / /mnt/media_rw/[^/ ]+ ","/proc/self/mountinfo"))
        val kernel=MountInfo.address(mount,target)
        val declared=Pairing.address(target.id)
        if(verbose) log(when {
            kernel!=null -> "原始挂载点与公开卷匹配 · 块设备 $kernel"
            mount.isBlank() -> "未读到原始挂载点，继续核对存储路径"
            else -> "原始挂载信息格式不同，需独立核对系统映射"
        })
        if(kernel!=null && declared!=null && kernel!=declared)
            fail("原始挂载点与卷编号指向不同设备")
        if(mount.isNotBlank() && mount.trimEnd().lines().size!=1)
            fail("系统报告了多个原始挂载点")
        if(mount.isNotBlank() && kernel==null) {
            val line=mount.trimEnd().split(' ')
            val separator=line.indexOf("-")
            val source=line.getOrNull(separator+2)
            if(separator<6 || line.size!=separator+4 ||
                !line[4].equals("/mnt/media_rw/"+target.uuid,true) ||
                (declared!=null && declared!=line[2]) ||
                (source!=null && source.startsWith("/dev/block/vold/") && source!="/dev/block/vold/"+target.id))
                fail("系统原始挂载记录与相机存储不一致")
        }
        // Nonstandard names are opaque. Only an exact mount record or Android's
        // explicit volume-to-disk mapping can resolve them.
        val address=kernel ?: declared
        val candidate=if(kernel!=null && declared==kernel) ScsiTable.expected(kernel) else null
        val evidence=candidate?.let { catalog.checkDisk(it,verbose) }
        var source="块设备链接"
        var partitionLink=address?.let { read(arrayOf("/system/bin/readlink","/sys/dev/block/$it")) }.orEmpty()
        if(partitionLink.isBlank() && candidate!=null && evidence?.present==true) {
            source="分区设备路径"
            partitionLink=read(arrayOf("/system/bin/readlink","/sys/class/block/${candidate.part}"))
            if(partitionLink.isBlank()) {
                source="整盘设备路径"
                partitionLink=read(arrayOf("/system/bin/readlink","/sys/class/block/${candidate.name}"))
            }
            if(partitionLink.isBlank()) {
                source="整盘链接"
                val raw=read(arrayOf("/system/bin/readlink","/sys/block/${candidate.name}"))
                partitionLink=if(raw.startsWith("../devices/")) "../"+raw else raw
            }
        }
        val partition=UsbTree.normalize(partitionLink)
        var block=if(partitionLink.isNotBlank()) UsbTree.block(partitionLink)
            ?: fail("块设备路径未指向可核实的 USB 接口") else null
        if(block!=null && candidate!=null) {
            val expectedLeaf=if(source=="整盘设备路径" || source=="整盘链接") candidate.name else candidate.part
            if(block.disk!=candidate.name || partition?.substringAfterLast('/')!=expectedLeaf)
                fail("块设备链接指向其他分区或整盘")
        }

        var check=block?.let { nodeProof(node,it,usb) }
        var usbReported=false
        if(block==null || check==null || (kernel==null && mount.isNotBlank())) {
            if(verbose) log("正在核对 Android 存储服务的卷与磁盘记录")
            val data=report()
            val summary=candidate?.let { UsbReport.inspect(data,target,it.whole,it.name) }
            if(summary?.conflict==true) fail("存储报告冲突 · "+summary.reason)
            if(verbose && summary!=null) log("系统报告 · "+summary.reason)
            usbReported=summary?.verified==true
            val path=summary?.path ?: MountReport.wholePath(data,target)
            if(path!=null) {
                val actual=UsbTree.block(path) ?: fail("系统磁盘路径未指向 USB 存储接口")
                if(actual.wholePath!=UsbTree.normalize(path)) fail("系统未返回整盘路径")
                if((block!=null && block!=actual) || (candidate!=null && candidate.name!=actual.disk))
                    fail("系统存储服务与块设备归属不一致")
                block=actual
                check=nodeProof(node,actual,usb)
                usbReported=true
                source="Android 存储服务"
            } else if(kernel==null) {
                fail("无法确认原始挂载点与 USB 磁盘的对应关系")
            }
        }
        // Only nodeProof can corroborate the USB ancestor against the live USB node.
        // A matching disk delta alone can never supply a physical remount anchor.
        val physicalUsbPath=if(check!=null) block?.usbPath else null
        if(check==null) {
            // CheckRun requires a clean USB/volume baseline and exactly one authorized
            // Sony mass-storage device throughout. This alternative additionally binds
            // the original raw mount to the sole new Android disk and independent Linux
            // evidence. No missing, ambiguous or contradictory result is counted as a match.
            if(candidate==null || evidence?.independent(usbReported)!=true) {
                if(verbose) log("独立核对 · 唯一新增系统盘 ${evidence?.android==true} · 内核新增匹配 ${evidence?.delta==true} · USB 报告 $usbReported")
                fail("缺少能证明卷归属的磁盘记录或 USB 端口信息")
            }
            source="系统唯一新增磁盘"
            check=if(evidence.delta) "接线前后分区与整盘匹配" else "USB 类型及当前分区匹配"
        }
        val name=block?.disk ?: candidate?.name ?: fail("未确认实际整盘")
        return Proof(node,target,block,source,partition,address,check,name,candidate?.whole,evidence,
            usbReported,physicalUsbPath)
    }

    suspend fun bind(node:Node,target:Target) {
        verified=false
        val active=round
        if(active!=Round.ORIGINAL && active!=Round.REMOUNT) fail("本次存储归属核对已停止")
        val original=first
        try {
            val current=inspect(node,target,original==null)
            if(round!=active || first!==original) fail("存储核对状态已变化")
            if(original!=null) {
                if(current!=original) fail("等待期间存储卷或 USB 归属已变化")
                log("已复核原存储卷与相机 USB 接口")
                verified=true
            } else {
                first=current
                log("${current.source} · ${current.usbCheck} · 已定位相机整盘")
            }
        } finally {
            if(active==Round.REMOUNT && !verified) {
                round=Round.STOPPED
                first=null
            }
        }
    }

    /** Consume the original proof once. Reuse the pre-attachment disk baseline, but
     * never reuse the old SCSI address, counters or final verification for a remount. */
    suspend fun bindRemount(node:Node,original:Target,target:Target) {
        val prior=first
        val eligible=round==Round.ORIGINAL && verified
        round=if(eligible) Round.REBINDING else Round.STOPPED
        first=null
        verified=false
        pinned=null
        procAddress=null
        width=0
        try {
            if(!eligible || prior==null) fail("原存储未通过两次核对，或已尝试过收尾")
            if(prior.node!=node || !Pairing.validCandidate(original) ||
                prior.target.copy(uuid=original.uuid)!=original || !prior.target.uuid.equals(original.uuid,true))
                fail("原 USB 设备或存储卷与首次核对不一致")
            if(!Pairing.validCandidate(target) || !target.uuid.equals(prior.target.uuid,true) ||
                target.state!=prior.target.state) fail("重新挂载的卡或挂载方式已变化")
            val path=prior.physicalUsbPath ?: fail("首次挂载缺少可复核的 USB 路径，已停止收尾")
            val next=inspect(node,target,true)
            if(next.physicalUsbPath!=path) fail("无法确认重新挂载的存储仍属于原相机 USB 路径")
            log("已核对原相机 USB 路径、存储卡标识和挂载方式，重新观察整盘读写")
            if(round!=Round.REBINDING) fail("收尾核对状态已变化")
            first=next
            round=Round.REMOUNT
        } finally {
            if(round==Round.REBINDING) round=Round.STOPPED
        }
    }

    private enum class Source(val title:String) {
        PROC("内核磁盘计数表（diskstats）"), CLASS("设备计数文件（class/stat）"),
        BLOCK("整盘计数文件（block/stat）")
    }
    private var pinned:Source?=null
    private var procAddress:String?=null
    private var width=0

    private suspend fun sample(proof:Proof,source:Source):List<Long>? {
        val disk=proof.disk
        if(source==Source.CLASS) return parseStats(read(arrayOf("/system/bin/cat","/sys/class/block/$disk/stat")))
        if(source==Source.BLOCK) return parseStats(read(arrayOf("/system/bin/cat","/sys/block/$disk/stat")))
        val row=read(arrayOf("/system/bin/grep","-E",
            "^[[:space:]]*[0-9]+[[:space:]]+[0-9]+[[:space:]]+$disk[[:space:]]","/proc/diskstats"))
        if(row.isBlank()) return null
        val line=row.trim()
        val fields=line.split(Regex("[ \t]+"),limit=4)
        if(line.any { it=='\r' || it=='\n' } || fields.size!=4 || fields[2]!=disk ||
            !Regex("[1-9][0-9]{0,3}").matches(fields[0]) || !Regex("0|[1-9][0-9]{0,6}").matches(fields[1]))
            fail("整盘计数表的设备记录不唯一或格式异常")
        val key=fields[0]+":"+fields[1]
        if((proof.whole!=null && key!=proof.whole) || (procAddress!=null && procAddress!=key))
            fail("读写计数来自其他磁盘")
        val values=parseStats(fields[3]) ?: fail("内核磁盘计数表的字段格式不支持")
        procAddress=key
        return values
    }

    suspend fun counters(target:Target):List<Long> {
        val proof=first?.takeIf { it.target==target } ?: fail("尚未确认相机磁盘")
        val chosen=pinned
        if(chosen!=null) {
            val values=sample(proof,chosen) ?: fail("原计数来源已不可读 · ${chosen.title}")
            if(values.size!=width) fail("整盘计数格式发生变化")
            return values
        }
        // If this exact disk already appeared in the readable kernel table, prefer
        // that source. Once selected, never splice samples from different sources.
        val order=if(proof.evidence?.liveStats==true) listOf(Source.PROC,Source.CLASS,Source.BLOCK)
            else listOf(Source.CLASS,Source.PROC,Source.BLOCK)
        for(source in order) {
            val values=sample(proof,source) ?: continue
            width=values.size
            pinned=source
            log("整盘读写采样 · 已选用${source.title} · $width 项 · 当前在途 ${values[8]}")
            return values
        }
        fail("无法读取整盘读写计数，未请求弹出")
    }

    fun requireVerified(target:Target) {
        if(!verified || first?.target!=target || !Pairing.validCandidate(target))
            fail("未完成两次相机存储归属核对")
    }
}

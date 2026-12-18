package com.zve10.szcheck

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ThreadLocalRandom

data class CameraInfo(val model:String, val firmware:String)

// The three fixed information requests used by Sony-PMCA-RE's "info" operation.
// Only the current version is reported. No caller-supplied command, payload,
// mode switch, firmware file or storage write can enter this transport.
private enum class InfoStep(val label:String, val group:Int, val request:Int) {
    MODEL("机型",1,1), INIT("版本查询初始化",0,1), CURRENT("当前固件",0,0x20);

    val capacity get()=if(this==MODEL) 8192 else 512
    fun message():ByteArray {
        val b=ByteBuffer.allocate(if(this==MODEL) 8192 else 32).order(ByteOrder.LITTLE_ENDIAN)
        if(this==MODEL) b.putShort(4,1)
        else b.putShort(4,0x100).putShort(6,request.toShort())
        return b.array()
    }
}

private fun ByteArray.le()=ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
private fun ByteBuffer.u16(offset:Int)=getShort(offset).toInt() and 0xffff
private fun checkInfo(ok:Boolean,error:String) {
    if(!ok) throw LinkError(error)
}

private class InfoReader(
    private val send:(ByteArray)->Int, private val receive:(ByteArray)->Int,
    private val guard:()->Unit, private val log:(String)->Unit,
    private val recoverHalt:(Boolean)->Boolean, private val pauseMs:(Long)->Unit
) {
    private var serialTag=ThreadLocalRandom.current().nextInt()

    private val waits=longArrayOf(100,200,400,800)

    private fun clear(input:Boolean,title:String) {
        guard()
        checkInfo(recoverHalt(input),"$title · 没有确认端点停顿已解除，停止传输")
        log("$title · 已解除原端点 STALL，核对本次命令状态")
        guard()
    }

    // BOT 6.7. A stalled data pipe can still have a CSW outstanding. Read it
    // before REQUEST SENSE. A CSW stall only permits one additional status read.
    private fun status(title:String,tag:Int,capacity:Int,inline:ByteArray?=null):Pair<Int,Int> {
        val csw=inline ?: ByteArray(13)
        if(inline==null) {
            var n=receive(csw)
            if(n<0) {
                log("$title · CSW 接收 $n/13")
                clear(true,title)
                n=receive(csw)
            }
            checkInfo(n==13,"$title · 状态长度异常（$n/13）")
        }
        val s=csw.le()
        checkInfo(s.int==0x53425355 && s.int==tag,"$title · 返回标签不匹配")
        val residue=s.int
        val code=s.get().toInt() and 255
        checkInfo(residue in 0..capacity,"$title · 状态剩余量超出范围")
        checkInfo(code==0 || code==1,"$title · 传输阶段错误（$code）")
        return code to residue
    }

    // Fixed standard SCSI REQUEST SENSE, no serial number or raw payload in logs.
    private fun verifyBusy(title:String) {
        guard()
        val tag=serialTag++
        val cbw=ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x43425355).putInt(tag).putInt(18)
            .put(0x80.toByte()).put(0).put(6).put(byteArrayOf(3,0,0,0,18,0)).array()
        checkInfo(send(cbw)==31,"$title · 无法请求错误状态")
        val data=ByteArray(18)
        val n=receive(data)
        if(n<0) clear(true,"REQUEST SENSE")
        val inline=n==13 && data.le().int==0x53425355
        val (code,left)=status("REQUEST SENSE",tag,18,if(inline) data else null)
        checkInfo(!inline && code==0 && n in 8..18 && n+left==18,"$title · 无法核对错误状态")
        fun byte(i:Int)=data[i].toInt() and 255
        val kind=byte(0) and 127
        val details=when(kind) {
            0x70,0x71 -> {
                checkInfo(n>=14 && byte(7)>=6,"$title · 错误状态字段不完整")
                listOf(byte(2) and 15,byte(12),byte(13))
            }
            0x72,0x73 -> listOf(byte(1) and 15,byte(2),byte(3))
            else -> throw LinkError("$title · 相机错误状态格式未知")
        }
        val triple=details.joinToString("/") { it.toString(16).uppercase().padStart(2,'0') }
        log("$title · REQUEST SENSE $triple")
        if(kind in listOf(0x70,0x72) && details==listOf(9,0x81,0x81)) return
        throw LinkError("$title · 相机拒绝查询（$triple）")
    }

    private fun exchange(step:InfoStep,input:Boolean,buffer:ByteArray):Int {
        val n=buffer.size
        val title=step.label+if(input) " · 应答" else " · 请求"
        for(attempt in 0..waits.size) {
            guard()
            if(input) buffer.fill(0)
            val tag=serialTag++
            val header=ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x43425355).putInt(tag).putInt(n)
                .put(if(input) 0x80.toByte() else 0.toByte()).put(0).put(12)
                .put(0x7a).putInt(step.group).array()
            checkInfo(send(header)==31,"$title · 命令头发送不完整")
            val used=if(input) receive(buffer) else send(buffer)
            if(used<0) {
                log("$title · 数据阶段 $used/$n，核对原端点")
                clear(input,title)
            } else checkInfo(used<=n && (input || used==n),"$title · 数据传输长度异常（$used/$n）")
            val inline=input && used==13 && buffer.le().int==0x53425355
            val (result,residue)=status(title,tag,n,if(inline) buffer else null)
            if(result==0) {
                checkInfo(!inline && used>=0 && residue==n-used,
                    "$title · 数据与成功状态不符（$used/$n，剩余 $residue）")
                return used
            }
            log("$title · CSW 状态 1 · 剩余 $residue 字节")
            verifyBusy(title)
            checkInfo(attempt<waits.size,"$title · 相机持续忙，已停止重试")
            val wait=waits[attempt]
            log("$title · 相机忙，等待 $wait ms 后只重试本阶段（${attempt+1}/${waits.size}）")
            pauseMs(wait)
        }
        throw LinkError("$title · 查询未完成")
    }

    private fun response(step:InfoStep):ByteArray {
        log("正在读取 · ${step.label}")
        exchange(step,false,step.message())
        // Give the camera time to prepare its reply before polling.
        pauseMs(if(step==InfoStep.MODEL) 120L else 80L)
        val raw=ByteArray(step.capacity)
        try {
            val n=exchange(step,true,raw)
            val b=raw.le()
            val header=if(step==InfoStep.MODEL) 16 else 32
            checkInfo(n>=header,"${step.label} · 响应头不完整")
            val size=b.int
            log("${step.label} · 返回 $n 字节 · 正文 $size 字节")
            checkInfo(size in 0..(n-header),"${step.label} · 正文长度异常")
            if(step!=InfoStep.MODEL) {
                val version=b.u16(4)
                val id=b.u16(6)
                val status=b.u16(8)
                log("${step.label} · 协议 $version · 应答编号 $id · 结果 $status")
                checkInfo(status==1,"${step.label} · 相机未确认查询（$status）")
                // Some responses leave request-only fields at zero.
                checkInfo((version==0 || version==0x100) && (id==0 || id==step.request),
                    "${step.label} · 返回的协议或请求编号不一致")
            }
            return raw.copyOfRange(header,header+size)
        } finally { raw.fill(0) }
    }

    fun read():CameraInfo {
        val body=response(InfoStep.MODEL)
        try {
            // Skip private camera metadata and read only the bounded model field.
            checkInfo(body.size>=9,"机型信息不完整")
            val skip=body.le().int
            checkInfo(skip in 0..(body.size-9),"机型字段位置异常")
            val pos=9+skip
            val len=body[pos-1].toInt() and 255
            checkInfo(len in 1..64 && len<=body.size-pos,"机型字段长度异常")
            val model=String(body,pos,len,Charsets.US_ASCII).trimEnd(' ', '\u0000')
            checkInfo(model=="ZV-E10","机型与 ZV-E10 不符，已停止读取")
            log("机型已确认 · ZV-E10")
        } finally { body.fill(0) }
        val init=response(InfoStep.INIT)
        checkInfo(init.size>=20,"版本查询初始化信息不完整")
        val record=response(InfoStep.CURRENT)
        checkInfo(record.size>=8,"固件版本字段不完整")
        val b=record.le()
        val minor=b.u16(0)
        val major=b.u16(2)
        fun validBcd(n:Int) = n in 0..0x99 && (n and 15)<=9
        checkInfo(major>0 && validBcd(major) && validBcd(minor),"固件版本格式无效")
        val version=major.toString(16)+"."+minor.toString(16).padStart(2,'0')
        log("机身当前固件 · $version")
        return CameraInfo("ZV-E10",version)
    }
}

internal fun readCameraInfo(
    send:(ByteArray)->Int, receive:(ByteArray)->Int, guard:()->Unit, log:(String)->Unit,
    recoverHalt:(Boolean)->Boolean={false}, pauseMs:(Long)->Unit={ Thread.sleep(it) }
):CameraInfo=InfoReader(send,receive,guard,log,recoverHalt,pauseMs).read()

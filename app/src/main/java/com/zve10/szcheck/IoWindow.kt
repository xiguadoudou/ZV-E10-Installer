package com.zve10.szcheck

/**
 * Linux /proc/diskstats, after the three identity columns, or block/<disk>/stat.
 * The 9th field is a gauge, not a monotonically increasing counter.
 * https://docs.kernel.org/admin-guide/iostats.html
 */
internal class IoWindow {
    companion object {
        const val QUIET_MS=2500L
        const val LIMIT_MS=60000L
        private const val PENDING=8
        private val widths=setOf(11,15,17)
        private val operations=intArrayOf(0,1,2,4,5,6,11,12,13,15)
        private val timing=intArrayOf(3,7,9,10,14,16)
    }
    private var first:List<Long>?=null
    private var last:List<Long>?=null
    private var lastTime:Long?=null
    private var since:Long?=null
    private var samples=0
    private var streak=0
    private var peak=0L
    private var timeOnly=0
    private var gaps=0
    var current="正在采样"
        private set

    private fun invalid(reason:String):Nothing =
        throw LinkError(reason,"本轮计数无法连续核对，未请求弹出。请保持接线直到读写结束。")

    /** A late activity sample invalidates the prior quiet interval, even during the final check. */
    fun observe(raw:List<Long>,now:Long,confirming:Boolean=false):Boolean {
        val v=raw.toList()
        if(v.size !in widths || v.any { it<0L }) invalid("磁盘计数格式不完整")
        val old=last
        if(old!=null && old.size!=v.size) invalid("磁盘计数字段数发生变化")
        if(old!=null && operations.any { it<v.size && v[it]<old[it] })
            invalid("磁盘活动计数回退，可能发生重新挂载")
        val elapsed=lastTime?.let { now-it } ?: 0L
        if(elapsed<0L) invalid("采样时间异常")
        val gap=elapsed>if(confirming) 8000L else 2000L
        if(gap) gaps++
        fun changed(i:Int)=old!=null && i<v.size && old[i]!=v[i]
        val read=changed(0)||changed(1)||changed(2)
        val write=changed(4)||changed(5)||changed(6)
        val discard=changed(11)||changed(12)||changed(13)
        val flush=changed(15)
        val active=read || write || discard || flush
        val pending=v[PENDING]
        val timed=timing.any { changed(it) }
        val timingAlone=!active && old?.get(PENDING)==0L && pending==0L && timed
        if(timingAlone) timeOnly++
        peak=maxOf(peak,pending)
        if(pending!=0L) {
            since=null
            streak=0
        } else if(since==null || active || gap) {
            since=now
            streak=1
        } else streak++
        if(first==null) first=v
        last=v
        lastTime=now
        samples++
        current=when {
            pending>0L -> "仍有 $pending 个请求未完成"
            write -> "检测到写入，正在等待"
            discard -> "检测到块丢弃，正在等待"
            flush -> "检测到缓存刷新，正在等待"
            read -> if(changed(2)) "检测到读取，正在等待" else "读取请求计数有变化"
            gap -> "采样间隔较长，重新确认空闲"
            else -> "当前无在途请求，正在确认连续空闲"
        }
        val start=since ?: return false
        return streak>=4 && now-start>=QUIET_MS
    }

    /** Only activity deltas are logged. Do not log cumulative device history. */
    fun summary():String {
        val a=first ?: return "尚无有效样本"
        val b=last ?: return "尚无有效样本"
        fun delta(n:Int)=b[n]-a[n]
        return buildString {
            append("$samples 次采样 · 读 +${delta(0)} 次 / +${delta(2)} 扇区")
            append(" · 写 +${delta(4)} 次 / +${delta(6)} 扇区")
            if(delta(1)>0 || delta(5)>0) append(" · 读写合并 +${delta(1)} / +${delta(5)}")
            if(b.size>=15) append(" · 丢弃 +${delta(11)} 次 / +${delta(13)} 扇区 · 合并 +${delta(12)}")
            if(b.size>=17) append(" · 刷新 +${delta(15)} 次")
            append(" · 在途 ${b[PENDING]}，峰值 $peak")
            if(timeOnly>0) append(" · 仅计时项变化 $timeOnly 次")
            if(gaps>0) append(" · 采样间隔过长 $gaps 次")
        }
    }
}

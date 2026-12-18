package com.zve10.szcheck

internal data class ScsiDisk(val address:String, val part:String, val whole:String, val name:String)

/** Static device numbers give a candidate only. Corroborate it with a live kernel table. */
internal object ScsiTable {
    private val addressPattern=Regex("""([1-9][0-9]{0,3}):(0|[1-9][0-9]{0,6})""")
    private val diskPattern=Regex("""(sd[a-z]{1,3})([1-9][0-9]{0,2})?""")
    private val unsigned=Regex("""0|[1-9][0-9]{0,19}""")
    private val columns=Regex("[ \t]+")

    private fun numbers(address:String):Pair<Int,Int>? {
        val match=addressPattern.matchEntire(address) ?: return null
        val major=match.groupValues[1].toInt()
        val minor=match.groupValues[2].toInt()
        if(major>4095 || minor>1048575) return null
        return major to minor
    }

    fun expected(address:String):ScsiDisk? {
        val (major,minor)=numbers(address) ?: return null
        if(minor>255) return null
        val group=when(major) {
            8 -> 0
            in 65..71 -> major-64
            in 128..135 -> major-120
            else -> return null
        }
        val diskNumber=group*16+minor/16
        val prefix=if(diskNumber<26) "" else ('a'+(diskNumber/26-1)).toString()
        val disk="sd"+prefix+('a'+diskNumber%26)
        val partition=minor%16
        return ScsiDisk(address,if(partition==0) disk else disk+partition,"$major:"+(minor-partition),disk)
    }

    private fun diskOf(name:String):String? {
        val fields=diskPattern.matchEntire(name)?.groupValues ?: return null
        if(fields[2].isNotEmpty() && fields[2].toInt()>255) return null
        return fields[1]
    }

    /** Input is prefiltered to sd rows. Empty output is not proof of an empty inventory. */
    fun parse(text:String,stats:Boolean):Map<String,String>? {
        val lines=text.replace("\r\n","\n").removeSuffix("\n")
        if(lines.isEmpty() || '\r' in lines) return null
        val table=linkedMapOf<String,String>()
        val names=mutableSetOf<String>()
        for(line in lines.split('\n')) {
            val fields=line.trim(' ','\t').split(columns)
            if(stats) {
                if(fields.size !in setOf(14,18,20)) return null
            } else if(fields.size!=4) return null
            val key=fields[0]+":"+fields[1]
            val name=fields[if(stats) 2 else 3]
            if(numbers(key)==null || diskOf(name)==null || key in table || !names.add(name)) return null
            val counters=if(stats) fields.subList(3,fields.size) else fields.subList(2,3)
            if(counters.any { !unsigned.matches(it) || it.toULongOrNull()==null }) return null
            table[key]=name
        }
        return table
    }

    fun confirms(table:Map<String,String>,disk:ScsiDisk):Boolean {
        if(expected(disk.address)!=disk || table[disk.address]!=disk.part || table[disk.whole]!=disk.name)
            return false
        val names=mutableSetOf<String>()
        for((key,name) in table) {
            val parent=diskOf(name) ?: return false
            if(numbers(key)==null || !names.add(name)) return false
            if(parent==disk.name && key!=disk.whole && key!=disk.address) return false
        }
        return true
    }

    fun newDisk(before:Map<String,String>,after:Map<String,String>,disk:ScsiDisk):Boolean {
        if(!confirms(after,disk)) return false
        val added=setOf(disk.whole,disk.address)
        return before.keys.none { it in added } && (after - added)==before
    }
}

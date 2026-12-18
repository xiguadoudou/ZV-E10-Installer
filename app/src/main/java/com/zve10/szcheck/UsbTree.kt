package com.zve10.szcheck

internal data class UsbBlock(
    val usbPath: String, val port: String, val disk: String, val wholePath: String
) {
    override fun toString() = "UsbBlock(redacted)"
}

/** Compare independent Linux /sys/dev/{char,block} links. No path lookup or command execution. */
internal object UsbTree {
    private val usbfs = Regex("/dev/bus/usb/([0-9]{3})/([0-9]{3})")
    private val component = Regex("[A-Za-z0-9_@+.,:-]{1,255}")
    private val rootHub = Regex("usb([1-9][0-9]{0,2})")
    private val portName = Regex("[1-9][0-9]{0,2}-[1-9][0-9]{0,2}(?:[.][1-9][0-9]{0,2}){0,5}")
    private val diskName = Regex("sd[a-z]{1,3}")
    private val partNumber = Regex("[1-9][0-9]{0,2}")
    private val scsiAddress = Regex("([0-9]{1,10}):([0-9]{1,10}):([0-9]{1,10}):([0-9]{1,10})")

    private fun address(node: Node): Pair<Int, Int>? {
        if (node.pid != MSC && node.pid != SERVICE) return null
        val fields = usbfs.matchEntire(node.path)?.groupValues ?: return null
        val bus = fields[1].toInt()
        val device = fields[2].toInt()
        // Address 1 belongs to the root hub, not a downstream camera.
        if (bus !in 1..255 || device !in 2..127) return null
        return bus to device
    }

    fun charAddress(node: Node):String? = if(node.pid==MSC) locationAddress(node) else null

    fun locationAddress(node: Node): String? {
        val (bus, device) = address(node) ?: return null
        return "189:" + ((bus - 1) * 128 + device - 1)
    }

    // Resolve only a device itself, never an interface, partition or root hub.
    fun location(node:Node,raw:String):String? {
        val (bus,_)=address(node) ?: return null
        val path=normalize(raw) ?: return null
        val parts=path.split('/')
        val root=parts.indices.singleOrNull { rootHub.matches(parts[it]) } ?: return null
        if(parts[root]!="usb$bus") return null
        val last=parts.last()
        if(!portName.matches(last) || last.substringBefore('-')!=bus.toString()) return null
        val ports=last.substringAfter('-').split('.')
        if(ports.any { it.toInt() !in 1..255 } || root+ports.size!=parts.lastIndex) return null
        for(i in ports.indices) {
            if(parts[root+i+1]!="$bus-"+ports.take(i+1).joinToString(".")) return null
        }
        return path
    }

    /** readlink -f or a raw link from /sys/dev/{char,block}. Never collapse embedded traversal. */
    fun normalize(raw: String): String? {
        if (raw.length !in 1..4096) return null
        val line = (if (raw.endsWith("\r\n")) raw.dropLast(2) else raw.removeSuffix("\n"))
            .removeSuffix("/")
        val tail = when {
            line.startsWith("/sys/devices/") -> line.removePrefix("/sys/devices/")
            line.startsWith("../../devices/") -> line.removePrefix("../../devices/")
            else -> return null
        }
        if (tail.split('/').any { it == "." || it == ".." || !component.matches(it) }) return null
        return "/sys/devices/" + tail
    }

    fun block(raw: String): UsbBlock? {
        val path = normalize(raw) ?: return null
        val parts = path.split('/')
        val hub = parts.indices.singleOrNull { rootHub.matches(parts[it]) } ?: return null
        val bus = parts[hub].drop(3)
        if (bus.toInt() !in 1..255) return null
        val marker = parts.indices.singleOrNull { parts[it] == "block" } ?: return null
        if (parts.size - marker !in 2..3 || marker < hub + 6) return null
        val disk = parts[marker + 1]
        if (!diskName.matches(disk)) return null
        val partition = parts.getOrNull(marker + 2)
        if (partition != null) {
            if (!partition.startsWith(disk)) return null
            val suffix = partition.removePrefix(disk)
            if (!partNumber.matches(suffix) || suffix.toInt() !in 1..255) return null
        }

        // Bind the complete SCSI chain to a single mass-storage interface.
        val scsi = scsiAddress.matchEntire(parts[marker - 1])?.groupValues ?: return null
        if (parts[marker - 2] != "target" + parts[marker - 1].substringBeforeLast(':') ||
            parts[marker - 3] != "host" + scsi[1]) return null
        val iface = marker - 4
        val port = parts[iface - 1]
        if (parts[iface] != port + ":1.0" || !portName.matches(port) || port.substringBefore('-') != bus)
            return null
        val chain = port.substringAfter('-').split('.')
        if (chain.size != iface - hub - 1) return null
        var expected = bus + "-"
        for ((index, number) in chain.withIndex()) {
            if (number.toInt() !in 1..255) return null
            if (index > 0) expected += "."
            expected += number
            if (parts[hub + 1 + index] != expected) return null
        }
        val usbPath = parts.take(iface).joinToString("/")
        return UsbBlock(usbPath, port, disk, parts.take(marker + 2).joinToString("/"))
    }

    fun matches(node: Node, usbLink: String, block: UsbBlock): Boolean {
        if(node.pid != MSC) return false
        val (bus, _) = address(node) ?: return false
        return normalize(usbLink) == block.usbPath &&
            block.port.substringBefore('-') == bus.toString() &&
            UsbTree.block(block.wholePath) == block
    }
}

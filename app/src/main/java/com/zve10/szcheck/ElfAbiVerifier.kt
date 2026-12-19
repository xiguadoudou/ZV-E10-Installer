package com.zve10.szcheck

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin port of `ZVE10-Plugin/tools/verify_elf_abi.py`.
 * Enforces Sony ZV-E10 (Gen 1) target constraints before caching or staging any `.so`:
 *  1. ELF32 little-endian dynamic shared object (`ET_DYN`, `EM_ARM`).
 *  2. `e_flags` is EABI5 (`0x05000000`) and NEVER has `EF_ARM_ABI_FLOAT_HARD` (`0x0400`).
 *  3. `.dynamic` lies inside a writable (`PF_W`) `PT_LOAD` segment.
 *  4. `DT_NEEDED` must not depend on `stdc++` or `gcc_s`.
 *  5. `.gnu.version_r` must not require any `GLIBC` version above `2.11.2`.
 *  6. `.dynsym` must not have strong undefined `zvp_*` / `_Z*` symbols or unversioned strong undefined symbols.
 */
internal object ElfAbiVerifier {
    private const val ET_DYN = 3
    private const val EM_ARM = 40
    private const val EF_ARM_EABI_MASK = 0xFF000000.toInt()
    private const val EF_ARM_EABI_VER5 = 0x05000000
    private const val EF_ARM_ABI_FLOAT_HARD = 0x00000400

    private const val PT_LOAD = 1
    private const val PF_W = 0x2

    private const val SHT_STRTAB = 3
    private const val SHT_DYNAMIC = 6
    private const val SHT_DYNSYM = 11
    private const val SHT_GNU_VERSYM = 0x6fffffff
    private const val SHT_GNU_VERNEED = 0x6ffffffe

    private const val DT_NULL = 0
    private const val DT_NEEDED = 1

    private const val STB_WEAK = 2
    private const val SHN_UNDEF = 0

    private val GLIBC_VER = Regex("""GLIBC_(\d+)\.(\d+)(?:\.(\d+))?""")

    private data class Section(
        val nameOffset: Int,
        val type: Int,
        val addr: Long,
        val offset: Int,
        val size: Int,
        val link: Int,
        val entSize: Int
    )

    private fun u16(b: ByteBuffer, off: Int): Int = b.getShort(off).toInt() and 0xffff
    private fun u32(b: ByteBuffer, off: Int): Long = b.getInt(off).toLong() and 0xffffffffL

    private fun readCString(bytes: ByteArray, start: Int, limit: Int): String {
        if (start < 0 || start >= limit || limit > bytes.size) return ""
        var end = start
        while (end < limit && bytes[end].toInt() != 0) end++
        return String(bytes, start, end - start, Charsets.US_ASCII)
    }

    internal fun isGlibcAboveLimit(versionName: String): Boolean {
        val m = GLIBC_VER.matchEntire(versionName) ?: return false
        val major = m.groupValues[1].toIntOrNull() ?: return false
        val minor = m.groupValues[2].toIntOrNull() ?: return false
        val patch = m.groupValues[3].toIntOrNull() ?: 0
        if (major != 2) return major > 2
        if (minor != 11) return minor > 11
        return patch > 2
    }

    /** Returns a list of ABI violation messages; empty list means all constraints passed. */
    fun check(bytes: ByteArray): List<String> {
        if (bytes.size < 52) return listOf("文件过小，不是有效的 ELF32 文件")
        if (bytes[0] != 0x7f.toByte() || bytes[1] != 'E'.code.toByte() ||
            bytes[2] != 'L'.code.toByte() || bytes[3] != 'F'.code.toByte()
        ) {
            return listOf("ELF 魔数无效")
        }
        val errors = mutableListOf<String>()
        if (bytes[4].toInt() != 1) errors.add("EI_CLASS 错误（期望 ELFCLASS32）")
        if (bytes[5].toInt() != 1) errors.add("EI_DATA 错误（期望小端 ELFDATA2LSB）")
        if (bytes[6].toInt() != 1) errors.add("EI_VERSION 错误")
        if (errors.isNotEmpty()) return errors

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val eType = u16(buf, 16)
        val eMachine = u16(buf, 18)
        val ePhoff = u32(buf, 28).toInt()
        val eShoff = u32(buf, 32).toInt()
        val eFlags = buf.getInt(36)
        val ePhentsize = u16(buf, 42)
        val ePhnum = u16(buf, 44)
        val eShentsize = u16(buf, 46)
        val eShnum = u16(buf, 48)

        if (eType != ET_DYN) errors.add("e_type 错误: $eType（期望 ET_DYN）")
        if (eMachine != EM_ARM) errors.add("e_machine 错误: $eMachine（期望 EM_ARM）")
        if ((eFlags and EF_ARM_EABI_MASK) != EF_ARM_EABI_VER5) {
            errors.add("e_flags EABI 版本异常: 0x${(eFlags.toLong() and 0xffffffffL).toString(16)}（期望 EABI5）")
        }
        if ((eFlags and EF_ARM_ABI_FLOAT_HARD) != 0) {
            errors.add("检测到 hard-float 标志位（目标机仅支持 soft-float）")
        }

        // Parse sections if present (header-only synthetic ELF with eShnum == 0 skips section checks only if no sections)
        val sections = mutableListOf<Section>()
        if (eShnum > 0) {
            if (eShentsize < 40 || eShoff < 0 || eShoff.toLong() + eShnum.toLong() * eShentsize > bytes.size) {
                errors.add("ELF 节表偏移或范围越界")
                return errors
            }
            for (i in 0 until eShnum) {
                val base = eShoff + i * eShentsize
                val sec = Section(
                    nameOffset = u32(buf, base).toInt(),
                    type = buf.getInt(base + 4),
                    addr = u32(buf, base + 12),
                    offset = u32(buf, base + 16).toInt(),
                    size = u32(buf, base + 20).toInt(),
                    link = u32(buf, base + 24).toInt(),
                    entSize = u32(buf, base + 36).toInt()
                )
                sections.add(sec)
            }
        }

        val dynSec = sections.firstOrNull { it.type == SHT_DYNAMIC }
        if (dynSec != null) {
            // Check .dynamic falls inside a writable PT_LOAD segment
            if (ePhnum > 0 && ePhentsize >= 32 && ePhoff >= 0 &&
                ePhoff.toLong() + ePhnum.toLong() * ePhentsize <= bytes.size
            ) {
                var inRw = false
                for (i in 0 until ePhnum) {
                    val pb = ePhoff + i * ePhentsize
                    val pType = buf.getInt(pb)
                    if (pType == PT_LOAD) {
                        val vaddr = u32(buf, pb + 8)
                        val memsz = u32(buf, pb + 20)
                        val pFlags = buf.getInt(pb + 24)
                        if (dynSec.addr >= vaddr && dynSec.addr < vaddr + memsz && (pFlags and PF_W) != 0) {
                            inRw = true
                            break
                        }
                    }
                }
                if (!inRw) errors.add(".dynamic 未落在可写 (PF_W) PT_LOAD 段中")
            }

            // Check DT_NEEDED against libstdc++ / libgcc_s
            val dynStr = sections.getOrNull(dynSec.link)?.takeIf { it.type == SHT_STRTAB }
            if (dynStr != null && dynSec.offset >= 0 && dynSec.offset + dynSec.size <= bytes.size &&
                dynStr.offset >= 0 && dynStr.offset + dynStr.size <= bytes.size
            ) {
                var pos = dynSec.offset
                val end = dynSec.offset + dynSec.size
                while (pos + 8 <= end) {
                    val tag = buf.getInt(pos)
                    val value = u32(buf, pos + 4).toInt()
                    pos += 8
                    if (tag == DT_NULL) break
                    if (tag == DT_NEEDED) {
                        val lib = readCString(bytes, dynStr.offset + value, dynStr.offset + dynStr.size)
                        if ("stdc++" in lib || "gcc_s" in lib) {
                            errors.add("不应动态依赖 $lib（相机兼容性风险）")
                        }
                    }
                }
            }
        }

        // Check .gnu.version_r (GLIBC <= 2.11.2)
        val verNeedSec = sections.firstOrNull { it.type == SHT_GNU_VERNEED }
        if (verNeedSec != null) {
            val strSec = sections.getOrNull(verNeedSec.link)?.takeIf { it.type == SHT_STRTAB }
            if (strSec != null && verNeedSec.offset >= 0 && verNeedSec.offset + verNeedSec.size <= bytes.size &&
                strSec.offset >= 0 && strSec.offset + strSec.size <= bytes.size
            ) {
                val high = linkedSetOf<String>()
                var vnPos = verNeedSec.offset
                val vnEnd = verNeedSec.offset + verNeedSec.size
                var guard = 0
                while (vnPos + 16 <= vnEnd && guard++ < 256) {
                    val vnCnt = u16(buf, vnPos + 2)
                    val vnAux = u32(buf, vnPos + 8).toInt()
                    val vnNext = u32(buf, vnPos + 12).toInt()
                    var auxPos = vnPos + vnAux
                    var auxGuard = 0
                    while (auxGuard < vnCnt && auxPos + 16 <= vnEnd) {
                        val vnaName = u32(buf, auxPos + 8).toInt()
                        val vnaNext = u32(buf, auxPos + 12).toInt()
                        val vname = readCString(bytes, strSec.offset + vnaName, strSec.offset + strSec.size)
                        if (isGlibcAboveLimit(vname)) high.add(vname)
                        if (vnaNext == 0) break
                        auxPos += vnaNext
                        auxGuard++
                    }
                    if (vnNext == 0) break
                    vnPos += vnNext
                }
                if (high.isNotEmpty()) {
                    errors.add("检测到超出相机 glibc 2.11.2 上限的版本符号依赖: ${high.sorted().joinToString(", ")}")
                }
            }
        }

        // Check .dynsym + .gnu.version for unresolved internal/unversioned strong symbols
        val dynSymSec = sections.firstOrNull { it.type == SHT_DYNSYM }
        val verSymSec = sections.firstOrNull { it.type == SHT_GNU_VERSYM }
        if (dynSymSec != null) {
            val strSec = sections.getOrNull(dynSymSec.link)?.takeIf { it.type == SHT_STRTAB }
            val symEnt = if (dynSymSec.entSize >= 16) dynSymSec.entSize else 16
            if (strSec != null && dynSymSec.offset >= 0 && dynSymSec.offset + dynSymSec.size <= bytes.size &&
                strSec.offset >= 0 && strSec.offset + strSec.size <= bytes.size
            ) {
                val symCount = dynSymSec.size / symEnt
                val hasVersym = verSymSec != null && verSymSec.offset >= 0 &&
                    verSymSec.offset + symCount * 2 <= bytes.size
                val internalUndef = linkedSetOf<String>()
                val unverStrong = linkedSetOf<String>()
                for (idx in 0 until symCount) {
                    val sb = dynSymSec.offset + idx * symEnt
                    val stName = u32(buf, sb).toInt()
                    val stInfo = bytes[sb + 12].toInt() and 0xff
                    val stShndx = u16(buf, sb + 14)
                    val bind = stInfo ushr 4
                    if (stShndx == SHN_UNDEF && stName > 0 && bind != STB_WEAK) {
                        val name = readCString(bytes, strSec.offset + stName, strSec.offset + strSec.size)
                        if (name.isEmpty()) continue
                        if (name.startsWith("zvp_") || name.startsWith("_Z")) {
                            internalUndef.add(name)
                        } else if (hasVersym) {
                            val vidx = u16(buf, verSymSec!!.offset + idx * 2) and 0x7fff
                            if (vidx == 0) unverStrong.add(name)
                        }
                    }
                }
                if (internalUndef.isNotEmpty()) {
                    errors.add("检测到未解析的内部/Hook强符号: ${internalUndef.sorted().take(5).joinToString(", ")}")
                }
                if (unverStrong.isNotEmpty()) {
                    errors.add("检测到无 GLIBC 版本绑定的强未定义符号: ${unverStrong.sorted().take(5).joinToString(", ")}")
                }
            }
        }

        return errors
    }

    fun requireValid(bytes: ByteArray) {
        val issues = check(bytes)
        if (issues.isNotEmpty()) {
            throw ReleaseProblem("插件 ELF/ABI 校验未通过：${issues.first()}")
        }
    }
}

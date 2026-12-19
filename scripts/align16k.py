#!/usr/bin/env python3
"""
Aligns uncompressed entries in an Android APK before apksigner:
- Uncompressed *.so entries: 16384-byte (16 KB) boundary (Android 15/16/17 16KB page-size ready)
- Other uncompressed entries: 4-byte boundary (standard zipalign -p 4)
"""
import struct
import sys
import zipfile


def align_apk(src_path: str, dst_path: str) -> None:
    with zipfile.ZipFile(src_path, "r") as zin, open(dst_path, "wb") as fout:
        central_entries = []
        for info in zin.infolist():
            # Skip old APK signatures (apksigner will sign cleanly)
            if info.filename.startswith("META-INF/") and info.filename.endswith((".SF", ".RSA", ".DSA", ".EC")):
                continue
            raw_data = zin.read(info.filename)
            compress_type = info.compress_type
            if compress_type == zipfile.ZIP_DEFLATED:
                import zlib
                comp = zlib.compressobj(zlib.Z_DEFAULT_COMPRESSION, zlib.DEFLATED, -15)
                payload = comp.compress(raw_data) + comp.flush()
            else:
                compress_type = zipfile.ZIP_STORED
                payload = raw_data

            crc = zipfile.crc32(raw_data) & 0xFFFFFFFF
            name_bytes = info.filename.encode("utf-8")
            flags = info.flag_bits & ~0x0008  # no data descriptor
            if info.filename.encode("utf-8") != info.filename.encode("ascii", "ignore"):
                flags |= 0x0800

            dos_time = (info.date_time[3] << 11) | (info.date_time[4] << 5) | (info.date_time[5] // 2)
            dos_date = ((info.date_time[0] - 1980) << 9) | (info.date_time[1] << 5) | info.date_time[2]

            local_offset = fout.tell()
            extra = b""
            if compress_type == zipfile.ZIP_STORED:
                boundary = 16384 if info.filename.endswith(".so") else 4
                data_start = local_offset + 30 + len(name_bytes)
                pad = (boundary - (data_start % boundary)) % boundary
                if pad > 0:
                    # Use harmless zero padding (same convention as Android zipalign)
                    extra = b"\x00" * pad

            local_hdr = struct.pack(
                "<IHHHHHIIIHH",
                0x04034B50,
                20,
                flags,
                compress_type,
                dos_time,
                dos_date,
                crc,
                len(payload),
                len(raw_data),
                len(name_bytes),
                len(extra),
            )
            fout.write(local_hdr)
            fout.write(name_bytes)
            fout.write(extra)
            data_offset = fout.tell()
            if compress_type == zipfile.ZIP_STORED and info.filename.endswith(".so"):
                assert data_offset % 16384 == 0, f"{info.filename} not 16KB aligned: {data_offset}"
            fout.write(payload)

            central_entries.append((
                flags, compress_type, dos_time, dos_date, crc,
                len(payload), len(raw_data), name_bytes, info.external_attr, local_offset
            ))

        cd_start = fout.tell()
        for (flags, ctype, dt, dd, crc, clen, ulen, nbytes, ext_attr, loff) in central_entries:
            cd_hdr = struct.pack(
                "<IHHHHHHIIIHHHHHII",
                0x02014B50,
                20,
                20,
                flags,
                ctype,
                dt,
                dd,
                crc,
                clen,
                ulen,
                len(nbytes),
                0,
                0,
                0,
                0,
                ext_attr,
                loff,
            )
            fout.write(cd_hdr)
            fout.write(nbytes)
        cd_size = fout.tell() - cd_start

        eocd = struct.pack(
            "<IHHHHIIH",
            0x06054B50,
            0,
            0,
            len(central_entries),
            len(central_entries),
            cd_size,
            cd_start,
            0,
        )
        fout.write(eocd)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("Usage: align16k.py <input.apk> <output.apk>")
    align_apk(sys.argv[1], sys.argv[2])
    print("ALIGN16K_OK", sys.argv[2])

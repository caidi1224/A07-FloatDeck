#!/usr/bin/env python3
"""极简 ARSC 解析：导出 dimen / layout / string 资源名与值。

用法：
    python3 arsc_dump.py resources.arsc dimen
    python3 arsc_dump.py resources.arsc layout
    python3 arsc_dump.py resources.arsc all
"""
import struct
import sys

TYPE_TABLE = 0x0002
TYPE_PACKAGE = 0x0200
TYPE_TYPE = 0x0201
TYPE_TYPESPEC = 0x0202

DIM_UNITS = {0: "px", 1: "dp", 2: "sp", 3: "pt", 4: "in", 5: "mm"}


class StrPool:
    def __init__(self, data, off):
        (t, hs, size, cnt, style_cnt, flags,
         s_start, st_start) = struct.unpack_from("<HHIIIIII", data, off)
        self.d = data
        self.count = cnt
        self.utf8 = bool(flags & 0x100)
        self.idx = off + hs
        self.base = off + s_start

    def get(self, i):
        if i >= self.count:
            return ""
        d = self.d
        o = self.base + struct.unpack_from("<I", d, self.idx + i * 4)[0]
        if self.utf8:
            n = d[o]
            o += 1
            if n & 0x80:
                n = ((n & 0x7F) << 8) | d[o]
                o += 1
            n2 = d[o]
            o += 1
            if n2 & 0x80:
                n2 = ((n2 & 0x7F) << 8) | d[o]
                o += 1
            return d[o:o + n].decode("utf-8", "replace")
        n = struct.unpack_from("<H", d, o)[0]
        o += 2
        if n & 0x8000:
            n2 = struct.unpack_from("<H", d, o)[0]
            o += 2
            n = ((n & 0x7FFF) << 16) | n2
        return d[o:o + n * 2].decode("utf-16-le", "replace")


def parse_value(data, off):
    size, res0, dtype, dval = struct.unpack_from("<HBBI", data, off)
    if dtype == 0x05:
        unit = (dval >> 24) & 0xFF
        val = dval & 0xFFFFFF
        f = val / 256.0
        return f"{f:.2f}{DIM_UNITS.get(unit, '?')}"
    if dtype == 0x03:  # string
        return f"str#{dval}"
    if dtype == 0x01:  # reference
        return f"@0x{dval:08X}"
    if dtype in (0x10, 0x11):
        return str(dval)
    if dtype == 0x1C:
        return f"#ff{dval:06X}"
    return f"type{dtype}:0x{dval:X}"


def main(path, want):
    data = open(path, "rb").read()
    t, hs, size = struct.unpack_from("<HHI", data, 0)
    out = []

    # 顶层 chunk 遍历（header 后先有全局字符串池，再是 package）
    top = hs
    pkg_offs = []
    gp = None
    while top < size:
        ct, chs, csize = struct.unpack_from("<HHI", data, top)
        if csize == 0:
            break
        if ct == TYPE_PACKAGE:
            pkg_offs.append(top)
        elif ct == 0x0001 and gp is None:
            gp = StrPool(data, top)
        top += csize

    for off in pkg_offs:
        pt, phs, psize = struct.unpack_from("<HHI", data, off)
        pid = struct.unpack_from("<I", data, off + 8)[0]
        base = off + 8 + 4 + 256
        type_off, last_type, key_off, last_key = struct.unpack_from("<IIII", data, base)
        types = StrPool(data, off + type_off)
        keys = StrPool(data, off + key_off)

        p = off + phs
        end = off + psize
        while p < end:
            ct, chs, csize = struct.unpack_from("<HHI", data, p)
            if csize == 0:
                break
            if ct == TYPE_TYPE:
                type_id = data[p + 8]
                entry_count = struct.unpack_from("<I", data, p + 12)[0]
                entries_start = struct.unpack_from("<I", data, p + 16)[0]
                tname = types.get(type_id - 1)
                if want != "all" and tname != want:
                    p += csize
                    continue
                for i in range(entry_count):
                    eo = struct.unpack_from("<I", data, p + chs + i * 4)[0]
                    if eo == 0xFFFFFFFF:
                        continue
                    ep = p + entries_start + eo
                    esize, eflags, ekey = struct.unpack_from("<HHI", data, ep)
                    kname = keys.get(ekey)
                    if eflags & 0x0001:
                        continue  # complex / bag
                    vp = ep + esize
                    val = parse_value(data, vp)
                    rid = (pid << 24) | (type_id << 16) | i
                    out.append((tname, kname, val, rid))
            p += csize

    def resolve(v):
        if gp is not None and v.startswith("str#"):
            try:
                return gp.get(int(v[4:]))
            except Exception:
                return v
        return v

    for tname, kname, val, rid in out:
        val = resolve(val)
        print(f"{tname:<10} {kname:<44} {val:<16} 0x{rid:08X}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else "dimen")

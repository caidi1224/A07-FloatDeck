#!/usr/bin/env python3
"""极简 ext4 只读解析器：列目录 / 导出文件 / 搜文件。"""
import struct
import sys

F_INLINE = 0x10000000
EXTENTS_FL = 0x80000
INLINE_DATA_FL = 0x10000000


class Ext4:
    def __init__(self, path):
        self.f = open(path, "rb")
        f = self.f
        f.seek(1024)
        sb = f.read(1024)
        (self.inodes_count,) = struct.unpack_from("<I", sb, 0)
        (self.blocks_count,) = struct.unpack_from("<I", sb, 4)
        (self.first_data_block,) = struct.unpack_from("<I", sb, 20)
        (log_bs,) = struct.unpack_from("<I", sb, 24)
        self.bs = 1024 << log_bs
        (self.blocks_per_group,) = struct.unpack_from("<I", sb, 32)
        (self.inodes_per_group,) = struct.unpack_from("<I", sb, 40)
        (self.inode_size,) = struct.unpack_from("<H", sb, 88)
        (self.desc_size,) = struct.unpack_from("<H", sb, 254)
        if self.desc_size < 32:
            self.desc_size = 32
        self.gdt_off = 2048 if self.bs == 1024 else self.bs
        self._inode_cache = {}

    def _inode(self, ino):
        if ino in self._inode_cache:
            return self._inode_cache[ino]
        g = (ino - 1) // self.inodes_per_group
        idx = (ino - 1) % self.inodes_per_group
        self.f.seek(self.gdt_off + g * self.desc_size)
        desc = self.f.read(self.desc_size)
        (inode_table,) = struct.unpack_from("<I", desc, 8)
        off = inode_table * self.bs + idx * self.inode_size
        self.f.seek(off)
        raw = self.f.read(self.inode_size)
        mode, = struct.unpack_from("<H", raw, 0)
        size_lo, = struct.unpack_from("<I", raw, 4)
        flags, = struct.unpack_from("<I", raw, 32)
        blocks = raw[40:40 + 60]
        size_high, = struct.unpack_from("<I", raw, 108)
        size = size_lo | (size_high << 32) if self.inode_size > 108 else size_lo
        info = dict(ino=ino, mode=mode, size=size, flags=flags, block=blocks)
        self._inode_cache[ino] = info
        return info

    def _extents(self, node, depth):
        """返回 [(logical, phys_start, count)]"""
        magic, entries, maxe, d = struct.unpack_from("<HHHH", node, 0)
        if magic != 0xF30A:
            return []
        out = []
        for i in range(entries):
            off = 12 + i * 12
            if d == 0:
                ee_block, ee_len, hi, lo = struct.unpack_from("<IHHI", node, off)
                if ee_len > 32768:  # 未初始化 extent
                    ee_len -= 32768
                out.append((ee_block, (hi << 32) | lo, ee_len))
            else:
                # ext4_extent_idx: ei_block(4) ei_leaf_lo(4) ei_leaf_hi(2) unused(2)
                ei_block, leaf_lo, leaf_hi, _ = struct.unpack_from("<IIHH", node, off)
                child = ((leaf_hi << 32) | leaf_lo) * self.bs
                self.f.seek(child)
                out.extend(self._extents(self.f.read(self.bs), d - 1))
        return out

    def read_file(self, ino):
        info = self._inode(ino)
        size = info["size"]
        if size == 0:
            return b""
        if info["flags"] & EXTENTS_FL:
            extents = self._extents(info["block"], 0)
        else:
            # 直接/间接块
            extents = []
            pts = struct.unpack_from("<15I", info["block"], 0)
            for i in range(12):
                if pts[i]:
                    extents.append((i, pts[i], 1))
            # 忽略间接块（APK 一般用 extents）
        buf = bytearray()
        for logical, phys, count in extents:
            start = logical * self.bs
            if start >= size:
                continue
            self.f.seek(phys * self.bs)
            need = min(count * self.bs, size - start)
            buf.extend(self.f.read(need))
        return bytes(buf[:size])

    def listdir(self, ino):
        info = self._inode(ino)
        data = self.read_file(ino)
        out = []
        pos = 0
        while pos < len(data):
            if pos + 8 > len(data):
                break
            e_ino, rec_len = struct.unpack_from("<IH", data, pos)
            name_len = data[pos + 6]
            ftype = data[pos + 7]
            if rec_len < 8:
                break
            name = data[pos + 8:pos + 8 + name_len].decode("utf-8", "replace")
            if e_ino and name not in (".", ".."):
                out.append((name, e_ino, ftype))
            pos += rec_len
        return out

    def is_dir(self, ino):
        return (self._inode(ino)["mode"] & 0xF000) == 0x4000

    def walk(self, path="/", depth=0, maxdepth=6, target=None):
        ino = 2
        parts = [p for p in path.split("/") if p]
        for p in parts:
            found = None
            for name, i, t in self.listdir(ino):
                if name == p:
                    found = i
                    break
            if found is None:
                return
            ino = found
        self._walk(ino, path, depth, maxdepth, target)

    def _walk(self, ino, path, depth, maxdepth, target):
        if depth > maxdepth:
            return
        try:
            entries = self.listdir(ino)
        except Exception:
            return
        for name, i, t in entries:
            full = path.rstrip("/") + "/" + name
            if target and target.lower() in name.lower():
                size = self._inode(i)["size"]
                print(f"{full}  ino={i}  size={size}")
            if t == 2 and depth < maxdepth:
                self._walk(i, full, depth + 1, maxdepth, target)


if __name__ == "__main__":
    img = sys.argv[1]
    cmd = sys.argv[2] if len(sys.argv) > 2 else "find"
    e = Ext4(img)
    print(f"block={e.bs} inode_size={e.inode_size} inodes={e.inodes_count} blocks={e.blocks_count}", file=sys.stderr)
    if cmd == "ls":
        path = sys.argv[3] if len(sys.argv) > 3 else "/"
        ino = 2
        for p in [x for x in path.split("/") if x]:
            for name, i, t in e.listdir(ino):
                if name == p:
                    ino = i
                    break
        for name, i, t in e.listdir(ino):
            sz = e._inode(i)["size"]
            kind = "d" if t == 2 else "-"
            print(f"{kind} {sz:>12} {name}")
    elif cmd == "find":
        target = sys.argv[3] if len(sys.argv) > 3 else "amap"
        e.walk("/", 0, 6, target)
    elif cmd == "get":
        path = sys.argv[3]
        out = sys.argv[4]
        ino = 2
        for p in [x for x in path.split("/") if x]:
            for name, i, t in e.listdir(ino):
                if name == p:
                    ino = i
                    break
        data = e.read_file(ino)
        with open(out, "wb") as fh:
            fh.write(data)
        print(f"wrote {out} ({len(data)} bytes)")

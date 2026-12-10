#!/usr/bin/env python3
"""
生成 A07 桌面预设壁纸（静态、抽象渐变风格，对齐 macOS / AppleTV 的观感）。

为什么不直接下载现成壁纸：Apple 的系统壁纸有版权，打进 APK 分发不合适。
这里用多色场 + 高斯模糊 + 轻噪声合成，做出同一类视觉（大色块、柔和过渡、
天光/地平线感），每个 2560x1600，WebP 压到 ~150KB，九个一共 ~1.4MB。

输出：android/app/src/main/assets/wallpapers/*.webp
"""
import math
import os
import random

from PIL import Image, ImageDraw, ImageFilter

W, H = 2560, 1600
OUT = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "..", "android", "app", "src", "main", "assets", "wallpapers",
)

# 每张：名字 + 底部色 + 中部色 + 顶部亮色 + 光晕(圆心x比例, 圆心y比例, 半径比例, 强度)
SPECS = {
    "sky":     ((0x0B2130, 0x2A6C93, 0xB9D4E1), (0.72, 0.18, 0.55, 0.85)),
    "bigsur":  ((0x1B2A3A, 0x3E6B8C, 0xC9D8E4), (0.62, 0.22, 0.62, 0.9)),
    "sequoia": ((0x0E1A16, 0x27503F, 0x9BBF9A), (0.68, 0.16, 0.50, 0.8)),
    "sonoma":  ((0x20130C, 0x7A3F1E, 0xE8B06A), (0.58, 0.24, 0.58, 0.95)),
    "ventura": ((0x0C1424, 0x274C86, 0xA8C3E8), (0.66, 0.20, 0.60, 0.9)),
    "monterey":((0x121A24, 0x2E5D7A, 0x8FB6C6), (0.70, 0.22, 0.52, 0.8)),
    "moon":    ((0x05070A, 0x1A2430, 0x5A6B7A), (0.50, 0.30, 0.30, 0.7)),
    "aurora":  ((0x04121A, 0x0F4A5C, 0x6FD3B8), (0.40, 0.26, 0.66, 0.85)),
    "sand":    ((0x1A120A, 0x6B4A28, 0xD9B98A), (0.60, 0.26, 0.56, 0.9)),
}


def lerp(a, b, t):
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(3))


def build(name, cols, glow):
    bottom, mid, top = (tuple((c >> 16 & 0xFF, c >> 8 & 0xFF, c & 0xFF)) for c in cols)
    gx, gy, gr, gi = glow

    # 1) 竖直三段渐变打底（0 → 0.5 → 1，与 GradientDrawable TOP_BOTTOM 三色一致）
    base = Image.new("RGB", (1, H))
    px = base.load()
    for y in range(H):
        t = y / (H - 1)
        c = lerp(top, mid, t / 0.5) if t < 0.5 else lerp(mid, bottom, (t - 0.5) / 0.5)
        px[0, y] = c
    img = base.resize((W, H))

    # 2) 径向光晕，模拟天光
    glow_img = Image.new("L", (W, H), 0)
    d = ImageDraw.Draw(glow_img)
    r = int(min(W, H) * gr)
    cx, cy = int(W * gx), int(H * gy)
    steps = 60
    for i in range(steps, 0, -1):
        rr = int(r * i / steps)
        v = int(255 * gi * (1 - i / steps) ** 1.6)
        d.ellipse([cx - rr, cy - rr, cx + rr, cy + rr], fill=v)
    glow_img = glow_img.filter(ImageFilter.GaussianBlur(r * 0.10))

    light = Image.new("RGB", (W, H), tuple(min(255, c + 70) for c in top))
    img = Image.composite(light, img, glow_img)

    # 3) 两团柔和大色块，避免"纯渐变"太假
    rnd = random.Random(hash(name) & 0xFFFF)
    blob = Image.new("L", (W, H), 0)
    bd = ImageDraw.Draw(blob)
    for _ in range(2):
        bx = int(W * rnd.uniform(0.1, 0.9))
        by = int(H * rnd.uniform(0.3, 0.9))
        br = int(min(W, H) * rnd.uniform(0.28, 0.5))
        bd.ellipse([bx - br, by - br, bx + br, by + br], fill=rnd.randint(28, 60))
    blob = blob.filter(ImageFilter.GaussianBlur(min(W, H) * 0.12))
    shade = Image.new("RGB", (W, H), tuple(int(c * 0.55) for c in mid))
    img = Image.composite(shade, img, blob)

    # 4) 细颗粒，压掉大面积渐变的色带（banding）
    noise = Image.effect_noise((W, H), 12).convert("L").point(lambda v: int(v * 0.09))
    img = Image.composite(
        Image.new("RGB", (W, H), (255, 255, 255)), img, noise
    )

    # 5) 轻微暗角，让四角更沉，卡片浮起来更有层次
    vig = Image.new("L", (W, H), 0)
    vd = ImageDraw.Draw(vig)
    rr = int(max(W, H) * 0.75)
    for i in range(30, 0, -1):
        r2 = int(rr * i / 30)
        vd.ellipse(
            [W // 2 - r2, H // 2 - r2, W // 2 + r2, H // 2 + r2],
            fill=int(70 * (1 - i / 30) ** 2),
        )
    vig = vig.filter(ImageFilter.GaussianBlur(90))
    img = Image.composite(Image.new("RGB", (W, H), (0, 0, 0)), img, vig)

    path = os.path.join(OUT, name + ".webp")
    img.save(path, "WEBP", quality=82, method=6)
    return path, os.path.getsize(path)


def main():
    os.makedirs(OUT, exist_ok=True)
    total = 0
    for name, (cols, glow) in SPECS.items():
        p, size = build(name, cols, glow)
        total += size
        print(f"{name:10s} {size/1024:7.1f} KB  -> {os.path.basename(p)}")
    print(f"{'total':10s} {total/1024:7.1f} KB")


if __name__ == "__main__":
    main()

# -*- coding: utf-8 -*-
"""Featherweight (羽量) mod logo: dark rounded tile + white feather."""
import math
from PIL import Image, ImageDraw

S = 256  # supersample, downscale to 128
img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
d = ImageDraw.Draw(img)

# background: rounded square, deep teal-navy
d.rounded_rectangle([8, 8, S - 8, S - 8], radius=48, fill=(24, 32, 42, 255), outline=(70, 90, 105, 255), width=4)

# feather: spine curve from bottom-left to top-right, leaf-shaped vane
def q(p0, p1, p2, t):
    x = (1 - t) ** 2 * p0[0] + 2 * (1 - t) * t * p1[0] + t ** 2 * p2[0]
    y = (1 - t) ** 2 * p0[1] + 2 * (1 - t) * t * p1[1] + t ** 2 * p2[1]
    return (x, y)

# vane outline (two quadratic curves from quill tip to feather tip)
quill = (74, 196)
tip = (188, 58)
ctrl_left = (44, 108)   # bulges left/up
ctrl_right = (168, 214)  # bulges right/down

left, right = [], []
for i in range(41):
    t = i / 40
    left.append(q(quill, ctrl_left, tip, t))
    right.append(q(quill, ctrl_right, tip, t))
d.polygon(left + right[::-1], fill=(226, 234, 240, 255))

# spine: quill -> tip, slightly curved
spine_pts = [q(quill, (108, 118), tip, i / 48) for i in range(49)]
d.line(spine_pts, fill=(120, 138, 152, 255), width=7, joint="curve")
# quill (calamus) extends past the vane
d.line([quill, q(quill, (108, 118), tip, 0.10)], fill=(210, 218, 226, 255), width=8, joint="curve")

# barbs: thin lines from spine toward vane edge (subtle, on the light vane)
for i in range(6, 40, 3):
    t = i / 48
    p = q(quill, (108, 118), tip, t)
    for sign, ctrl in ((1, ctrl_left), (-1, ctrl_right)):
        e = q(quill, ctrl, tip, min(t + 0.16, 1.0))
        dx, dy = e[0] - p[0], e[1] - p[1]
        n = math.hypot(dx, dy) or 1.0
        # pull endpoint 12% back from the edge
        ex, ey = p[0] + dx * 0.88, p[1] + dy * 0.88
        d.line([p, (ex, ey)], fill=(178, 192, 204, 255), width=2)

# two drifting barbs (lightness motif)
for cx, cy, a in ((196, 168, -35), (214, 140, 25)):
    x2 = cx + 22 * math.cos(math.radians(a)); y2 = cy + 22 * math.sin(math.radians(a))
    d.line([(cx, cy), (x2, y2)], fill=(200, 212, 222, 220), width=3)

img = img.resize((128, 128), Image.LANCZOS)
img.save(r"C:\我的所有项目\空项目\蛊之奇境材质包\适配工具\modellite\logo.png")
print("logo saved")

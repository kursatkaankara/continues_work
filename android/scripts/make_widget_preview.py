# Generates the widget picker preview: python3 scripts/make_widget_preview.py app/src/main/res/drawable-nodpi/widget_preview.png
import sys
from PIL import Image, ImageDraw, ImageFilter, ImageFont

W, H, S = 560, 264, 2  # final size, supersampling
w, h = W * S, H * S
img = Image.new("RGB", (w, h))
d = ImageDraw.Draw(img)
# sky gradient
for y in range(h):
    t = y / h
    r = int(255 * (0.98 - 0.35 * t)); g = int(255 * (0.62 - 0.30 * t)); b = int(255 * (0.42 + 0.10 * t))
    d.line([(0, y), (w, y)], fill=(r, g, b))
# sun
d.ellipse([w * 0.62, h * 0.18, w * 0.62 + 150 * S, h * 0.18 + 150 * S], fill=(255, 226, 160))
# mountains
d.polygon([(0, h * 0.75), (w * 0.22, h * 0.38), (w * 0.45, h * 0.72), (w * 0.68, h * 0.30), (w, h * 0.70), (w, h), (0, h)], fill=(74, 52, 92))
d.polygon([(0, h * 0.88), (w * 0.30, h * 0.62), (w * 0.58, h * 0.86), (w * 0.85, h * 0.60), (w, h * 0.78), (w, h), (0, h)], fill=(40, 30, 58))
# scrim
scrim = Image.new("L", (w, h))
sd = ImageDraw.Draw(scrim)
for y in range(h):
    t = max(0.0, (y / h - 0.35) / 0.65)
    sd.line([(0, y), (w, y)], fill=int(215 * t ** 1.3))
img = Image.composite(Image.new("RGB", (w, h), (0, 0, 0)), img, scrim)
d = ImageDraw.Draw(img)
# play button
cx, cy, rr = w / 2, h * 0.40, 26 * S
d.ellipse([cx - rr, cy - rr, cx + rr, cy + rr], fill=(255, 45, 45))
d.polygon([(cx - 8 * S, cy - 12 * S), (cx + 13 * S, cy), (cx - 8 * S, cy + 12 * S)], fill=(255, 255, 255))
font_b = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 15 * S)
font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 12 * S)
px = 16 * S
d.text((px, h - 70 * S), "Kaldığın sahneden devam et", font=font_b, fill=(255, 255, 255))
by = h - 42 * S
d.rounded_rectangle([px, by, w - px, by + 3 * S], radius=2 * S, fill=(255, 255, 255, 100))
d.rounded_rectangle([px, by, px + (w - 2 * px) * 0.42, by + 3 * S], radius=2 * S, fill=(255, 59, 59))
d.text((px, h - 30 * S), "12:34 / 29:10", font=font, fill=(235, 235, 235))
tw = d.textlength("MacBook", font=font)
d.text((w - px - tw, h - 30 * S), "MacBook", font=font, fill=(200, 200, 200))
img = img.resize((W, H), Image.LANCZOS)
# rounded corners
mask = Image.new("L", (W, H), 0)
ImageDraw.Draw(mask).rounded_rectangle([0, 0, W - 1, H - 1], radius=28, fill=255)
out = Image.new("RGBA", (W, H))
out.paste(img, (0, 0), mask)
out.save(sys.argv[1], optimize=True)

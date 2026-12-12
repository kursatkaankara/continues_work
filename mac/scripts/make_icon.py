"""Draws the 1024x1024 app icon (laptop + phone + play) used by the macOS bundle.

Run: python3 mac/scripts/make_icon.py mac/Resources/AppIcon.png
"""
import sys

from PIL import Image, ImageDraw

S = 1024
SS = 4  # supersampling for smooth edges
W = S * SS


def box(x0, y0, x1, y1):
    return [x0 * SS, y0 * SS, x1 * SS, y1 * SS]


def main(out):
    img = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    # macOS style rounded square with a vertical gradient.
    top, bottom = (238, 70, 64), (176, 28, 40)
    grad = Image.new("RGBA", (W, W))
    gd = ImageDraw.Draw(grad)
    for y in range(W):
        t = y / (W - 1)
        c = tuple(int(top[i] + (bottom[i] - top[i]) * t) for i in range(3)) + (255,)
        gd.line([(0, y), (W, y)], fill=c)
    mask = Image.new("L", (W, W), 0)
    ImageDraw.Draw(mask).rounded_rectangle(box(100, 100, 924, 924), radius=185 * SS, fill=255)
    img.paste(grad, (0, 0), mask)

    white = (255, 255, 255, 255)
    red = (214, 48, 49, 255)
    # Laptop screen and base.
    d.rounded_rectangle(box(190, 280, 690, 600), radius=28 * SS, fill=white)
    d.rounded_rectangle(box(215, 305, 665, 575), radius=14 * SS, fill=(40, 22, 26, 255))
    d.rounded_rectangle(box(150, 612, 730, 652), radius=20 * SS, fill=white)
    # Play triangle on the laptop screen.
    d.polygon([(400 * SS, 370 * SS), (400 * SS, 510 * SS), (520 * SS, 440 * SS)], fill=red)
    # Phone overlapping on the right.
    d.rounded_rectangle(box(600, 420, 820, 800), radius=36 * SS, outline=(176, 28, 40, 255), width=18 * SS, fill=white)
    d.rounded_rectangle(box(628, 470, 792, 740), radius=12 * SS, fill=(40, 22, 26, 255))
    d.polygon([(688 * SS, 560 * SS), (688 * SS, 650 * SS), (764 * SS, 605 * SS)], fill=red)
    # Sync arc from laptop to phone.
    d.arc(box(520, 170, 860, 510), start=290, end=20, fill=white, width=22 * SS)
    d.polygon([(842 * SS, 392 * SS), (884 * SS, 330 * SS), (800 * SS, 336 * SS)], fill=white)

    img.resize((S, S), Image.LANCZOS).save(out)


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "AppIcon.png")

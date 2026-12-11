"""Draws 720x720 wallpapers for the BlackBerry Classic's square screen, in Tune10's colours.

    python make_wallpapers.py <output folder> [preview.png]
    python make_wallpapers.py --cover <default_cover.jpg>

--cover draws the app's default song cover instead: Aurora with the waveform on the exact centre, since the
cover spins on the now-playing record. The wallpaper keeps it lower, clear of the lock screen clock.
"""
import colorsys
import math
import os
import sys

from PIL import Image, ImageDraw, ImageFilter

SIZE = 720


def blobs(base, spots, blur):
    """Soft colour light: filled circles on a transparent layer, heavily blurred, over a flat base."""
    img = Image.new('RGB', (SIZE, SIZE), base)
    layer = Image.new('RGBA', (SIZE, SIZE), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    for (x, y, r, colour, alpha) in spots:
        d.ellipse((x - r, y - r, x + r, y + r), fill=colour + (alpha,))
    img.paste(layer.filter(ImageFilter.GaussianBlur(blur)), (0, 0), layer.filter(ImageFilter.GaussianBlur(blur)))
    return img


def overlay(img, draw_fn, blur=0):
    layer = Image.new('RGBA', (SIZE, SIZE), (0, 0, 0, 0))
    draw_fn(ImageDraw.Draw(layer))
    if blur:
        layer = layer.filter(ImageFilter.GaussianBlur(blur))
    img.paste(layer, (0, 0), layer)


def waveform(d, cy, colour, alpha, bars=23, max_h=150, width=10, gap=10):
    total = bars * width + (bars - 1) * gap
    x = (SIZE - total) / 2
    for i in range(bars):
        t = i / (bars - 1)
        h = max_h * (0.25 + 0.75 * abs(math.sin(t * math.pi * 2.6 + 0.4)) * math.sin(t * math.pi))
        d.rounded_rectangle((x, cy - h / 2, x + width, cy + h / 2), radius=width / 2, fill=colour + (alpha,))
        x += width + gap


def ring(d, cx, cy, r, width, hue_from, hue_to, alpha=255, steps=180):
    for i in range(steps):
        t = i / steps
        h = hue_from + (hue_to - hue_from) * (0.5 - 0.5 * math.cos(t * 2 * math.pi))
        rgb = tuple(int(c * 255) for c in colorsys.hsv_to_rgb(h % 1, 0.75, 1))
        a0 = t * 360 - 90
        d.arc((cx - r, cy - r, cx + r, cy + r), a0, a0 + 360 / steps + 0.8, fill=rgb + (alpha,), width=width)


def aurora(wave_cy):
    """The icon's purple/blue/magenta light on deep navy, with a faint waveform centred at height wave_cy."""
    img = blobs((11, 13, 26), [
        (120, 140, 260, (123, 47, 247), 230),
        (640, 300, 240, (30, 107, 255), 210),
        (300, 700, 260, (255, 60, 172), 170),
        (700, 720, 160, (43, 217, 160), 90),
    ], blur=110)
    overlay(img, lambda d: waveform(d, wave_cy, (255, 255, 255), 38))
    return img


if sys.argv[1] == '--cover':
    aurora(SIZE / 2).save(sys.argv[2], 'JPEG', quality=90, optimize=True, subsampling=0)
    print('ok')
    sys.exit()

out_dir = sys.argv[1]
os.makedirs(out_dir, exist_ok=True)

# 1. Aurora.
aurora(400).save(os.path.join(out_dir, 'Tune10 Aurora.png'))

# 2. Midnight: near-black with a teal glow and the grooves of a record.
img = blobs((14, 16, 20), [(90, 650, 300, (43, 217, 160), 120), (700, 60, 220, (76, 154, 255), 70)], blur=120)


def grooves(d):
    cx, cy = 520, 520
    for r in range(120, 520, 7):
        a = 44 if r % 35 == 0 else 20
        d.ellipse((cx - r, cy - r, cx + r, cy + r), outline=(255, 255, 255, a), width=1)


overlay(img, grooves)
img.save(os.path.join(out_dir, 'Tune10 Midnight.png'))

# 3. AMOLED: true black (pixels off on AMOLED screens) with one glowing neon ring.
img = Image.new('RGB', (SIZE, SIZE), (0, 0, 0))
overlay(img, lambda d: ring(d, 360, 360, 250, 26, 0.72, 0.95, alpha=150), blur=24)
overlay(img, lambda d: ring(d, 360, 360, 250, 5, 0.72, 0.95))
img.save(os.path.join(out_dir, 'Tune10 AMOLED.png'))

# 4. Pastel: light theme, soft lavender, sky and peach.
img = blobs((245, 243, 252), [
    (140, 160, 260, (196, 176, 255), 200),
    (640, 260, 230, (168, 214, 255), 190),
    (380, 680, 270, (255, 200, 214), 170),
], blur=110)
overlay(img, lambda d: waveform(d, 400, (90, 70, 160), 34))
img.save(os.path.join(out_dir, 'Tune10 Pastel.png'))

# Contact sheet for a quick look.
names = ['Tune10 Aurora.png', 'Tune10 Midnight.png', 'Tune10 AMOLED.png', 'Tune10 Pastel.png']
sheet = Image.new('RGB', (4 * 180 + 50, 200), (60, 60, 60))
for i, n in enumerate(names):
    sheet.paste(Image.open(os.path.join(out_dir, n)).resize((180, 180), Image.LANCZOS), (10 + i * 190, 10))
if len(sys.argv) > 2:
    sheet.save(sys.argv[2])
print('ok')

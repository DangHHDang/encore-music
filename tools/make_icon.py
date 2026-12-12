"""Draws Encore's launcher icon.

    python make_icon.py preview <out.png>        every concept side by side, on light and dark
    python make_icon.py <concept> <res folder>   writes drawable-{xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png
    python make_icon.py splash <concept> <res>   writes splash_logo.jpg (xhdpi, xxhdpi), the launch screen logo

Concepts: pulse (radial equalizer round a play button, sunset), phones (headphones and a waveform, neon on
black), vinyl (a record and tone arm on warm yellow), bars (equalizer bars in a gradient, on white).
Drawn at 4x and scaled down, so edges are smooth.
"""
import math
import os
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

S = 768  # working size; the largest icon is 192
SIZES = {'drawable-xhdpi': 96, 'drawable-xxhdpi': 144, 'drawable-xxxhdpi': 192}
CORNER = 170


def gradient(c1, c2, angle=45):
    """A linear gradient from c1 to c2 across the square, at angle degrees (0 = left to right, 90 = down)."""
    a = math.radians(angle)
    dx, dy = math.cos(a), math.sin(a)
    span = abs(dx) + abs(dy)  # corner to corner along the direction
    yy, xx = np.mgrid[0:S, 0:S] / (S - 1) - 0.5
    t = np.clip((xx * dx + yy * dy) / span + 0.5, 0, 1)
    rgb = np.stack([c1[i] + (c2[i] - c1[i]) * t for i in range(3)] + [np.full_like(t, 255)], axis=-1)
    return Image.fromarray(rgb.astype(np.uint8), 'RGBA')


def rounded(img):
    mask = Image.new('L', (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle((24, 24, S - 24, S - 24), radius=CORNER, fill=255)
    out = Image.new('RGBA', (S, S), (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    return out


def layer(draw_fn):
    l = Image.new('RGBA', (S, S), (0, 0, 0, 0))
    draw_fn(ImageDraw.Draw(l))
    return l


def shadow(img, shape, blur=22, offset=14, alpha=90):
    """A soft drop shadow under shape (an RGBA layer), then the shape."""
    sh = Image.new('RGBA', (S, S), (0, 0, 0, 0))
    sh.putalpha(shape.getchannel('A').point(lambda v: v * alpha // 255))
    sh = sh.filter(ImageFilter.GaussianBlur(blur))
    img.alpha_composite(sh, (0, offset))
    img.alpha_composite(shape)


def glow(img, shape, blur=26, alpha=170):
    halo = shape.filter(ImageFilter.GaussianBlur(blur))
    halo.putalpha(halo.getchannel('A').point(lambda v: v * alpha // 255))
    img.alpha_composite(halo)
    img.alpha_composite(shape)


def fill_with(shape, colours):
    """shape's alpha filled with a gradient instead of its own colour."""
    g = gradient(*colours)
    g.putalpha(shape.getchannel('A'))
    return g


# ---- concepts ----

def concept_pulse():
    """Sunset orange to pink; white bars radiating round a white disc with a pink play button."""
    img = gradient((255, 154, 60), (255, 46, 126), 60)
    cx = cy = S / 2

    def bars(d):
        n = 40
        for i in range(n):
            a = 2 * math.pi * i / n - math.pi / 2
            v = 0.35 + 0.65 * abs(math.sin(i * 0.9) * math.cos(i * 0.37 + 1))
            r0, r1 = 168, 168 + 30 + 120 * v
            w = 15
            x0, y0 = cx + r0 * math.cos(a), cy + r0 * math.sin(a)
            x1, y1 = cx + r1 * math.cos(a), cy + r1 * math.sin(a)
            d.line((x0, y0, x1, y1), fill=(255, 255, 255, 235), width=w)
            for x, y in ((x0, y0), (x1, y1)):
                d.ellipse((x - w / 2, y - w / 2, x + w / 2, y + w / 2), fill=(255, 255, 255, 235))
    img.alpha_composite(layer(bars))
    disc = layer(lambda d: d.ellipse((cx - 138, cy - 138, cx + 138, cy + 138), fill=(255, 255, 255, 255)))
    shadow(img, disc, blur=18, offset=10, alpha=70)

    def play(d):
        r = 62
        pts = [(cx - r * 0.55, cy - r), (cx + r * 1.0, cy), (cx - r * 0.55, cy + r)]
        d.polygon(pts, fill=(255, 255, 255, 255))
    img.alpha_composite(fill_with(layer(play), ((255, 120, 70), (255, 46, 126))))
    return rounded(img)


def concept_phones():
    """Near-black with a teal glow; headphones and a waveform in mint to cyan neon."""
    img = Image.new('RGBA', (S, S), (14, 15, 20, 255))
    halo = layer(lambda d: d.ellipse((90, 300, 680, 900), fill=(0, 210, 190, 90)))
    img.alpha_composite(halo.filter(ImageFilter.GaussianBlur(110)))
    cx = S / 2

    def phones(d):
        w = 44
        d.arc((cx - 230, 150, cx + 230, 610), 180, 360, fill=(255, 255, 255, 255), width=w)
        for side in (-1, 1):
            x = cx + side * 230
            d.rounded_rectangle((x - 62, 370, x + 62, 590), radius=50, fill=(255, 255, 255, 255))
        heights = (60, 120, 190, 120, 60)
        for i, h in enumerate(heights):
            x = cx - 112 + i * 56
            d.rounded_rectangle((x - 15, 480 - h / 2, x + 15, 480 + h / 2), radius=15, fill=(255, 255, 255, 255))
    shape = fill_with(layer(phones), ((80, 255, 190), (40, 170, 255)))
    glow(img, shape, blur=24, alpha=150)
    return rounded(img)


def concept_vinyl():
    """Warm yellow to orange; a black record with a red label and a silver tone arm."""
    img = gradient((255, 214, 92), (255, 140, 50), 45)
    cx, cy, r = S / 2 - 30, S / 2 + 20, 250
    rec = layer(lambda d: d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=(20, 20, 24, 255)))
    shadow(img, rec, blur=24, offset=16, alpha=110)
    d = ImageDraw.Draw(img)
    for k in range(7):
        rr = r * (0.93 - k * 0.07)
        d.ellipse((cx - rr, cy - rr, cx + rr, cy + rr), outline=(255, 255, 255, 20), width=3)
    shine = layer(lambda dd: dd.pieslice((cx - r, cy - r, cx + r, cy + r), 205, 240, fill=(255, 255, 255, 46)))
    img.alpha_composite(shine.filter(ImageFilter.GaussianBlur(8)))
    lr = r * 0.34
    d = ImageDraw.Draw(img)
    d.ellipse((cx - lr, cy - lr, cx + lr, cy + lr), fill=(232, 52, 64, 255))
    d.ellipse((cx - lr * 0.55, cy - lr * 0.55, cx + lr * 0.55, cy + lr * 0.55), outline=(255, 255, 255, 90), width=3)
    d.ellipse((cx - 11, cy - 11, cx + 11, cy + 11), fill=(20, 20, 24, 255))

    def arm(dd):
        px, py = S - 150, 160  # pivot
        ex, ey = cx + 120, cy - 40  # head on the record
        dd.line((px, py, px - 10, py + 190, ex + 40, ey - 40), fill=(235, 235, 240, 255), width=22, joint='curve')
        dd.rounded_rectangle((ex - 10, ey - 52, ex + 58, ey + 4), radius=12, fill=(235, 235, 240, 255))
        dd.ellipse((px - 46, py - 46, px + 46, py + 46), fill=(235, 235, 240, 255))
        dd.ellipse((px - 18, py - 18, px + 18, py + 18), fill=(180, 180, 190, 255))
    shadow(img, layer(arm), blur=12, offset=10, alpha=90)
    return rounded(img)


def concept_bars():
    """Off-white; five rounded equalizer bars, each a cyan to violet gradient."""
    img = gradient((255, 255, 255), (236, 238, 246), 90)
    heights = (230, 400, 300, 470, 260)
    w, gap = 78, 36
    x0 = S / 2 - (5 * w + 4 * gap) / 2

    def bars(d):
        for i, h in enumerate(heights):
            x = x0 + i * (w + gap)
            d.rounded_rectangle((x, S / 2 + 235 - h, x + w, S / 2 + 235), radius=w / 2, fill=(255, 255, 255, 255))
    shape = fill_with(layer(bars), ((0, 200, 255), (150, 60, 255)))
    shadow(img, shape, blur=20, offset=14, alpha=60)
    return rounded(img)


# ---- E monograms: the name's initial, made musical ----

def e_shape(d, x0, y0, h, stroke, arms, colour, middle=None):
    """An E: a spine of height h and three arms of the given lengths (None skips one), rounded ends.
    middle, if given, draws the middle arm instead: middle(d, x, y) with (x, y) its start."""
    r = stroke / 2
    d.rounded_rectangle((x0, y0, x0 + stroke, y0 + h), radius=r, fill=colour)
    ys = (y0, y0 + (h - stroke) / 2, y0 + h - stroke)
    for k, (y, length) in enumerate(zip(ys, arms)):
        if k == 1 and middle is not None:
            middle(d, x0 + stroke, y + r)
        elif length:
            d.rounded_rectangle((x0, y, x0 + length, y + stroke), radius=r, fill=colour)


def concept_e_wave():
    """Sunset gradient; a white E whose middle arm breaks into a waveform, as if the letter sang."""
    img = gradient((255, 154, 60), (255, 46, 126), 60)

    def mid(d, x, cy):
        for i, hh in enumerate((92, 150, 64, 120, 44)):
            bx = x + 34 + i * 54
            d.rounded_rectangle((bx - 15, cy - hh / 2, bx + 15, cy + hh / 2), radius=15, fill=(255, 255, 255, 255))
    shape = layer(lambda d: e_shape(d, 210, 186, 396, 96, (350, None, 350), (255, 255, 255, 255), mid))
    shadow(img, shape, blur=20, offset=12, alpha=70)
    return rounded(img)


def concept_e_neon():
    """Black; a neon E in mint to cyan whose arms are equalizer bars of different lengths."""
    img = Image.new('RGBA', (S, S), (14, 15, 20, 255))
    halo = layer(lambda d: d.ellipse((60, 220, 700, 860), fill=(0, 210, 190, 80)))
    img.alpha_composite(halo.filter(ImageFilter.GaussianBlur(120)))
    shape = layer(lambda d: e_shape(d, 222, 180, 408, 84, (330, 240, 300), (255, 255, 255, 255)))
    # Dots after the arms, like level meter segments trailing off.
    dots = layer(lambda d: [d.ellipse((x - 21, y - 21, x + 21, y + 21), fill=(255, 255, 255, 255))
                            for x, y in ((222 + 330 + 52, 222), (222 + 240 + 52, 384), (222 + 240 + 118, 384),
                                         (222 + 300 + 52, 546))])
    shape.alpha_composite(dots)
    glow(img, fill_with(shape, ((80, 255, 190), (40, 170, 255))), blur=24, alpha=150)
    return rounded(img)


def concept_e_vinyl():
    """Warm yellow; a record whose red label carries a white E."""
    img = gradient((255, 214, 92), (255, 140, 50), 45)
    cx, cy, r = S / 2, S / 2, 280
    rec = layer(lambda d: d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=(20, 20, 24, 255)))
    shadow(img, rec, blur=24, offset=16, alpha=110)
    d = ImageDraw.Draw(img)
    for k in range(5):
        rr = r * (0.94 - k * 0.06)
        d.ellipse((cx - rr, cy - rr, cx + rr, cy + rr), outline=(255, 255, 255, 22), width=3)
    shine = layer(lambda dd: dd.pieslice((cx - r, cy - r, cx + r, cy + r), 205, 240, fill=(255, 255, 255, 46)))
    img.alpha_composite(shine.filter(ImageFilter.GaussianBlur(8)))
    lr = r * 0.6
    d = ImageDraw.Draw(img)
    d.ellipse((cx - lr, cy - lr, cx + lr, cy + lr), fill=(232, 52, 64, 255))
    img.alpha_composite(layer(lambda dd: e_shape(dd, cx - 70, cy - 110, 220, 54, (160, 130, 160),
                                                  (255, 255, 255, 255))))
    return rounded(img)


def concept_e_bars():
    """White; an E built from equalizer bars lying on their side, each a cyan to violet gradient."""
    img = gradient((255, 255, 255), (236, 238, 246), 90)
    shape = layer(lambda d: e_shape(d, 214, 190, 388, 92, (340, 250, 340), (255, 255, 255, 255)))
    shadow(img, fill_with(shape, ((0, 200, 255), (150, 60, 255))), blur=20, offset=14, alpha=60)
    return rounded(img)


def concept_e_note():
    """Deep blue to cyan; an E whose spine is a note's stem, with the note head at its foot."""
    img = gradient((40, 60, 220), (0, 200, 240), 60)

    def draw(d):
        e_shape(d, 300, 170, 360, 76, (290, 220, 290), (255, 255, 255, 255))
        head = Image.new('L', (S, S), 0)
        ImageDraw.Draw(head).ellipse((196, 448, 386, 578), fill=255)
        d.bitmap((0, 0), head.rotate(22, center=(291, 513)), fill=(255, 255, 255, 255))
    shadow(img, layer(draw), blur=20, offset=12, alpha=80)
    return rounded(img)


def concept_e_play():
    """Charcoal; a white E whose middle arm is an orange play button."""
    img = gradient((44, 46, 56), (18, 19, 24), 70)
    img.alpha_composite(layer(lambda d: d.ellipse((380, 260, 760, 640), fill=(255, 120, 40, 60)))
                        .filter(ImageFilter.GaussianBlur(100)))
    e = layer(lambda d: e_shape(d, 214, 186, 396, 92, (340, None, 340), (255, 255, 255, 255)))
    shadow(img, e, blur=18, offset=10, alpha=120)

    def play(d):
        x, cy, h = 330, S / 2, 150
        d.polygon([(x, cy - h / 2), (x + h * 0.95, cy), (x, cy + h / 2)], fill=(255, 255, 255, 255))
    img.alpha_composite(fill_with(layer(play), ((255, 170, 60), (255, 90, 40))))
    return rounded(img)


def concept_e_phones():
    """Violet to magenta; an E sitting between the cups of a pair of headphones."""
    img = gradient((110, 50, 240), (240, 60, 170), 60)
    cx = S / 2

    def draw(d):
        d.arc((cx - 250, 130, cx + 250, 630), 180, 360, fill=(255, 255, 255, 255), width=40)
        for side in (-1, 1):
            x = cx + side * 250
            d.rounded_rectangle((x - 56, 380, x + 56, 600), radius=46, fill=(255, 255, 255, 255))
        e_shape(d, cx - 100, 300, 300, 66, (200, 160, 200), (255, 255, 255, 255))
    shadow(img, layer(draw), blur=18, offset=12, alpha=80)
    return rounded(img)


def concept_e_round():
    """Magenta to orange; a bold lowercase e, its crossbar running out into a waveform."""
    img = gradient((230, 40, 120), (255, 150, 50), 45)
    cx, cy, r, w = S / 2, S / 2 + 10, 215, 82

    def draw(d):
        d.arc((cx - r, cy - r, cx + r, cy + r), 40, 360, fill=(255, 255, 255, 255), width=w)
        a = math.radians(40)
        x, y = cx + (r - w / 2) * math.cos(a), cy + (r - w / 2) * math.sin(a)
        d.ellipse((x - w / 2, y - w / 2, x + w / 2, y + w / 2), fill=(255, 255, 255, 255))
        d.rectangle((cx - r + w / 2, cy - w / 2 + 6, cx + r - w / 2, cy + w / 2 - 6), fill=(255, 255, 255, 255))
    shadow(img, layer(draw), blur=20, offset=12, alpha=70)
    return rounded(img)


def concept_e_waves():
    """Teal to blue; an E sending out sound waves, like a speaker."""
    img = gradient((0, 190, 170), (40, 90, 230), 60)

    def draw(d):
        e_shape(d, 150, 214, 340, 78, (230, 180, 230), (255, 255, 255, 255))
        cx, cy = 300, S / 2
        for k, rr in enumerate((150, 235, 320)):
            d.arc((cx - rr, cy - rr, cx + rr, cy + rr), -42, 42, fill=(255, 255, 255, 255 - k * 55), width=40)
    shadow(img, layer(draw), blur=18, offset=12, alpha=70)
    return rounded(img)


def concept_e_led():
    """Black; an E lit on a dot-matrix display, amber like an old stereo's level meter."""
    img = Image.new('RGBA', (S, S), (16, 16, 18, 255))
    rows = ('11111', '10000', '10000', '11110', '10000', '10000', '11111')
    step, rad = 68, 25
    x0, y0 = S / 2 - 2 * step, S / 2 - 3 * step

    def dots(lit):
        def draw(d):
            for j, row in enumerate(rows):
                for i, on in enumerate(row):
                    if (on == '1') == lit:
                        x, y = x0 + i * step, y0 + j * step
                        d.ellipse((x - rad, y - rad, x + rad, y + rad), fill=(255, 255, 255, 255))
        return layer(draw)
    off = dots(False)
    off.putalpha(off.getchannel('A').point(lambda v: v * 22 // 255))
    img.alpha_composite(off)
    glow(img, fill_with(dots(True), ((255, 200, 60), (255, 110, 30))), blur=22, alpha=190)
    return rounded(img)


# ---- EM monograms (Encore Music) ----

EM_H, EM_STROKE = 290, 70


def m_zigzag(d, x, y, w, h, stroke, colour):
    """An M as one zigzag line, like a burst on a waveform."""
    r = stroke / 2
    pts = [(x + r, y + h - r), (x + r, y + r), (x + w / 2, y + h * 0.62), (x + w - r, y + r), (x + w - r, y + h - r)]
    d.line(pts, fill=colour, width=int(round(stroke)), joint='curve')
    for px, py in pts:
        d.ellipse((px - r, py - r, px + r, py + r), fill=colour)


def m_bars(d, x, y, w, h, colour, n=5):
    """An M of bars hanging from the top: tall at the sides, shortest in the middle, like an equalizer."""
    bw = w / (n * 1.18)
    gap = (w - n * bw) / (n - 1)
    for i, f in enumerate((1.0, 0.66, 0.42, 0.66, 1.0)):
        bx = x + i * (bw + gap)
        d.rounded_rectangle((bx, y, bx + bw, y + h * f), radius=bw / 2, fill=colour)


def em_layout(width_m):
    """x of E and of M, and the top y, centring both letters."""
    e_w, gap = 185, 46
    total = e_w + gap + width_m
    x = (S - total) / 2
    return x, x + e_w + gap, (S - EM_H) / 2


def concept_em_wave():
    """Sunset; a white E and an M drawn as a waveform zigzag."""
    img = gradient((255, 154, 60), (255, 46, 126), 60)
    xe, xm, y = em_layout(270)
    white = (255, 255, 255, 255)
    def mid(d, x, cy):  # the E's middle arm sings: three short bars
        for i, hh in enumerate((70, 118, 52)):
            bx = x + 26 + i * 40
            d.rounded_rectangle((bx - 12, cy - hh / 2, bx + 12, cy + hh / 2), radius=12, fill=white)
    shape = layer(lambda d: (e_shape(d, xe, y, EM_H, EM_STROKE, (185, None, 185), white, mid),
                             m_zigzag(d, xm, y, 270, EM_H, EM_STROKE, white)))
    shadow(img, shape, blur=20, offset=12, alpha=70)
    return rounded(img)


def concept_em_bars():
    """Black; a neon E and an M made of equalizer bars."""
    img = Image.new('RGBA', (S, S), (14, 15, 20, 255))
    img.alpha_composite(layer(lambda d: d.ellipse((60, 220, 700, 860), fill=(0, 210, 190, 80)))
                        .filter(ImageFilter.GaussianBlur(120)))
    xe, xm, y = em_layout(260)
    white = (255, 255, 255, 255)
    shape = layer(lambda d: (e_shape(d, xe, y, EM_H, EM_STROKE, (185, 150, 185), white),
                             m_bars(d, xm, y, 260, EM_H, white)))
    glow(img, fill_with(shape, ((80, 255, 190), (40, 170, 255))), blur=24, alpha=150)
    return rounded(img)


def concept_em_vinyl():
    """Warm yellow; a record whose red label reads EM."""
    img = concept_e_vinyl_base()
    cx = cy = S / 2
    s = 0.5  # letters at half size on the label
    h, stroke = EM_H * s, EM_STROKE * s
    xe = cx - (185 + 46 + 250) * s / 2
    xm = xe + (185 + 46) * s
    y = cy - h / 2
    white = (255, 255, 255, 255)
    img.alpha_composite(layer(lambda d: (e_shape(d, xe, y, h, stroke, (185 * s, 150 * s, 185 * s), white),
                                         m_zigzag(d, xm, y, 250 * s, h, stroke, white))))
    return rounded(img)


def concept_e_vinyl_base():
    img = gradient((255, 214, 92), (255, 140, 50), 45)
    cx, cy, r = S / 2, S / 2, 280
    rec = layer(lambda d: d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=(20, 20, 24, 255)))
    shadow(img, rec, blur=24, offset=16, alpha=110)
    d = ImageDraw.Draw(img)
    for k in range(5):
        rr = r * (0.94 - k * 0.06)
        d.ellipse((cx - rr, cy - rr, cx + rr, cy + rr), outline=(255, 255, 255, 22), width=3)
    shine = layer(lambda dd: dd.pieslice((cx - r, cy - r, cx + r, cy + r), 205, 240, fill=(255, 255, 255, 46)))
    img.alpha_composite(shine.filter(ImageFilter.GaussianBlur(8)))
    lr = r * 0.62
    ImageDraw.Draw(img).ellipse((cx - lr, cy - lr, cx + lr, cy + lr), fill=(232, 52, 64, 255))
    return img


def concept_em_play():
    """Charcoal; E with an orange play button for its middle arm, then a white zigzag M."""
    img = gradient((44, 46, 56), (18, 19, 24), 70)
    img.alpha_composite(layer(lambda d: d.ellipse((120, 260, 500, 640), fill=(255, 120, 40, 60)))
                        .filter(ImageFilter.GaussianBlur(100)))
    xe, xm, y = em_layout(270)
    white = (255, 255, 255, 255)
    shape = layer(lambda d: (e_shape(d, xe, y, EM_H, EM_STROKE, (185, None, 185), white),
                             m_zigzag(d, xm, y, 270, EM_H, EM_STROKE, white)))
    shadow(img, shape, blur=18, offset=10, alpha=120)

    def play(d):
        x, cy, h = xe + EM_STROKE + 14, y + EM_H / 2, 104
        d.polygon([(x, cy - h / 2), (x + h * 0.92, cy), (x, cy + h / 2)], fill=white)
    img.alpha_composite(fill_with(layer(play), ((255, 170, 60), (255, 90, 40))))
    return rounded(img)


# ---- blue: modern, technical, musical ----

NAVY, DEEP, BLUE, CYAN, INDIGO = (6, 14, 40), (10, 36, 110), (30, 110, 255), (0, 214, 255), (90, 80, 255)
WHITE = (255, 255, 255, 255)


def tech_grid(img, step=64, alpha=16):
    """Faint graph-paper lines, like an oscilloscope screen."""
    img.alpha_composite(layer(lambda d: [d.line((x, 0, x, S), fill=(150, 200, 255, alpha), width=2)
                                         for x in range(step // 2, S, step)] +
                              [d.line((0, y, S, y), fill=(150, 200, 255, alpha), width=2)
                               for y in range(step // 2, S, step)]))


def blue_base(grid=True):
    img = gradient(NAVY, DEEP, 60)
    img.alpha_composite(layer(lambda d: (d.ellipse((380, -120, 900, 400), fill=BLUE + (150,)),
                                         d.ellipse((-200, 480, 360, 960), fill=CYAN + (70,))))
                        .filter(ImageFilter.GaussianBlur(130)))
    if grid:
        tech_grid(img)
    return img


def concept_b_em():
    """Navy grid; a white E whose middle arm is a waveform, and a cyan glowing zigzag M."""
    img = blue_base()
    xe, xm, y = em_layout(270)

    def mid(d, x, cy):
        for i, hh in enumerate((70, 118, 52)):
            bx = x + 26 + i * 40
            d.rounded_rectangle((bx - 12, cy - hh / 2, bx + 12, cy + hh / 2), radius=12, fill=WHITE)
    shadow(img, layer(lambda d: e_shape(d, xe, y, EM_H, EM_STROKE, (185, None, 185), WHITE, mid)),
           blur=16, offset=8, alpha=110)
    m = fill_with(layer(lambda d: m_zigzag(d, xm, y, 270, EM_H, EM_STROKE, WHITE)), (CYAN, BLUE))
    glow(img, m, blur=22, alpha=170)
    return rounded(img)


def concept_b_ring():
    """Deep blue; a white E inside a ring of radiating bars in cyan to blue."""
    img = blue_base(grid=False)
    cx = cy = S / 2

    def bars(d):
        n = 44
        for i in range(n):
            a = 2 * math.pi * i / n - math.pi / 2
            v = 0.3 + 0.7 * abs(math.sin(i * 0.83) * math.cos(i * 0.29 + 0.6))
            r0, r1 = 206, 206 + 20 + 70 * v
            x0, y0 = cx + r0 * math.cos(a), cy + r0 * math.sin(a)
            x1, y1 = cx + r1 * math.cos(a), cy + r1 * math.sin(a)
            d.line((x0, y0, x1, y1), fill=WHITE, width=14)
            for x, y in ((x0, y0), (x1, y1)):
                d.ellipse((x - 7, y - 7, x + 7, y + 7), fill=WHITE)
    glow(img, fill_with(layer(bars), (CYAN, INDIGO)), blur=18, alpha=140)
    shadow(img, layer(lambda d: e_shape(d, cx - 100, cy - 150, 300, 74, (200, 160, 200), WHITE)),
           blur=14, offset=8, alpha=110)
    return rounded(img)


BRONZE_DARK, BRONZE, GOLD, COPPER, PALE_GOLD = (34, 20, 6), (96, 58, 14), (255, 186, 52), (214, 112, 40), \
    (255, 228, 150)
CREAM = (255, 249, 236, 255)


def concept_b_ring_dev():
    """The b_ring icon in bronze and gold, for the Encore Dev build, so it stands apart from the blue user build."""
    img = gradient(BRONZE_DARK, BRONZE, 60)
    img.alpha_composite(layer(lambda d: (d.ellipse((380, -120, 900, 400), fill=GOLD + (140,)),
                                         d.ellipse((-200, 480, 360, 960), fill=COPPER + (90,))))
                        .filter(ImageFilter.GaussianBlur(130)))
    cx = cy = S / 2

    def bars(d):
        n = 44
        for i in range(n):
            a = 2 * math.pi * i / n - math.pi / 2
            v = 0.3 + 0.7 * abs(math.sin(i * 0.83) * math.cos(i * 0.29 + 0.6))
            r0, r1 = 206, 206 + 20 + 70 * v
            x0, y0 = cx + r0 * math.cos(a), cy + r0 * math.sin(a)
            x1, y1 = cx + r1 * math.cos(a), cy + r1 * math.sin(a)
            d.line((x0, y0, x1, y1), fill=WHITE, width=14)
            for x, y in ((x0, y0), (x1, y1)):
                d.ellipse((x - 7, y - 7, x + 7, y + 7), fill=WHITE)
    glow(img, fill_with(layer(bars), (PALE_GOLD, COPPER)), blur=18, alpha=140)
    shadow(img, layer(lambda d: e_shape(d, cx - 100, cy - 150, 300, 74, (200, 160, 200), CREAM)),
           blur=14, offset=8, alpha=120)
    dev_badge(img)
    return rounded(img)


def dev_badge(img):
    """A gold-on-dark DEV pill at the icon's foot, the same mark as Lịch Việt Dev, so a dev build is plain to see."""
    d = ImageDraw.Draw(img)
    w, h = S * 0.50, S * 0.20
    box = ((S - w) / 2, S * 0.755, (S + w) / 2, S * 0.755 + h)
    d.rounded_rectangle(box, radius=h / 2, fill=(22, 26, 34, 245), outline=(255, 210, 77, 255), width=int(S * 0.012))
    font = ImageFont.load_default()
    for name in ('segoeuib.ttf', 'arialbd.ttf'):
        try:
            font = ImageFont.truetype(name, int(S * 0.135))
            break
        except OSError:
            pass
    d.text((S / 2, box[1] + h / 2), 'DEV', font=font, fill=(255, 210, 77, 255), anchor='mm')


def concept_b_circuit():
    """Navy grid; an E traced in cyan like a circuit: arms run out into nodes, the middle one into a pulse."""
    img = blue_base()
    w = 30
    x0, y0, h = 196, 176, 416
    ym = y0 + h / 2

    def draw(d):
        def seg(pts):
            d.line(pts, fill=WHITE, width=w, joint='curve')
            for px, py in (pts[0], pts[-1]):
                d.ellipse((px - w / 2, py - w / 2, px + w / 2, py + w / 2), fill=WHITE)

        def node(x, y):
            d.ellipse((x - 30, y - 30, x + 30, y + 30), outline=WHITE, width=16)
        seg([(x0 + 260, y0), (x0, y0), (x0, y0 + h), (x0 + 260, y0 + h)])
        node(x0 + 260 + 40, y0)
        node(x0 + 260 + 40, y0 + h)
        # Middle arm: flat, then a heartbeat-like pulse, then flat to a node.
        seg([(x0, ym), (x0 + 110, ym), (x0 + 150, ym - 90), (x0 + 200, ym + 70), (x0 + 240, ym - 40),
             (x0 + 270, ym), (x0 + 330, ym)])
        node(x0 + 330 + 40, ym)
    glow(img, fill_with(layer(draw), (CYAN, BLUE)), blur=20, alpha=190)
    return rounded(img)


def concept_b_glass():
    """Vivid blue light; a frosted glass tile holding a white E with a waveform arm."""
    img = gradient((20, 60, 200), (60, 20, 160), 45)
    img.alpha_composite(layer(lambda d: (d.ellipse((-80, -80, 420, 420), fill=CYAN + (220,)),
                                         d.ellipse((380, 360, 900, 900), fill=INDIGO + (220,)),
                                         d.ellipse((420, -60, 820, 300), fill=BLUE + (200,))))
                        .filter(ImageFilter.GaussianBlur(90)))
    box = (150, 150, S - 150, S - 150)
    blurred = img.filter(ImageFilter.GaussianBlur(30))
    mask = Image.new('L', (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle(box, radius=96, fill=255)
    shadow(img, layer(lambda d: d.rounded_rectangle(box, radius=96, fill=(0, 0, 40, 255))), blur=30, offset=18,
           alpha=80)
    img.paste(blurred, (0, 0), mask)
    img.alpha_composite(layer(lambda d: d.rounded_rectangle(box, radius=96, fill=(255, 255, 255, 46),
                                                            outline=(255, 255, 255, 120), width=5)))

    def mid(d, x, cy):
        for i, hh in enumerate((64, 110, 48)):
            bx = x + 24 + i * 38
            d.rounded_rectangle((bx - 11, cy - hh / 2, bx + 11, cy + hh / 2), radius=11, fill=WHITE)
    img.alpha_composite(layer(lambda d: e_shape(d, 262, 238, 292, 68, (230, None, 230), WHITE, mid)))
    return rounded(img)


def concept_b_trace():
    """Navy grid; E and M drawn as one continuous oscilloscope trace in cyan, running on into a pulse."""
    img = blue_base()
    w = 34
    y0, h = 250, 268
    yb = y0 + h

    def draw(d):
        e0, m0 = 120, 330
        pts = [(e0 + 150, y0), (e0, y0), (e0, yb), (m0, yb), (m0, y0), (m0 + 85, y0 + 150), (m0 + 170, y0),
               (m0 + 170, yb), (m0 + 230, yb), (m0 + 255, yb - 50), (m0 + 285, yb + 36), (m0 + 310, yb),
               (S - 70, yb)]
        d.line(pts, fill=WHITE, width=w, joint='curve')
        for px, py in (pts[0], pts[-1]):
            d.ellipse((px - w / 2, py - w / 2, px + w / 2, py + w / 2), fill=WHITE)
        d.line((e0, y0 + h / 2, e0 + 120, y0 + h / 2), fill=WHITE, width=w)
        d.ellipse((e0 + 120 - w / 2, y0 + h / 2 - w / 2, e0 + 120 + w / 2, y0 + h / 2 + w / 2), fill=WHITE)
        d.ellipse((S - 70 - 26, yb - 26, S - 70 + 26, yb + 26), fill=WHITE)
    glow(img, fill_with(layer(draw), (CYAN, INDIGO)), blur=22, alpha=200)
    return rounded(img)


def concept_b_meter():
    """Navy; an E lit on a column level meter: segments in cyan to blue, the unlit ones faint."""
    img = blue_base(grid=False)
    cols, rows = 4, 9
    sw, sh, gx, gy = 92, 34, 22, 12
    x0 = S / 2 - (cols * sw + (cols - 1) * gx) / 2
    y0 = S / 2 - (rows * sh + (rows - 1) * gy) / 2
    lit_rows = {0, 4, 8}

    def segs(lit):
        def draw(d):
            for c in range(cols):
                for r in range(rows):
                    on = c == 0 or (r in lit_rows and (c < 3 or r != 4))
                    if on == lit:
                        x, y = x0 + c * (sw + gx), y0 + r * (sh + gy)
                        d.rounded_rectangle((x, y, x + sw, y + sh), radius=10, fill=WHITE)
        return layer(draw)
    off = segs(False)
    off.putalpha(off.getchannel('A').point(lambda v: v * 12 // 255))
    img.alpha_composite(off)
    glow(img, fill_with(segs(True), ((150, 240, 255), CYAN)), blur=20, alpha=200)
    return rounded(img)


CONCEPTS = {'b_em': concept_b_em, 'b_ring': concept_b_ring, 'b_ring_dev': concept_b_ring_dev,
            'b_circuit': concept_b_circuit,
            'b_glass': concept_b_glass, 'b_trace': concept_b_trace, 'b_meter': concept_b_meter,
            'em_wave': concept_em_wave, 'em_bars': concept_em_bars, 'em_vinyl': concept_em_vinyl,
            'em_play': concept_em_play,
            'e_note': concept_e_note, 'e_play': concept_e_play, 'e_phones': concept_e_phones,
            'e_round': concept_e_round, 'e_waves': concept_e_waves, 'e_led': concept_e_led,
            'pulse': concept_pulse, 'phones': concept_phones, 'vinyl': concept_vinyl, 'bars': concept_bars,
            'e_wave': concept_e_wave, 'e_neon': concept_e_neon, 'e_vinyl': concept_e_vinyl, 'e_bars': concept_e_bars}
ORDER = tuple(sys.argv[3].split(',')) if len(sys.argv) > 3 else ('pulse', 'phones', 'vinyl', 'bars')


def main():
    if len(sys.argv) not in (3, 4):
        print(__doc__)
        return
    what, out = sys.argv[1], sys.argv[2]
    if what == 'splash':
        # python make_icon.py splash <concept> <res folder>: the larger logo of the launch screen, 120 dp.
        # Flattened onto the launch screen's background (@color/bg) and saved as JPEG: the glow makes a PNG heavy.
        img = CONCEPTS[out]()
        for folder, px in {'drawable-xhdpi': 240, 'drawable-xxhdpi': 360}.items():
            flat = Image.new('RGB', (px, px), (0x0E, 0x10, 0x14))
            small = img.resize((px, px), Image.LANCZOS)
            flat.paste(small, (0, 0), small)
            path = os.path.join(sys.argv[3], folder, 'splash_logo.jpg')
            flat.save(path, quality=90, optimize=True)
            print('wrote', path)
        return
    if what == 'preview':
        icons = [CONCEPTS[k]().resize((192, 192), Image.LANCZOS) for k in ORDER]
        cell = 232
        sheet = Image.new('RGB', (len(icons) * cell + 20, 2 * cell + 20), (235, 235, 240))
        sheet.paste(Image.new('RGB', (sheet.width, cell + 10), (18, 18, 22)), (0, cell + 10))
        for i, icon in enumerate(icons):
            for row in range(2):
                sheet.paste(icon, (20 + i * cell + 10, 20 + row * cell), icon)
        sheet.save(out)
        return
    img = CONCEPTS[what]()
    for folder, px in SIZES.items():
        path = os.path.join(out, folder, 'ic_launcher.png')
        img.resize((px, px), Image.LANCZOS).save(path, optimize=True)
        print('wrote', path)


main()

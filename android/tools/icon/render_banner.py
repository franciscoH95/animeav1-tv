#!/usr/bin/env python3
"""Genera el banner de Android TV (320x180 dp) con el logo y el nombre de la app.

Un vector de Android no puede escribir texto, y el banner de TV debe llevar el nombre de la app,
así que este se genera como PNG. Uso (necesita Pillow y la fuente Avenir Next de macOS):

    python3 tools/icon/render_banner.py

Escribe drawable-xhdpi/tv_banner.png (640x360) y drawable-xxxhdpi/tv_banner.png (1280x720).
La forma del logo es la MISMA que app/src/main/res/drawable/ic_launcher_foreground.xml: si se
cambia, cambiarla en los dos sitios.
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

RES = Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "res"
FONT = "/System/Library/Fonts/Avenir Next.ttc"
FONT_HEAVY = 8          # índice de "Avenir Next Heavy" dentro del .ttc
SS = 4                  # supermuestreo para suavizar los bordes

BG_START, BG_END = "#3A2A86", "#141018"
A_START, A_END = "#D6CCFF", "#7B6CF6"

# Logo en un lienzo de 108 (como el vector del icono).
OUTER = [(54, 22), (83, 84), (25, 84)]
INNER = [(54, 42), (69, 84), (39, 84)]
PLAY = [(49.5, 62), (49.5, 78), (61.5, 70)]


def rgb(hex_color):
    h = hex_color.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def gradient(size, start, end):
    """Degradado diagonal: `start` arriba a la izquierda, `end` abajo a la derecha."""
    w, h = size
    n = int((w * w + h * h) ** 0.5) + 4
    mask = Image.linear_gradient("L").resize((n, n)).rotate(45, resample=Image.BICUBIC)
    left, top = (n - w) // 2, (n - h) // 2
    mask = mask.crop((left, top, left + w, top + h))
    return Image.composite(Image.new("RGB", size, rgb(end)), Image.new("RGB", size, rgb(start)), mask)


def draw_logo(canvas, cx, cy, scale):
    """Pinta la A con el play centrada en (cx, cy); `scale` = píxeles por unidad del lienzo de 108."""
    def tr(p):
        return (cx + (p[0] - 54) * scale, cy + (p[1] - 53) * scale)

    mask = Image.new("L", canvas.size, 0)
    d = ImageDraw.Draw(mask)
    d.polygon([tr(p) for p in OUTER], fill=255)
    d.polygon([tr(p) for p in INNER], fill=0)
    canvas.paste(gradient(canvas.size, A_START, A_END), (0, 0), mask)
    ImageDraw.Draw(canvas).polygon([tr(p) for p in PLAY], fill=(255, 255, 255))


def banner(width, height):
    w, h = width * SS, height * SS
    img = gradient((w, h), BG_START, BG_END)
    logo_h = h * 0.56                      # alto de la A: 62 unidades de 108 = 22..84
    scale = logo_h / 62
    logo_cx = w * 0.19
    draw_logo(img, logo_cx, h / 2, scale)

    # Nombre: "Anime" en blanco y "AV1" en el morado claro de la app.
    # El tamaño se ajusta MIDIENDO el texto: tiene que caber entre el logo y el margen derecho.
    d = ImageDraw.Draw(img)
    x, room = w * 0.355, w * 0.58
    size = int(h * 0.24)
    font = ImageFont.truetype(FONT, size, index=FONT_HEAVY)
    while d.textlength("AnimeAV1", font=font) > room:
        size -= SS
        font = ImageFont.truetype(FONT, size, index=FONT_HEAVY)
    ascent, descent = font.getmetrics()
    y = (h - (ascent + descent)) / 2
    d.text((x, y), "Anime", font=font, fill=(255, 255, 255))
    x += d.textlength("Anime", font=font)
    d.text((x, y), "AV1", font=font, fill=rgb("#B09CF8"))
    return img.resize((width, height), Image.LANCZOS)


def main():
    for folder, (bw, bh) in {"drawable-xhdpi": (640, 360), "drawable-xxxhdpi": (1280, 720)}.items():
        out = RES / folder / "tv_banner.png"
        out.parent.mkdir(parents=True, exist_ok=True)
        banner(bw, bh).save(out, optimize=True)
        print(f"{out.relative_to(RES.parents[3])}  {bw}x{bh}")


if __name__ == "__main__":
    main()

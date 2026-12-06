"""Карточка «Мои итоги года» одной картинкой — чтобы поделиться в мессенджере или в сторис.

1080×1920, как у историй: чёрный фон с живыми линиями VaginaWave (изолинии вокруг точки, у каждого
человека своя), обложка исполнителя года, минуты, трек года, топ-5 исполнителей и строка «жанр ·
эпоха · по часам». Адреса сервера и логина на картинке нет: её отправляют куда угодно.
Шрифт — Inter (пакет fonts-inter в образе), без него — DejaVu, без обоих — встроенный в Pillow.
"""

from __future__ import annotations

import glob
import io
import math
import random
from functools import lru_cache

from PIL import Image, ImageDraw, ImageFont, ImageOps

W, H = 1080, 1920
LEFT = 90
WIDTH = W - 2 * LEFT
FG = (255, 255, 255)
MUTED = (255, 255, 255, 150)
FAINT = (255, 255, 255, 34)
COVER = 560


@lru_cache(maxsize=None)
def font(size: int, weight: str = "Bold") -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    names = {"Bold": ("Bold",), "SemiBold": ("SemiBold", "Medium", "Bold"), "Regular": ("Regular", "Book")}[weight]
    files = sorted(glob.glob("/usr/share/fonts/**/Inter*.[ot]tf", recursive=True))
    for name in names:
        for f in files:
            if f.rsplit("/", 1)[-1].startswith(f"Inter-{name}.") or f.rsplit("/", 1)[-1].startswith(f"Inter{name}."):
                return ImageFont.truetype(f, size)
    fallback = "DejaVuSans-Bold.ttf" if weight != "Regular" else "DejaVuSans.ttf"
    for f in glob.glob(f"/usr/share/fonts/**/{fallback}", recursive=True):
        return ImageFont.truetype(f, size)
    return ImageFont.load_default(size)


def fit(draw: ImageDraw.ImageDraw, text: str, f, width: int) -> str:
    """Обрезать с многоточием, чтобы влезло в ширину."""
    if draw.textlength(text, font=f) <= width:
        return text
    while text and draw.textlength(text + "…", font=f) > width:
        text = text[:-1]
    return text.rstrip() + "…"


def wrap(draw: ImageDraw.ImageDraw, text: str, f, width: int, lines: int) -> list[str]:
    words, out, line = text.split(), [], ""
    for w in words:
        test = f"{line} {w}".strip()
        if draw.textlength(test, font=f) <= width:
            line = test
            continue
        if line:
            out.append(line)
        line = w
        if len(out) == lines:
            break
    if line and len(out) < lines:
        out.append(line)
    if len(out) == lines and " ".join(out) != text:
        out[-1] = fit(draw, out[-1] + " …", f, width)
    return [fit(draw, l, f, width) for l in out]


def topo(img: Image.Image, seed: str) -> None:
    """Изолинии вокруг точки, как на обложках и фоне VaginaWave: у каждого свои."""
    rng = random.Random(seed)
    layer = Image.new("RGBA", img.size)
    d = ImageDraw.Draw(layer)
    cx, cy = rng.uniform(0.6, 0.95) * W, rng.uniform(0.05, 0.3) * H
    for ring in range(26):
        radius = 60 + ring * 58
        lobes, phase, amp = rng.randint(2, 5), rng.uniform(0, 2 * math.pi), 8 + ring * 3.2
        points = []
        for k in range(181):
            a = 2 * math.pi * k / 180
            r = radius + amp * math.sin(lobes * a + phase)
            points.append((cx + r * math.cos(a), cy + r * math.sin(a)))
        d.line(points, fill=FAINT, width=2)
    img.alpha_composite(layer)


def rounded(cover: Image.Image, size: int, radius: int) -> Image.Image:
    cover = ImageOps.fit(cover.convert("RGBA"), (size, size), Image.LANCZOS)
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, size - 1, size - 1), radius, fill=255)
    cover.putalpha(mask)
    return cover


def render(recap: dict, cover_bytes: bytes | None, seed: str) -> bytes:
    """PNG карточки по ответу /api/recap/{year}."""
    slides = {s["type"]: s for s in recap.get("slides", [])}
    summary = slides.get("summary", {})
    top = slides.get("top_artists", {}).get("items", [])
    img = Image.new("RGBA", (W, H), (0, 0, 0, 255))
    topo(img, seed)
    d = ImageDraw.Draw(img)

    d.text((LEFT, 110), "VaginaWave", font=font(40, "SemiBold"), fill=MUTED)
    d.text((LEFT, 162), f"Итоги {recap['year']}", font=font(120), fill=FG)

    y = 350
    cover = None
    if cover_bytes:
        try:
            cover = Image.open(io.BytesIO(cover_bytes))
            cover.load()
        except Exception:  # noqa: BLE001 — не картинка (у демо SVG): обойдёмся без обложки
            cover = None
    if cover is not None:
        img.alpha_composite(rounded(cover, COVER, 36), ((W - COVER) // 2, y))
    else:
        d.rounded_rectangle(((W - COVER) // 2, y, (W + COVER) // 2, y + COVER), 36, outline=FAINT, width=3)
    y += COVER + 50

    artist = summary.get("artist", {}).get("name", "")
    d.text((LEFT, y), "Исполнитель года", font=font(32, "Regular"), fill=MUTED)
    d.text((LEFT, y + 42), fit(d, artist, font(68), WIDTH), font=font(68), fill=FG)
    y += 160

    half = WIDTH // 2 - 20
    right = LEFT + WIDTH // 2 + 20
    d.text((LEFT, y), "Минут музыки", font=font(32, "Regular"), fill=MUTED)
    d.text((LEFT, y + 40), f"{summary.get('minutes', 0):,}".replace(",", " "), font=font(88), fill=FG)
    track = summary.get("track", {})
    d.text((right, y), "Трек года", font=font(32, "Regular"), fill=MUTED)
    ty = y + 44
    for line in wrap(d, track.get("title", ""), font(44), half, 2):
        d.text((right, ty), line, font=font(44), fill=FG)
        ty += 54
    d.text((right, ty + 2), fit(d, track.get("artist", ""), font(32, "Regular"), half), font=font(32, "Regular"), fill=MUTED)
    y += 250

    if top:
        d.text((LEFT, y), "Топ исполнителей", font=font(32, "Regular"), fill=MUTED)
        y += 52
        for a in top[:5]:
            d.text((LEFT, y), str(a.get("rank", "")), font=font(40, "SemiBold"), fill=MUTED)
            d.text((LEFT + 56, y), fit(d, a.get("name", ""), font(40, "SemiBold"), WIDTH - 56), font=font(40, "SemiBold"), fill=FG)
            y += 60

    clock = {"night": "полуночник", "morning": "жаворонок", "day": "музыка днём", "evening": "музыка по вечерам"}
    facts = [summary.get("genre", ""), f"эпоха {summary['era_year']}" if summary.get("era_year") else "",
             clock.get(slides.get("clock", {}).get("part", ""), "музыка круглые сутки")]
    line = " · ".join(x for x in facts if x)
    if line:
        d.text((LEFT, H - 130), fit(d, line, font(34, "Regular"), WIDTH), font=font(34, "Regular"), fill=MUTED)

    out = io.BytesIO()
    img.convert("RGB").save(out, "PNG", optimize=True)
    return out.getvalue()

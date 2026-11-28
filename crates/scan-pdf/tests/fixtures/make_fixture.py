#!/usr/bin/env python3
"""Generate the round-trip fixture: a synthetic scanned page and its OCR payload.

Run from the repository root:  python3 -I crates/scan-pdf/tests/fixtures/make_fixture.py
Deterministic apart from Pillow's JPEG encoder, so commit the outputs rather than regenerating.
"""
import json
import pathlib

from PIL import Image, ImageDraw, ImageFont

HERE = pathlib.Path(__file__).resolve().parent
DPI = 150
WIDTH, HEIGHT = 1240, 1754  # A4 at 150 dpi

LINES = [
    (120, 140, 56, ["Invoice", "2026-10-13"]),
    (120, 260, 40, ["Customer:", "Ångström", "Ltd"]),
    (120, 340, 40, ["Total", "1,234.56", "EUR"]),
    (120, 1500, 32, ["Thank", "you", "for", "your", "business"]),
]

img = Image.new("L", (WIDTH, HEIGHT), 245)
draw = ImageDraw.Draw(img)
# A faint page border so the JPEG is not a flat field.
draw.rectangle([40, 40, WIDTH - 41, HEIGHT - 41], outline=200, width=3)

FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"


def load_font(size):
    try:
        return ImageFont.truetype(FONT, size)
    except OSError:
        return ImageFont.load_default(size=size)


words = []
for x0, y, size, texts in LINES:
    font = load_font(size)
    x = x0
    for text in texts:
        draw.text((x, y), text, fill=20, font=font)
        left, top, right, bottom = draw.textbbox((x, y), text, font=font)
        words.append({"text": text, "left": left, "top": top, "right": right, "bottom": bottom})
        x = right + size // 2

img.save(HERE / "page.jpg", "JPEG", quality=80, dpi=(DPI, DPI))
payload = {
    "version": 1,
    "pages": [{"index": 0, "image_width_px": WIDTH, "image_height_px": HEIGHT, "words": words}],
}
(HERE / "page.json").write_text(json.dumps(payload, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
print(f"wrote page.jpg ({WIDTH}x{HEIGHT}) and page.json with {len(words)} words")

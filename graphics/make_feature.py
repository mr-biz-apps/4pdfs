"""Draws play/graphics/feature-1024x500.png in the family layout (as 4Tasks' feature graphic):
name and tagline on the left, the "4" tile and the app's mark on a panel on the right.
python3 graphics/make_feature.py"""
from PIL import Image, ImageDraw, ImageFont
import pathlib
NAVY, PANEL, WHITE, MUTED, ACCENT, GREY = "#0F172A", "#1E293B", "#F8FAFC", "#94A3B8", "#38BDF8", "#94A3B8"
BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
REG = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
im = Image.new("RGB", (1024, 500), NAVY); d = ImageDraw.Draw(im)
d.text((70, 160), "4PDFs", font=ImageFont.truetype(BOLD, 92), fill=WHITE)
d.rounded_rectangle((74, 271, 195, 278), radius=4, fill=ACCENT)
small = ImageFont.truetype(REG, 33)
d.text((70, 302), "Searchable PDFs", font=small, fill=MUTED)
d.text((70, 348), "from your camera.", font=small, fill=MUTED)
d.text((70, 394), "Offline. No account.", font=small, fill=ACCENT)
d.rounded_rectangle((540, 50, 985, 450), radius=40, fill=PANEL)
for x0 in (557, 777):
    d.rounded_rectangle((x0, 155, x0 + 190, 345), radius=40, fill=NAVY)
f4 = ImageFont.truetype(BOLD, 170); w = d.textlength("4", font=f4)
d.text((557 + 95 - w / 2, 160), "4", font=f4, fill=ACCENT)
# The launcher mark (108-unit viewport), scaled into the right tile.
s, ox, oy = 190 / 108, 777, 155
P = lambda x, y: (ox + x * s, oy + y * s)
d.rounded_rectangle((*P(34, 30), *P(74, 82)), radius=4 * s, fill=WHITE)
d.polygon([P(62, 29), P(75, 29), P(75, 42)], fill=NAVY)          # cut the corner
d.polygon([P(62, 30), P(62, 42), P(74, 42)], fill=GREY)          # the fold
d.rounded_rectangle((*P(25, 54), *P(83, 64)), radius=3 * s, fill=ACCENT)
out = pathlib.Path(__file__).resolve().parent.parent / "play/graphics/feature-1024x500.png"
im.save(out); print(out)

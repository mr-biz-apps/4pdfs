"""Build tests/fixtures/skewed-table.json from page 3 of a real export (not in the repository).

Geometry only: every word's text is replaced. The export draws each row on one baseline,
so the measured tilt (slope -0.0135, from the page image) is restored about each drawn
row's centre to get back boxes like the recogniser's.

    pdftotext -bbox-layout -f 3 -l 3 export.pdf page3.html
    python3 make_skewed_table.py page3.html skewed-table.json
"""
import json, re, sys
SLOPE = -0.0135
PX = 200 / 72
src, out = sys.argv[1], sys.argv[2]
t = open(src, encoding="utf-8").read()
words = []
for m in re.finditer(r'<word xMin="([\d.]+)" yMin="([\d.]+)" xMax="([\d.]+)" yMax="([\d.]+)">(.*?)</word>', t):
    x0, y0, x1, y1 = map(float, m.group(1, 2, 3, 4))
    words.append(dict(text=m.group(5), x0=x0, y0=y0, x1=x1, y1=y1))
# Paragraph lines above the table and the table rows; skip the margin code (x < 20).
body = [w for w in words if 37 < w["y0"] < 78 and w["x0"] > 20]
table = [w for w in words if 144 < w["y0"] < 242 and w["x0"] > 20]
chosen = body + table
# Drawn rows: words drawn on the same baseline share yMin/yMax exactly.
rows = {}
for w in chosen:
    rows.setdefault((round(w["y0"], 1), round(w["y1"], 1)), []).append(w)
for ws in rows.values():
    cx = sum((w["x0"] + w["x1"]) / 2 for w in ws) / len(ws)
    for w in ws:
        dy = SLOPE * ((w["x0"] + w["x1"]) / 2 - cx)
        w["y0"] += dy; w["y1"] += dy
# Recogniser lines: each paragraph line; in the table the letter, the label and the
# amount are three separate lines, as the recogniser's column blocks give them.
amount_no = {}
label_no = {}
out_words = []
line_ids = {}
def lid(key):
    return line_ids.setdefault(key, len(line_ids))
for key in sorted(rows, key=lambda k: k[0]):
    ws = sorted(rows[key], key=lambda w: w["x0"])
    for w in ws:
        if w in body:
            text, line = "word", lid(("body", key))
        elif w["x0"] > 500:
            n = amount_no.setdefault(id(w), len(amount_no) + 1)
            text, line = f"£{n}.00", lid(("amount", key))
        elif w["x1"] < 50:
            text, line = "A", lid(("letter", key))
        else:
            n = label_no.setdefault(key, len(label_no) + 1)
            text, line = f"row{n}", lid(("label", key))
        out_words.append(dict(text=text,
            left=round(w["x0"] * PX), top=round(w["y0"] * PX),
            right=round(w["x1"] * PX), bottom=round(w["y1"] * PX), line=line))
# The rows the page shows: label k goes with amount k (checked against the page image).
json.dump({"version": 1, "pages": [{"index": 0, "image_width_px": 1633,
    "image_height_px": 2339, "words": out_words}]}, open(out, "w"), indent=1, ensure_ascii=False)
print(len(out_words), "words,", len(line_ids), "lines")

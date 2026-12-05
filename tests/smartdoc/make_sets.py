"""Turns SmartDoc 2015 challenge 1 frames into Foldout detector test sets.

    python tests/smartdoc/make_sets.py <frames dir> <out dir> <every nth frame>

(needs numpy and opencv-python-headless; see README.md here)

Writes <out>/portrait and <out>/full, each with <name>.rgba (long side 320,
shrunk by pixel averaging) and index.json ({name, w, h, bg, quad TL TR BR BL}).
portrait: a 3:4 window the frame's full height, centred on the page, as a
phone held upright and closer would see it; frames whose page does not fit
are skipped. full: the 1920x1080 frame as filmed.
"""
import csv, gzip, json, os, sys
import numpy as np, cv2

src, out, every = sys.argv[1], sys.argv[2], int(sys.argv[3])
rows = list(csv.DictReader(gzip.open(os.path.join(src, "metadata.csv.gz"), "rt")))
sets = {"portrait": [], "full": []}
for k in sets: os.makedirs(os.path.join(out, k), exist_ok=True)

for r in rows:
    if int(r["frame_index"]) % every: continue
    img = cv2.imread(os.path.join(src, r["image_path"]))
    if img is None: continue
    H, W = img.shape[:2]
    quad = np.array([[float(r[c + "_x"]), float(r[c + "_y"])] for c in ("tl", "tr", "br", "bl")])
    name = f'{r["bg_name"][-2:]}_{r["model_name"]}_{int(r["frame_index"]):04d}'
    variants = {"full": (img, quad)}
    cw = H * 3 // 4
    x0 = int(round(quad[:, 0].mean() - cw / 2)); x0 = max(0, min(W - cw, x0))
    if quad[:, 0].min() >= x0 + 2 and quad[:, 0].max() <= x0 + cw - 2 and quad[:, 1].min() >= 2 and quad[:, 1].max() <= H - 2:
        variants["portrait"] = (img[:, x0:x0 + cw], quad - [x0, 0])
    for k, (im, q) in variants.items():
        h0, w0 = im.shape[:2]; s = 320 / max(h0, w0)
        w, h = round(w0 * s), round(h0 * s)
        small = cv2.cvtColor(cv2.resize(im, (w, h), interpolation=cv2.INTER_AREA), cv2.COLOR_BGR2RGBA)
        open(os.path.join(out, k, name + ".rgba"), "wb").write(small.tobytes())
        sets[k].append({"name": name, "w": w, "h": h, "bg": r["bg_name"], "quad": (q * s).round(2).tolist()})
for k, idx in sets.items():
    json.dump(idx, open(os.path.join(out, k, "index.json"), "w"))
    print(k, len(idx), "frames")

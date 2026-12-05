"""Camera-like test photos for Foldout's page detector, with known page corners.

Harder than make_scenes.py and closer to what a phone sees: a 3000x4000 photo
of a printed page (real text, a form) warped into place, with soft shadows,
lens vignetting, sensor noise and JPEG compression. Each is shrunk to 320 px
twice, once by averaging pixels (like a browser with imageSmoothingQuality
"high") and once by plain bilinear sampling (like the default), and added to
the index.json that make_scenes.py wrote in the same folder.

    python tests/make_scenes.py tests/scenes
    python tests/make_camera_scenes.py tests/scenes     (needs opencv-python-headless)
"""
import json, os, random, sys
import numpy as np, cv2
from PIL import Image, ImageDraw, ImageFont

OUT = sys.argv[1]
rng = np.random.default_rng(3)
R = random.Random(3)
W, H = 3000, 4000


def font(name, size):
    try:
        return ImageFont.truetype(name, size)
    except OSError:
        return ImageFont.load_default()


def document(w=1240, h=1754, kind="text"):
    """A printed page: a heading and lines of text, optionally a form with boxes."""
    im = Image.new("RGB", (w, h), (245, 244, 238))
    d = ImageDraw.Draw(im)
    body, head = font("DejaVuSans.ttf", 26), font("DejaVuSans-Bold.ttf", 54)
    d.text((100, 90), "INVOICE  No. 20931", font=head, fill=(20, 20, 30))
    words = "lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor".split()
    y = 200
    while y < h - 150:
        if kind == "form" and 600 < y < 1100:
            for _ in range(6):
                d.rectangle((100, y, w - 100, y + 70), outline=(30, 30, 30), width=3)
                d.line((500, y, 500, y + 70), fill=(30, 30, 30), width=3)
                y += 70
            y += 30
            continue
        d.text((100, y), " ".join(R.choice(words) for _ in range(R.randint(6, 11))), font=body, fill=(25, 25, 30))
        y += 40
    return np.array(im)[..., ::-1].astype(np.float32)  # BGR, like the rest


def surface(kind):
    if kind == "wood":
        img = np.zeros((H, W, 3), np.float32) + np.array([60, 90, 140], np.float32)
        grain = np.linspace(0, 60, W)[None, :] + rng.normal(0, 1, (H, 1)).cumsum(0) * 0.02
        return img + (np.sin(grain) * 18)[..., None]
    if kind == "granite":
        n = rng.normal(0, 35, (H // 4, W // 4, 3)).astype(np.float32)
        return 120 + cv2.resize(n, (W, H), interpolation=cv2.INTER_NEAREST)
    if kind == "white_desk":
        return np.zeros((H, W, 3), np.float32) + np.array([212, 214, 216], np.float32)
    if kind == "carpet":
        return 95 + np.repeat(rng.normal(0, 25, (H, W, 1)).astype(np.float32), 3, axis=2)
    if kind == "beige":
        return np.zeros((H, W, 3), np.float32) + np.array([170, 195, 215], np.float32)
    if kind == "floral":
        # A cream bedsheet printed with big yellow flowers and green and
        # grey-violet leaves: as light as paper in places, busy everywhere.
        img = np.zeros((H, W, 3), np.float32) + np.array([131, 154, 167], np.float32)
        for colour, n, size in (((70, 160, 190), 60, 160), ((110, 160, 120), 45, 420), ((120, 100, 105), 30, 380), ((145, 160, 165), 40, 300)):
            for _ in range(n):
                c = (R.randrange(W), R.randrange(H))
                axes = (R.randint(size // 2, size), R.randint(size // 6, size // 3))
                cv2.ellipse(img, c, axes, R.randrange(180), 0, 360, colour, -1, cv2.LINE_AA)
        return img
    return np.zeros((H, W, 3), np.float32) + 50


def spiral(page):
    """Holes and wire loops down the left edge, as on a page torn from a notebook."""
    h = page.shape[0]
    for y in range(60, h - 40, 52):
        cv2.circle(page, (30, y), 11, (60, 60, 60), -1, cv2.LINE_AA)
        cv2.ellipse(page, (14, y), (22, 9), 0, 0, 360, (90, 90, 95), 4, cv2.LINE_AA)
    return page


def place(img, page, quad, bow=0.0):
    """Warps the page onto img at quad. bow curls the top edge by that share of the page's height."""
    h, w = page.shape[:2]
    mask = np.ones((h, w), np.float32)
    if bow:
        ys, xs = np.mgrid[0:h, 0:w].astype(np.float32)
        lift = bow * h * (1 - ((xs - w / 2) / (w / 2)) ** 2)
        page = cv2.remap(page, xs, ys - lift * (1 - ys / h), cv2.INTER_LINEAR, borderValue=(-1, -1, -1))
        mask = (page[..., 0] >= 0).astype(np.float32)
    M = cv2.getPerspectiveTransform(np.float32([[0, 0], [w, 0], [w, h], [0, h]]), np.float32(quad))
    m = cv2.warpPerspective(mask, M, (W, H), flags=cv2.INTER_LINEAR)[..., None]
    return img * (1 - m) + cv2.warpPerspective(page, M, (W, H), flags=cv2.INTER_LINEAR) * m


def shadow_under(quad, offset=(40, 60), soft=60, strength=0.45):
    m = np.zeros((H, W), np.float32)
    cv2.fillPoly(m, [np.int32(np.array(quad) + offset)], 1)
    return 1 - strength * cv2.GaussianBlur(m, (0, 0), soft)


def photograph(img, shade=None, vignette=0.35, noise=5, jpeg=85, motion=0):
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    img = img * (1 - vignette * (((xx - W / 2) / (W / 2)) ** 2 + ((yy - H / 2) / (H / 2)) ** 2) / 2)[..., None]
    if shade is not None:
        img = img * shade[..., None]
    img = cv2.GaussianBlur(img, (0, 0), 2.0)
    if motion:
        k = np.zeros((motion, motion), np.float32)
        k[motion // 2, :] = 1 / motion
        img = cv2.filter2D(img, -1, k)
    img = np.clip(img + rng.normal(0, noise, img.shape).astype(np.float32), 0, 255).astype(np.uint8)
    return cv2.imdecode(cv2.imencode(".jpg", img, [cv2.IMWRITE_JPEG_QUALITY, jpeg])[1], 1)


scenes = []
yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)

q = [(520, 700), (2480, 760), (2650, 3500), (380, 3420)]
scenes.append(("cam_wood", photograph(place(surface("wood"), document(), q), shadow_under(q)), q))

# White page on a white desk: the paper's edge is fainter than the text on it.
q = [(450, 520), (2560, 600), (2600, 3560), (400, 3480)]
scenes.append(("cam_white_desk", photograph(place(surface("white_desk"), document(), q), shadow_under(q, (25, 35), 40, 0.25), vignette=0.5), q))

q = [(600, 650), (2400, 560), (2550, 3300), (500, 3400)]
scenes.append(("cam_granite", photograph(place(surface("granite"), document(kind="form"), q), shadow_under(q)), q))

# Page filling the frame, as when the phone is held close.
q = [(140, 180), (2870, 220), (2900, 3820), (110, 3790)]
scenes.append(("cam_close", photograph(place(surface("wood"), document(), q)), q))

q = [(500, 800), (2500, 800), (2600, 3500), (400, 3500)]
scenes.append(("cam_curl", photograph(place(surface("carpet"), document(), q, bow=0.02), shadow_under(q)), q))

# The phone's soft shadow across half the page: its edge must not be taken for a side.
q = [(450, 600), (2550, 650), (2650, 3450), (350, 3400)]
shade = 1 - 0.5 * cv2.GaussianBlur(((xx * 0.8 + yy) < 2600).astype(np.float32), (0, 0), 80)
scenes.append(("cam_phone_shadow", photograph(place(surface("beige"), document(), q), shade), q))

q = [(1100, 300), (1900, 330), (1950, 3700), (1050, 3680)]
scenes.append(("cam_receipt", photograph(place(surface("dark"), document(600, 2400), q)), q))

# A light keyboard just below the page and a white mug: the bottom side must stay on the paper.
q = [(700, 900), (2500, 950), (2600, 3500), (600, 3450)]
desk = surface("wood")
cv2.rectangle(desk, (0, 3550), (3000, 4000), (200, 200, 200), -1)
cv2.circle(desk, (2750, 500), 260, (235, 235, 235), -1)
scenes.append(("cam_keyboard", photograph(place(desk, document(), q), shadow_under(q)), q))

q = [(900, 500), (2200, 520), (2250, 3450), (850, 3480)]
scenes.append(("cam_motion", photograph(place(surface("granite"), document(), q), motion=25, noise=8, jpeg=60), q))

# Shot from a low angle, grey page on a grey desk: too faint to be sure of.
q = [(900, 1100), (2100, 1100), (2850, 3700), (150, 3700)]
scenes.append(("cam_steep", photograph(place(surface("white_desk") * 0.85, document(kind="form"), q), shadow_under(q, (20, 30), 30, 0.3)), q))

q = [(500, 700), (2450, 650), (2600, 3400), (400, 3500)]
dim = place(surface("wood"), document(), q) * np.array([0.35, 0.45, 0.6], np.float32)
scenes.append(("cam_dim", photograph(dim, noise=14, jpeg=70), q))

# A notebook page on a floral bedsheet (from a real photo the detector
# missed): the page's top edge differs from the cream cloth only in colour,
# light falls off towards the top left, and the left side is a spiral binding.
q = [(560, 950), (2380, 900), (2440, 3600), (520, 3650)]
sheet = surface("floral")
cv2.rectangle(sheet, (2300, -100), (3200, 700), (25, 25, 30), -1)  # a phone lying near the page
page = spiral(document() * 0 + np.array([193, 185, 192], np.float32))
page[180:1600] = np.minimum(page[180:1600], document()[180:1600] * 0.25 + 150)
shade = np.clip(0.72 + 0.28 * (xx / W * 0.6 + yy / H * 0.6), 0, 1)
scenes.append(("cam_floral", photograph(place(sheet, page, q), shade, vignette=0.2), q))

index_path = os.path.join(OUT, "index.json")
index = json.load(open(index_path)) if os.path.exists(index_path) else []
s = 320 / max(W, H)
w, h = round(W * s), round(H * s)
for name, img, quad in scenes:
    for mode, interp in (("avg", cv2.INTER_AREA), ("lin", cv2.INTER_LINEAR)):
        small = cv2.cvtColor(cv2.resize(img, (w, h), interpolation=interp), cv2.COLOR_BGR2RGBA)
        open(os.path.join(OUT, f"{name}_{mode}.rgba"), "wb").write(small.tobytes())
        index.append({"name": f"{name}_{mode}", "w": w, "h": h, "camera": True, "quad": [[x * s, y * s] for x, y in quad]})
    cv2.imwrite(os.path.join(OUT, f"{name}.jpg"), cv2.resize(img, (900, 1200), interpolation=cv2.INTER_AREA))
json.dump(index, open(index_path, "w"))
print(len(scenes) * 2, "camera scenes")

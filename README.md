# Foldout — Document Scanner

A browser-based document scanner: capture a page, straighten it, apply a filter, optionally watermark it, and export a PDF or image set. Everything — camera capture, perspective correction, filtering, watermarking, PDF generation — runs **entirely on-device**. No upload, no account, no network calls.

The whole scanner is one self-contained HTML file (`foldout-scanner.html`). There are three ways to use it:

- **In the browser:** open **https://arrnb.github.io/foldout/** on a phone. Nothing to install.
- **As an installed web app:** in Chrome, open the menu and choose *Install app* (or *Add to Home screen* on iPhone). It then opens full-screen and works offline.
- **As an Android app:** the `android/` folder wraps the same page in a small native app (about 300 KB, Android 10+). See [Android app](#android-app) below.

## Android app

Putting it on the Google Play Store: see [PLAY_STORE.md](PLAY_STORE.md).

`android/` is a minimal Kotlin app that shows `foldout-scanner.html` in a WebView. The HTML is copied in from the repository root at build time, so the website and the app are always the same scanner. The app adds only what a web page cannot do by itself:

- **Take Photo** opens Google's on-device document scanner (ML Kit, part of Google Play services): it finds the page, captures it by itself and crops it. It is far more reliable than Foldout's own detector on hard backgrounds (a white page on a pale bedsheet, which Foldout's detector misses). Up to 30 pages can be scanned in one go; its review screen also offers its own clean-up (shadows, stains, fingers). Back in Foldout each page goes through the filter screen in turn (**Next page (2 of 5)**); Cancel on the corner screen skips a page. On phones without Play services, Foldout's own live camera is used instead (see *Live camera* below). **Choose from Library** opens the system photo picker
- **Searchable PDFs**: the text on each page is read on the phone (ML Kit text recognition, Latin alphabet) and written into the PDF as an invisible layer, so it can be searched and copied. Accents and other non-ASCII characters are simplified (é becomes e; other scripts become "?")
- **Save** writes the PDF or JPGs to *Downloads/Foldout* (through MediaStore, so no storage permission); **Share** hands them to any app through the Android share sheet
- The **Back** button steps back through the scanner's screens and closes the app from the home screen
- If the camera permission is refused, Take Photo falls back to the photo picker
- Tapping the Foldout logo (top left of the scan list) opens **About**, with the version and **Share the app**: the app's own APK goes to the share sheet, so anyone can be sent a copy (they allow installing from that source, then tap Install). A copy installed from the Play Store in parts can't be sent as one file, and the page says so
- If Android stops the app while the phone's camera app is open (common on low memory), the photo is still delivered when it comes back

It asks for **one permission, the camera**, for the live viewfinder, and only the first time you tap Take Photo. Frames are looked at on the phone and never leave it. It has **no internet permission**: the page is bundled inside the app. (The ML Kit libraries ask for internet access to send usage logs; the manifest removes it. The scanner and text recognition models are fetched by Google Play services itself.)

Debug builds from CI are signed with one fixed key (the `FOLDOUT_DEBUG_KEYSTORE` repository secret), so a new build installs over the old one and keeps saved scans. Without the secret (forks, local builds) the usual per-machine debug key is used.

Build it with Android Studio (open the `android/` folder), or from the command line:

```
cd android
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # shrunk with R8, ~300 KB (sign it before installing)
```

GitHub Actions builds the app on every push and attaches the debug APK to each run.

## Features

### Your scans
- The app opens on a list of every scan kept on this device, newest first, each with a thumbnail, page count and date; **New scan** starts one
- The ⋯ menu on a scan opens, renames or deletes it (with a confirmation); a new scan is named after the day ("Scan 5 Dec 2026")
- A scan left with no pages isn't kept

### Capture
- "Scan page" opens a choice of **Take Photo**, **Choose from Library** (existing photo) or **ID card**
- **ID card**: scan the front, then the back (in the Android app, both in one go of the scanner). Both are put on one A4 page at the card's real size, 85.6 × 54 mm, ready to print as an ID copy

### Live camera with auto-capture
- **Take Photo** opens a live viewfinder inside Foldout. About seven times a second the picture is run through the page detector, and the page is outlined as it comes into frame. Detection runs in a background worker, so the viewfinder and buttons don't stutter while a frame is looked at
- With **Auto** on (the switch at the top right, remembered), once the page has been found with confidence and holds still for about a second, the ring on the shutter fills and the photo is taken by itself, then cropped and straightened straight away
- If the page runs out of the picture, the camera says to move back rather than taking a photo with a piece missing
- A look or two that misses the page (a flicker of light, a frame caught mid-focus) doesn't restart the ring or hide the outline, and a page turned about 45° doesn't count as moving when the detector swaps which corner it calls top-left
- A page the camera was sure of is cropped straight away even if the final still is a shade less certain, so auto-capture always ends in the straightened page rather than the corner screen
- The shutter always works by hand; an outline the detector is unsure of opens the corner screen instead of being cropped blindly
- Where the live camera can't open (permission refused, older browsers), Take Photo uses the phone's normal camera route instead
- For testing without a camera, `foldout-scanner.html?fakecam=tests/scenes/persp_a.jpg` plays a picture as the camera feed (it slides in, then shakes slightly)

### Automatic page detection
- When a photo comes in, Foldout finds the page and puts the four corners on it
- When it is sure (score ≥ 0.95), it straightens the page straight away and skips the corner screen; **Back** returns there if you want to adjust. Switch this off with *Auto-crop when a page is found* on the corner screen
- When it is not sure, the corner screen opens with its best guess; when it finds nothing, the corners start at the usual default
- Runs on a 320 px copy of the photo in plain JavaScript (no model, no library, about 25–60 ms for most photos and up to about 100 ms on a busy background), so it works offline and in the app
- How it works: two ways of separating page from background (a brightness split with holes filled in, and an outline traced from brightness edges at three strengths, since a white page's edge on a light desk is often fainter than its text), the largest four-sided shape inside each, each side straightened with a RANSAC line fit (so a thumb over a corner or a dog-ear is ignored) and moved onto the strongest nearby edge that faces the page's way (paper lighter than its surroundings, or darker), then the candidate whose sides run along such edges all the way round wins. Requiring the edge to face the same way on every side is what keeps a keyboard beside the page or a patterned tablecloth from being taken for its outline. A side that fades over many pixels instead of stepping is the edge of a shadow (a phone or hand over the page), and an outline with such a side, or one running along the photo's own border, is never treated as sure
- When none of that is sure, as with a white page on a cream, flowery bedsheet (about as light as the paper, and its pattern breaks up the paper's outline), it runs again on whiteness (the lowest of red, green and blue: high only where a pixel is light and colourless) and then on paperness (whiteness less twice the colourfulness, so a cream cloth scores low even where it is as light as the paper). Each pass also looks for the page's four sides as long straight lines (a Hough transform), which survive gaps in the outline. A line outline only counts if every stretch of every side has paper just inside it and something clearly different just outside, so a line of text or a stripe of the cloth can't stand in for a side. On 80 real camera frames of a spiral notebook page on a floral bedsheet, this outlines the page in 78 (where before it was never found), sure in 15, nine of them in a row
- Tested on 18 synthetic scenes with known corners (rotated, perspective, low light, white-on-white, shadows, thumbs, clutter, cut-off pages, no page) and 24 camera-like ones (12-megapixel renders of a printed page with soft shadows, a phone's shadow across the page, a white desk, a curled edge, a keyboard alongside, motion blur, dim light, a notebook page on a floral bedsheet and JPEG, each shrunk to 320 px with and without pixel averaging): 39 of 42 pass, with corners within 1% of the photo's diagonal (1.6% for the white page on a white desk). The misses are two overlapping sheets, which merge into one outline, and a grey page on a grey desk seen from a low angle; both are flagged as unsure or not found, so the corner screen opens. The test also fails if any scene is wrong but sure, since that would be cropped without asking. `tests/` has the generators and the test, and CI runs them
- Also measured on real phone photos: 2,272 frames of the SmartDoc 2015 benchmark (30 printed pages filmed by hand on five light tables, one of them cluttered), cropped to portrait. The outline is right in 87% and right and sure in 80%, and no frame is sure and wrong. Pages lying on other sheets on the cluttered table are the main miss. `tests/smartdoc/` has the steps to download and rerun it

### Crop & straighten
- Drag 4 corner handles to trace a page's actual edges over a photo taken at an angle
- 4 additional edge-midpoint handles let you nudge a whole side (constrained to one axis) instead of lining up two corners by hand
- A magnifier loupe appears while dragging, showing a zoomed, brightened view of exactly what's under your finger — repositions itself above or below your finger so it's never covered
- Pinch-to-zoom (2 fingers) lets you inspect the image closely; the photo itself never pans/drifts, so corner placement stays precise
- On confirm, a real **perspective (homography) warp** straightens the page — not a simple rectangular crop

### Filters
- Original, Enhance (contrast/brightness), B&W, Grayscale
- The turn button (top right) turns the page a quarter turn clockwise; it sticks with the page
- Live thumbnail previews for each option

### Watermark
- Free text, applied automatically once you type something (no separate on/off switch)
- **7 placement styles**: Center diagonal, Straight center, Tiled repeat, Corner label, Footer band, Top band, and **Custom** (drag directly on the preview to position it anywhere, plus a rotation slider)
- **6 fonts**: Sans, Serif, Mono, Stamp, Script, Condensed
- Size and transparency sliders (persist independently of which placement style is selected)
- **8 color presets** (gray, black, cream, red, orange, green, blue, purple) + a rainbow-ringed custom color picker
- **Per-document or per-page**: a document-wide watermark applies to every page by default; toggling "Apply to every page" off lets a single page carry its own watermark instead. A dropdown ("Different watermark per page") lists every page's current status and jumps you straight into editing any one of them
- A fullscreen inspector (expand icon) lets you check placement/legibility up close with its own pinch-zoom

### Signature
- Take a photo of your signature or upload a picture of it. It is kept exactly as it is (only made smaller, at most 1000 px), on this device; a PNG with a transparent background stays transparent
- The **Sign** tab of the edit screen places it on a page; drag it anywhere and set its size. Like the watermark, it is drawn at export, so it can be moved or removed later
- Each signed page keeps its own copy, so replacing or deleting the saved signature (top right of the scan list) never changes pages already signed

### Document management
- Multi-page documents with reorder (left/right), delete (with Undo), and per-page filter, signature and watermark re-editing, all from the page grid; tapping a page opens it
- Home screen thumbnails show the resolved watermark (global or page-specific override) so you can see the real output before exporting

### Export
- **PDF**: all pages combined into one file. Page size **A4**, **Letter** (landscape pages get a landscape sheet) or **Fit photo** (the page is the scan's own shape, no margin)
- **Images**: each page as its own JPG
- **File size**: *Best quality*, or *Smaller* (pages re-encoded at most 1200 px, roughly a third of the size), for portals and email limits
- **Password**: the PDF is encrypted with AES-256 (PDF 2.0 standard security, revision 6, made with the browser's WebCrypto). Every PDF reader asks for the password to open it; a forgotten password can't be recovered
- **Save** or **Share** (Android share sheet in the app, the Web Share API in browsers that can share files)
- Both honor each page's resolved watermark at full export resolution (not just preview resolution)
- Pages without a watermark go into the PDF exactly as stored — no second round of JPEG compression

### Keeps your scans
- Every scan (pages, watermark settings, title) and the saved signature are kept in IndexedDB, on this device only, as you work, so a refresh, a closed tab, or the phone killing the app in the background loses nothing
- The single scan kept by earlier versions becomes the first scan in the list

## Privacy model

Everything — image capture, the perspective warp, filters, watermark compositing, and PDF assembly — happens in the browser using Canvas and plain JavaScript. The PDF is written by a small built-in writer (a JPEG can go into a PDF as-is), so the page loads **no external scripts and makes no network requests at all**; it works offline once opened. Saved scans stay in this browser's storage on this device.

## Performance notes

- Very large camera photos (50–200 MP) are scaled to 4096 px on the long side when loaded, which keeps them inside browser canvas limits; the straightened page is capped at 1500 px anyway
- Photos are read through object URLs rather than base64 strings
- The filter screen builds its four preview chips from a 160 px copy and only filters the full page for the filter you pick
- Watermark sliders and drags redraw at most once per frame
- Home-screen thumbnails are drawn at 600 px instead of full page size
- The perspective warp's per-pixel loop is unrolled and samples pixel centres

## Known limitations

- Page detection can merge overlapping sheets and is untested on real-world photos of unusual pages (very glossy, see-through, or the same colour as the table); the corner screen is always there to fix it
- JPG export downloads one file at a time rather than as a single zip
- The signature picture is placed as it is, background included; a picture cropped close to the signature, or a transparent PNG, fits best
- PDF passwords protect opening the file; the PDF gives every permission (printing, copying) once opened
- Tested primarily on mobile Chrome/Safari; desktop browsers will work but the UI is optimized for a phone-width screen

## Possible next steps

- Shadow and glare removal on the straightened page
- OCR / searchable-text layer for the website's PDFs (the Android app has one)
- Zip bundling for multi-image export

# Real-photo benchmark: SmartDoc 2015, challenge 1

About 25,000 frames from a tablet camera's preview, filmed by hand: 30
printed pages (data sheets, letters, magazine pages, papers, forms, tax
forms), each on 5 light tables, the fifth cluttered with a mouse, a mug,
pens and other sheets. Every frame is labelled with the page's four corners.
It is too big for the repo and for CI, so it is run by hand.

    # 1. download and check (972 MB; licence CC BY 4.0)
    curl -LO https://github.com/jchazalon/smartdoc15-ch1-dataset/releases/download/v2.0.0/frames.tar.gz
    curl -LO https://github.com/jchazalon/smartdoc15-ch1-dataset/releases/download/v2.0.0/sha256.chksum
    sha256sum -c sha256.chksum --ignore-missing
    mkdir frames && tar xzf frames.tar.gz -C frames

    # 2. every 10th frame, shrunk to 320 px: "portrait" (a 3:4 crop around
    #    the page, as a phone held upright and closer sees it) and "full"
    python tests/smartdoc/make_sets.py frames sd 10

    # 3. score the detector, per table
    node tests/smartdoc/evaluate.mjs foldout-scanner.html sd/portrait
    node tests/smartdoc/evaluate.mjs foldout-scanner.html sd/full

"right" means every corner within 3% of the frame's diagonal; "right+sure"
would be cropped or captured without asking; SURE-WRONG must stay at zero.

Credit: J.-C. Burie, J. Chazalon, M. Coustaty et al., "ICDAR2015 Competition
on Smartphone Document Capture and OCR (SmartDoc)", ICDAR 2015.

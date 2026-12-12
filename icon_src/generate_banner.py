#!/usr/bin/env python3
"""Regenerate tv_banner.png: solid navy (no alpha) 320x180 with card + wordmark,
kept inside safe margins so the TV launcher cannot crop into the artwork.
"""
from PIL import Image

NAVY = (0, 11, 46, 255)
W, H = 320, 180

src = Image.open("assets/icon.png").convert("RGBA")
card = Image.open("icon_src/_card_holes.png").convert("RGBA")   # transparent-corner card
wordmark = src.crop((464, 1059, 1455 + 1, 1223 + 1))            # white "BitStream"

def fit(img, box_w, box_h):
    s = min(box_w / img.width, box_h / img.height)
    return img.resize((max(1, round(img.width * s)), max(1, round(img.height * s))), Image.LANCZOS)

banner = Image.new("RGBA", (W, H), NAVY)

# Layout: card top-center, wordmark below. Safe margin ~14px all around.
MARGIN = 14
card_h = 96                      # card height budget
rc = fit(card, card_h, card_h)   # square-ish card
cx = (W - rc.width) // 2
cy = MARGIN
banner.alpha_composite(rc, (cx, cy))

# wordmark under the card, within remaining vertical space
wm_top = cy + rc.height + 6
avail_h = H - MARGIN - wm_top
rw = fit(wordmark, W - 2 * MARGIN, avail_h)
wx = (W - rw.width) // 2
wy = wm_top + (avail_h - rw.height) // 2
banner.alpha_composite(rw, (wx, wy))

# flatten onto opaque navy (drop alpha entirely)
flat = Image.new("RGB", (W, H), NAVY[:3])
flat.paste(banner, (0, 0), banner)
flat.save("app/src/main/res/drawable/tv_banner.png")
print("wrote tv_banner.png", flat.size, "card", rc.size, "at", (cx, cy), "wordmark", rw.size, "at", (wx, wy))

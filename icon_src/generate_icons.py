#!/usr/bin/env python3
"""Regenerate launcher icons from the clean card logo (icon_src/_card_holes.png).

Adaptive icon (Android 8+):
  - background layer: solid navy, full-bleed (only this gets clipped by the mask)
  - foreground layer: the card, scaled into the 72/108 safe zone, centered
Legacy icon (Android <8): the card on navy, rounded to a square with small margin.
"""
import os
from PIL import Image

RES = "app/src/main/res"
NAVY = (0, 11, 46, 255)

# density -> (legacy ic_launcher px, adaptive foreground px=108dp)
DENSITIES = {
    "mdpi":    (48, 108),
    "hdpi":    (72, 162),
    "xhdpi":   (96, 216),
    "xxhdpi":  (144, 324),
    "xxxhdpi": (192, 432),
}

card = Image.open("icon_src/_card_holes.png").convert("RGBA")

def scaled_card(target, frac):
    """Return card scaled so its longest side == target*frac, centered on a
    transparent target x target canvas."""
    inner = int(round(target * frac))
    cw, ch = card.size
    s = inner / max(cw, ch)
    rc = card.resize((max(1, int(cw * s)), max(1, int(ch * s))), Image.LANCZOS)
    canvas = Image.new("RGBA", (target, target), (0, 0, 0, 0))
    canvas.paste(rc, ((target - rc.width) // 2, (target - rc.height) // 2), rc)
    return canvas

for dens, (legacy_px, fg_px) in DENSITIES.items():
    mip = os.path.join(RES, f"mipmap-{dens}")
    os.makedirs(mip, exist_ok=True)

    # --- adaptive foreground: card in the safe zone (72/108 = 0.667) ---
    fg = scaled_card(fg_px, 0.66)
    fg.save(os.path.join(mip, "ic_launcher_foreground.png"))

    # --- legacy square icon: navy bg + card at ~90% ---
    legacy = Image.new("RGBA", (legacy_px, legacy_px), NAVY)
    lc = scaled_card(legacy_px, 0.90)
    legacy.alpha_composite(lc)
    legacy.save(os.path.join(mip, "ic_launcher.png"))

    print(f"{dens}: foreground {fg_px}px, legacy {legacy_px}px")

print("done")

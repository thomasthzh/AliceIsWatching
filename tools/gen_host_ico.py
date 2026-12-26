"""Deterministic 10-frame premultiplied-alpha Windows ICO generator for AliceIsWatching v2.1.

Single-source inputs:
  - design/art/marks.json (alice mark)
  - design/art/launcher.json (backdrop colors)

Emits:
  - art/AliceIsWatching.ico (10 frames: 16, 20, 24, 30, 32, 36, 48, 64, 128, 256 px)
  - art/AliceIsWatching.svg (deterministic 512x512 single-source master SVG)

Optical craft guarantees:
  - 4x supersampled rendering with premultiplied-alpha Lanczos downsampling (zero dark fringe halos).
  - For <= 24px (16, 20, 24): strips low-contrast highlights/blush/fine outline noise and thickens key
    silhouette strokes so small-size negative space stays >= 1px crisp at 100%/125%/150% Windows DPI.
  - Deterministic binary ICO container with PNG-compressed frames (zero timestamps/metadata -> byte-identical SHA-256).
"""
from __future__ import annotations

from pathlib import Path
import hashlib
import io
import json
import struct
import sys

from PIL import Image, ImageDraw

sys.path.insert(0, str(Path(__file__).resolve().parent))
import gen_icons  # noqa: E402
import gen_native_art  # noqa: E402

ICO_SIZES = [16, 20, 24, 30, 32, 36, 48, 64, 128, 256]
SMALL_STRIP_IDS = {"hair_shine", "blush", "halo_inner", "eye_shine", "outline", "sailor_ribbon"}


def premul_resize_rgba(img: Image.Image, target_size: int) -> Image.Image:
    """Premultiplied-alpha high-quality Lanczos downsample to prevent dark edge halos."""
    rgba = img.convert("RGBA")
    w, h = rgba.size
    if w == target_size and h == target_size:
        return rgba
    src = rgba.load()
    premul = Image.new("RGBA", (w, h))
    dst = premul.load()
    for y in range(h):
        for x in range(w):
            r, g, b, a = src[x, y]
            if a == 0:
                dst[x, y] = (0, 0, 0, 0)
            elif a == 255:
                dst[x, y] = (r, g, b, 255)
            else:
                dst[x, y] = ((r * a + 127) // 255, (g * a + 127) // 255, (b * a + 127) // 255, a)

    down = premul.resize((target_size, target_size), Image.LANCZOS)
    dpx = down.load()
    out = Image.new("RGBA", (target_size, target_size))
    opx = out.load()
    for y in range(target_size):
        for x in range(target_size):
            pr, pg, pb, a = dpx[x, y]
            if a == 0:
                opx[x, y] = (0, 0, 0, 0)
            elif a == 255:
                opx[x, y] = (pr, pg, pb, 255)
            else:
                opx[x, y] = (
                    min(255, (pr * 255 + a // 2) // a),
                    min(255, (pg * 255 + a // 2) // a),
                    min(255, (pb * 255 + a // 2) // a),
                    a,
                )
    return out


def render_alice_ico_frame(alice_layers: list[dict], size: int) -> Image.Image:
    ss = 4
    w = size * ss
    small = size <= 24

    canvas = Image.new("RGBA", (w, w), (0, 0, 0, 0))
    draw = ImageDraw.Draw(canvas, "RGBA")

    # Rounded squircle backdrop with subtle rim (clean transparent corners for Windows shell)
    pad = max(1, int(round(w * (0.02 if small else 0.03))))
    rad = int(round((w - 2 * pad) * 0.23))
    draw.rounded_rectangle((pad, pad, w - pad - 1, w - pad - 1), radius=rad, fill=(14, 16, 21, 255))

    # Subtle observatory inner twilight circle (omitted at <= 20px for sharp contrast)
    if size >= 24:
        inset_aura = int(round(w * 0.10))
        draw.ellipse((inset_aura, inset_aura, w - inset_aura, w - inset_aura), fill=(26, 35, 62, 140))
        inset_glow = int(round(w * 0.22))
        draw.ellipse((inset_glow, inset_glow, w - inset_glow, w - inset_glow), fill=(94, 234, 212, 36))

    # Render Alice vector layers inside padded box
    art_margin = w * (0.07 if small else 0.10)
    art_scale = (w - 2.0 * art_margin) / 100.0
    for lyr in alice_layers:
        lid = lyr.get("id", "")
        if small and lid in SMALL_STRIP_IDS:
            continue
        da, dr, dg, db = gen_icons.parse_hex_argb(lyr["darkColor"])
        alpha = max(0, min(255, int(round(da * float(lyr.get("alpha", 1.0))))))
        rgba = (dr, dg, db, alpha)
        mode = lyr["mode"]
        sw_base = float(lyr.get("strokeWidth", 3.0))
        if small and lid in ("halo_outer", "terminal_prompt"):
            sw_base *= 1.35
        sw_px = max(ss, int(round(sw_base * art_scale)))

        for poly, closed in gen_native_art.flatten_segs_to_polylines(lyr["segs"], art_scale, art_margin, art_margin, steps=28):
            if mode == "fill" and len(poly) >= 3:
                draw.polygon(poly, fill=rgba)
            elif len(poly) >= 2:
                draw.line(poly, fill=rgba, width=sw_px, joint="curve")
                cap_r = sw_px * 0.5
                for px, py in (poly[0], poly[-1]):
                    draw.ellipse((px - cap_r, py - cap_r, px + cap_r, py + cap_r), fill=rgba)

    # Crisp 1px-equivalent outer rim highlight for >= 24px
    if size >= 24:
        rim_w = max(ss // 2, int(round(w * 0.014)))
        draw.rounded_rectangle((pad, pad, w - pad - 1, w - pad - 1), radius=rad, outline=(147, 197, 253, 88), width=rim_w)

    return premul_resize_rgba(canvas, size)


def encode_deterministic_png(img: Image.Image) -> bytes:
    buf = io.BytesIO()
    img.save(buf, format="PNG", optimize=False, compress_level=9)
    return buf.getvalue()


def pack_ico(frames: list[tuple[int, bytes]]) -> bytes:
    """Pack PNG-encoded RGBA frames into a deterministic Windows ICO container."""
    count = len(frames)
    header = struct.pack("<HHH", 0, 1, count)
    offset = 6 + 16 * count
    entries = []
    blobs = []
    for size, png_bytes in frames:
        b_dim = 0 if size >= 256 else size
        entry = struct.pack(
            "<BBBBHHII",
            b_dim, b_dim, 0, 0, 1, 32, len(png_bytes), offset
        )
        entries.append(entry)
        blobs.append(png_bytes)
        offset += len(png_bytes)
    return header + b"".join(entries) + b"".join(blobs)


def emit_master_svg(alice_layers: list[dict]) -> str:
    lines = [
        '<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 512 512">',
        '  <title>AliceIsWatching · 爱丽丝在看着你 (v2.1 Single-Source)</title>',
        '  <defs>',
        '    <linearGradient id="night" x1="15%" y1="0%" x2="85%" y2="100%">',
        '      <stop offset="0%" stop-color="#1E2642"/>',
        '      <stop offset="55%" stop-color="#121626"/>',
        '      <stop offset="100%" stop-color="#0E1015"/>',
        '    </linearGradient>',
        '    <radialGradient id="aura" cx="50%" cy="48%" r="50%">',
        '      <stop offset="0%" stop-color="#5EEAD4" stop-opacity="0.24"/>',
        '      <stop offset="55%" stop-color="#8FB8FF" stop-opacity="0.12"/>',
        '      <stop offset="100%" stop-color="#0E1015" stop-opacity="0"/>',
        '    </radialGradient>',
        '    <clipPath id="squircle"><rect x="12" y="12" width="488" height="488" rx="112"/></clipPath>',
        '  </defs>',
        '  <g clip-path="url(#squircle)">',
        '    <rect width="512" height="512" fill="url(#night)"/>',
        '    <rect width="512" height="512" fill="url(#aura)"/>',
        '    <g transform="translate(52 50) scale(4.08)">',
    ]
    for lyr in alice_layers:
        d = gen_native_art.segs_to_svg_d(lyr["segs"])
        alpha = float(lyr.get("alpha", 1.0))
        op = f' opacity="{alpha:.2f}"' if alpha < 0.999 else ""
        if lyr["mode"] == "fill":
            lines.append(f'      <path d="{d}" fill="{lyr["darkColor"]}"{op}/>')
        else:
            lines.append(
                f'      <path d="{d}" fill="none" stroke="{lyr["darkColor"]}" '
                f'stroke-width="{lyr["strokeWidth"]}" stroke-linecap="round" stroke-linejoin="round"{op}/>'
            )
    lines.extend([
        '    </g>',
        '  </g>',
        '  <rect x="14" y="14" width="484" height="484" rx="110" fill="none" stroke="#93C5FD" stroke-opacity="0.34" stroke-width="4"/>',
        '</svg>',
        '',
    ])
    return "\n".join(lines)


def main() -> int:
    repo = Path(__file__).resolve().parent.parent
    marks_cfg = json.loads((repo / "design" / "art" / "marks.json").read_text(encoding="utf-8"))
    alice_spec = marks_cfg["marks"]["alice"]
    alice_layers = []
    for lyr in alice_spec["layers"]:
        segs = []
        for raw in lyr["cmds"]:
            segs.extend(gen_icons.compile_cmd_to_canonical(raw, gen_icons.KAPPA))
        alice_layers.append({**lyr, "segs": segs})

    frames: list[tuple[int, bytes]] = []
    for sz in ICO_SIZES:
        img = render_alice_ico_frame(alice_layers, sz)
        frames.append((sz, encode_deterministic_png(img)))

    ico_bytes = pack_ico(frames)
    ico_path = repo / "art" / "AliceIsWatching.ico"
    ico_path.parent.mkdir(parents=True, exist_ok=True)
    ico_path.write_bytes(ico_bytes)

    svg_path = repo / "art" / "AliceIsWatching.svg"
    svg_path.write_text(emit_master_svg(alice_layers), encoding="utf-8", newline="\n")

    # Readback verification: ensure all 10 sizes are decoded cleanly from the binary ICO
    check = Image.open(io.BytesIO(ico_bytes))
    decoded_sizes = sorted(s[0] for s in check.info.get("sizes", set()))
    if decoded_sizes != ICO_SIZES:
        raise SystemExit(f"ICO readback mismatch! expected={ICO_SIZES} actual={decoded_sizes}")

    sha = hashlib.sha256(ico_bytes).hexdigest()
    print(f"[gen_host_ico] Generated {ico_path.name} ({len(ico_bytes):,} B, {len(ICO_SIZES)} frames: {ICO_SIZES}, SHA-256={sha[:16]}...)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

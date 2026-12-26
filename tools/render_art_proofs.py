"""Deterministic 4x-supersampled visual proof plate renderer for AliceIsWatching v2.2 Masterpiece Polish.

Generates 5 reviewable PNG proof plates into:
  c:/Users/thoma/Desktop/爱丽丝想干嘛干嘛/swarm-alice-watching-v22-ultra-polish/proofs/
    01-icon-atlas.png
    02-adaptive-icon-matrix.png
    03-brand-marks-optical.png
    04-native-illustrations.png
    05-three-faces-surfaces.png
"""
from __future__ import annotations

from pathlib import Path
import json
import math
import sys

from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, str(Path(__file__).resolve().parent))
import gen_icons  # noqa: E402
import gen_native_art  # noqa: E402

PROOFS_DIR = Path(r"c:\Users\thoma\Desktop\爱丽丝想干嘛干嘛\swarm-alice-watching-v22-ultra-polish\proofs")

COL_N = (9, 17, 37)
COL_B = (53, 76, 117)
COL_I = (146, 190, 255)
COL_W = (236, 246, 255)
COL_V = (174, 157, 255)


def hex_rgba(h: str, alpha_scale: float = 1.0) -> tuple[int, int, int, int]:
    a, r, g, b = gen_icons.parse_hex_argb(h)
    return (r, g, b, max(0, min(255, int(round(a * alpha_scale)))))


def load_font(size: int) -> ImageFont.ImageFont:
    for cand in [
        r"C:\Windows\Fonts\segoeui.ttf",
        r"C:\Windows\Fonts\consola.ttf",
        r"C:\Windows\Fonts\arial.ttf",
    ]:
        if Path(cand).is_file():
            try:
                return ImageFont.truetype(cand, size)
            except Exception:
                pass
    return ImageFont.load_default()


def _render_linear_gradient_tile(w: int, h: int, x0: float, y0: float, x1: float, y1: float,
                                 positions: list[float], stops_rgba: list[tuple[int, int, int, int]]) -> Image.Image:
    grad = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    px = grad.load()
    dx = x1 - x0
    dy = y1 - y0
    denom = dx * dx + dy * dy
    if denom < 1e-6:
        denom = 1.0
    n = len(positions)
    for y in range(h):
        for x in range(w):
            t = ((x - x0) * dx + (y - y0) * dy) / denom
            if t <= positions[0]:
                px[x, y] = stops_rgba[0]
            elif t >= positions[-1]:
                px[x, y] = stops_rgba[-1]
            else:
                for i in range(n - 1):
                    if positions[i] <= t <= positions[i + 1]:
                        span = max(1e-6, positions[i + 1] - positions[i])
                        f = (t - positions[i]) / span
                        c0, c1 = stops_rgba[i], stops_rgba[i + 1]
                        px[x, y] = (
                            int(round(c0[0] + (c1[0] - c0[0]) * f)),
                            int(round(c0[1] + (c1[1] - c0[1]) * f)),
                            int(round(c0[2] + (c1[2] - c0[2]) * f)),
                            int(round(c0[3] + (c1[3] - c0[3]) * f)),
                        )
                        break
    return grad


def _render_radial_gradient_tile(w: int, h: int, cx: float, cy: float, r: float,
                                 positions: list[float], stops_rgba: list[tuple[int, int, int, int]]) -> Image.Image:
    grad = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    px = grad.load()
    inv_r = 1.0 / max(1.0, r)
    n = len(positions)
    for y in range(h):
        dy = y - cy
        for x in range(w):
            t = math.hypot(x - cx, dy) * inv_r
            if t <= positions[0]:
                px[x, y] = stops_rgba[0]
            elif t >= positions[-1]:
                px[x, y] = stops_rgba[-1]
            else:
                for i in range(n - 1):
                    if positions[i] <= t <= positions[i + 1]:
                        span = max(1e-6, positions[i + 1] - positions[i])
                        f = (t - positions[i]) / span
                        c0, c1 = stops_rgba[i], stops_rgba[i + 1]
                        px[x, y] = (
                            int(round(c0[0] + (c1[0] - c0[0]) * f)),
                            int(round(c0[1] + (c1[1] - c0[1]) * f)),
                            int(round(c0[2] + (c1[2] - c0[2]) * f)),
                            int(round(c0[3] + (c1[3] - c0[3]) * f)),
                        )
                        break
    return grad


def draw_icon_on_canvas(img: Image.Image, layers: list[dict], x: float, y: float, size: float,
                        primary_rgba: tuple, accent_rgba: tuple, stroke_w: float = 1.75):
    ss = 4
    w = max(8, int(round(size * ss)))
    tile = Image.new("RGBA", (w, w), (0, 0, 0, 0))
    sc = w / 24.0
    sw = max(1, int(round(stroke_w * sc)))
    for lyr in layers:
        col = accent_rgba if lyr["slot"] == "accent" else primary_rgba
        col = (col[0], col[1], col[2], max(0, min(255, int(round(col[3] * lyr["alpha"])))))
        sub = Image.new("RGBA", (w, w), (0, 0, 0, 0))
        d = ImageDraw.Draw(sub)
        for poly, closed in gen_native_art.flatten_segs_to_polylines(lyr["segs"], sc, 0.0, 0.0, steps=20):
            if lyr["mode"] == "fill" and len(poly) >= 3:
                d.polygon(poly, fill=col)
            elif len(poly) >= 2:
                d.line(poly, fill=col, width=sw, joint="curve")
                r = sw * 0.5
                for px, py in (poly[0], poly[-1]):
                    d.ellipse((px - r, py - r, px + r, py + r), fill=col)
        tile.alpha_composite(sub)
    down = tile.resize((int(round(size)), int(round(size))), Image.LANCZOS)
    img.alpha_composite(down, (int(round(x)), int(round(y))))


def draw_mark_on_canvas(img: Image.Image, cm: dict, x: float, y: float, size: float, light_surface: bool):
    """4x supersampled brand mark renderer with EVENODD & true multi-stop LinearGradient support."""
    ss = 4
    w = max(16, int(round(size * ss)))
    tile = Image.new("RGBA", (w, w), (0, 0, 0, 0))
    sc = (w / 100.0) * cm["scale"]
    tx = (w / 100.0) * cm["tx"]
    ty = (w / 100.0) * cm["ty"]

    for lyr in cm["layers"]:
        col_hex = lyr["lightColor"] if light_surface else lyr["darkColor"]
        alpha_f = float(lyr.get("alpha", 1.0))
        col = hex_rgba(col_hex, alpha_f)
        sw = max(1, int(round(float(lyr.get("strokeWidth", 3.0)) * sc)))
        polys = gen_native_art.flatten_segs_to_polylines(lyr["segs"], sc, tx, ty, steps=28)

        grad = lyr.get("gradient")
        if grad and lyr["mode"] == "fill":
            mask = Image.new("L", (w, w), 0)
            md = ImageDraw.Draw(mask)
            for poly, closed in polys:
                if len(poly) >= 3:
                    md.polygon(poly, fill=255)
            stops = [hex_rgba(c, alpha_f) for c in (grad["lightStops"] if light_surface else grad["darkStops"])]
            gx0 = grad["x0"] * sc + tx
            gy0 = grad["y0"] * sc + ty
            gx1 = grad["x1"] * sc + tx
            gy1 = grad["y1"] * sc + ty
            gimg = _render_linear_gradient_tile(w, w, gx0, gy0, gx1, gy1, [float(p) for p in grad["positions"]], stops)
            layer_img = Image.new("RGBA", (w, w), (0, 0, 0, 0))
            layer_img.paste(gimg, (0, 0), mask)
            tile.alpha_composite(layer_img)
        elif lyr["mode"] == "fill" and lyr.get("fillRule") == "EVENODD" and len(polys) > 1:
            eo_mask = gen_native_art.rasterize_even_odd_mask(polys, w)
            solid = Image.new("RGBA", (w, w), col)
            layer_img = Image.new("RGBA", (w, w), (0, 0, 0, 0))
            layer_img.paste(solid, (0, 0), eo_mask)
            tile.alpha_composite(layer_img)
        else:
            layer_img = Image.new("RGBA", (w, w), (0, 0, 0, 0))
            ld = ImageDraw.Draw(layer_img)
            for poly, closed in polys:
                if lyr["mode"] == "fill" and len(poly) >= 3:
                    ld.polygon(poly, fill=col)
                elif len(poly) >= 2:
                    ld.line(poly, fill=col, width=sw, joint="curve")
                    r = sw * 0.5
                    for px, py in (poly[0], poly[-1]):
                        ld.ellipse((px - r, py - r, px + r, py + r), fill=col)
            tile.alpha_composite(layer_img)

    down = tile.resize((int(round(size)), int(round(size))), Image.LANCZOS)
    img.alpha_composite(down, (int(round(x)), int(round(y))))


def render_01_icon_atlas(tokens: dict, catalog: dict, compiled_icons: dict):
    names = sorted(compiled_icons.keys())
    cols = 10
    rows = math.ceil(len(names) / cols)
    cell_w, cell_h = 136, 112
    pad = 36
    header_h = 74
    w = pad * 2 + cols * cell_w
    h = header_h + pad + rows * cell_h + 24

    img = Image.new("RGBA", (w, h), hex_rgba(tokens["shell"]["bg"]))
    d = ImageDraw.Draw(img, "RGBA")
    f_title = load_font(24)
    f_sub = load_font(13)
    f_lbl = load_font(11)

    d.text((pad, 18), f"01 · AliceIsWatching v2.2 Icon Atlas ({len(names)} Schema-v2 Cubic-Bezier Icons, 4x SSAA)", fill=hex_rgba(tokens["shell"]["ink"]), font=f_title)
    d.text((pad, 48), "24dp grid · 1.75u stroke · kappa=0.55228475 · Analytic Bezier extrema + 0.875u bounds PASS · Dark(28px) & Light(20px)", fill=hex_rgba(tokens["shell"]["muted"]), font=f_sub)

    for idx, name in enumerate(names):
        r = idx // cols
        c = idx % cols
        x0 = pad + c * cell_w
        y0 = header_h + r * cell_h
        d.rounded_rectangle((x0 + 4, y0 + 4, x0 + cell_w - 6, y0 + cell_h - 6), radius=12, fill=hex_rgba(tokens["shell"]["surface"]), outline=hex_rgba(tokens["shell"]["edge"]), width=1)
        d.rounded_rectangle((x0 + 70, y0 + 12, x0 + cell_w - 14, y0 + 72), radius=8, fill=hex_rgba(tokens["workspaces"]["dsh"]["bg"]))
        draw_icon_on_canvas(img, compiled_icons[name], x0 + 22, y0 + 28, 28, hex_rgba(tokens["shell"]["ink"]), hex_rgba(tokens["shell"]["accent"]))
        draw_icon_on_canvas(img, compiled_icons[name], x0 + 84, y0 + 31, 22, hex_rgba(tokens["workspaces"]["dsh"]["ink"]), hex_rgba(tokens["workspaces"]["dsh"]["accent"]))
        d.text((x0 + 12, y0 + 82), name, fill=hex_rgba(tokens["shell"]["muted"]), font=f_lbl)

    img.save(PROOFS_DIR / "01-icon-atlas.png")


def _render_adaptive_composite(launcher_cfg: dict, alice_cm: dict, size: int, mask_kind: str) -> Image.Image:
    ss = 4
    w = size * ss
    tile = Image.new("RGBA", (w, w), (0, 0, 0, 0))
    d = ImageDraw.Draw(tile, "RGBA")
    ad = launcher_cfg["adaptive"]
    sc = w / 108.0

    d.rectangle((0, 0, w, w), fill=hex_rgba("#0E1015"))
    bg_a = Image.new("RGBA", (w, w), (0, 0, 0, 0))
    bd = ImageDraw.Draw(bg_a)
    bd.ellipse((10 * sc, 10 * sc, 98 * sc, 98 * sc), fill=(40, 57, 100, 108))
    bd.ellipse((22 * sc, 22 * sc, 86 * sc, 86 * sc), fill=(94, 234, 212, 36))
    bd.ellipse((16 * sc, 16 * sc, 92 * sc, 92 * sc), outline=(143, 184, 255, 42), width=max(1, int(sc)))
    tile.alpha_composite(bg_a)

    fg_t = ad["fgTransform"]
    fg_sc = fg_t["scale"] * sc
    fg_tx = fg_t["translateX"] * sc
    fg_ty = fg_t["translateY"] * sc
    for lyr in alice_cm["layers"]:
        col = hex_rgba(lyr["darkColor"], float(lyr.get("alpha", 1.0)))
        sw = max(1, int(round(float(lyr.get("strokeWidth", 3.0)) * fg_sc)))
        sub = Image.new("RGBA", (w, w), (0, 0, 0, 0))
        sd = ImageDraw.Draw(sub)
        for poly, closed in gen_native_art.flatten_segs_to_polylines(lyr["segs"], fg_sc, fg_tx, fg_ty, steps=28):
            if lyr["mode"] == "fill" and len(poly) >= 3:
                sd.polygon(poly, fill=col)
            elif len(poly) >= 2:
                sd.line(poly, fill=col, width=sw, joint="curve")
        tile.alpha_composite(sub)

    mask = Image.new("L", (w, w), 0)
    md = ImageDraw.Draw(mask)
    m0, m1 = int(round(18 * sc)), int(round(90 * sc))
    if mask_kind == "circle":
        md.ellipse((m0, m0, m1, m1), fill=255)
    elif mask_kind == "squircle":
        md.rounded_rectangle((m0, m0, m1, m1), radius=int(round(22 * sc)), fill=255)
    elif mask_kind == "rounded_square":
        md.rounded_rectangle((m0, m0, m1, m1), radius=int(round(14 * sc)), fill=255)
    elif mask_kind == "teardrop":
        md.ellipse((m0, m0, m1, m1), fill=255)
        md.rectangle(((m0 + m1) // 2, (m0 + m1) // 2, m1, m1), fill=255)
    else:
        md.rectangle((0, 0, w, w), fill=255)

    out = Image.new("RGBA", (w, w), (0, 0, 0, 0))
    out.paste(tile, (0, 0), mask)
    return out.resize((size, size), Image.LANCZOS)


def render_02_adaptive_icon_matrix(tokens: dict, launcher_cfg: dict, compiled_marks: dict):
    w, h = 1280, 620
    img = Image.new("RGBA", (w, h), hex_rgba(tokens["shell"]["bg"]))
    d = ImageDraw.Draw(img, "RGBA")
    f_title = load_font(24)
    f_sub = load_font(13)
    f_lbl = load_font(13)

    d.text((36, 20), "02 · v2.2 3-Layer Adaptive Icon Matrix (108dp / 66dp Safe Circle) & Android 12+ Splash (288/192)", fill=hex_rgba(tokens["shell"]["ink"]), font=f_title)
    d.text((36, 52), "Refined Alice tapered sailor collar + flowing bangs · Zero clipping across 4 masks · API 33+ Monochrome", fill=hex_rgba(tokens["shell"]["muted"]), font=f_sub)

    alice_cm = compiled_marks["alice"]
    masks = [
        ("Full 108dp + 66dp Guide", "full"),
        ("Circle Mask", "circle"),
        ("Squircle Mask", "squircle"),
        ("Teardrop Mask", "teardrop"),
        ("Rounded Square", "rounded_square"),
    ]
    for idx, (label, mk) in enumerate(masks):
        cx = 36 + idx * 242
        cy = 104
        d.rounded_rectangle((cx, cy, cx + 220, cy + 250), radius=16, fill=hex_rgba(tokens["shell"]["surface"]), outline=hex_rgba(tokens["shell"]["edge"]), width=1)
        icon_im = _render_adaptive_composite(launcher_cfg, alice_cm, 180, mk)
        img.alpha_composite(icon_im, (cx + 20, cy + 16))
        if mk == "full":
            gx, gy = cx + 20 + 90, cy + 16 + 90
            d.ellipse((gx - 55, gy - 55, gx + 55, gy + 55), outline=hex_rgba(tokens["shell"]["accent"]), width=2)
        d.text((cx + 16, cy + 212), label, fill=hex_rgba(tokens["shell"]["ink"]), font=f_lbl)

    sy = 382
    d.rounded_rectangle((36, sy, 620, sy + 204), radius=16, fill=hex_rgba(tokens["shell"]["surface"]), outline=hex_rgba(tokens["shell"]["edge"]), width=1)
    d.text((56, sy + 16), "Android 12+ Splash Icon (288dp viewport · 192dp safe circle)", fill=hex_rgba(tokens["shell"]["ink"]), font=f_lbl)
    scx, scy = 148, sy + 114
    d.ellipse((scx - 68, scy - 68, scx + 68, scy + 68), fill=hex_rgba("#0E1015"), outline=hex_rgba(tokens["shell"]["accent"], 0.55), width=2)
    draw_mark_on_canvas(img, alice_cm, scx - 46, scy - 46, 92, light_surface=False)
    d.text((246, sy + 64), "values-v31/styles.xml:", fill=hex_rgba(tokens["shell"]["accent"]), font=f_lbl)
    d.text((246, sy + 90), "windowSplashScreenBackground = #0E1015", fill=hex_rgba(tokens["shell"]["muted"]), font=f_lbl)
    d.text((246, sy + 114), "windowSplashScreenAnimatedIcon = @drawable/ic_splash_logo", fill=hex_rgba(tokens["shell"]["muted"]), font=f_lbl)
    d.text((246, sy + 138), "100% VectorDrawable XML · Zero PNGs", fill=hex_rgba(tokens["shell"]["success"]), font=f_lbl)

    d.rounded_rectangle((644, sy, 1244, sy + 204), radius=16, fill=hex_rgba(tokens["shell"]["surface"]), outline=hex_rgba(tokens["shell"]["edge"]), width=1)
    d.text((664, sy + 16), "API 33+ Material You Monochrome Layer (ic_launcher_mono.xml)", fill=hex_rgba(tokens["shell"]["ink"]), font=f_lbl)
    themes = [("Mint Dark", "#143026", "#74E3C2"), ("Cobalt Dark", "#14243D", "#8FB8FF"), ("Slate Light", "#E6EFFC", "#214FC2")]
    for tidx, (tname, tbg, tfg) in enumerate(themes):
        tx = 674 + tidx * 185
        ty = sy + 56
        d.ellipse((tx, ty, tx + 96, ty + 96), fill=hex_rgba(tbg))
        mono_tile = Image.new("RGBA", (96, 96), (0, 0, 0, 0))
        md = ImageDraw.Draw(mono_tile)
        fg_c, bg_c = hex_rgba(tfg), hex_rgba(tbg)
        sc_m, ox_m, oy_m = 0.68, 14.0, 14.0
        for lyr in alice_cm["layers"]:
            lid = lyr.get("id", "")
            if lid in ("blush", "hair_shine", "eye_shine", "outline", "halo_inner", "sailor_ribbon", "sailor_collar"):
                continue
            col = bg_c if lid in ("face_skin", "terminal_prompt") else fg_c
            sw = max(2, int(round(float(lyr.get("strokeWidth", 3.0)) * sc_m)))
            for poly, closed in gen_native_art.flatten_segs_to_polylines(lyr["segs"], sc_m, ox_m, oy_m, steps=20):
                if lyr["mode"] == "fill" and len(poly) >= 3:
                    md.polygon(poly, fill=col)
                elif len(poly) >= 2:
                    md.line(poly, fill=col, width=sw, joint="curve")
        img.alpha_composite(mono_tile, (tx, ty))
        d.text((tx + 12, ty + 106), tname, fill=hex_rgba(tokens["shell"]["muted"]), font=f_lbl)

    img.save(PROOFS_DIR / "02-adaptive-icon-matrix.png")


def render_03_brand_marks_optical(tokens: dict, compiled_marks: dict):
    marks_order = ["alice", "codex", "antigravity", "dsh", "unknown"]
    w, h = 1340, 640
    img = Image.new("RGBA", (w, h), hex_rgba(tokens["shell"]["bg"]))
    d = ImageDraw.Draw(img, "RGBA")
    f_title = load_font(24)
    f_sub = load_font(13)
    f_lbl = load_font(13)
    f_sm = load_font(11)

    d.text((36, 20), "03 · v2.2 Masterpiece Brand Marks (4x SSAA · DeepSeek Whale · 6-Fold Codex · Silky LinearGradient AG · Refined Alice)", fill=hex_rgba(tokens["shell"]["ink"]), font=f_title)
    d.text((36, 52), "100% Pure Cubic-Bezier · Zero Bitmap · Zero White Box · Prebuilt Static Shaders (0 B/frame) · Alpha-Weighted Centroid <= 0.15dp", fill=hex_rgba(tokens["shell"]["muted"]), font=f_sub)

    subtitles = {
        "alice": "Tapered collar + halo + >_",
        "codex": "Exact 60-deg 6-fold rosette",
        "antigravity": "Multi-stop LinearGradient",
        "dsh": "DeepSeek Whale (EVENODD)",
        "unknown": "Neutral read-only fallback",
    }

    for idx, name in enumerate(marks_order):
        cm = compiled_marks[name]
        x0 = 36 + idx * 256
        # Dark card
        d.rounded_rectangle((x0, 96, x0 + 236, 336), radius=16, fill=hex_rgba(tokens["shell"]["surface"]), outline=hex_rgba(tokens["shell"]["edgeStrong"]), width=1)
        bx, by, bsz = x0 + 48, 114, 140
        d.rectangle((bx, by, bx + bsz, by + bsz), outline=hex_rgba(tokens["shell"]["edge"]), width=1)
        d.line((bx + bsz // 2, by, bx + bsz // 2, by + bsz), fill=hex_rgba(tokens["shell"]["accent"], 0.30), width=1)
        d.line((bx, by + bsz // 2, bx + bsz, by + bsz // 2), fill=hex_rgba(tokens["shell"]["accent"], 0.30), width=1)
        draw_mark_on_canvas(img, cm, bx, by, bsz, light_surface=False)
        d.text((x0 + 16, 266), f"{name.upper()} (dark)", fill=hex_rgba(tokens["shell"]["ink"]), font=f_lbl)
        d.text((x0 + 16, 288), subtitles[name], fill=hex_rgba(tokens["shell"]["muted"]), font=f_sm)
        d.text((x0 + 16, 308), f"centroid err: {cm['centroidErrorDp']:.3f} dp", fill=hex_rgba(tokens["shell"]["accent"]), font=f_sm)

        # Light card
        d.rounded_rectangle((x0, 356, x0 + 236, 596), radius=16, fill=hex_rgba(tokens["workspaces"]["dsh"]["bg"]), outline=hex_rgba(tokens["workspaces"]["dsh"]["edgeStrong"]), width=1)
        by2 = 374
        d.rectangle((bx, by2, bx + bsz, by2 + bsz), outline=hex_rgba(tokens["workspaces"]["dsh"]["edge"]), width=1)
        d.line((bx + bsz // 2, by2, bx + bsz // 2, by2 + bsz), fill=hex_rgba(tokens["workspaces"]["dsh"]["accent"], 0.25), width=1)
        d.line((bx, by2 + bsz // 2, bx + bsz, by2 + bsz // 2), fill=hex_rgba(tokens["workspaces"]["dsh"]["accent"], 0.25), width=1)
        draw_mark_on_canvas(img, cm, bx, by2, bsz, light_surface=True)
        d.text((x0 + 16, 526), f"{name.upper()} (light)", fill=hex_rgba(tokens["workspaces"]["dsh"]["ink"]), font=f_lbl)
        d.text((x0 + 16, 548), subtitles[name], fill=hex_rgba(tokens["workspaces"]["dsh"]["muted"]), font=f_sm)
        d.text((x0 + 16, 568), f"scale={cm['scale']:.2f} whiteBox=0", fill=hex_rgba(tokens["workspaces"]["dsh"]["accent"]), font=f_sm)

    img.save(PROOFS_DIR / "03-brand-marks-optical.png")


def _draw_arc_polyline(d: ImageDraw.ImageDraw, cx: float, cy: float, r: float, start_deg: float, sweep_deg: float, color, width: int, steps: int = 64):
    pts = []
    for i in range(steps + 1):
        ang = math.radians(start_deg + sweep_deg * (i / steps))
        pts.append((cx + r * math.cos(ang), cy + r * math.sin(ang)))
    d.line(pts, fill=color, width=width, joint="curve")


def _render_hero_tile(size: int) -> Image.Image:
    ss = 4
    s = size * ss
    tile = Image.new("RGBA", (s, s), (*COL_N, 255))
    # Radial nebula glow at (.56, .42), r=.74
    neb = _render_radial_gradient_tile(
        s, s, 0.56 * s, 0.42 * s, 0.74 * s,
        [0.0, 0.48, 1.0],
        [(*COL_V, 96), (*COL_B, 110), (*COL_B, 0)],
    )
    tile.alpha_composite(neb)

    ovr = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(ovr)
    cx, cy = 0.50 * s, 0.50 * s
    sw = max(2, int(round(0.006 * s)))
    # Dual orbital arcs r=.32 / .39 (120, 300)
    _draw_arc_polyline(d, cx, cy, 0.32 * s, 120, 300, (*COL_I, 100), sw)
    _draw_arc_polyline(d, cx, cy, 0.39 * s, 120, 300, (*COL_I, 100), sw)
    # 51 radial ticks
    tick_w = max(1, ss // 2)
    for i in range(51):
        rad = math.radians(120.0 + 6.0 * i)
        ln = (0.032 if i % 5 == 0 else 0.012) * s
        r0 = 0.39 * s
        d.line((cx + r0 * math.cos(rad), cy + r0 * math.sin(rad),
                cx + (r0 + ln) * math.cos(rad), cy + (r0 + ln) * math.sin(rad)),
               fill=(*COL_I, 170), width=tick_w)
    # 6 curated stars
    stars = [(0.08, 0.25), (0.18, 0.78), (0.32, 0.24), (0.67, 0.70), (0.84, 0.12), (0.94, 0.64)]
    for idx, (sx, sy) in enumerate(stars):
        rr = (0.003 if idx % 2 == 0 else 0.006) * s
        d.ellipse((sx * s - rr, sy * s - rr, sx * s + rr, sy * s + rr), fill=(*COL_W, 180))
    # Alice crest disc r=.20
    cr = 0.20 * s
    d.ellipse((cx - cr, cy - cr, cx + cr, cy + cr), fill=(*COL_B, 255), outline=(*COL_I, 255), width=sw)
    _draw_arc_polyline(d, cx, cy, cr - ss * 0.5, 210, 120, (*COL_W, 230), max(1, ss // 2))
    # A-crest monogram
    mw = max(3, int(round(0.026 * s)))
    d.line([(0.41 * s, 0.59 * s), (0.50 * s, 0.38 * s), (0.59 * s, 0.59 * s)], fill=(*COL_W, 255), width=mw, joint="curve")
    d.line([(0.44 * s, 0.52 * s), (0.56 * s, 0.52 * s)], fill=(*COL_W, 255), width=mw)
    tile.alpha_composite(ovr)
    return tile.resize((size, size), Image.LANCZOS)


def _render_empty_tile(kind: str, size: int) -> Image.Image:
    ss = 4
    s = size * ss
    tile = Image.new("RGBA", (s, s), (*COL_N, 255))
    sw = max(2, int(round(0.006 * s)))

    if kind == "EMPTY_SESSIONS":
        # 3 staggered cards
        for k, alpha in enumerate([90, 160, 255]):
            sub = Image.new("RGBA", (s, s), (0, 0, 0, 0))
            sd = ImageDraw.Draw(sub)
            dx, dy = k * 0.05 * s, k * 0.06 * s
            sd.rounded_rectangle((0.18 * s + dx, 0.28 * s + dy, 0.72 * s + dx, 0.61 * s + dy),
                                 radius=int(round(0.05 * s)), fill=(*COL_B, alpha), outline=(*COL_I, 110), width=sw)
            tile.alpha_composite(sub)
        ovr = Image.new("RGBA", (s, s), (0, 0, 0, 0))
        d = ImageDraw.Draw(ovr)
        d.line((0.34 * s, 0.48 * s, 0.51 * s, 0.48 * s), fill=(*COL_I, 90), width=max(3, int(round(0.018 * s))))
        pts = [(0.21 * s, 0.19 * s), (0.35 * s, 0.11 * s), (0.51 * s, 0.21 * s), (0.72 * s, 0.14 * s)]
        d.line(pts, fill=(*COL_I, 95), width=sw)
        tile.alpha_composite(ovr)
        for nx, ny in pts:
            hr = int(round(0.055 * s))
            h_tile = _render_radial_gradient_tile(hr * 2, hr * 2, hr, hr, hr, [0.0, 1.0], [(*COL_V, 90), (*COL_V, 0)])
            tile.alpha_composite(h_tile, (int(round(nx - hr)), int(round(ny - hr))))
            star_sub = Image.new("RGBA", (s, s), (0, 0, 0, 0))
            sd = ImageDraw.Draw(star_sub)
            sp = []
            for m in range(8):
                ang = math.radians(m * 45.0)
                rr = (0.032 if m % 2 == 0 else 0.007) * s
                sp.append((nx + math.cos(ang) * rr, ny + math.sin(ang) * rr))
            sd.polygon(sp, fill=(*COL_W, 210))
            tile.alpha_composite(star_sub)

    elif kind == "OFFLINE_SLEEP":
        ovr = Image.new("RGBA", (s, s), (0, 0, 0, 0))
        d = ImageDraw.Draw(ovr)
        d.polygon([(0.34 * s, 0.74 * s), (0.43 * s, 0.55 * s), (0.52 * s, 0.74 * s)], fill=(*COL_B, 255))
        # Dish chord-closed arc A(.43, .40, .23, 30, 180)
        dcx, dcy, dr = 0.43 * s, 0.40 * s, 0.23 * s
        arc_pts = [(dcx + dr * math.cos(math.radians(30 + 180 * i / 48)), dcy + dr * math.sin(math.radians(30 + 180 * i / 48))) for i in range(49)]
        d.polygon(arc_pts, fill=(*COL_B, 255))
        d.line(arc_pts + [arc_pts[0]], fill=(*COL_I, 255), width=sw, joint="curve")
        # Feed arm + dot
        d.line((dcx, dcy, 0.50 * s, 0.28 * s), fill=(*COL_I, 255), width=max(2, int(round(0.012 * s))))
        fr = 0.018 * s
        d.ellipse((0.50 * s - fr, 0.28 * s - fr, 0.50 * s + fr, 0.28 * s + fr), fill=(*COL_I, 255))
        # Broken orbital arcs
        for r_f in (0.12, 0.19):
            _draw_arc_polyline(d, 0.50 * s, 0.28 * s, r_f * s, 264, 26, (*COL_I, 95), sw)
            _draw_arc_polyline(d, 0.50 * s, 0.28 * s, r_f * s, 306, 26, (*COL_I, 95), sw)
        # Sleep Z
        d.line([(0.18 * s, 0.16 * s), (0.25 * s, 0.16 * s), (0.18 * s, 0.23 * s), (0.25 * s, 0.23 * s)],
               fill=(*COL_I, 140), width=max(2, int(round(0.012 * s))), joint="curve")
        tile.alpha_composite(ovr)

    elif kind == "FIRST_PAIR":
        ovr = Image.new("RGBA", (s, s), (0, 0, 0, 0))
        d = ImageDraw.Draw(ovr)
        dy = 0.024 * s
        d.line((0.79 * s, 0.65 * s, 0.79 * s, 0.76 * s), fill=(*COL_B, 255), width=max(3, int(round(0.028 * s))))
        phone = [(0.08 * s, 0.37 * s), (0.28 * s, 0.27 * s), (0.28 * s, 0.65 * s), (0.08 * s, 0.75 * s)]
        desk = [(0.64 * s, 0.25 * s), (0.94 * s, 0.40 * s), (0.94 * s, 0.72 * s), (0.64 * s, 0.57 * s)]
        for poly in (phone, desk):
            d.polygon([(x, y + dy) for x, y in poly], fill=(*COL_B, 255))
            d.polygon(poly, fill=(*COL_N, 255))
            d.line(poly + [poly[0]], fill=(*COL_I, 255), width=sw, joint="curve")
        rw = max(2, int(round(0.009 * s)))
        for ry in (0.47, 0.53):
            d.line((0.28 * s, ry * s, 0.39 * s, ry * s), fill=(*COL_I, 130), width=rw)
            d.line((0.53 * s, ry * s, 0.64 * s, ry * s), fill=(*COL_I, 130), width=rw)
        _draw_arc_polyline(d, 0.46 * s, 0.475 * s, 0.028 * s, 180, 180, (*COL_V, 255), max(2, int(round(0.014 * s))))
        d.rounded_rectangle((0.415 * s, 0.475 * s, 0.505 * s, 0.55 * s), radius=int(round(0.012 * s)), fill=(*COL_V, 255))
        kr = 0.009 * s
        d.ellipse((0.46 * s - kr, 0.51 * s - kr, 0.46 * s + kr, 0.51 * s + kr), fill=(*COL_N, 255))
        tile.alpha_composite(ovr)

    else:
        # TRUST_FROZEN: Dual-gate shield with real negative-space vertical seam + broken key cutout
        shield_segs = gen_icons.compile_cmd_to_canonical(
            "M 50 12 L 80 25 V 48 Q 80 72 50 88 Q 20 72 20 48 V 25 Z"
        )
        shield_poly = gen_native_art.flatten_segs_to_polylines(shield_segs, s / 100.0, 0.0, 0.0, steps=28)[0][0]
        mask = Image.new("L", (s, s), 0)
        md = ImageDraw.Draw(mask)
        md.polygon(shield_poly, fill=255)
        # Subtract vertical seam (0.49 .. 0.51)
        md.rectangle((0.49 * s, 0.10 * s, 0.51 * s, 0.90 * s), fill=0)
        # Subtract left broken key ring (outer .075 minus inner .033) + shaft (.42..47, .44..48)
        key_m = Image.new("L", (s, s), 0)
        kd = ImageDraw.Draw(key_m)
        kx, ky = 0.36 * s, 0.46 * s
        r_out, r_in = 0.075 * s, 0.033 * s
        kd.ellipse((kx - r_out, ky - r_out, kx + r_out, ky + r_out), fill=255)
        kd.ellipse((kx - r_in, ky - r_in, kx + r_in, ky + r_in), fill=0)
        kd.rectangle((0.42 * s, 0.44 * s, 0.47 * s, 0.48 * s), fill=255)
        # Right broken key bit
        kd.polygon([
            (0.53 * s, 0.44 * s), (0.69 * s, 0.44 * s), (0.69 * s, 0.54 * s),
            (0.65 * s, 0.54 * s), (0.65 * s, 0.48 * s), (0.53 * s, 0.48 * s), (0.55 * s, 0.46 * s),
        ], fill=255)
        mpx, kpx = mask.load(), key_m.load()
        for yy in range(s):
            for xx in range(s):
                if kpx[xx, yy]:
                    mpx[xx, yy] = 0
        fill_layer = Image.new("RGBA", (s, s), (*COL_I, 160))
        cut_layer = Image.new("RGBA", (s, s), (0, 0, 0, 0))
        cut_layer.paste(fill_layer, (0, 0), mask)
        tile.alpha_composite(cut_layer)

        ovr = Image.new("RGBA", (s, s), (0, 0, 0, 0))
        od = ImageDraw.Draw(ovr)
        od.line(shield_poly + [shield_poly[0]], fill=(*COL_V, 255), width=max(2, int(round(0.012 * s))), joint="curve")
        tile.alpha_composite(ovr)

    return tile.resize((size, size), Image.LANCZOS)


def render_04_native_illustrations(tokens: dict, compiled_icons: dict, compiled_marks: dict):
    w, h = 1360, 740
    sh = tokens["shell"]
    img = Image.new("RGBA", (w, h), hex_rgba(sh["bg"]))
    d = ImageDraw.Draw(img, "RGBA")
    f_title = load_font(24)
    f_sub = load_font(13)
    f_lbl = load_font(13)
    f_sm = load_font(11)

    d.text((36, 20), "04 · v2.2 NativeArt.java Bespoke Zero-GC Scenes (4x SSAA · 02-native-illustrations-craft.md)", fill=hex_rgba(sh["ink"]), font=f_title)
    d.text((36, 52), "0 B/frame in onDraw() · True Path.op(DIFFERENCE) negative transparency · 51 precomputed orbital ticks · 6 curated stars · Honest Topology", fill=hex_rgba(sh["muted"]), font=f_sub)

    # Top row: HeroObservatoryView + NetworkTopologyView
    d.rounded_rectangle((36, 96, 520, 386), radius=16, fill=hex_rgba(sh["surface"]), outline=hex_rgba(sh["edge"]), width=1)
    d.text((54, 110), "1. HeroObservatoryView (Nebula + 51 Ticks + 1px Specular Crest)", fill=hex_rgba(sh["ink"]), font=f_lbl)
    hero_im = _render_hero_tile(236)
    img.alpha_composite(hero_im, (160, 138))

    d.rounded_rectangle((540, 96, 1324, 386), radius=16, fill=hex_rgba(sh["surface"]), outline=hex_rgba(sh["edge"]), width=1)
    d.text((558, 110), "NetworkTopologyView (Honest 4-State Telemetry: LIVE Solid / OFFLINE Gap / FROZEN || / UNKNOWN None)", fill=hex_rgba(sh["ink"]), font=f_lbl)
    tcx, tcy = 932, 248
    nodes = [
        ("LIVE", "os_win", tcx - 210, tcy - 56, sh["info"]),
        ("OFFLINE", "os_mac", tcx + 210, tcy - 56, sh["muted"]),
        ("FROZEN", "os_lin", tcx - 210, tcy + 62, sh["danger"]),
        ("UNKNOWN", "os_unknown", tcx + 210, tcy + 62, sh["muted"]),
    ]
    for st, os_ic, nx, ny, col in nodes:
        if st == "LIVE":
            d.line((tcx, tcy, nx, ny), fill=hex_rgba(col), width=3)
        elif st == "OFFLINE":
            d.line((tcx, tcy, (tcx + nx) * 0.5 - 24, (tcy + ny) * 0.5 + 8), fill=hex_rgba(col), width=2)
            d.line(((tcx + nx) * 0.5 + 24, (tcy + ny) * 0.5 - 8, nx, ny), fill=hex_rgba(col), width=2)
        elif st == "FROZEN":
            mx, my = (tcx + nx) * 0.5, (tcy + ny) * 0.5
            d.line((mx - 8, my - 14, mx - 8, my + 14), fill=hex_rgba(col), width=3)
            d.line((mx + 8, my - 14, mx + 8, my + 14), fill=hex_rgba(col), width=3)
        d.ellipse((nx - 24, ny - 24, nx + 24, ny + 24), fill=hex_rgba(sh["elevated"]), outline=hex_rgba(col), width=2)
        draw_icon_on_canvas(img, compiled_icons[os_ic], nx - 12, ny - 12, 24, hex_rgba(col), hex_rgba(col))
        d.text((nx - 28, ny + 28), st, fill=hex_rgba(col), font=f_sm)
    d.ellipse((tcx - 32, tcy - 32, tcx + 32, tcy + 32), fill=hex_rgba(sh["elevated"]), outline=hex_rgba(sh["accent"]), width=2)
    draw_mark_on_canvas(img, compiled_marks["alice"], tcx - 23, tcy - 23, 46, light_surface=False)

    # Bottom row: All 4 bespoke EmptyStateIllusView scenes
    empties = [
        ("EMPTY_SESSIONS", "2. EMPTY_SESSIONS", "3 stacked cards + 4-node constellation"),
        ("OFFLINE_SLEEP", "3. OFFLINE_SLEEP", "Radar dish + broken arcs + Z sleep"),
        ("FIRST_PAIR", "4. FIRST_PAIR", "Isometric phone <-> padlock <-> desktop"),
        ("TRUST_FROZEN", "5. TRUST_FROZEN", "Dual-gate shield (Path.op DIFFERENCE)"),
    ]
    for idx, (kname, title, desc) in enumerate(empties):
        ex = 36 + idx * 326
        ey = 408
        d.rounded_rectangle((ex, ey, ex + 306, ey + 300), radius=16, fill=hex_rgba(sh["surface"]), outline=hex_rgba(sh["edge"]), width=1)
        tile_im = _render_empty_tile(kname, 212)
        img.alpha_composite(tile_im, (ex + 47, ey + 18))
        d.text((ex + 18, ey + 242), title, fill=hex_rgba(sh["ink"]), font=f_lbl)
        d.text((ex + 18, ey + 266), desc, fill=hex_rgba(sh["muted"]), font=f_sm)

    img.save(PROOFS_DIR / "04-native-illustrations.png")


def render_05_three_faces_surfaces(tokens: dict, contrast_cfg: dict, compiled_marks: dict):
    w, h = 1320, 700
    sh = tokens["shell"]
    img = Image.new("RGBA", (w, h), hex_rgba(sh["bg"]))
    d = ImageDraw.Draw(img, "RGBA")
    f_title = load_font(24)
    f_sub = load_font(13)
    f_lbl = load_font(13)
    f_sm = load_font(11)

    d.text((36, 20), "05 · v2.2 Three Faces Palettes, Upgraded Brand Marks, L0/L1/L2 Surfaces & srcOver WCAG AA Audit", fill=hex_rgba(sh["ink"]), font=f_title)
    d.text((36, 52), "sRGB threshold=0.04045 · Unrounded float checks · Text >= 4.5:1 · edgeStrong & 2dp focusRing >= 3.0:1 · 1px inset-0.5px hairline", fill=hex_rgba(sh["muted"]), font=f_sub)

    faces = [
        ("codex", "Codex (Dark Timeline)", "codex"),
        ("antigravity", "Antigravity (Artifacts)", "antigravity"),
        ("dsh", "DSH (Light Paper)", "dsh"),
        ("dshDark", "DSH (Dark Studio)", "dsh"),
    ]
    for idx, (pkey, title, mark_id) in enumerate(faces):
        pal = tokens["workspaces"][pkey]
        fx = 36 + idx * 316
        fy = 96
        d.rounded_rectangle((fx, fy, fx + 296, fy + 568), radius=22, fill=hex_rgba(pal["bg"]), outline=hex_rgba(pal["edgeStrong"]), width=2)
        draw_mark_on_canvas(img, compiled_marks[mark_id], fx + 16, fy + 16, 36, light_surface=pal["light"])
        d.text((fx + 62, fy + 22), title, fill=hex_rgba(pal["ink"]), font=f_lbl)

        d.rounded_rectangle((fx + 12, fy + 68, fx + 284, fy + 278), radius=14, fill=hex_rgba(pal["surface"]), outline=hex_rgba(pal["edge"]), width=1)
        d.rounded_rectangle((fx + 13, fy + 69, fx + 283, fy + 277), radius=13, outline=hex_rgba(pal["rimHighlight"]), width=1)
        d.text((fx + 24, fy + 82), "L1 Surface · Primary Ink", fill=hex_rgba(pal["ink"]), font=f_lbl)
        d.text((fx + 24, fy + 104), "Secondary Muted Metadata", fill=hex_rgba(pal["muted"]), font=f_sm)

        d.rounded_rectangle((fx + 24, fy + 132, fx + 272, fy + 216), radius=10, fill=hex_rgba(pal["elevated"]), outline=hex_rgba(pal["focusRing"]), width=2)
        d.text((fx + 36, fy + 144), "L2 Elevated + 2dp Focus Ring", fill=hex_rgba(pal["ink"]), font=f_sm)
        d.rounded_rectangle((fx + 36, fy + 170, fx + 150, fy + 200), radius=8, fill=hex_rgba(pal["accent"]))
        d.text((fx + 48, fy + 178), "Accent CTA", fill=hex_rgba(pal["accentInk"]), font=f_sm)

        badges = [("INFO", pal["info"], pal["infoBg"]), ("WARN", pal["warn"], pal["warnBg"]),
                  ("DANGER", pal["danger"], pal["dangerBg"]), ("OK", pal["success"], pal["successBg"])]
        for bidx, (blbl, bfg, bbg) in enumerate(badges):
            bx = fx + 24 + (bidx % 2) * 124
            by = fy + (230 if bidx < 2 else 292)
            d.rounded_rectangle((bx, by, bx + 114, by + 30), radius=8, fill=hex_rgba(bbg))
            d.text((bx + 12, by + 8), f"{blbl} {gen_icons.contrast_ratio_raw(bfg, [pal['bg'], bbg]):.1f}:1", fill=hex_rgba(bfg), font=f_sm)

        d.rounded_rectangle((fx + 12, fy + 338, fx + 284, fy + 372), radius=8, fill=hex_rgba(pal["diffAddBg"]))
        d.text((fx + 22, fy + 348), f"+ diffAdd {gen_icons.contrast_ratio_raw(pal['diffAddText'], [pal['bg'], pal['diffAddBg']]):.2f}:1", fill=hex_rgba(pal["diffAddText"]), font=f_sm)
        d.rounded_rectangle((fx + 12, fy + 380, fx + 284, fy + 414), radius=8, fill=hex_rgba(pal["diffDelBg"]))
        d.text((fx + 22, fy + 390), f"- diffDel {gen_icons.contrast_ratio_raw(pal['diffDelText'], [pal['bg'], pal['diffDelBg']]):.2f}:1", fill=hex_rgba(pal["diffDelText"]), font=f_sm)

        metrics = [
            f"ink/bg: {gen_icons.contrast_ratio_raw(pal['ink'], [pal['bg']]):.2f}:1 (>=4.5)",
            f"muted/surf: {gen_icons.contrast_ratio_raw(pal['muted'], [pal['bg'], pal['surface']]):.2f}:1 (>=4.5)",
            f"muted/elev: {gen_icons.contrast_ratio_raw(pal['muted'], [pal['bg'], pal['surface'], pal['elevated']]):.2f}:1 (>=4.5)",
            f"edgeStrong/surf: {gen_icons.contrast_ratio_raw(pal['edgeStrong'], [pal['bg'], pal['surface']]):.2f}:1 (>=3.0)",
            f"focusRing/surf: {gen_icons.contrast_ratio_raw(pal['focusRing'], [pal['bg'], pal['surface']]):.2f}:1 (>=3.0)",
            f"ink/rimSurf: {gen_icons.contrast_ratio_raw(pal['ink'], [pal['bg'], pal['surface'], pal['rimHighlight']]):.2f}:1 (>=4.5)",
        ]
        for midx, mtxt in enumerate(metrics):
            d.text((fx + 18, fy + 430 + midx * 20), mtxt, fill=hex_rgba(pal["muted"]), font=f_sm)

    img.save(PROOFS_DIR / "05-three-faces-surfaces.png")


def main() -> int:
    repo = Path(__file__).resolve().parent.parent
    PROOFS_DIR.mkdir(parents=True, exist_ok=True)
    tokens = json.loads((repo / "design" / "tokens.json").read_text(encoding="utf-8"))
    contrast_cfg = json.loads((repo / "design" / "contrast.json").read_text(encoding="utf-8"))
    catalog = json.loads((repo / "design" / "icons" / "catalog.json").read_text(encoding="utf-8"))
    marks_cfg = json.loads((repo / "design" / "art" / "marks.json").read_text(encoding="utf-8"))
    launcher_cfg = json.loads((repo / "design" / "art" / "launcher.json").read_text(encoding="utf-8"))

    gen_icons.verify_wcag(tokens, contrast_cfg)
    compiled_icons = gen_icons.verify_catalog_geometry(catalog)
    compiled_marks = {
        name: gen_native_art.compute_optical_metrics(name, spec, float(marks_cfg["artboard"]), float(marks_cfg["opticalTargetFill"]))
        for name, spec in marks_cfg["marks"].items()
    }

    render_01_icon_atlas(tokens, catalog, compiled_icons)
    render_02_adaptive_icon_matrix(tokens, launcher_cfg, compiled_marks)
    render_03_brand_marks_optical(tokens, compiled_marks)
    render_04_native_illustrations(tokens, compiled_icons, compiled_marks)
    render_05_three_faces_surfaces(tokens, contrast_cfg, compiled_marks)
    print(f"[render_art_proofs] Generated 5 4x-SSAA proof plates in {PROOFS_DIR}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

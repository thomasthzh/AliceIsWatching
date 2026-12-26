"""Deterministic compiler for AliceIsWatching v2.1 design tokens, WCAG AA srcOver audit, and Schema v2 vector icons.

Reads:
  - design/tokens.json
  - design/contrast.json
  - design/icons/catalog.json

Emits:
  - android/src/Tokens.java
  - android/src/IconGlyph.java

Enforces:
  - P0-06: Exact sRGB 0.04045 piecewise threshold, true srcOver Alpha compositing,
           unrounded raw float checks (>= 4.5:1 text, >= 3.0:1 graphics/focusRing, >= 21.0:1 QR).
  - P0-02: Schema v2 DSL (circle/fill_circle/rr/M/L/C/S/H/V/Q/Z + fillRule EVENODD|WINDING),
           build-time expansion to canonical M/L/C/Z with kappa=0.55228475,
           analytic cubic Bezier extrema + 0.875u half-stroke bounds check inside [0, 24],
           private immutable Path geometry in IconGlyph.java, unknown_mark fallback.
"""
from __future__ import annotations

from pathlib import Path
import json
import math
import sys

KAPPA = 0.55228475
SRGB_THRESHOLD = 0.04045


def parse_hex_argb(value: str) -> tuple[int, int, int, int]:
    s = value.strip()
    if s.startswith("#"):
        s = s[1:]
    if len(s) == 6:
        s = "FF" + s
    if len(s) != 8:
        raise ValueError(f"Invalid hex color: {value}")
    v = int(s, 16)
    return ((v >> 24) & 0xFF, (v >> 16) & 0xFF, (v >> 8) & 0xFF, v & 0xFF)


def java_hex(value: str) -> str:
    a, r, g, b = parse_hex_argb(value)
    return f"0x{a:02X}{r:02X}{g:02X}{b:02X}"


def src_over_rgb(fg: tuple[int, int, int, int], bg: tuple[int, int, int]) -> tuple[float, float, float]:
    fa, fr, fg_c, fb = fg
    alpha = fa / 255.0
    inv = 1.0 - alpha
    return (
        fr * alpha + bg[0] * inv,
        fg_c * alpha + bg[1] * inv,
        fb * alpha + bg[2] * inv,
    )


def composite_stack(colors: list[str]) -> tuple[float, float, float]:
    if not colors:
        raise ValueError("Empty color stack")
    a0, r0, g0, b0 = parse_hex_argb(colors[0])
    if a0 != 255:
        raise ValueError(f"Base layer must be opaque: {colors[0]}")
    cur = (float(r0), float(g0), float(b0))
    for hex_c in colors[1:]:
        fg = parse_hex_argb(hex_c)
        cur = src_over_rgb(fg, cur)
    return cur


def srgb_channel_linear(c255: float) -> float:
    v = c255 / 255.0
    if v <= SRGB_THRESHOLD:
        return v / 12.92
    return ((v + 0.055) / 1.055) ** 2.4


def rel_lum_rgb(rgb: tuple[float, float, float]) -> float:
    return (
        0.2126 * srgb_channel_linear(rgb[0])
        + 0.7152 * srgb_channel_linear(rgb[1])
        + 0.0722 * srgb_channel_linear(rgb[2])
    )


def contrast_ratio_raw(fg_hex: str, bg_stack_hex: list[str]) -> float:
    bg_rgb = composite_stack(bg_stack_hex)
    fg_argb = parse_hex_argb(fg_hex)
    fg_rgb = src_over_rgb(fg_argb, bg_rgb)
    l1 = rel_lum_rgb(fg_rgb)
    l2 = rel_lum_rgb(bg_rgb)
    hi, lo = (l1, l2) if l1 >= l2 else (l2, l1)
    return (hi + 0.05) / (lo + 0.05)


def resolve_palette(tokens: dict, name: str) -> dict:
    if name == "shell":
        return tokens["shell"]
    return tokens["workspaces"][name]


def verify_wcag(tokens: dict, contrast_cfg: dict) -> list[tuple[str, float, float]]:
    if abs(float(contrast_cfg.get("srgbThreshold", 0.0)) - SRGB_THRESHOLD) > 1e-9:
        raise SystemExit(f"contrast.json srgbThreshold must be {SRGB_THRESHOLD}")
    if contrast_cfg.get("rounding") != "none":
        raise SystemExit("contrast.json rounding must be 'none'")

    results: list[tuple[str, float, float]] = []
    failures: list[str] = []

    for pal_name in contrast_cfg["palettes"]:
        pal = resolve_palette(tokens, pal_name)
        for chk in contrast_cfg["perPaletteChecks"]:
            fg_key = chk["fg"]
            bg_keys = chk["bg"]
            req = float(chk["min"])
            fg_hex = pal[fg_key]
            bg_stack = [pal[k] for k in bg_keys]
            ratio = contrast_ratio_raw(fg_hex, bg_stack)
            label = f"{pal_name}.{chk['id']}"
            results.append((label, ratio, req))
            # Unrounded raw float comparison (ZERO rounding pass!)
            if ratio < req:
                failures.append(
                    f"WCAG FAIL: {label} ({fg_hex} over {bg_stack}) = {ratio:.6f}:1 < {req:.2f}:1"
                )

    qr = contrast_cfg["qrInvariant"]
    qr_ratio = contrast_ratio_raw(qr["fg"], [qr["bg"]])
    results.append(("qr.invariant", qr_ratio, float(qr["min"])))
    if qr_ratio < float(qr["min"]) - 1e-9:
        failures.append(f"QR CONTRAST FAIL: {qr_ratio:.6f}:1 < {qr['min']}:1")

    if failures:
        raise SystemExit("\n".join(failures))
    return results


# --- Canonical Cubic Bezier Path Compiler (M / L / C / Z) ---

def _circle_segments(cx: float, cy: float, r: float, kappa: float = KAPPA) -> list[tuple]:
    k = r * kappa
    return [
        ("M", cx, cy - r),
        ("C", cx + k, cy - r, cx + r, cy - k, cx + r, cy),
        ("C", cx + r, cy + k, cx + k, cy + r, cx, cy + r),
        ("C", cx - k, cy + r, cx - r, cy + k, cx - r, cy),
        ("C", cx - r, cy - k, cx - k, cy - r, cx, cy - r),
        ("Z",),
    ]


def _round_rect_segments(x1: float, y1: float, x2: float, y2: float, r: float, kappa: float = KAPPA) -> list[tuple]:
    rx = min(r, (x2 - x1) / 2.0, (y2 - y1) / 2.0)
    k = rx * kappa
    return [
        ("M", x1 + rx, y1),
        ("L", x2 - rx, y1),
        ("C", x2 - rx + k, y1, x2, y1 + rx - k, x2, y1 + rx),
        ("L", x2, y2 - rx),
        ("C", x2, y2 - rx + k, x2 - rx + k, y2, x2 - rx, y2),
        ("L", x1 + rx, y2),
        ("C", x1 + rx - k, y2, x1, y2 - rx + k, x1, y2 - rx),
        ("L", x1, y1 + rx),
        ("C", x1, y1 + rx - k, x1 + rx - k, y1, x1 + rx, y1),
        ("Z",),
    ]


def compile_cmd_to_canonical(raw: str, kappa: float = KAPPA) -> list[tuple]:
    parts = raw.strip().split()
    if not parts:
        return []
    head = parts[0]
    if head in ("circle", "fill_circle"):
        cx, cy, r = map(float, parts[1:4])
        return _circle_segments(cx, cy, r, kappa)
    if head == "rr":
        x1, y1, x2, y2, r = map(float, parts[1:6])
        return _round_rect_segments(x1, y1, x2, y2, r, kappa)

    # Path DSL: M / L / C / S / H / V / Q / Z
    segs: list[tuple] = []
    idx = 0
    cx = cy = 0.0
    sx = sy = 0.0
    prev_cmd = ""
    prev_c2x = prev_c2y = 0.0

    while idx < len(parts):
        tok = parts[idx]
        if tok == "M":
            x, y = float(parts[idx + 1]), float(parts[idx + 2])
            idx += 3
            segs.append(("M", x, y))
            cx, cy = x, y
            sx, sy = x, y
            prev_cmd = "M"
        elif tok == "L":
            x, y = float(parts[idx + 1]), float(parts[idx + 2])
            idx += 3
            segs.append(("L", x, y))
            cx, cy = x, y
            prev_cmd = "L"
        elif tok == "H":
            x = float(parts[idx + 1])
            idx += 2
            segs.append(("L", x, cy))
            cx = x
            prev_cmd = "H"
        elif tok == "V":
            y = float(parts[idx + 1])
            idx += 2
            segs.append(("L", cx, y))
            cy = y
            prev_cmd = "V"
        elif tok == "C":
            x1, y1, x2, y2, x, y = map(float, parts[idx + 1 : idx + 7])
            idx += 7
            segs.append(("C", x1, y1, x2, y2, x, y))
            prev_c2x, prev_c2y = x2, y2
            cx, cy = x, y
            prev_cmd = "C"
        elif tok == "S":
            x2, y2, x, y = map(float, parts[idx + 1 : idx + 5])
            idx += 5
            if prev_cmd in ("C", "S"):
                x1 = 2.0 * cx - prev_c2x
                y1 = 2.0 * cy - prev_c2y
            else:
                x1, y1 = cx, cy
            segs.append(("C", x1, y1, x2, y2, x, y))
            prev_c2x, prev_c2y = x2, y2
            cx, cy = x, y
            prev_cmd = "S"
        elif tok == "Q":
            qx, qy, x, y = map(float, parts[idx + 1 : idx + 5])
            idx += 5
            # Exact degree elevation from quadratic to cubic Bezier
            c1x = cx + (2.0 / 3.0) * (qx - cx)
            c1y = cy + (2.0 / 3.0) * (qy - cy)
            c2x = x + (2.0 / 3.0) * (qx - x)
            c2y = y + (2.0 / 3.0) * (qy - y)
            segs.append(("C", c1x, c1y, c2x, c2y, x, y))
            prev_c2x, prev_c2y = c2x, c2y
            cx, cy = x, y
            prev_cmd = "Q"
        elif tok == "Z":
            idx += 1
            segs.append(("Z",))
            cx, cy = sx, sy
            prev_cmd = "Z"
        else:
            raise ValueError(f"Unsupported Schema v2 path token '{tok}' in: {raw}")
    return segs


def _cubic_extrema_1d(p0: float, p1: float, p2: float, p3: float) -> list[float]:
    vals = [p0, p3]
    a = -3.0 * p0 + 9.0 * p1 - 9.0 * p2 + 3.0 * p3
    b = 6.0 * p0 - 12.0 * p1 + 6.0 * p2
    c = -3.0 * p0 + 3.0 * p1

    def eval_c(t: float) -> float:
        mt = 1.0 - t
        return mt * mt * mt * p0 + 3.0 * mt * mt * t * p1 + 3.0 * mt * t * t * p2 + t * t * t * p3

    if abs(a) < 1e-12:
        if abs(b) > 1e-12:
            t = -c / b
            if 0.0 < t < 1.0:
                vals.append(eval_c(t))
    else:
        disc = b * b - 4.0 * a * c
        if disc >= 0.0:
            sq = math.sqrt(disc)
            for t in ((-b - sq) / (2.0 * a), (-b + sq) / (2.0 * a)):
                if 0.0 < t < 1.0:
                    vals.append(eval_c(t))
    return vals


def canonical_bounds(segs: list[tuple]) -> tuple[float, float, float, float]:
    min_x = min_y = float("inf")
    max_x = max_y = float("-inf")
    cx = cy = sx = sy = 0.0
    for seg in segs:
        op = seg[0]
        if op == "M":
            cx, cy = seg[1], seg[2]
            sx, sy = cx, cy
            min_x = min(min_x, cx); max_x = max(max_x, cx)
            min_y = min(min_y, cy); max_y = max(max_y, cy)
        elif op == "L":
            x, y = seg[1], seg[2]
            min_x = min(min_x, cx, x); max_x = max(max_x, cx, x)
            min_y = min(min_y, cy, y); max_y = max(max_y, cy, y)
            cx, cy = x, y
        elif op == "C":
            _, x1, y1, x2, y2, x, y = seg
            xs = _cubic_extrema_1d(cx, x1, x2, x)
            ys = _cubic_extrema_1d(cy, y1, y2, y)
            min_x = min(min_x, *xs); max_x = max(max_x, *xs)
            min_y = min(min_y, *ys); max_y = max(max_y, *ys)
            cx, cy = x, y
        elif op == "Z":
            cx, cy = sx, sy
    return (min_x, min_y, max_x, max_y)


def verify_catalog_geometry(catalog: dict) -> dict[str, list[dict]]:
    if catalog.get("schema") != 2:
        raise SystemExit("catalog.json must be schema 2")
    grid = float(catalog["grid"])
    half_sw = float(catalog["strokeWidth"]) / 2.0
    kappa = float(catalog.get("kappa", KAPPA))
    icons = catalog["icons"]
    if len(icons) < 64:
        raise SystemExit(f"catalog.json must have >= 64 icons, found {len(icons)}")
    if catalog.get("fallback") != "unknown_mark" or "unknown_mark" not in icons:
        raise SystemExit("catalog.json must define fallback='unknown_mark'")

    compiled: dict[str, list[dict]] = {}
    errors: list[str] = []

    for name in sorted(icons.keys()):
        entry = icons[name]
        layers_out = []
        for l_idx, layer in enumerate(entry["layers"]):
            mode = layer["mode"]
            if mode not in ("stroke", "fill"):
                raise ValueError(f"{name}[{l_idx}] invalid mode {mode}")
            slot = layer.get("slot", "primary")
            if slot not in ("primary", "secondary", "accent"):
                raise ValueError(f"{name}[{l_idx}] invalid slot {slot}")
            alpha = float(layer.get("alpha", 1.0))
            fill_rule = layer.get("fillRule", "WINDING")
            if fill_rule not in ("WINDING", "EVENODD"):
                raise ValueError(f"{name}[{l_idx}] invalid fillRule {fill_rule}")

            segs: list[tuple] = []
            for raw in layer["cmds"]:
                segs.extend(compile_cmd_to_canonical(raw, kappa))

            min_x, min_y, max_x, max_y = canonical_bounds(segs)
            pad = half_sw if mode == "stroke" else 0.0
            if (min_x - pad) < -1e-4 or (min_y - pad) < -1e-4 or (max_x + pad) > (grid + 1e-4) or (max_y + pad) > (grid + 1e-4):
                errors.append(
                    f"BOUNDS EXCEEDED: {name}[{l_idx}] ({mode}) env=[{min_x-pad:.3f},{min_y-pad:.3f},{max_x+pad:.3f},{max_y+pad:.3f}] outside [0,{grid}]"
                )
            layers_out.append({
                "mode": mode,
                "slot": slot,
                "alpha": alpha,
                "fillRule": fill_rule,
                "segs": segs,
            })
        compiled[name] = layers_out

    # Verify refresh circular arc radial error <= 0.03%
    max_radial_err = 0.0
    for layer in compiled["refresh"]:
        cx, cy, target_r = 12.0, 12.0, 7.5
        px = py = 0.0
        for seg in layer["segs"]:
            if seg[0] == "M":
                px, py = seg[1], seg[2]
            elif seg[0] == "C":
                _, x1, y1, x2, y2, x3, y3 = seg
                for step in range(1, 32):
                    t = step / 32.0
                    mt = 1.0 - t
                    bx = mt**3 * px + 3 * mt**2 * t * x1 + 3 * mt * t**2 * x2 + t**3 * x3
                    by = mt**3 * py + 3 * mt**2 * t * y1 + 3 * mt * t**2 * y2 + t**3 * y3
                    r = math.hypot(bx - cx, by - cy)
                    err = abs(r - target_r) / target_r
                    if err > max_radial_err:
                        max_radial_err = err
                px, py = x3, y3
    if max_radial_err > 0.0003:
        errors.append(f"refresh arc radial error {max_radial_err*100:.4f}% > 0.03%")

    if errors:
        raise SystemExit("\n".join(errors))
    return compiled


def _fmt_f(v: float) -> str:
    s = f"{v:.4f}".rstrip("0").rstrip(".")
    if s in ("-0", ""):
        s = "0"
    return s + "f"


def emit_tokens_java(tokens: dict, release: dict) -> str:
    sh = tokens["shell"]
    sp = tokens["spacing"]
    rd = tokens["radius"]
    ty = tokens["typography"]
    lines = [
        "// AUTO-GENERATED by tools/gen_icons.py from design/tokens.json, design/release.json & design/contrast.json. Do not edit by hand.",
        "package studio.prism.deck;",
        "",
        "public final class Tokens {",
        "    private Tokens() {}",
        f'    public static final String APP_VERSION = "{release["appVersion"]}";',
        f'    public static final int APP_VERSION_CODE = {int(release["versionCode"])};',
        f"    public static final int TOUCH_MIN_DP = {int(sp['touchMin'])};",
        f"    public static final int SPACE_XS = {int(sp['xs'])};",
        f"    public static final int SPACE_SM = {int(sp['sm'])};",
        f"    public static final int SPACE_MD = {int(sp['md'])};",
        f"    public static final int SPACE_LG = {int(sp['lg'])};",
        f"    public static final int SPACE_XL = {int(sp['xl'])};",
        f"    public static final int SPACE_XXL = {int(sp['xxl'])};",
        f"    public static final int RADIUS_XS = {int(rd['xs'])};",
        f"    public static final int RADIUS_SM = {int(rd['sm'])};",
        f"    public static final int RADIUS_MD = {int(rd['md'])};",
        f"    public static final int RADIUS_LG = {int(rd['lg'])};",
        f"    public static final int RADIUS_XL = {int(rd['xl'])};",
        f"    public static final int RADIUS_PILL = {int(rd['pill'])};",
        "",
        "    // Typography scale (sp)",
    ]
    for key in ["display", "title", "headline", "body", "caption", "micro", "code"]:
        u = key.upper()
        t = ty[key]
        lines.append(f"    public static final float TYPE_{u}_SP = {float(t['sizeSp'])}f;")
        lines.append(f"    public static final float TYPE_{u}_LH_SP = {float(t['lineHeightSp'])}f;")

    lines.extend([
        "",
        "    // Fleet shell palette (#0E1015)",
        f"    public static final int SHELL_BG = {java_hex(sh['bg'])};",
        f"    public static final int SHELL_SURFACE = {java_hex(sh['surface'])};",
        f"    public static final int SHELL_ELEVATED = {java_hex(sh['elevated'])};",
        f"    public static final int SHELL_BUBBLE = {java_hex(sh['bubble'])};",
        f"    public static final int SHELL_BORDER = {java_hex(sh['border'])};",
        f"    public static final int SHELL_EDGE = {java_hex(sh['edge'])};",
        f"    public static final int SHELL_EDGE_STRONG = {java_hex(sh['edgeStrong'])};",
        f"    public static final int SHELL_RIM_HIGHLIGHT = {java_hex(sh['rimHighlight'])};",
        f"    public static final int SHELL_FOCUS_RING = {java_hex(sh['focusRing'])};",
        f"    public static final int SHELL_SCRIM = {java_hex(sh['scrim'])};",
        f"    public static final int SHELL_INK = {java_hex(sh['ink'])};",
        f"    public static final int SHELL_MUTED = {java_hex(sh['muted'])};",
        f"    public static final int SHELL_ACCENT = {java_hex(sh['accent'])};",
        f"    public static final int SHELL_ACCENT_INK = {java_hex(sh['accentInk'])};",
        f"    public static final int SHELL_INFO = {java_hex(sh['info'])};",
        f"    public static final int SHELL_INFO_BG = {java_hex(sh['infoBg'])};",
        f"    public static final int SHELL_WARN = {java_hex(sh['warn'])};",
        f"    public static final int SHELL_WARN_BG = {java_hex(sh['warnBg'])};",
        f"    public static final int SHELL_DANGER = {java_hex(sh['danger'])};",
        f"    public static final int SHELL_DANGER_BG = {java_hex(sh['dangerBg'])};",
        f"    public static final int SHELL_SUCCESS = {java_hex(sh['success'])};",
        f"    public static final int SHELL_SUCCESS_BG = {java_hex(sh['successBg'])};",
        "",
        "    public static final class Palette {",
        "        public final String name;",
        "        public final boolean light;",
        "        public final int bg, surface, panel, elevated, bubble;",
        "        public final int edge, edgeStrong, rimHighlight, focusRing, scrim;",
        "        public final int ink, muted, accent, accentInk;",
        "        public final int info, infoBg, warn, warnBg, danger, dangerBg, success, successBg;",
        "        public final int diffAddText, diffAddBg, diffDelText, diffDelBg, diffHunkText, diffHunkBg;",
        "        Palette(String name, boolean light, int bg, int surface, int elevated, int bubble,",
        "                int edge, int edgeStrong, int rimHighlight, int focusRing, int scrim,",
        "                int ink, int muted, int accent, int accentInk,",
        "                int info, int infoBg, int warn, int warnBg, int danger, int dangerBg, int success, int successBg,",
        "                int diffAddText, int diffAddBg, int diffDelText, int diffDelBg, int diffHunkText, int diffHunkBg) {",
        "            this.name = name; this.light = light; this.bg = bg; this.surface = surface; this.panel = surface;",
        "            this.elevated = elevated; this.bubble = bubble;",
        "            this.edge = edge; this.edgeStrong = edgeStrong; this.rimHighlight = rimHighlight;",
        "            this.focusRing = focusRing; this.scrim = scrim;",
        "            this.ink = ink; this.muted = muted; this.accent = accent; this.accentInk = accentInk;",
        "            this.info = info; this.infoBg = infoBg; this.warn = warn; this.warnBg = warnBg;",
        "            this.danger = danger; this.dangerBg = dangerBg; this.success = success; this.successBg = successBg;",
        "            this.diffAddText = diffAddText; this.diffAddBg = diffAddBg;",
        "            this.diffDelText = diffDelText; this.diffDelBg = diffDelBg;",
        "            this.diffHunkText = diffHunkText; this.diffHunkBg = diffHunkBg;",
        "        }",
        "    }",
        "",
    ])

    def palette_ctor(const_name: str, p: dict) -> str:
        return (
            f"    public static final Palette {const_name} = new Palette("
            f"\"{p['name']}\", {'true' if p['light'] else 'false'}, "
            f"{java_hex(p['bg'])}, {java_hex(p['surface'])}, {java_hex(p['elevated'])}, {java_hex(p['bubble'])}, "
            f"{java_hex(p['edge'])}, {java_hex(p['edgeStrong'])}, {java_hex(p['rimHighlight'])}, "
            f"{java_hex(p['focusRing'])}, {java_hex(p['scrim'])}, "
            f"{java_hex(p['ink'])}, {java_hex(p['muted'])}, {java_hex(p['accent'])}, {java_hex(p['accentInk'])}, "
            f"{java_hex(p['info'])}, {java_hex(p['infoBg'])}, {java_hex(p['warn'])}, {java_hex(p['warnBg'])}, "
            f"{java_hex(p['danger'])}, {java_hex(p['dangerBg'])}, {java_hex(p['success'])}, {java_hex(p['successBg'])}, "
            f"{java_hex(p['diffAddText'])}, {java_hex(p['diffAddBg'])}, {java_hex(p['diffDelText'])}, "
            f"{java_hex(p['diffDelBg'])}, {java_hex(p['diffHunkText'])}, {java_hex(p['diffHunkBg'])});"
        )

    lines.append(palette_ctor("SHELL", sh))
    for key in ["codex", "antigravity", "dsh", "dshDark", "unknown"]:
        ws = tokens["workspaces"][key]
        const_name = key.upper() if key != "dshDark" else "DSH_DARK"
        lines.append(palette_ctor(const_name, ws))

    lines.extend([
        "",
        "    public static Palette forAgent(String agent, boolean darkOverride) {",
        "        if (agent == null) return UNKNOWN;",
        "        String a = agent.trim().toLowerCase(java.util.Locale.ROOT);",
        "        if (\"codex\".equals(a) || \"cd\".equals(a)) return CODEX;",
        "        if (\"antigravity\".equals(a) || \"ag\".equals(a) || \"anti\".equals(a)) return ANTIGRAVITY;",
        "        if (\"dsh\".equals(a) || \"ds\".equals(a)) return darkOverride ? DSH_DARK : DSH;",
        "        return UNKNOWN;",
        "    }",
        "",
        "    public static int srcOver(int fgArgb, int bgRgb) {",
        "        int fa = (fgArgb >>> 24) & 0xFF;",
        "        if (fa >= 255) return fgArgb;",
        "        if (fa <= 0) return 0xFF000000 | (bgRgb & 0x00FFFFFF);",
        "        int inv = 255 - fa;",
        "        int r = (((fgArgb >>> 16) & 0xFF) * fa + ((bgRgb >>> 16) & 0xFF) * inv + 127) / 255;",
        "        int g = (((fgArgb >>> 8) & 0xFF) * fa + ((bgRgb >>> 8) & 0xFF) * inv + 127) / 255;",
        "        int b = ((fgArgb & 0xFF) * fa + (bgRgb & 0xFF) * inv + 127) / 255;",
        "        return 0xFF000000 | (r << 16) | (g << 8) | b;",
        "    }",
        "",
        "    public static int withAlpha(int argb, float factor) {",
        "        int a = Math.max(0, Math.min(255, Math.round(((argb >>> 24) & 0xFF) * factor)));",
        "        return (a << 24) | (argb & 0x00FFFFFF);",
        "    }",
        "",
        "    public static double relativeLuminance(int argb) {",
        "        double r = channel(((argb >>> 16) & 0xFF) / 255.0);",
        "        double g = channel(((argb >>> 8) & 0xFF) / 255.0);",
        "        double b = channel((argb & 0xFF) / 255.0);",
        "        return 0.2126 * r + 0.7152 * g + 0.0722 * b;",
        "    }",
        "    private static double channel(double v) {",
        f"        return v <= {SRGB_THRESHOLD} ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);",
        "    }",
        "    public static double contrastRatio(int fg, int bg) {",
        "        int effFg = srcOver(fg, bg);",
        "        double l1 = relativeLuminance(effFg), l2 = relativeLuminance(bg);",
        "        double hi = Math.max(l1, l2), lo = Math.min(l1, l2);",
        "        return (hi + 0.05) / (lo + 0.05);",
        "    }",
        "}",
        "",
    ])
    return "\n".join(lines)


def emit_icons_java(catalog: dict, compiled: dict[str, list[dict]]) -> str:
    grid = float(catalog["grid"])
    sw = float(catalog["strokeWidth"])
    lines = [
        "// AUTO-GENERATED by tools/gen_icons.py from design/icons/catalog.json (Schema v2). Do not edit by hand.",
        "package studio.prism.deck;",
        "",
        "import android.graphics.Canvas;",
        "import android.graphics.Paint;",
        "import android.graphics.Path;",
        "import java.util.Collections;",
        "import java.util.HashMap;",
        "import java.util.Map;",
        "import java.util.Set;",
        "",
        "// Strictly private immutable Path geometry + caller-owned Paint.",
        "// Zero runtime SVG parsing, zero shared mutable Drawable, zero per-draw allocation.",
        "public final class IconGlyph {",
        f"    public static final float GRID = {grid}f;",
        f"    public static final float STROKE_WIDTH = {sw}f;",
        "    public static final String FALLBACK = \"unknown_mark\";",
        "",
        "    private static final int SLOT_PRIMARY = 0;",
        "    private static final int SLOT_SECONDARY = 1;",
        "    private static final int SLOT_ACCENT = 2;",
        "",
        "    private static final class Layer {",
        "        final Path path;",
        "        final boolean fill;",
        "        final int slot;",
        "        final float alpha;",
        "        Layer(Path path, boolean fill, int slot, float alpha) {",
        "            this.path = path; this.fill = fill; this.slot = slot; this.alpha = alpha;",
        "        }",
        "    }",
        "",
        "    private static final Map<String, Layer[]> SPECS;",
        "    static {",
        "        Map<String, Layer[]> m = new HashMap<>();",
    ]
    slot_map = {"primary": "SLOT_PRIMARY", "secondary": "SLOT_SECONDARY", "accent": "SLOT_ACCENT"}
    for name in sorted(compiled.keys()):
        layers = compiled[name]
        lines.append(f"        {{ Layer[] ls = new Layer[{len(layers)}];")
        for idx, layer in enumerate(layers):
            lines.append("          { Path p = new Path();")
            if layer["fillRule"] == "EVENODD":
                lines.append("            p.setFillType(Path.FillType.EVEN_ODD);")
            for seg in layer["segs"]:
                op = seg[0]
                if op == "M":
                    lines.append(f"            p.moveTo({_fmt_f(seg[1])}, {_fmt_f(seg[2])});")
                elif op == "L":
                    lines.append(f"            p.lineTo({_fmt_f(seg[1])}, {_fmt_f(seg[2])});")
                elif op == "C":
                    lines.append(
                        f"            p.cubicTo({_fmt_f(seg[1])}, {_fmt_f(seg[2])}, "
                        f"{_fmt_f(seg[3])}, {_fmt_f(seg[4])}, {_fmt_f(seg[5])}, {_fmt_f(seg[6])});"
                    )
                elif op == "Z":
                    lines.append("            p.close();")
            is_fill = "true" if layer["mode"] == "fill" else "false"
            lines.append(
                f"            ls[{idx}] = new Layer(p, {is_fill}, {slot_map[layer['slot']]}, {_fmt_f(layer['alpha'])}); }}"
            )
        lines.append(f"          m.put(\"{name}\", ls); }}")

    lines.extend([
        "        SPECS = Collections.unmodifiableMap(m);",
        "    }",
        "",
        "    private IconGlyph() {}",
        "",
        "    public static boolean has(String name) { return name != null && SPECS.containsKey(name); }",
        "",
        "    public static int count() { return SPECS.size(); }",
        "",
        "    public static Set<String> names() { return SPECS.keySet(); }",
        "",
        "    public static String resolve(String name) {",
        "        return (name != null && SPECS.containsKey(name)) ? name : FALLBACK;",
        "    }",
        "",
        "    public static void draw(Canvas canvas, Paint paint, String name, int color, int width, int height) {",
        "        draw(canvas, paint, name, color, color, width, height);",
        "    }",
        "",
        "    public static void draw(Canvas canvas, Paint paint, String name, int primaryColor, int accentColor, int width, int height) {",
        "        float side = Math.min(width, height);",
        "        if (side <= 0f) return;",
        "        draw(canvas, paint, name, primaryColor, accentColor, (width - side) * 0.5f, (height - side) * 0.5f, side);",
        "    }",
        "",
        "    public static void draw(Canvas canvas, Paint paint, String name, int primaryColor, int accentColor,",
        "                            float left, float top, float size) {",
        "        if (canvas == null || paint == null || size <= 0f) return;",
        "        Layer[] layers = SPECS.get(name);",
        "        if (layers == null) layers = SPECS.get(FALLBACK);",
        "        if (layers == null) return;",
        "        float u = size / GRID;",
        "        int sc = canvas.save();",
        "        canvas.translate(left, top);",
        "        canvas.scale(u, u);",
        "        paint.setShader(null);",
        "        paint.setColorFilter(null);",
        "        paint.setStrokeWidth(STROKE_WIDTH);",
        "        paint.setStrokeCap(Paint.Cap.ROUND);",
        "        paint.setStrokeJoin(Paint.Join.ROUND);",
        "        for (int i = 0; i < layers.length; i++) {",
        "            Layer l = layers[i];",
        "            int base = (l.slot == SLOT_ACCENT) ? accentColor : primaryColor;",
        "            int col = (l.alpha >= 0.999f) ? base : Tokens.withAlpha(base, l.alpha);",
        "            paint.setColor(col);",
        "            paint.setStyle(l.fill ? Paint.Style.FILL : Paint.Style.STROKE);",
        "            canvas.drawPath(l.path, paint);",
        "        }",
        "        canvas.restoreToCount(sc);",
        "    }",
        "}",
        "",
    ])
    return "\n".join(lines)


def main() -> int:
    repo = Path(__file__).resolve().parent.parent
    tokens = json.loads((repo / "design" / "tokens.json").read_text(encoding="utf-8"))
    release = json.loads((repo / "design" / "release.json").read_text(encoding="utf-8"))
    contrast_cfg = json.loads((repo / "design" / "contrast.json").read_text(encoding="utf-8"))
    catalog = json.loads((repo / "design" / "icons" / "catalog.json").read_text(encoding="utf-8"))

    wcag_results = verify_wcag(tokens, contrast_cfg)
    compiled_icons = verify_catalog_geometry(catalog)

    out_tokens = repo / "android" / "src" / "Tokens.java"
    out_icons = repo / "android" / "src" / "IconGlyph.java"
    out_tokens.write_text(emit_tokens_java(tokens, release), encoding="utf-8", newline="\n")
    out_icons.write_text(emit_icons_java(catalog, compiled_icons), encoding="utf-8", newline="\n")
    min_text = min(r for lbl, r, req in wcag_results if req >= 4.5 and lbl != "qr.invariant")
    min_gfx = min(r for lbl, r, req in wcag_results if req < 4.5)
    print(
        f"[gen_icons] Generated Tokens.java & IconGlyph.java "
        f"({len(compiled_icons)} icons, {len(wcag_results)} srcOver WCAG checks PASS; "
        f"minText={min_text:.2f}:1, minGraphic={min_gfx:.2f}:1)"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

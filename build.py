"""Deterministic, reproducible build route for AliceIsWatching v2.2:
JDK 17 + Android SDK platform/build-tools 35 + pinned ZXing core-3.5.3.jar + Go 1.25+.

Features (v2.2):
- Auto-detects portable toolchain at C:\\Users\\thoma\\AppData\\Local\\AliceToolchain\\{jdk-17,android-sdk} when JAVA_HOME/ANDROID_HOME unset.
- Runs tools/gen_icons.py (70 icons + 145 srcOver WCAG AA checks) AND tools/gen_native_art.py (pure-Bezier Marks + Adaptive Launcher + Splash + Cordis art-assets.mjs).
- Enforces art/AliceIsWatching.ico exists (fails loudly if missing!).
- Verifies android/libs/core-3.5.3.jar exact SHA-256 and passes it to BOTH javac -classpath and d8.
- Recursively scans & sorts android/src/**/*.java.
- Normalizes all ZIP/APK timestamps (fixed 2026-01-01 00:00:00) so two clean builds produce byte-identical unsigned APKs.
- Persistent signing keystore outside temp build dir (~/.alice-watching/android-signing/prism.p12 or ALICE_KEYSTORE env).
  Fails loudly if keystore is missing; NEVER silently regenerates a new certificate unless --init-keystore is explicitly passed.
- Supports --apk-only, --host-only, --init-keystore, --repro-check, --out <dir>.
"""
from pathlib import Path
from subprocess import run
import argparse
import hashlib
import json
import os
import re
import secrets
import shutil
import sys
import tempfile
import zipfile

ZXING_JAR_REL = Path("android/libs/core-3.5.3.jar")
ZXING_EXPECTED_SHA256 = "8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82"
FIXED_ZIP_DATE = (2026, 1, 1, 0, 0, 0)
DEFAULT_TOOLCHAIN = Path(r"C:\Users\thoma\AppData\Local\AliceToolchain")


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def resolve_tool_paths() -> tuple[Path, Path]:
    java_home_env = os.getenv("JAVA_HOME")
    android_home_env = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
    if java_home_env:
        java_home = Path(java_home_env).resolve()
    elif (DEFAULT_TOOLCHAIN / "jdk-17").is_dir():
        java_home = (DEFAULT_TOOLCHAIN / "jdk-17").resolve()
    else:
        raise SystemExit("ERROR: JAVA_HOME not set and portable jdk-17 not found in AliceToolchain.")

    if android_home_env:
        android_home = Path(android_home_env).resolve()
    elif (DEFAULT_TOOLCHAIN / "android-sdk").is_dir():
        android_home = (DEFAULT_TOOLCHAIN / "android-sdk").resolve()
    else:
        raise SystemExit("ERROR: ANDROID_HOME not set and portable android-sdk not found in AliceToolchain.")
    return java_home, android_home


def exe_name(base: str) -> str:
    return base + ".exe" if os.name == "nt" else base


def execute(*args, cwd: Path):
    run(list(map(str, args)), cwd=cwd, check=True)


def normalize_zip_deterministic(src_zip: Path, dst_zip: Path, extra_entries: list[tuple[str, bytes, int]] | None = None):
    """Rewrite ZIP archive with sorted entries and fixed timestamp for byte-identical reproducibility."""
    entries: dict[str, tuple[bytes, int]] = {}
    with zipfile.ZipFile(src_zip, "r") as zin:
        for info in zin.infolist():
            if info.is_dir():
                continue
            entries[info.filename] = (zin.read(info.filename), info.compress_type)
    if extra_entries:
        for name, data, comp in extra_entries:
            entries[name] = (data, comp)

    with zipfile.ZipFile(dst_zip, "w") as zout:
        for name in sorted(entries.keys()):
            data, comp = entries[name]
            zi = zipfile.ZipInfo(filename=name, date_time=FIXED_ZIP_DATE)
            zi.compress_type = comp
            zi.external_attr = 0o644 << 16
            zout.writestr(zi, data)


def verify_art_assets(src: Path):
    ico = src / "art" / "AliceIsWatching.ico"
    if not ico.is_file() or ico.stat().st_size == 0:
        raise SystemExit(f"ERROR: Missing required 10-frame icon at {ico} (refusing to build without icon).")
    execute(sys.executable, src / "tools" / "gen_icons.py", cwd=src)
    execute(sys.executable, src / "tools" / "gen_native_art.py", cwd=src)

    # R2 single-source-of-truth version consistency check (release.json == AndroidManifest == art-assets.mjs)
    release = json.loads((src / "design" / "release.json").read_text(encoding="utf-8"))
    rel_ver = str(release["appVersion"])
    rel_code = str(int(release["versionCode"]))
    manifest_xml = (src / "android" / "AndroidManifest.xml").read_text(encoding="utf-8")
    m_ver = re.search(r'android:versionName="([^"]+)"', manifest_xml)
    m_code = re.search(r'android:versionCode="([^"]+)"', manifest_xml)
    if not m_ver or not m_code:
        raise SystemExit("ERROR: Missing android:versionName or android:versionCode in android/AndroidManifest.xml")
    art_js = (src / "cordis-plugin" / "art-assets.mjs").read_text(encoding="utf-8")
    m_art = re.search(r"ART_ASSETS_VERSION\s*=\s*'([^']+)'", art_js)
    if not m_art:
        raise SystemExit("ERROR: Missing ART_ASSETS_VERSION in cordis-plugin/art-assets.mjs")
    if not (rel_ver == m_ver.group(1) == m_art.group(1)) or rel_code != m_code.group(1):
        raise SystemExit(
            f"ERROR: Version drift detected! release.json={rel_ver}({rel_code}), "
            f"AndroidManifest.xml={m_ver.group(1)}({m_code.group(1)}), art-assets.mjs={m_art.group(1)}"
        )
    print(f"[verify] Version single-source-of-truth OK ({rel_ver} / {rel_code})")


def build_unsigned_apk(src: Path, java_home: Path, android_home: Path, work_dir: Path) -> Path:
    jdk = java_home / "bin"
    jar = Path(os.getenv("PRISM_ANDROID_JAR", str(android_home / "platforms" / "android-35" / "android.jar"))).resolve()
    tools = Path(os.getenv("PRISM_BUILD_TOOLS", str(android_home / "build-tools" / "35.0.0"))).resolve()
    android = src / "android"
    zxing_jar = (src / ZXING_JAR_REL).resolve()

    if not zxing_jar.is_file():
        raise SystemExit(f"ERROR: Missing pinned ZXing JAR at {zxing_jar}")
    actual_zxing = sha256_file(zxing_jar)
    if actual_zxing != ZXING_EXPECTED_SHA256:
        raise SystemExit(
            f"ERROR: ZXing JAR SHA-256 mismatch!\n"
            f"  Expected: {ZXING_EXPECTED_SHA256}\n"
            f"  Actual:   {actual_zxing}"
        )
    print(f"[verify] core-3.5.3.jar SHA-256 OK ({actual_zxing[:16]}...)")

    # Deterministically verify/generate Tokens.java, IconGlyph.java, Marks.java, Adaptive XMLs, and art/AliceIsWatching.ico
    verify_art_assets(src)

    java_sources = sorted((android / "src").rglob("*.java"))
    if not java_sources:
        raise SystemExit("ERROR: No .java sources found under android/src")

    classes = work_dir / "classes"
    classes.mkdir(parents=True, exist_ok=True)
    execute(
        jdk / exe_name("javac"),
        "-J-Duser.language=en",
        "-encoding", "UTF-8",
        "-source", "8",
        "-target", "8",
        "-Xlint:-options",
        "-bootclasspath", str(tools / "core-lambda-stubs.jar") + os.pathsep + str(jar),
        "-classpath", str(zxing_jar),
        "-d", classes,
        *java_sources,
        cwd=work_dir,
    )
    print(f"[javac] Compiled {len(java_sources)} Java sources cleanly.")

    # Deterministic classes.jar
    classes_jar = work_dir / "classes.jar"
    with zipfile.ZipFile(classes_jar, "w") as z:
        for f in sorted(classes.rglob("*.class")):
            rel = f.relative_to(classes).as_posix()
            zi = zipfile.ZipInfo(filename=rel, date_time=FIXED_ZIP_DATE)
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = 0o644 << 16
            z.writestr(zi, f.read_bytes())

    # Compile & link resources with aapt2 (only pass -A if android/assets contains files)
    execute(tools / exe_name("aapt2"), "compile", "--dir", android / "res", "-o", work_dir / "res.zip", cwd=work_dir)
    link_cmd = [
        tools / exe_name("aapt2"),
        "link",
        "-I", jar,
        "--manifest", android / "AndroidManifest.xml",
        "-o", work_dir / "aapt_base.apk",
        work_dir / "res.zip",
    ]
    assets_dir = android / "assets"
    if assets_dir.is_dir() and any(assets_dir.iterdir()):
        link_cmd[4:4] = ["-A", assets_dir]
    execute(*link_cmd, cwd=work_dir)

    # Dex BOTH classes.jar AND pinned ZXing core-3.5.3.jar!
    execute(
        jdk / exe_name("java"),
        "-Duser.language=en",
        "-cp", tools / "lib" / "d8.jar",
        "com.android.tools.r8.D8",
        "--min-api", "26",
        "--lib", jar,
        "--release",
        "--output", work_dir,
        classes_jar,
        zxing_jar,
        cwd=work_dir,
    )
    dex_bytes = (work_dir / "classes.dex").read_bytes()

    # Deterministic unsigned APK with normalized timestamps and sorted entries
    unsigned_apk = work_dir / "unsigned.apk"
    normalize_zip_deterministic(
        work_dir / "aapt_base.apk",
        unsigned_apk,
        extra_entries=[("classes.dex", dex_bytes, zipfile.ZIP_DEFLATED)],
    )
    aligned_unsigned = work_dir / "aligned_unsigned.apk"
    execute(tools / exe_name("zipalign"), "-f", "4", unsigned_apk, aligned_unsigned, cwd=work_dir)
    return aligned_unsigned


def resolve_keystore(init_keystore: bool, java_home: Path, work_dir: Path) -> tuple[Path, Path]:
    default_dir = Path.home() / ".alice-watching" / "android-signing"
    store = Path(os.getenv("ALICE_KEYSTORE", str(default_dir / "prism.p12"))).resolve()
    secret = Path(os.getenv("ALICE_KEYSTORE_PASS_FILE", str(store.parent / "signing.pass"))).resolve()

    if store.is_file():
        if not secret.is_file():
            raise SystemExit(
                f"ERROR: Signing keystore exists at {store}, but password file is missing at {secret}.\n"
                "Refusing to regenerate keystore silently (P0-07)."
            )
        return store, secret

    if not init_keystore:
        raise SystemExit(
            f"ERROR: Persistent signing keystore NOT found at {store}.\n"
            "Refusing to auto-regenerate a new certificate silently (P0-07).\n"
            "Run with `--init-keystore` explicitly to initialize a new persistent signing keystore once."
        )

    store.parent.mkdir(parents=True, exist_ok=True)
    if not secret.is_file():
        secret.write_text(secrets.token_urlsafe(35), encoding="ascii")
    jdk = java_home / "bin"
    execute(
        jdk / exe_name("keytool"),
        "-J-Duser.language=en",
        "-genkeypair",
        "-alias", "prism",
        "-keystore", store,
        "-storetype", "PKCS12",
        "-storepass:file", secret,
        "-dname", "CN=AliceIsWatching v2.0 Persistent Build",
        "-keyalg", "RSA",
        "-keysize", "3072",
        "-validity", "10000",
        cwd=work_dir,
    )
    print(f"[keystore] Initialized persistent signing keystore at {store}")
    return store, secret


def build_host(src: Path, dest: Path, work_dir: Path):
    ico = src / "art" / "AliceIsWatching.ico"
    if not ico.is_file() or ico.stat().st_size == 0:
        raise SystemExit(f"ERROR: Missing required 10-frame icon at {ico} for Go Host rsrc embedding.")
    execute("go", "test", "-count=1", "-v", ".", cwd=src / "host")
    win = work_dir / "host"
    win.mkdir(parents=True, exist_ok=True)
    for source in (src / "host").iterdir():
        if source.is_file() and source.suffix in (".go", ".mod", ".sum", ".ps1"):
            shutil.copyfile(source, win / source.name)
    execute(
        "go", "run", "github.com/akavel/rsrc@v0.10.2",
        "-arch", "amd64",
        "-ico", ico,
        "-o", win / "alice_windows_amd64.syso",
        cwd=work_dir,
    )
    execute(
        "go", "build", "-buildvcs=false", "-trimpath", "-ldflags", "-s -w",
        "-o", dest / exe_name("AliceIsWatchingHost"),
        ".",
        cwd=win,
    )


def main() -> int:
    parser = argparse.ArgumentParser(description="Deterministic build for AliceIsWatching v2.2")
    parser.add_argument("--apk-only", action="store_true", help="Build Android APK only (skip Go host)")
    parser.add_argument("--host-only", action="store_true", help="Build Go host only (skip Android APK)")
    parser.add_argument("--init-keystore", action="store_true", help="Explicitly initialize persistent keystore if absent")
    parser.add_argument("--repro-check", action="store_true", help="Run two clean unsigned APK builds and verify identical SHA-256")
    parser.add_argument("--out", type=str, default="", help="Output directory (default: dist)")
    args = parser.parse_args()

    src = Path(__file__).resolve().parent
    dest = Path(args.out or os.getenv("PRISM_OUT", str(src / "dist"))).resolve()
    dest.mkdir(exist_ok=True, parents=True)
    local = Path(os.getenv("PRISM_LOCAL", str(src / ".prism-build"))).resolve()
    local.mkdir(exist_ok=True, parents=True)
    work_dir = Path(tempfile.mkdtemp(prefix="run-", dir=local))

    try:
        if not args.apk_only:
            build_host(src, dest, work_dir)
        if args.host_only:
            return 0

        java_home, android_home = resolve_tool_paths()
        jdk = java_home / "bin"
        tools = Path(os.getenv("PRISM_BUILD_TOOLS", str(android_home / "build-tools" / "35.0.0"))).resolve()

        build1_dir = work_dir / "apk1"
        build1_dir.mkdir(parents=True, exist_ok=True)
        aligned1 = build_unsigned_apk(src, java_home, android_home, build1_dir)
        unsigned_sha1 = sha256_file(aligned1)
        print(f"[repro] Build #1 aligned unsigned APK SHA-256: {unsigned_sha1}")

        if args.repro_check:
            build2_dir = work_dir / "apk2"
            build2_dir.mkdir(parents=True, exist_ok=True)
            aligned2 = build_unsigned_apk(src, java_home, android_home, build2_dir)
            unsigned_sha2 = sha256_file(aligned2)
            print(f"[repro] Build #2 aligned unsigned APK SHA-256: {unsigned_sha2}")
            if unsigned_sha1 != unsigned_sha2:
                raise SystemExit("ERROR: Reproducibility check FAILED! Unsigned APK SHA-256 digests differ.")
            print("[repro] PASS: Two clean builds produced byte-identical unsigned APKs!")

        store, secret = resolve_keystore(args.init_keystore, java_home, work_dir)
        sign_jar = tools / "lib" / "apksigner.jar"
        apk = dest / "AliceIsWatching.apk"
        execute(
            jdk / exe_name("java"),
            "-Duser.language=en",
            "-jar", sign_jar,
            "sign",
            "--v4-signing-enabled", "false",
            "--ks", store,
            "--ks-pass", "file:" + str(secret),
            "--out", apk,
            aligned1,
            cwd=work_dir,
        )
        execute(
            jdk / exe_name("java"),
            "-Duser.language=en",
            "-jar", sign_jar,
            "verify",
            "--verbose",
            "--print-certs",
            apk,
            cwd=work_dir,
        )
        execute(tools / exe_name("zipalign"), "-c", "4", apk, cwd=work_dir)
        final_size = apk.stat().st_size
        final_sha = sha256_file(apk)
        print(f"[done] Verified {apk}")
        print(f"       Size:            {final_size:,} bytes ({final_size / (1024 * 1024):.2f} MiB)")
        print(f"       Signed SHA-256:  {final_sha}")
        print(f"       Unsigned SHA256: {unsigned_sha1}")
        return 0
    finally:
        shutil.rmtree(work_dir, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())

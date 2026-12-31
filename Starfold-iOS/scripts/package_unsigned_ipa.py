"""Package a generic, unsigned iPhone Release build without touching the archive."""

import argparse
from collections import Counter
import json
from pathlib import Path
import plistlib
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


def renditions(catalog):
    items = json.loads(subprocess.check_output(["xcrun", "assetutil", "--info", catalog]))
    # Ignore the catalog header. Check every rendition including exact content digests.
    return Counter(json.dumps(item, sort_keys=True) for item in items
                   if "AssetType" in item and item.get("Idiom") != "pad")


def package(app, output):
    info = plistlib.loads((app / "Info.plist").read_bytes())
    if info.get("UIDeviceFamily") != [1] or info.get("DTPlatformName") != "iphoneos":
        raise SystemExit("Expected a physical-device build targeting iPhone only")
    if info.get("SyncServiceHost") or info.get("SyncServiceAccessKey"):
        raise SystemExit("Release builds must not contain debug service configuration")
    if (app / "_CodeSignature").exists() or (app / "embedded.mobileprovision").exists():
        raise SystemExit("Build with CODE_SIGNING_ALLOWED=NO. Do not pass a signed archive")

    catalog = app / "Assets.car"
    with TemporaryDirectory(dir=output.parent) as temp:
        slim = Path(temp) / "Assets.car"
        # Xcode emits iPad fallbacks even for iPhone-only Icon Composer targets.
        # Request both phone scales explicitly to retain all raster and P3 variants.
        subprocess.run(["xcrun", "assetutil",
                        "--idiom", "phone", "--scale", "2", "--display-gamut", "all",
                        "--idiom", "phone", "--scale", "3", "--display-gamut", "all",
                        "--output", slim, catalog], check=True)
        subprocess.run(["xcrun", "assetutil", "--validate-file", slim], check=True)
        before = renditions(catalog)
        if not before or before != renditions(slim):
            raise SystemExit("Thinning changed non-iPad assets. Check the current Xcode output")

        staged = Path(temp) / "unsigned.ipa"
        with ZipFile(staged, "w") as ipa:
            for file in sorted(app.rglob("*")):
                if not file.is_file() or file.name == ".DS_Store" or file.name.startswith("._"):
                    continue
                entry = ZipInfo.from_file(file, Path("Payload") / file.relative_to(app.parent))
                # A restrictive build umask must not prevent the re-signed app from launching.
                entry.external_attr = (0o100755 if file.stat().st_mode & 0o111 else 0o100644) << 16
                data = (slim if file == catalog else file).read_bytes()
                ipa.writestr(entry, data, compress_type=ZIP_DEFLATED, compresslevel=9)
        staged.replace(output)
    print(f"{output.name}  {output.stat().st_size / 1_000_000:.2f} MB")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("app", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if args.app.suffix != ".app" or args.output.suffix != ".ipa":
        parser.error("Expected a .app input and .ipa output")
    package(args.app, args.output)

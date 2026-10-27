import argparse
import io
from pathlib import Path
import zipfile


root = Path(__file__).resolve().parent.parent
source = root / "public/examples/java-lld"
destination = root / "public/examples/java-lld.zip"
parser = argparse.ArgumentParser(description="Package reproducible, source-only Java LLD examples.")
parser.add_argument("--check", action="store_true", help="Fail if the downloadable archive is stale.")
args = parser.parse_args()
files = [source / "README.md", source / "pom.xml"]
files += sorted((source / "src").rglob("*.java"))
if not any(path.suffix == ".java" for path in files):
    raise SystemExit("No Java examples to package.")
buffer = io.BytesIO()
with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_DEFLATED) as archive:
    for path in sorted(files):
        if path.is_symlink():
            raise SystemExit(f"Refusing symlink in example archive: {path}")
        entry = zipfile.ZipInfo(f"java-lld/{path.relative_to(source).as_posix()}")
        entry.compress_type = zipfile.ZIP_DEFLATED
        entry.create_system = 3
        entry.external_attr = 0o100644 << 16
        archive.writestr(entry, path.read_bytes())
contents = buffer.getvalue()
if args.check:
    if not destination.exists():
        raise SystemExit("Java examples download is stale; run bun run package:java-lld.")
    with zipfile.ZipFile(destination) as actual, zipfile.ZipFile(io.BytesIO(contents)) as expected:
        if actual.namelist() != expected.namelist() or any(
            actual.read(name) != expected.read(name) for name in expected.namelist()
        ):
            raise SystemExit("Java examples download is stale; run bun run package:java-lld.")
    print(f"Java archive matches {len(files)} source files.")
else:
    destination.write_bytes(contents)
    print(f"Packaged {len(files)} source files ({len(contents)} bytes).")

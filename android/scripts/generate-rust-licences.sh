#!/usr/bin/env bash
#
# Regenerates the Rust core's attribution list from the real Cargo graph.
#
#   android/scripts/generate-rust-licences.sh
#
# Writes android/app/src/main/res/raw/rust_licences.txt, which is CHECKED IN. It is checked in
# because the Android build has no Rust-toolchain contract beyond cargo-ndk: wiring `cargo about`
# into Gradle would make the licences page depend on a tool that may not be there, and a licences
# page that silently empties is worse than one that is a commit behind. Run this whenever
# Cargo.lock changes; LicencesScreen shows exactly what it writes.
#
# The configuration is about.toml and about.hbs at the repository root. The Android dependencies
# are a separate list, generated into the build by the oss-licences Gradle plugin.
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
repo=$(cd "$here/../.." && pwd)
out="$repo/android/app/src/main/res/raw/rust_licences.txt"

if ! command -v cargo-about > /dev/null 2>&1; then
    echo "cargo-about is not installed. Install it with:" >&2
    echo "    cargo install cargo-about --locked --features cli" >&2
    echo "(the 'cli' feature is required; without it cargo install reports success and" >&2
    echo " installs no binary)" >&2
    exit 1
fi

cd "$repo"
mkdir -p "$(dirname "$out")"
cargo about generate about.hbs -o "$out"

# The format is sentinel-delimited, so a licence text containing a sentinel would split one record
# into two and attribute a crate to the wrong licence. LicenceListTest covers the parser; this
# covers the generated file, which is the thing that actually ships.
for sentinel in '===4PDFS-LICENCE===' '===4PDFS-USED-BY==='; do
    bodies=$(awk -v s="$sentinel" '
        /^===4PDFS-LICENCE=== / { inbody = 0; next }
        /^===4PDFS-USED-BY=== / { inbody = 1; next }
        inbody && index($0, s) { print }
    ' "$out")
    if [ -n "$bodies" ]; then
        echo "A licence body contains the sentinel $sentinel; the format cannot carry it:" >&2
        echo "$bodies" >&2
        exit 1
    fi
done

records=$(grep -c '^===4PDFS-LICENCE=== ' "$out")
# Deduplicated: a crate appears under more than one record when its versions are licensed
# differently, or when a crate offers several licences and more than one text is reproduced.
crates=$(grep '^===4PDFS-USED-BY=== ' "$out" | sed 's/^===4PDFS-USED-BY=== //' | tr ',' '\n' \
    | sed 's/^ *//; s/ *$//' | grep . | sort -u | wc -l)
echo "Wrote $out: $records licence records, $crates distinct crates."

#!/usr/bin/env bash
# Builds the signed 4PDFs App Bundle for Google Play. Run it yourself in a terminal: it asks for
# the keystore password and keeps it in this shell's memory only (never in a file, never on the
# command line, never shown). Do not hand it to an automated agent.
#
#   android/scripts/build-release.sh path/to/keystore.p12
#
# The keystore lives outside the repository and its path is always given, never assumed. This
# script only builds the PUBLISHED app: it stops unless the keystore holds the certificate
# pinned below. To release a fork under your own key, change EXPECTED here and
# expectedReleaseCertificateSha256 in app/build.gradle.kts to your certificate's digest.
#
# Steps: unlock the keystore, read its alias, check the certificate is the one pinned in
# app/build.gradle.kts and lasts past 22 October 2033 (Play's rule for an uploaded app signing
# key), build bundleRelease (which also checks the release APK's certificate), then check the
# bundle's own signature.
set -euo pipefail

KEYSTORE="${1:?usage: build-release.sh path/to/keystore.p12}"
EXPECTED="52bf661f8b14e2fbf716bb6a432645ca88ce8e2b8ad46360fbacb689c8ed49cc"
ANDROID_DIR="$(cd "$(dirname "$0")/.." && pwd)"
export PATH="$HOME/.cargo/bin:$PATH"   # rustup's Rust before the system's

[ -f "$KEYSTORE" ] || { echo "No keystore at $KEYSTORE"; exit 1; }

read -r -s -p "Keystore password: " FOURPDFS_RELEASE_STORE_PASSWORD; echo
export FOURPDFS_RELEASE_STORE_PASSWORD
listing="$(keytool -list -v -keystore "$KEYSTORE" -storetype PKCS12 -storepass:env FOURPDFS_RELEASE_STORE_PASSWORD 2>&1)" \
  || { echo "The keystore did not open. Wrong password?"; exit 1; }

alias="$(printf '%s\n' "$listing" | sed -n 's/^Alias name: //p' | head -1)"
sha="$(printf '%s\n' "$listing" | sed -n 's/^[[:space:]]*SHA256: //p' | head -1 | tr -d ':' | tr 'A-F' 'a-f')"
until="$(printf '%s\n' "$listing" | sed -n 's/^Valid from: .* until: //p' | head -1)"
echo "Alias: $alias"
echo "Certificate valid until: $until"
[ "$sha" = "$EXPECTED" ] || { echo "Certificate $sha is not the pinned 4PDFs certificate. Stopping."; exit 1; }
echo "Certificate matches the pinned 4PDFs certificate."
if [ "$(date -d "$until" +%s)" -le "$(date -d 2033-10-22 +%s)" ]; then
  echo "The certificate ends before 22 October 2033; Play will refuse it as an app signing key."; exit 1
fi

read -r -s -p "Key password (Enter if the same as the keystore's): " key_password; echo
export FOURPDFS_RELEASE_KEY_PASSWORD="${key_password:-$FOURPDFS_RELEASE_STORE_PASSWORD}"
unset key_password
export FOURPDFS_RELEASE_STORE_FILE="$KEYSTORE" FOURPDFS_RELEASE_KEY_ALIAS="$alias"

cd "$ANDROID_DIR"
./gradlew --no-daemon :app:bundleRelease

AAB="$ANDROID_DIR/app/build/outputs/bundle/release/app-release.aab"
bundle_sha="$(keytool -printcert -jarfile "$AAB" | sed -n 's/^[[:space:]]*SHA256: //p' | head -1 | tr -d ':' | tr 'A-F' 'a-f')"
[ "$bundle_sha" = "$EXPECTED" ] || { echo "The bundle is signed with $bundle_sha, not the 4PDFs certificate. Do not upload it."; exit 1; }
unset FOURPDFS_RELEASE_STORE_PASSWORD FOURPDFS_RELEASE_KEY_PASSWORD
echo
echo "Done: $AAB"
echo "Signed with the 4PDFs certificate. Size: $(du -h "$AAB" | cut -f1)"

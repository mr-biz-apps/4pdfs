# 4PDFs

An offline document scanner for Android that writes **searchable PDFs**: the scanned page as
you see it, with an invisible, correctly positioned text layer underneath, so a PDF reader can
find and copy the words.

[<img src="https://play.google.com/intl/en_gb/badges/static/images/badges/en_badge_web_generic.png"
      alt="Get it on Google Play" height="80">](https://play.google.com/store/apps/details?id=uk.mr_biz.fourpdfs)

<p>
  <img src="play/screenshots/phone-1-scan.png" width="31%"
       alt="The Scan page: the Scan button and the output settings beneath it">
  <img src="play/screenshots/phone-2-scanner.png" width="31%"
       alt="The document scanner capturing a page">
  <img src="play/screenshots/phone-4-library.png" width="31%"
       alt="The Library: a scan card with its counts, its file name and Export PDF">
</p>

- **Android only** (Android 12 and later), made for phones, tablets and Samsung DeX windows.
- **Offline. The app has no internet permission at all** — in fact it declares no permission
  of its own. Scanning, text recognition and PDF writing all happen on the device, and the
  build fails if a network or storage permission ever appears in the merged manifest.
- **Built on [pdfcraft](https://github.com/storytold/pdfcraft)**, the pure-Rust PDF engine by the
  [ArtCraft](https://getartcraft.com/) team (MIT OR Apache-2.0). 4PDFs uses its `pdfcraft-cos`
  and `pdfcraft-create` crates to write every file. Thank you to its authors.
- **Free on Google Play** (application id `uk.mr_biz.fourpdfs`). No purchase, no subscription,
  no advertising and no in-app products. You do not have to build it to use it. Manual:
  <https://mr-biz.uk/4pdfs/manual/>.
  Privacy policy: <https://mr-biz.uk/4pdfs/privacy/>.

## Not buildable from free software alone

Page capture and text recognition use **Google ML Kit** (the Play services document scanner
and the bundled text-recognition model). ML Kit is a **proprietary Google SDK**, used under the
[ML Kit Terms of Service](https://developers.google.com/ml-kit/terms), and the document scanner
needs a device with Google Play services. So although this repository's own code is open
source, the app cannot be built or run from free software alone, and as it stands it does not
meet F-Droid's inclusion rules. The PDF engine in `crates/scan-pdf` has no such dependency: it
is plain Rust and builds and tests on any host.

## Licence

Dual **MIT OR Apache-2.0**, at your option — see [LICENSE](LICENSE), with the full texts in
[LICENSE-MIT](LICENSE-MIT) and [LICENSE-APACHE](LICENSE-APACHE). The app's name, launcher icon
and store graphics are not part of that grant. Third-party licences are in
`android/app/src/main/res/raw/rust_licences.txt` (Rust) and on the app's *Open-source
licences* page (Android).

## Layout

- `crates/scan-pdf`: pure Rust, host-testable. Parses the OCR payload and writes the searchable
  PDF (JPEG passthrough or a re-encoded image, plus an invisible Type0 text layer over a
  glyphless font).
- `crates/scan-jni`: the Android `cdylib` (`libfourpdfs.so`): three native methods on
  `uk.mr_biz.fourpdfs.ScanPdf` (`version`, `describe`, `buildPdf`) over scan-pdf, with no
  state of their own.
- `android/`: the Gradle project. Kotlin and Jetpack Compose own the UI, settings, the scan
  library and storage; the Rust engine is called from a worker thread.
- `samples/sample-searchable.pdf`: generated from the test fixture; open it and search for
  "Ångström" or copy a line of text.
- `play/`: the privacy policy and permissions note, the source of the manual and privacy web
  pages (`play/site/`), and the store graphics and screenshots.
- `SPEC.md`: the original brief the project started from. It is kept because the code cites
  its section 2.3 for the OCR payload format; **it is not current elsewhere** — the UI it
  describes (egui in a GameActivity) was replaced by Compose, and signing works as described
  below, not as its section 6 says.

Comments mention "the family": 4PDFs is one of a set of sibling "4" apps by the same developer
(4Zones, 4Dictate and others) that share a look and some conventions. `FAMILY-LOOK.md`, cited
by rule number in places, is that shared style guide; it is not part of this repository. None
of the sibling apps is needed to build or use 4PDFs.

## Rust core

Build and test on any Linux host; no Android tooling is needed (Rust 1.95 or later):

```sh
sudo apt-get install poppler-utils qpdf   # round-trip tests shell out to pdftotext and qpdf
cargo fmt --check
cargo clippy -p scan-pdf --all-targets -- -D warnings
SCAN_PDF_REQUIRE_TOOLS=1 cargo test -p scan-pdf
cargo run -p scan-pdf --example sample -- samples/sample-searchable.pdf
```

Without `SCAN_PDF_REQUIRE_TOOLS` the round-trip tests skip when the tools are missing. The
fixture page and its OCR payload are regenerated with
`python3 -I crates/scan-pdf/tests/fixtures/make_fixture.py` (Pillow required; commit the output).
All fixtures are synthetic; no real document is in this repository.

## How the text layer works

- Page size is `pixels * 72 / dpi`, default 300 dpi; with the output settings at their
  originals the JPEG is drawn to fill the page with `/DCTDecode`, never re-encoded.
- Each OCR word is shown in text render mode 3 (invisible) with a Type0 font, Identity-H
  encoding, over a tiny generated TrueType program with a single empty glyph. Every CID is a
  UTF-16 code unit; a ToUnicode CMap maps it back, so any Unicode text is searchable and
  copyable without embedding a real font.
- Font size is the box height, `Tz` horizontal scaling makes the word span its box, and a space
  glyph is drawn between words on the same line so extraction separates them.
- Files are written to a `.tmp` file beside the target and renamed into place; if the rename
  fails, the target is written directly. There is no explicit fsync.

## Android build

You need:

- **JDK 17.** Make sure `JAVA_HOME` points at it; a newer default JDK on the machine is not
  what this build is tested with.
- The Android SDK with platform 37.2, build-tools 37.0.0 and NDK 30.0.16248370
  (`sdkmanager "platforms;android-37.2" "build-tools;37.0.0" "ndk;30.0.16248370"`). Point
  `ANDROID_HOME` at the SDK, or write `sdk.dir` in `android/local.properties` (git-ignored).
- Rust from **rustup**, 1.95 or later, with
  `rustup target add aarch64-linux-android x86_64-linux-android`, and
  `cargo install cargo-ndk --version 4.1.2 --locked`.
- **`~/.cargo/bin` first on `PATH`.** `cargo ndk` re-resolves `cargo` and `rustc` from `PATH`
  for its inner build, so if a distribution's older Rust (for example `/usr/bin/rustc`) comes
  first, the build fails with "rustc … is not supported by the following packages". Run
  `export PATH="$HOME/.cargo/bin:$PATH"` before Gradle.
- Network access on the first build: Cargo fetches pdfcraft from GitHub at a pinned commit (it
  is not on crates.io), and Gradle fetches the Android and ML Kit libraries from Google's Maven.

```sh
export PATH="$HOME/.cargo/bin:$PATH"
cd android
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
```

Gradle builds the Rust library itself (`cargoNdkDebug` / `cargoNdkRelease`) with cargo-ndk for
`arm64-v8a` and `x86_64` and packages it as jniLibs. Pass `-Pscanner.abis=arm64-v8a` to build
a single ABI for faster device installs.

### Release builds and signing

A debug build needs no key. A **release** build (`./gradlew bundleRelease`) needs four signing
inputs, from `android/keystore/release-signing.properties` (git-ignored, with `keystore/`,
`*.p12`, `*.jks` and `*.keystore`; keys `storeFile`, `storePassword`, `keyAlias`,
`keyPassword`) or from the `FOURPDFS_RELEASE_STORE_FILE`, `_STORE_PASSWORD`, `_KEY_ALIAS` and
`_KEY_PASSWORD` environment variables. With any input missing it stops with a sentence saying
which, before anything is compiled, and never falls back to another key.

No signing key is, or ever was, in this repository. The release build also checks the APK's
certificate against the digest of the published app's certificate
(`expectedReleaseCertificateSha256` in `android/app/build.gradle.kts`,
`verifyReleaseCertificate`). **If you fork and release under your own key, change that value
to your certificate's SHA-256, or to `null`**, and choose your own `applicationId`.

CI (`.github/workflows/build.yml`) runs the Rust checks and tests, proves an unsigned release
build stops as it should, and then builds a signed bundle only when the `FOURPDFS_RELEASE_*`
secrets exist; otherwise it builds a debug APK.

## Using the app

The app opens on two pages, **Scan** and **Library**, under the app name and the gear.
*Scan* has the **Scan** button at the top, with the output choices beneath it: the ML Kit
document scanner (camera or gallery import) captures the pages, the bundled text recogniser
reads them (unless **OCR document** is off: then it does not run and the PDF has no text
layer), and the Rust engine builds a searchable PDF. *Library* lists the scans.
Each scan is a card in the library with its page and word counts, size, the settings it was
built with and the first words of its text. Edit the file name and press Done, or tap
**Export PDF**, to save it through the system file picker, anywhere the picker reaches
(internal storage, a card, a USB drive, a cloud provider's folder). Scans stay until
**Discard**, so you can scan handheld and export later from DeX; the list and the status
line survive the move between displays.

The output choices on the Scan page: page size (A4, A5, A3, Letter, passport, card, receipt,
or as captured; sheets turn with the capture, and a passport, card or receipt sits at true
size on an A4 sheet unless "Place small documents on A4" is off, when it gets a page of its
own size; a scan can pick its own page on its card, and a kept scan rebuilds at export),
split double pages (a landscape capture with a text-free gutter becomes two pages), image
mode (greyscale, black & white or colour) and JPEG quality, output resolution (original down
to 75 dpi), and what to do with the original captures. OCR always reads the full capture;
the output settings only decide what goes into the PDF. While a scan has its originals, an
export rebuilds the PDF whenever the output settings changed since the scan. "Originals"
chooses how long they stay: **Don't keep**, **Until exported** (the default: removed after
the first successful export) or **Keep** (until **Remove originals** on the card). **OCR
document** is decided when a scan is made; an export rebuild keeps whatever text the scan
was read with.

**Settings** (the gear) is a tab row of cards. *Storage*: where the library lives (internal
storage, the app's private folder on a mounted card or drive, or a folder you choose;
changing it moves every scan, copying, reading back and comparing before the old copy goes)
and a raw-capture folder that receives every scan's pages and OCR JSON as they came from the
scanner, for other tools; **Save originals…** on a card does the same for one scan. *Look*:
follow the wallpaper's colours (the default) or use the app's own. *About*: the build, the
open-source licences, and links to the manual and privacy policy.

### Shortcuts and addresses

4PDFs binds no keys of its own. Its five verbs — Scan, Open 4PDFs, Export latest, Library and
Settings — are offered as launcher shortcuts (long-press the icon) and through
`ACTION_CREATE_SHORTCUT`, so a launcher, a gesture app or a key-binding app such as the
sibling 4Zones can pin or bind any of them. Escape leaves Settings. Right-click (or
long-press) a scan card for its actions, and the background for Scan and Settings.

Each verb is also an address — `fourpdfs://open`, `…//scan`, `…//export-latest`,
`…//library`, `…//settings`. The rule for these: an address that makes the app act must never
be reachable from a web page, so the intent filter carries no `BROWSABLE` category, and
`checkNoBrowsableTrigger` fails any build whose merged manifest gains it.

To rebuild a scan's raw captures on the host with any options, as the app would:

```sh
cargo run -p scan-jni --example raw2pdf -- <folder-with-page-N.jpg-and-ocr.json> out.pdf '{"page_size":"A3"}'
```

## Testing on a device

- `adb logcat -s fourpdfs MainActivity DocumentScanner` shows the engine and the activity.
- Scanning uses the ML Kit Document Scanner (camera or gallery import) followed by bundled
  text recognition. To exercise the pipeline without a camera or Play services, launch a debug
  build with a dummy page rendered in Kotlin:
  `adb shell am start -n uk.mr_biz.fourpdfs/.MainActivity --ez dummy_scan true`

## Contact

Support and security reports: support@mr-biz.uk.

Google Play and the Google Play logo are trademarks of Google LLC.

# Offline Document Scanner for Samsung DeX: Project Specification

Version 2. Hand this file to the coding agent and commit it to the repository root.

## 0. Instructions for the coding agent

- Act as an expert Android, Kotlin and Rust developer.
- Do not invent crate, plugin or library APIs. Before using any dependency, check its current published version and real API. If something in this spec turns out to be wrong or unavailable, stop that part, say so, and propose the alternative named here.
- Pin every dependency to an exact version once verified.
- Work in the phases in section 8. Finish and test one phase before starting the next.
- The Rust core must build and pass its tests on a Linux host with no Android tooling installed.

## 1. Product summary

A privacy-first Android document scanner designed for full-screen and windowed use on Samsung DeX and large tablets. It produces searchable PDFs: the scanned page image with an invisible, correctly positioned text layer.

Privacy position (use this wording, not "fully offline"):
- All image processing, OCR and PDF generation happen on the device.
- The app does not declare the INTERNET permission.
- Document scanning relies on Google Play services (ML Kit Document Scanner), so the app requires a device with Google Play services. The scanner module is downloaded by Play services on first use.
- Text recognition uses the bundled ML Kit model, so OCR works without any download.
- Before release, verify ML Kit's own data disclosures for the Play Data safety form.

## 2. Architecture decisions (fixed)

### 2.1 Activity ownership

- Kotlin `MainActivity` extends `GameActivity` (androidx.games:games-activity).
- The egui UI runs in Rust via `eframe` / `winit` using the `android-activity` crate with its `game-activity` feature. Verify the exact feature flags against current eframe and winit releases.
- Kotlin owns everything that needs Android APIs: launching the scanner, receiving activity results, running OCR, and Storage Access Framework export.
- Rust owns the UI, application state and PDF generation.

### 2.2 The contract between Kotlin and Rust

Rust to Kotlin (Rust calls a Kotlin method via the `jni` crate, using the activity pointer from `AndroidApp`):
- `requestScan()`: Kotlin launches the ML Kit Document Scanner.
- `requestExport(tempPath: String, suggestedName: String)`: Kotlin opens `ACTION_CREATE_DOCUMENT` and copies the file to the chosen location.

Kotlin to Rust (Kotlin calls `external` native functions):
- `nativeSubmitScan(pages: Array<ByteArray>, ocrJson: String)`: one JPEG per page plus one JSON document describing OCR results for all pages.
- `nativeScanCancelled()`
- `nativeExportResult(success: Boolean, message: String)`

Rust receives these on the JNI thread and pushes them into a channel. The egui update loop drains the channel each frame. No egui state is touched from the JNI thread.

### 2.3 OCR payload format (versioned JSON)

```json
{
  "version": 1,
  "pages": [
    {
      "index": 0,
      "image_width_px": 2480,
      "image_height_px": 3508,
      "words": [
        { "text": "Invoice", "left": 120, "top": 340, "right": 410, "bottom": 392 }
      ]
    }
  ]
}
```

- Coordinates are image pixels, origin top left, matching ML Kit `Text.Element` bounding boxes.
- Use word level (`Element`) boxes, not blocks or lines.
- Parse with `serde` in Rust. Reject unknown versions with a clear error.

## 3. Repository layout

```
/
├── SPEC.md
├── README.md
├── .github/workflows/build.yml
├── Cargo.toml                  # workspace
├── crates/
│   ├── scan-pdf/               # pure Rust: payload parsing + PDF generation, host-testable
│   │   ├── src/
│   │   └── tests/              # golden PDFs, text-layer round-trip tests
│   └── scan-app/               # cdylib: egui UI + JNI bridge, depends on scan-pdf
│       └── src/lib.rs
├── android/
│   ├── settings.gradle.kts
│   ├── build.gradle.kts
│   ├── gradle/libs.versions.toml
│   └── app/
│       ├── build.gradle.kts
│       └── src/main/
│           ├── AndroidManifest.xml
│           └── kotlin/.../MainActivity.kt
└── .gitignore                  # must exclude *.jks, *.keystore, local.properties, target/
```

Package name placeholder: `uk.mrbiz.scanner` (to be confirmed).

## 4. PDF engine (`scan-pdf` crate)

### 4.1 Library choice

- First choice: headless crates from `storytold/pdfcraft` (`pdfcraft-cos`, `pdfcraft-engine`). The project is new and in early alpha.
- Phase 1 must start with a spike that confirms: the crates exist as separately usable crates, their licence, that they can write a PDF with an embedded JPEG and custom content stream operators, and that they compile for `aarch64-linux-android`. Pin a specific git commit, never a branch.
- If any check fails, use `lopdf` instead. Hide the backend behind an internal module so it can be swapped.
- `pdfcraft-render` is not needed.

### 4.2 Page geometry

- Page size derives from the image: `points = pixels * 72 / dpi`, default `dpi = 300`.
- Draw the JPEG to fill the page using DCTDecode passthrough (do not re-encode).

### 4.3 Invisible text layer

- Text render mode 3 (`3 Tr`, invisible).
- Font: a minimal embedded Type0 font with Identity-H encoding, uniform glyph widths and a ToUnicode CMap, in the style of Tesseract's GlyphLessFont. This makes any Unicode text searchable and copyable without embedding a real font.
- Coordinate transform per word: `x_pt = left * 72 / dpi`, `y_pt = page_height_pt - bottom * 72 / dpi`.
- Font size = box height in points.
- Horizontal scaling (`Tz`) so the rendered word width equals the box width.
- Insert a space between words on the same line so text extraction produces separated words.

### 4.4 Saving

- Write to a temp file in the app cache directory, flush and fsync, then rename into place (atomic).
- Export to user-visible storage only through Kotlin's SAF flow (section 2.2).

### 4.5 Tests (host, no Android)

- Unit tests for the coordinate transform and JSON parsing.
- Round-trip test: generate a PDF from a fixture image and payload, run `pdftotext -bbox` (poppler-utils) in CI, and assert each word is found within a tolerance of its expected box.
- The generated PDF must pass `qpdf --check`.

## 5. Android side

- `minSdk` 26. `targetSdk` and `compileSdk` set to the level Google Play currently requires.
- Dependencies (verify latest stable versions): ML Kit Document Scanner (`play-services-mlkit-document-scanner`), bundled ML Kit Text Recognition (`com.google.mlkit:text-recognition`, not the Play services variant), `androidx.games:games-activity`.
- Scanner options: JPEG result format, page limit configurable, gallery import allowed.
- OCR runs off the main thread. Convert results to the section 2.3 JSON.
- ABIs: `arm64-v8a` (DeX devices) and `x86_64` (emulator). Others optional.
- Manifest: no INTERNET permission. Declare large-screen and resizable support for DeX.

## 6. Build and signing

- Android Gradle Plugin with `org.mozilla.rust-android-gradle.rust-android` (latest is 0.9.6, released January 2025). Verify it works with the current AGP early. Fallback: `cargo-ndk` driven by a small Gradle task that copies the `.so` files into `jniLibs`.
- `scan-app` crate type: `cdylib`. Library name must match `System.loadLibrary` / `android.app.lib_name`.
- Release output: Android App Bundle (`bundleRelease`).
- Signing: Play App Signing with an upload key. Gradle reads these environment variables:
  - `UPLOAD_KEYSTORE_PATH`
  - `UPLOAD_KEYSTORE_PASSWORD`
  - `UPLOAD_KEY_ALIAS`
  - `UPLOAD_KEY_PASSWORD`
- If the variables are missing, release signing is skipped with a clear warning (debug builds still work). Never commit a keystore or passwords.

## 7. CI (`.github/workflows/build.yml`)

Job 1, `rust-core` (ubuntu-latest):
- `cargo fmt --check`, `cargo clippy -D warnings`, `cargo test -p scan-pdf`.
- Install poppler-utils and qpdf for the round-trip tests.

Job 2, `android` (ubuntu-latest, needs `rust-core`):
- Java 17, Android SDK and NDK (pinned NDK version), rustup targets `aarch64-linux-android` and `x86_64-linux-android`.
- Cache Gradle and Cargo.
- If the `UPLOAD_KEYSTORE_BASE64` secret exists, decode it to a file. Otherwise generate a throwaway keystore with `keytool` so the signed bundle step is still exercised.
- `./gradlew bundleRelease`, upload the `.aab` as a workflow artifact.

## 8. Phases

1. **PDF core (cloud session).** pdfcraft spike and decision. `scan-pdf` crate with text layer, tests and fixture. Deliver a sample searchable PDF.
2. **Android skeleton and CI (cloud session).** Gradle project, GameActivity, empty egui window, signing config, full workflow producing an `.aab`.
3. **JNI bridge (cloud, then local check).** Dummy round trip: egui button calls `requestScan()`, Kotlin replies with a dummy `nativeSubmitScan` payload, Rust displays it.
4. **Scanner and OCR integration (local, real device).** ML Kit scanner, bundled OCR, PDF generation from real scans, SAF export.
5. **DeX polish (local, real device).** Window resizing, mouse and right-click, keyboard shortcuts, IME for file names, scaling on WQXGA+ displays.

## 9. Phase 1 and 2 deliverables

- Directory tree as in section 3.
- Workspace and crate `Cargo.toml` files (`scan-app` as `cdylib`).
- `android/` Gradle files with the Rust plugin, ML Kit dependencies and signing config.
- `MainActivity.kt` and `lib.rs` demonstrating the dummy JNI round trip.
- `build.yml` as in section 7.
- A short report listing every dependency version chosen and any part of this spec that had to change.

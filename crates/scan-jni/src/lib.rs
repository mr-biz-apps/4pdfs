//! The JNI facade the Kotlin app calls: a handful of pure functions over `scan-pdf`.
//!
//! The app (Kotlin, Compose) owns the UI, settings, the scan library and storage. This crate
//! owns nothing: every call takes the captures and the OCR JSON and returns bytes or JSON.
//!
//! - [`describe`]: what a scan would become under some options (page count, words, preview),
//!   without decoding any image.
//! - [`build`]: the searchable PDF.
//!
//! The Android entry points live in [`android`] and map onto `uk.mr_biz.fourpdfs.ScanPdf`.

#![deny(clippy::unwrap_used, clippy::expect_used, clippy::panic)]

use serde::{Deserialize, Serialize};

pub const VERSION: &str = concat!("scan-pdf ", env!("CARGO_PKG_VERSION"));

/// How pages become PDF page sizes. Sheets turn with the capture; small documents are
/// pages of their own size, or at true size on an A4 sheet when `place_on_a4` is set.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum PageSize {
    A3,
    A4,
    A5,
    Letter,
    /// ID-3, a passport page.
    Passport,
    /// ID-1, a bank or identity card.
    Card,
    /// 80 mm wide, as long as the capture.
    Receipt,
    /// The spec's default: 300 dpi, so the page size follows the pixel count.
    Dpi300,
}

impl PageSize {
    /// A passport, a card or a receipt: a small document with a size of its own, not a sheet.
    /// The app's Kotlin `PageSize` carries the same flag under the same name
    /// (`PageSize(val small: Boolean)` in `data/Settings.kt`); the two lists must stay
    /// identical.
    pub fn small(self) -> bool {
        matches!(
            self,
            PageSize::Passport | PageSize::Card | PageSize::Receipt
        )
    }

    fn policy(self, place_on_a4: bool) -> scan_pdf::PagePolicy {
        use scan_pdf::pages;
        use scan_pdf::{ImageFit, PagePolicy};
        match self {
            PageSize::A3 => PagePolicy::Fixed(pages::sheet(pages::A3)),
            PageSize::A4 => PagePolicy::Fixed(pages::sheet(pages::A4)),
            PageSize::A5 => PagePolicy::Fixed(pages::sheet(pages::A5)),
            PageSize::Letter => PagePolicy::Fixed(pages::sheet(pages::LETTER)),
            // Small documents go by their width, so an open passport (portrait) and a single
            // passport page (landscape) both come out 125 mm across; a card 85.6 mm; a
            // receipt 80 mm. On their own page the height follows the capture.
            PageSize::Passport if place_on_a4 => {
                PagePolicy::Fixed(pages::on_a4(ImageFit::Width(pages::PASSPORT.0)))
            }
            PageSize::Passport => PagePolicy::FixedWidth(pages::PASSPORT.0),
            PageSize::Card if place_on_a4 => {
                PagePolicy::Fixed(pages::on_a4(ImageFit::Width(pages::CARD.0)))
            }
            PageSize::Card => PagePolicy::FixedWidth(pages::CARD.0),
            PageSize::Receipt if place_on_a4 => {
                PagePolicy::Fixed(pages::on_a4(ImageFit::Width(pages::RECEIPT_WIDTH)))
            }
            PageSize::Receipt => PagePolicy::FixedWidth(pages::RECEIPT_WIDTH),
            PageSize::Dpi300 => PagePolicy::Dpi(300.0),
        }
    }
}

/// How page images are stored.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ImageMode {
    Color,
    Gray,
    BlackWhite,
}

/// Output options, as the app's settings serialise them.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct BuildOptions {
    pub page_size: PageSize,
    pub image_mode: ImageMode,
    /// JPEG quality 1–100 for colour and greyscale pages.
    pub jpeg_quality: u8,
    /// Resolution cap in dots per inch of the chosen paper size; `None` keeps the capture's
    /// pixels. OCR always ran on the full capture.
    pub max_dpi: Option<f64>,
    /// Cut landscape captures with a text-free gutter (an open book) into two pages. This is
    /// the switch as the user set it; whether captures are in fact cut is
    /// [`BuildOptions::splits_spreads`], which is what the rest of this file asks.
    pub split_spreads: bool,
    /// Put a passport, card or receipt at true size on an A4 sheet, like a photocopy.
    pub place_on_a4: bool,
    /// Document title for the PDF's Info dictionary.
    pub title: Option<String>,
    /// Creation date in PDF form (`D:YYYYMMDDHHmmSSZ`).
    pub created: Option<String>,
}

impl Default for BuildOptions {
    fn default() -> Self {
        Self {
            page_size: PageSize::A4,
            image_mode: ImageMode::Gray,
            jpeg_quality: 60,
            max_dpi: Some(200.0),
            split_spreads: false,
            place_on_a4: true,
            title: None,
            created: None,
        }
    }
}

impl BuildOptions {
    pub fn parse(json: &str) -> Result<Self, String> {
        serde_json::from_str(json).map_err(|e| format!("options: {e}"))
    }

    /// Whether spreads are cut in two: the switch is on **and** the page is a sheet.
    ///
    /// A passport, a card or a receipt is never a spread, whatever its capture looks like.
    /// The detector asks only whether a landscape capture has a text-free band down its
    /// middle, which a card always has, and it cuts a landscape capture with no words at
    /// all in half. Having been told what the document is, the engine does not ask.
    ///
    /// [`describe`] and [`build`] both take the decision from here, so they cannot disagree
    /// about how many pages a PDF has.
    pub fn splits_spreads(&self) -> bool {
        self.split_spreads && !self.page_size.small()
    }

    /// The scan-pdf options for these settings.
    pub fn pdf_options(&self) -> scan_pdf::Options {
        let image = scan_pdf::ImageOptions {
            mode: match self.image_mode {
                ImageMode::Color => scan_pdf::ImageMode::Color,
                ImageMode::Gray => scan_pdf::ImageMode::Gray,
                ImageMode::BlackWhite => scan_pdf::ImageMode::Bilevel,
            },
            // Colour at the capture's own resolution keeps the scanner's JPEG untouched.
            jpeg_quality: match (self.image_mode, self.max_dpi) {
                (ImageMode::Color, None) => None,
                _ => Some(self.jpeg_quality.clamp(1, 100)),
            },
            max_long_side_px: None,
        };
        scan_pdf::Options {
            page: self.page_size.policy(self.place_on_a4),
            max_dpi: self.max_dpi.filter(|d| d.is_finite() && *d > 0.0),
            image,
            title: self.title.clone(),
            created: self.created.clone(),
        }
    }
}

/// What a scan becomes, before any image is decoded.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Description {
    /// Captures from the scanner.
    pub captures: usize,
    /// Pages the PDF will have (more than `captures` when spreads are split).
    pub pdf_pages: usize,
    pub words: usize,
    /// The first words of the text, for the scan list.
    pub preview: String,
}

/// Describe `capture_count` captures with `ocr_json` under `options`.
pub fn describe(
    capture_count: usize,
    ocr_json: &str,
    options: &BuildOptions,
) -> Result<Description, String> {
    let payload = scan_pdf::payload::parse(ocr_json).map_err(|e| e.to_string())?;
    if payload.pages.len() != capture_count {
        return Err(format!(
            "{capture_count} captures but {} OCR pages",
            payload.pages.len()
        ));
    }
    let words = payload.pages.iter().map(|p| p.words.len()).sum();
    let preview: Vec<&str> = payload
        .pages
        .iter()
        .flat_map(|p| p.words.iter().map(|w| w.text.as_str()))
        .take(12)
        .collect();
    let splits = if options.splits_spreads() {
        payload
            .pages
            .iter()
            .filter(|p| scan_pdf::split::gutter(p).is_some())
            .count()
    } else {
        0
    };
    Ok(Description {
        captures: capture_count,
        pdf_pages: capture_count + splits,
        words,
        preview: preview.join(" "),
    })
}

/// A built PDF.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Built {
    pub pdf: Vec<u8>,
    pub pdf_pages: usize,
}

/// Build the searchable PDF for `pages` (the scanner's JPEGs) and `ocr_json` under `options`,
/// splitting spreads first when asked.
pub fn build(pages: &[Vec<u8>], ocr_json: &str, options: &BuildOptions) -> Result<Built, String> {
    let payload = scan_pdf::payload::parse(ocr_json).map_err(|e| e.to_string())?;
    let pdf_options = options.pdf_options();
    if options.splits_spreads() {
        let (jpegs, payload, _) =
            scan_pdf::split::split_spreads(pages, &payload).map_err(|e| e.to_string())?;
        let pdf = scan_pdf::build_searchable_pdf(&jpegs, &payload, &pdf_options)
            .map_err(|e| e.to_string())?;
        return Ok(Built {
            pdf,
            pdf_pages: payload.pages.len(),
        });
    }
    let pdf =
        scan_pdf::build_searchable_pdf(pages, &payload, &pdf_options).map_err(|e| e.to_string())?;
    Ok(Built {
        pdf,
        pdf_pages: payload.pages.len(),
    })
}

#[cfg(target_os = "android")]
mod android {
    //! `uk.mr_biz.fourpdfs.ScanPdf`'s native methods. Errors become `RuntimeException`s with
    //! the message, which the Kotlin side shows.

    use jni::objects::{JByteArray, JClass, JObjectArray, JString};
    use jni::{EnvUnowned, jni_str};

    use super::BuildOptions;

    /// Throw a `RuntimeException` carrying `message` and report it as pending, so the
    /// caller's `resolve` returns the default value without throwing a second exception.
    fn fail<T>(env: &mut jni::Env<'_>, message: &str) -> jni::errors::Result<T> {
        log::warn!("{message}");
        env.throw_new(
            jni_str!("java/lang/RuntimeException"),
            jni::strings::JNIString::from(message),
        )?;
        Err(jni::errors::Error::JavaException)
    }

    fn init_logging() {
        android_logger::init_once(
            android_logger::Config::default()
                .with_max_level(log::LevelFilter::Info)
                .with_tag("fourpdfs"),
        );
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_uk_mr_1biz_fourpdfs_ScanPdf_version<'caller>(
        mut unowned_env: EnvUnowned<'caller>,
        _class: JClass<'caller>,
    ) -> JString<'caller> {
        init_logging();
        unowned_env
            .with_env(|env| JString::from_str(env, super::VERSION))
            .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_uk_mr_1biz_fourpdfs_ScanPdf_describe<'caller>(
        mut unowned_env: EnvUnowned<'caller>,
        _class: JClass<'caller>,
        capture_count: i32,
        ocr_json: JString<'caller>,
        options_json: JString<'caller>,
    ) -> JString<'caller> {
        unowned_env
            .with_env(|env| -> jni::errors::Result<JString<'caller>> {
                let ocr_json = ocr_json.mutf8_chars(env)?.to_str().into_owned();
                let options_json = options_json.mutf8_chars(env)?.to_str().into_owned();
                let count = usize::try_from(capture_count).unwrap_or(0);
                let result = BuildOptions::parse(&options_json)
                    .and_then(|o| super::describe(count, &ocr_json, &o))
                    .and_then(|d| serde_json::to_string(&d).map_err(|e| e.to_string()));
                match result {
                    Ok(json) => JString::from_str(env, &json),
                    Err(message) => fail(env, &message),
                }
            })
            .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_uk_mr_1biz_fourpdfs_ScanPdf_buildPdf<'caller>(
        mut unowned_env: EnvUnowned<'caller>,
        _class: JClass<'caller>,
        pages: JObjectArray<'caller, JByteArray<'caller>>,
        ocr_json: JString<'caller>,
        options_json: JString<'caller>,
    ) -> JByteArray<'caller> {
        unowned_env
            .with_env(|env| -> jni::errors::Result<JByteArray<'caller>> {
                let count = pages.len(env)?;
                let mut jpegs = Vec::with_capacity(count);
                for i in 0..count {
                    let page = pages.get_element(env, i)?;
                    jpegs.push(env.convert_byte_array(&page)?);
                }
                let ocr_json = ocr_json.mutf8_chars(env)?.to_str().into_owned();
                let options_json = options_json.mutf8_chars(env)?.to_str().into_owned();
                let built = BuildOptions::parse(&options_json)
                    .and_then(|o| super::build(&jpegs, &ocr_json, &o));
                match built {
                    Ok(built) => {
                        log::info!(
                            "built {} page(s), {} bytes from {count} capture(s)",
                            built.pdf_pages,
                            built.pdf.len()
                        );
                        env.byte_array_from_slice(&built.pdf)
                    }
                    Err(message) => fail(env, &message),
                }
            })
            .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]
mod tests {
    use super::*;

    fn fixture() -> (Vec<u8>, String) {
        let dir = concat!(env!("CARGO_MANIFEST_DIR"), "/../scan-pdf/tests/fixtures");
        (
            std::fs::read(format!("{dir}/page.jpg")).unwrap(),
            std::fs::read_to_string(format!("{dir}/page.json")).unwrap(),
        )
    }

    #[test]
    fn options_round_trip_and_map() {
        let json = r#"{"page_size":"Letter","image_mode":"BlackWhite","jpeg_quality":200,"max_dpi":150,"split_spreads":true,"created":"D:20261014090000Z"}"#;
        let o = BuildOptions::parse(json).unwrap();
        let p = o.pdf_options();
        assert_eq!(
            p.page,
            scan_pdf::PagePolicy::Fixed(scan_pdf::pages::sheet(scan_pdf::pages::LETTER))
        );
        assert_eq!(p.image.mode, scan_pdf::ImageMode::Bilevel);
        assert_eq!(p.image.jpeg_quality, Some(100));
        assert_eq!(p.max_dpi, Some(150.0));
        assert_eq!(p.created.as_deref(), Some("D:20261014090000Z"));
        assert!(o.split_spreads);
        // Small documents: their own page, or true size on A4.
        let passport = BuildOptions::parse(r#"{"page_size":"Passport"}"#).unwrap();
        assert!(matches!(passport.pdf_options().page, scan_pdf::PagePolicy::Fixed(f) if !f.orient));
        let own = BuildOptions::parse(r#"{"page_size":"Passport","place_on_a4":false}"#).unwrap();
        assert_eq!(
            own.pdf_options().page,
            scan_pdf::PagePolicy::FixedWidth(scan_pdf::pages::PASSPORT.0)
        );
        let receipt =
            BuildOptions::parse(r#"{"page_size":"Receipt","place_on_a4":false}"#).unwrap();
        assert_eq!(
            receipt.pdf_options().page,
            scan_pdf::PagePolicy::FixedWidth(scan_pdf::pages::RECEIPT_WIDTH)
        );
        // Defaults fill in what the JSON leaves out.
        let d = BuildOptions::parse("{}").unwrap();
        assert_eq!(d, BuildOptions::default());
        assert_eq!(d.pdf_options().max_dpi, Some(200.0));
        // Colour at full resolution is the passthrough.
        let c = BuildOptions::parse(r#"{"image_mode":"Color","max_dpi":null}"#).unwrap();
        assert_eq!(c.pdf_options().image, scan_pdf::ImageOptions::default());
        assert!(BuildOptions::parse("{\"page_size\":\"B5\"}").is_err());
    }

    #[test]
    fn describe_and_build_the_fixture() {
        let (jpeg, json) = fixture();
        let o = BuildOptions::default();
        let d = describe(1, &json, &o).unwrap();
        assert_eq!((d.captures, d.pdf_pages, d.words), (1, 1, 13));
        assert!(d.preview.starts_with("Invoice 2026-10-13"));
        assert!(describe(2, &json, &o).is_err());
        let built = build(std::slice::from_ref(&jpeg), &json, &o).unwrap();
        assert_eq!(built.pdf_pages, 1);
        assert!(built.pdf.starts_with(b"%PDF"));
        let bw = build(
            &[jpeg],
            &json,
            &BuildOptions {
                image_mode: ImageMode::BlackWhite,
                split_spreads: true,
                ..BuildOptions::default()
            },
        )
        .unwrap();
        assert!(bw.pdf.len() < built.pdf.len() / 3);
        assert_eq!(bw.pdf_pages, 1);
        assert!(build(&[], "{", &o).is_err());
    }

    /// The payload the app writes with OCR document off (`DocumentScanner.process` and
    /// `DummyScan.render` with `ocr = false`): the capture's size, no words.
    #[test]
    fn a_scan_without_ocr() {
        let (jpeg, json) = fixture();
        let bare = r#"{"version":1,"pages":[{"index":0,"image_width_px":1240,"image_height_px":1754,"words":[]}]}"#;
        let o = BuildOptions::default();
        let d = describe(1, bare, &o).unwrap();
        assert_eq!((d.captures, d.pdf_pages, d.words), (1, 1, 0));
        assert_eq!(d.preview, "");
        let with = build(std::slice::from_ref(&jpeg), &json, &o).unwrap();
        let without = build(std::slice::from_ref(&jpeg), bare, &o).unwrap();
        let (with, without) = (
            String::from_utf8_lossy(&with.pdf).into_owned(),
            String::from_utf8_lossy(&without.pdf).into_owned(),
        );
        // The same page and image placement; only the text layer and its font go.
        let media_box = |pdf: &str| pdf.split("/MediaBox").nth(1).map(|r| r[..40].to_owned());
        assert_eq!(media_box(&with), media_box(&without));
        assert!(with.contains("/Font") && !without.contains("/Font"));
        assert!(without.len() < with.len());

        // With Split double pages on, a landscape capture without words is cut in the
        // middle (`split::gutter`), so OCR off splits every landscape capture.
        let landscape = r#"{"version":1,"pages":[{"index":0,"image_width_px":2000,"image_height_px":1400,"words":[]}]}"#;
        let split = BuildOptions {
            split_spreads: true,
            ..BuildOptions::default()
        };
        assert_eq!(describe(1, landscape, &split).unwrap().pdf_pages, 2);
        assert_eq!(describe(1, landscape, &o).unwrap().pdf_pages, 1);
    }

    // ---- Split double pages, and the documents that are never a spread ----

    /// A plain landscape capture of `w` x `h` pixels, as a JPEG.
    fn capture(w: u32, h: u32) -> Vec<u8> {
        let image = image::RgbImage::from_pixel(w, h, image::Rgb([236, 232, 220]));
        let mut jpeg = Vec::new();
        image::codecs::jpeg::JpegEncoder::new_with_quality(&mut jpeg, 90)
            .encode_image(&image)
            .unwrap();
        jpeg
    }

    /// The OCR payload for one capture: its size and `words` as `(text, left, right)`, each
    /// on a line of its own.
    fn payload(w: u32, h: u32, words: &[(&str, i32, i32)]) -> String {
        let words: Vec<String> = words
            .iter()
            .enumerate()
            .map(|(i, (text, left, right))| {
                let top = 60 + 70 * i as i32;
                format!(
                    r#"{{"text":"{text}","left":{left},"top":{top},"right":{right},"bottom":{}}}"#,
                    top + 40
                )
            })
            .collect();
        format!(
            r#"{{"version":1,"pages":[{{"index":0,"image_width_px":{w},"image_height_px":{h},"words":[{}]}}]}}"#,
            words.join(",")
        )
    }

    fn would_be_cut(json: &str) -> bool {
        let parsed = scan_pdf::payload::parse(json).unwrap();
        scan_pdf::split::gutter(&parsed.pages[0]).is_some()
    }

    fn contains(haystack: &[u8], needle: &[u8]) -> bool {
        haystack.windows(needle.len()).any(|w| w == needle)
    }

    /// Colour at the capture's own resolution, so the capture's bytes go into the PDF as they
    /// are and can be looked for there.
    fn with(page_size: PageSize, place_on_a4: bool, split_spreads: bool) -> BuildOptions {
        BuildOptions {
            page_size,
            place_on_a4,
            split_spreads,
            image_mode: ImageMode::Color,
            max_dpi: None,
            ..BuildOptions::default()
        }
    }

    /// Landscape captures the detector does match, one for each small size: a card (ID-1,
    /// 1.59 to 1), a single passport page (1.42 to 1), and a short receipt (a till slip
    /// shorter than it is wide, 1.33 to 1). Words on either side and none across the middle.
    fn small_documents() -> Vec<(PageSize, u32, u32, String)> {
        let sides = |w: u32| {
            let w = w as i32;
            vec![
                ("NAME", w / 16, w * 3 / 8),
                ("NUMBER", w / 16, w / 3),
                ("VALID", w * 5 / 8, w * 15 / 16),
                ("THRU", w * 2 / 3, w * 15 / 16),
            ]
        };
        [
            (PageSize::Card, 1016, 640),
            (PageSize::Passport, 1250, 880),
            (PageSize::Receipt, 800, 600),
        ]
        .into_iter()
        .map(|(size, w, h)| (size, w, h, payload(w, h, &sides(w))))
        .collect()
    }

    #[test]
    fn a_passport_a_card_and_a_receipt_are_never_split() {
        for (size, w, h, json) in small_documents() {
            assert!(
                would_be_cut(&json),
                "{size:?}: the detector matches this capture"
            );
            let jpeg = capture(w, h);
            for place_on_a4 in [true, false] {
                let on = with(size, place_on_a4, true);
                let off = with(size, place_on_a4, false);
                let what = format!("{size:?}, on A4 {place_on_a4}");

                let described = describe(1, &json, &on).unwrap();
                assert_eq!((described.captures, described.pdf_pages), (1, 1), "{what}");

                let built = build(std::slice::from_ref(&jpeg), &json, &on).unwrap();
                assert_eq!(built.pdf_pages, 1, "{what}");
                // The capture's own bytes, passed through.
                assert!(contains(&built.pdf, &jpeg), "{what}");
                // And the whole PDF is the one the switch being off gives: the same image,
                // the same page, the word boxes where they were.
                let unsplit = build(std::slice::from_ref(&jpeg), &json, &off).unwrap();
                assert!(built.pdf == unsplit.pdf, "{what}");
            }
        }
    }

    /// The case that fired every time: a card the reader found no words on. The detector
    /// cuts a landscape capture without words down the middle.
    #[test]
    fn a_card_with_no_readable_words_is_not_halved() {
        let (w, h) = (1016, 640);
        let json = payload(w, h, &[]);
        assert!(would_be_cut(&json));
        let jpeg = capture(w, h);
        for place_on_a4 in [true, false] {
            let on = with(PageSize::Card, place_on_a4, true);
            assert_eq!(describe(1, &json, &on).unwrap().pdf_pages, 1);
            let built = build(std::slice::from_ref(&jpeg), &json, &on).unwrap();
            assert_eq!(built.pdf_pages, 1);
            assert!(contains(&built.pdf, &jpeg));
        }
    }

    /// The other two, captured on their sides: an open passport (two pages, 176 x 125 mm
    /// turned) and a receipt laid across. Both are landscape captures the detector matches.
    #[test]
    fn an_open_passport_or_a_receipt_on_its_side_is_not_split_either() {
        for (size, w, h) in [
            (PageSize::Passport, 1760, 1250),
            (PageSize::Receipt, 2400, 800),
        ] {
            let json = payload(
                w,
                h,
                &[
                    ("LEFT", 100, w as i32 * 2 / 5),
                    ("RIGHT", w as i32 * 3 / 5, w as i32 - 100),
                ],
            );
            assert!(would_be_cut(&json), "{size:?}");
            let jpeg = capture(w, h);
            let on = with(size, false, true);
            assert_eq!(describe(1, &json, &on).unwrap().pdf_pages, 1, "{size:?}");
            assert_eq!(build(&[jpeg], &json, &on).unwrap().pdf_pages, 1, "{size:?}");
        }
    }

    /// The regression that matters: a sheet is still split, at every size that is a sheet,
    /// and `describe` and `build` say the same number.
    #[test]
    fn a_spread_on_a_sheet_is_still_split() {
        let (w, h) = (2000, 1400);
        let json = payload(w, h, &[("left", 100, 900), ("right", 1100, 1900)]);
        assert!(would_be_cut(&json));
        let jpeg = capture(w, h);
        for size in [
            PageSize::A3,
            PageSize::A4,
            PageSize::A5,
            PageSize::Letter,
            PageSize::Dpi300,
        ] {
            let on = with(size, true, true);
            assert_eq!(describe(1, &json, &on).unwrap().pdf_pages, 2, "{size:?}");
            let built = build(std::slice::from_ref(&jpeg), &json, &on).unwrap();
            assert_eq!(built.pdf_pages, 2, "{size:?}");
            // Cut and re-encoded: the capture itself is no longer in the PDF.
            assert!(!contains(&built.pdf, &jpeg), "{size:?}");

            let off = with(size, true, false);
            assert_eq!(describe(1, &json, &off).unwrap().pdf_pages, 1, "{size:?}");
            assert_eq!(
                build(std::slice::from_ref(&jpeg), &json, &off)
                    .unwrap()
                    .pdf_pages,
                1,
                "{size:?}"
            );
        }
        // With no words at all a sheet is still cut in the middle: the best guess for a book.
        let bare = payload(w, h, &[]);
        assert_eq!(
            describe(1, &bare, &with(PageSize::A4, true, true))
                .unwrap()
                .pdf_pages,
            2
        );
        assert_eq!(
            build(&[jpeg], &bare, &with(PageSize::A4, true, true))
                .unwrap()
                .pdf_pages,
            2
        );
    }

    /// The three the app calls small (`PageSize.small` in `data/Settings.kt`), and only they.
    #[test]
    fn the_small_sizes_are_passport_card_and_receipt() {
        use PageSize::*;
        for size in [Passport, Card, Receipt] {
            assert!(size.small(), "{size:?}");
            assert!(!with(size, true, true).splits_spreads(), "{size:?}");
        }
        for size in [A3, A4, A5, Letter, Dpi300] {
            assert!(!size.small(), "{size:?}");
            assert!(with(size, true, true).splits_spreads(), "{size:?}");
            assert!(!with(size, true, false).splits_spreads(), "{size:?}");
        }
    }
}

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
    /// Cut landscape captures with a text-free gutter (an open book) into two pages.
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
    let splits = if options.split_spreads {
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
    if options.split_spreads {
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
}

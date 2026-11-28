//! `scan-pdf`: turn scanned JPEG pages and OCR word boxes into a searchable PDF.
//!
//! The crate is pure Rust and host-testable. Each page is the JPEG drawn to fill the page
//! (DCTDecode passthrough, never re-encoded) with an invisible text layer (`3 Tr`) positioned
//! from the OCR word boxes, so the PDF is searchable and its text can be copied.
//!
//! Entry points: [`payload::parse`] for the OCR JSON, [`build_searchable_pdf`] for the bytes,
//! and [`save::save_atomic`] to put them on disk.

#![forbid(unsafe_code)]
#![deny(clippy::unwrap_used, clippy::expect_used, clippy::panic)]

mod backend;
mod font;
pub mod geometry;
pub mod imaging;
mod jpeg;
mod layer;
pub mod payload;
pub mod save;
pub mod split;

pub use geometry::{FixedPage, ImageFit, Placement};
pub use imaging::{ImageMode, ImageOptions};
use payload::{OcrPayload, Page, Word};

/// Errors from payload parsing and PDF generation.
#[derive(Debug, thiserror::Error)]
pub enum Error {
    /// The OCR JSON could not be parsed.
    #[error("OCR payload: {0}")]
    Payload(String),
    /// The OCR JSON declares a version this crate does not understand.
    #[error("unsupported OCR payload version {found} (this build supports version {supported})")]
    UnsupportedVersion { found: u32, supported: u32 },
    /// A page description is inconsistent (index, size, or box data).
    #[error("page {index}: {message}")]
    Page { index: usize, message: String },
    /// A page image is missing, malformed, or does not match its OCR description.
    #[error("image {index}: {message}")]
    Image { index: usize, message: String },
    /// The PDF backend refused to build or serialise the document.
    #[error("PDF: {0}")]
    Pdf(String),
    /// File I/O while saving.
    #[error(transparent)]
    Io(#[from] std::io::Error),
}

/// Long side of an A4 page in points.
pub const A4_LONG_SIDE_PT: f64 = 841.89;
/// Long side of a US Letter page in points.
pub const LETTER_LONG_SIDE_PT: f64 = 792.0;

/// Common fixed pages, in points (portrait).
pub mod pages {
    use crate::geometry::{FixedPage, ImageFit};

    pub const A3: (f64, f64) = (841.89, 1190.55);
    pub const A4: (f64, f64) = (595.28, 841.89);
    pub const A5: (f64, f64) = (419.53, 595.28);
    pub const LETTER: (f64, f64) = (612.0, 792.0);
    /// ID-3, a passport page: 125 × 88 mm.
    pub const PASSPORT: (f64, f64) = (354.33, 249.45);
    /// ID-1, a bank or identity card: 85.6 × 53.98 mm.
    pub const CARD: (f64, f64) = (242.65, 153.01);
    /// A till receipt's width: 80 mm.
    pub const RECEIPT_WIDTH: f64 = 226.77;

    /// A sheet that turns with the image and holds it as large as it can.
    pub fn sheet((width, height): (f64, f64)) -> FixedPage {
        FixedPage {
            width,
            height,
            orient: true,
            image: ImageFit::Fit,
        }
    }

    /// A4 that stays portrait, with a small document at true size on it, like a photocopy.
    pub fn on_a4(image: ImageFit) -> FixedPage {
        FixedPage {
            width: A4.0,
            height: A4.1,
            orient: false,
            image,
        }
    }
}

/// How a page's size follows its image.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum PagePolicy {
    /// The page is the image at this resolution (`points = pixels * 72 / dpi`); scanner
    /// output carries no resolution, so this is a guess at the paper size.
    Dpi(f64),
    /// The page follows the image's proportions, its longer side spanning this many points
    /// (for example [`A4_LONG_SIDE_PT`]).
    FitLongSide(f64),
    /// A fixed page with the image centred on it (see [`FixedPage`]).
    Fixed(FixedPage),
    /// A fixed width with the height following the image (a receipt).
    FixedWidth(f64),
}

/// Generation options.
#[derive(Debug, Clone, PartialEq)]
pub struct Options {
    pub page: PagePolicy,
    /// Cap on the resolution the image is stored at, in dots per inch of its size on the
    /// page; `None` keeps every pixel. OCR has already run on the full capture.
    pub max_dpi: Option<f64>,
    /// How page images are stored (colour, greyscale or bilevel; quality).
    pub image: ImageOptions,
    /// Document title written to the Info dictionary.
    pub title: Option<String>,
    /// Creation date for the Info dictionary, in PDF form (`D:YYYYMMDDHHmmSSZ`).
    pub created: Option<String>,
}

impl Default for Options {
    fn default() -> Self {
        Self {
            page: PagePolicy::Dpi(geometry::DEFAULT_DPI),
            max_dpi: None,
            image: ImageOptions::default(),
            title: None,
            created: None,
        }
    }
}

impl Options {
    /// The page and the image's place on it for an image of the given pixel size.
    pub fn layout(&self, width_px: u32, height_px: u32) -> (geometry::PageSize, Placement) {
        match self.page {
            PagePolicy::Dpi(dpi) => {
                let size = geometry::page_size_pt(width_px, height_px, dpi);
                (size, Placement::full(size))
            }
            PagePolicy::FitLongSide(side) => {
                let long = f64::from(width_px.max(height_px).max(1));
                let dpi = (long * 72.0 / side.max(1.0)).clamp(1.0, 1200.0);
                let size = geometry::page_size_pt(width_px, height_px, dpi);
                (size, Placement::full(size))
            }
            PagePolicy::Fixed(page) => geometry::place_on_fixed(width_px, height_px, page),
            PagePolicy::FixedWidth(width) => {
                let dpi = (f64::from(width_px.max(1)) * 72.0 / width.max(1.0)).clamp(1.0, 1200.0);
                let size = geometry::page_size_pt(width_px, height_px, dpi);
                (size, Placement::full(size))
            }
        }
    }

    /// The resolution an image of `width_px` is drawn at under this policy.
    pub fn dpi_for(&self, width_px: u32, height_px: u32) -> f64 {
        self.layout(width_px, height_px).1.dpi_for(width_px)
    }
}

/// Build a searchable PDF: one page per JPEG, each with the matching OCR page's text layer.
///
/// `jpegs[i]` must be the image that `payload.pages[i]` describes; the JPEG header dimensions
/// must equal `image_width_px` × `image_height_px`, otherwise the text layer would not line up.
pub fn build_searchable_pdf(
    jpegs: &[impl AsRef<[u8]>],
    payload: &OcrPayload,
    options: &Options,
) -> Result<Vec<u8>, Error> {
    payload.validate()?;
    if let PagePolicy::Dpi(dpi) = options.page {
        geometry::validate_dpi(dpi)?;
    }
    if jpegs.len() != payload.pages.len() {
        return Err(Error::Payload(format!(
            "{} images but {} OCR pages",
            jpegs.len(),
            payload.pages.len()
        )));
    }
    if jpegs.is_empty() {
        return Err(Error::Payload("no pages".into()));
    }

    let mut builder = backend::Builder::new(options.title.as_deref(), options.created.as_deref())?;
    for (jpeg, page) in jpegs.iter().zip(&payload.pages) {
        let jpeg = jpeg.as_ref();
        let (w_px, h_px) = jpeg::dimensions(jpeg).map_err(|message| Error::Image {
            index: page.index,
            message,
        })?;
        if (w_px, h_px) != (page.image_width_px, page.image_height_px) {
            return Err(Error::Image {
                index: page.index,
                message: format!(
                    "JPEG is {w_px}x{h_px} px but the OCR page says {}x{} px",
                    page.image_width_px, page.image_height_px
                ),
            });
        }
        // The page and the image's place on it follow the capture's pixel size; storing the
        // image at fewer pixels changes neither, only the resolution it is drawn at.
        let (size, at) = options.layout(w_px, h_px);
        let mut image = options.image;
        if let Some(max_dpi) = options.max_dpi.filter(|d| d.is_finite() && *d > 0.0) {
            let long_pt = at.width.max(at.height);
            let cap = (max_dpi * long_pt / 72.0).round() as u32;
            image.max_long_side_px = Some(image.max_long_side_px.map_or(cap, |m| m.min(cap)));
        }
        let prepared =
            imaging::prepare(jpeg, w_px, h_px, &image).map_err(|message| Error::Image {
                index: page.index,
                message,
            })?;
        let dpi = at.dpi_for(prepared.width_px);
        let scaled = scale_page(page, &prepared);
        let (content, has_text) = layer::page_content(&scaled, at, dpi);
        builder.add_page(
            page.index,
            &prepared.image,
            prepared.width_px,
            prepared.height_px,
            size,
            &content,
            has_text,
        )?;
    }
    builder.finish()
}

/// The OCR page with its boxes mapped onto the prepared (possibly downscaled) image.
fn scale_page(page: &Page, prepared: &imaging::Prepared) -> Page {
    if prepared.scale == 1.0 {
        return page.clone();
    }
    let s = prepared.scale;
    let f = |v: i32| (f64::from(v) * s).round() as i32;
    Page {
        index: page.index,
        image_width_px: prepared.width_px,
        image_height_px: prepared.height_px,
        words: page
            .words
            .iter()
            .map(|w| Word {
                text: w.text.clone(),
                left: f(w.left),
                top: f(w.top),
                right: f(w.right),
                bottom: f(w.bottom),
                line: w.line,
                block: w.block,
            })
            .collect(),
    }
}

/// [`build_searchable_pdf`] followed by an atomic write to `path` (see [`save::save_atomic`]).
pub fn write_searchable_pdf(
    path: &std::path::Path,
    jpegs: &[impl AsRef<[u8]>],
    payload: &OcrPayload,
    options: &Options,
) -> Result<(), Error> {
    let bytes = build_searchable_pdf(jpegs, payload, options)?;
    save::save_atomic(path, &bytes)?;
    Ok(())
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]
mod tests {
    use super::*;

    #[test]
    fn fit_long_side_picks_a_per_page_resolution() {
        let o = Options {
            page: PagePolicy::FitLongSide(A4_LONG_SIDE_PT),
            ..Options::default()
        };
        // 2093 px long side on A4: 2093 * 72 / 841.89 = 179 dpi.
        assert!((o.dpi_for(934, 2093) - 179.0).abs() < 0.05);
        // Landscape images use the longer side too.
        assert!((o.dpi_for(2093, 934) - o.dpi_for(934, 2093)).abs() < 1e-9);
        // Without a fit the configured dpi is used.
        assert_eq!(Options::default().dpi_for(934, 2093), geometry::DEFAULT_DPI);
    }

    #[test]
    fn fixed_pages_and_the_dpi_cap() {
        let fixture = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/fixtures");
        let jpeg = std::fs::read(format!("{fixture}/page.jpg")).unwrap();
        let ocr = payload::parse(&std::fs::read_to_string(format!("{fixture}/page.json")).unwrap())
            .unwrap();
        // The 1240 x 1754 fixture (A4 proportions) on an A3 sheet: the page is A3 portrait.
        let a3 = Options {
            page: PagePolicy::Fixed(pages::sheet(pages::A3)),
            created: Some("D:20261014090000Z".into()),
            ..Options::default()
        };
        let pdf = build_searchable_pdf(&[&jpeg], &ocr, &a3).unwrap();
        let text = String::from_utf8_lossy(&pdf);
        assert!(
            text.contains("/MediaBox [0 0 841.89 1190.55]"),
            "A3 MediaBox missing"
        );
        assert!(text.contains("D:20261014090000Z"), "creation date missing");
        // The same capture as a "passport" at true size on A4: the image is 354.33 pt long
        // and centred, and the text layer is offset with it.
        let (size, at) = Options {
            page: PagePolicy::Fixed(pages::on_a4(ImageFit::LongSide(pages::PASSPORT.0))),
            ..Options::default()
        }
        .layout(1240, 1754);
        assert_eq!((size.width, size.height), pages::A4);
        assert!((at.height - 354.33).abs() < 1e-9);
        assert!(at.x > 150.0 && at.y > 200.0);
        // A 150 dpi cap on an A4 sheet stores the long side at 150 * 841.89 / 72 = 1754 px:
        // the fixture is exactly that, so it is untouched; 100 dpi halves it.
        let capped = Options {
            page: PagePolicy::Fixed(pages::sheet(pages::A4)),
            max_dpi: Some(100.0),
            image: ImageOptions {
                mode: ImageMode::Gray,
                jpeg_quality: Some(60),
                max_long_side_px: None,
            },
            ..Options::default()
        };
        let pdf = build_searchable_pdf(&[&jpeg], &ocr, &capped).unwrap();
        let text = String::from_utf8_lossy(&pdf);
        assert!(text.contains("/Height 1169"), "capped image height missing");
        assert!(text.contains("/MediaBox [0 0 595.28 841.89]"));
    }
}

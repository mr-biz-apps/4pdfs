//! Pixel-to-point geometry shared by page sizing and the text layer.

use crate::Error;
use crate::payload::Word;

/// Resolution assumed when the caller gives none.
pub const DEFAULT_DPI: f64 = 300.0;

/// The largest page side PDF allows (ISO 32000-2 Annex C), in points.
pub const MAX_PAGE_SIDE_PT: f64 = 14_400.0;

/// A page size in points.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PageSize {
    pub width: f64,
    pub height: f64,
}

/// Where the page image sits on the page, in points, origin bottom left.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Placement {
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
}

impl Placement {
    /// The whole page.
    pub fn full(size: PageSize) -> Self {
        Self {
            x: 0.0,
            y: 0.0,
            width: size.width,
            height: size.height,
        }
    }

    /// The image's resolution on the page, from its pixel width.
    pub fn dpi_for(&self, width_px: u32) -> f64 {
        f64::from(width_px) * 72.0 / self.width
    }
}

/// How big the image is drawn on a fixed page.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum ImageFit {
    /// As large as the page allows, keeping its proportions.
    Fit,
    /// Its longer side this many points (a passport at true size on a sheet), shrunk only
    /// when the page is smaller.
    LongSide(f64),
    /// Its shorter side this many points (a receipt's width), shrunk only when needed.
    ShortSide(f64),
    /// Its width this many points whatever its orientation: a passport is 125 mm across
    /// both as one landscape page and as an open portrait booklet. Shrunk only when needed.
    Width(f64),
}

/// A fixed page in points, portrait; `orient` lets a landscape image turn the page.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FixedPage {
    pub width: f64,
    pub height: f64,
    pub orient: bool,
    pub image: ImageFit,
}

/// Centre an image of `width_px` × `height_px` on `page`, returning the page and the image's
/// placement.
pub fn place_on_fixed(width_px: u32, height_px: u32, page: FixedPage) -> (PageSize, Placement) {
    let (w, h) = (f64::from(width_px.max(1)), f64::from(height_px.max(1)));
    let landscape = w > h;
    let size = if page.orient && landscape != (page.width > page.height) {
        PageSize {
            width: page.height,
            height: page.width,
        }
    } else {
        PageSize {
            width: page.width,
            height: page.height,
        }
    };
    let fit_scale = (size.width / w).min(size.height / h);
    let scale = match page.image {
        ImageFit::Fit => fit_scale,
        ImageFit::LongSide(pt) => (pt / w.max(h)).min(fit_scale),
        ImageFit::ShortSide(pt) => (pt / w.min(h)).min(fit_scale),
        ImageFit::Width(pt) => (pt / w).min(fit_scale),
    };
    let (iw, ih) = (w * scale, h * scale);
    (
        size,
        Placement {
            x: (size.width - iw) / 2.0,
            y: (size.height - ih) / 2.0,
            width: iw,
            height: ih,
        },
    )
}

/// A word box in PDF user space: `x`/`baseline` is the bottom-left corner, origin bottom left.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WordBox {
    pub x: f64,
    pub baseline: f64,
    pub width: f64,
    pub height: f64,
}

/// `points = pixels * 72 / dpi`.
pub fn px_to_pt(px: f64, dpi: f64) -> f64 {
    px * 72.0 / dpi
}

/// Reject resolutions that are not finite or would produce absurd pages.
pub fn validate_dpi(dpi: f64) -> Result<(), Error> {
    if dpi.is_finite() && (1.0..=1200.0).contains(&dpi) {
        Ok(())
    } else {
        Err(Error::Pdf(format!(
            "dpi must be finite and between 1 and 1200, got {dpi}"
        )))
    }
}

/// Page size for an image of the given pixel size at `dpi`.
pub fn page_size_pt(width_px: u32, height_px: u32, dpi: f64) -> PageSize {
    PageSize {
        width: px_to_pt(f64::from(width_px), dpi),
        height: px_to_pt(f64::from(height_px), dpi),
    }
}

/// Transform a (clamped) pixel box into PDF user space for an image drawn at `at`:
/// `x = at.x + left * 72 / dpi`, `baseline = at.y + at.height - bottom * 72 / dpi`.
pub fn word_box_pt(word: &Word, at: Placement, dpi: f64) -> WordBox {
    let left = px_to_pt(f64::from(word.left), dpi);
    let right = px_to_pt(f64::from(word.right), dpi);
    let top = px_to_pt(f64::from(word.top), dpi);
    let bottom = px_to_pt(f64::from(word.bottom), dpi);
    WordBox {
        x: at.x + left,
        baseline: at.y + at.height - bottom,
        width: right - left,
        height: bottom - top,
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]
mod tests {
    use super::*;

    fn close(a: f64, b: f64) -> bool {
        (a - b).abs() < 1e-9
    }

    #[test]
    fn a4_at_300_dpi_is_595_by_842_points() {
        let s = page_size_pt(2480, 3508, 300.0);
        assert!(close(s.width, 595.2), "{}", s.width);
        assert!(close(s.height, 841.92), "{}", s.height);
    }

    #[test]
    fn seventy_two_dpi_is_one_point_per_pixel() {
        assert!(close(px_to_pt(123.0, 72.0), 123.0));
    }

    #[test]
    fn word_box_flips_y_and_uses_the_bottom_edge_as_baseline() {
        let w = Word {
            text: "Invoice".into(),
            left: 120,
            top: 340,
            right: 410,
            bottom: 392,
            ..Word::default()
        };
        let page = page_size_pt(2480, 3508, 300.0);
        let b = word_box_pt(&w, Placement::full(page), 300.0);
        assert!(close(b.x, 28.8), "{}", b.x);
        assert!(close(b.width, (410.0 - 120.0) * 0.24), "{}", b.width);
        assert!(close(b.height, 52.0 * 0.24), "{}", b.height);
        assert!(close(b.baseline, 841.92 - 392.0 * 0.24), "{}", b.baseline);
    }

    #[test]
    fn word_box_follows_the_placement() {
        let w = Word {
            text: "x".into(),
            left: 0,
            top: 0,
            right: 100,
            bottom: 50,
            ..Word::default()
        };
        let at = Placement {
            x: 100.0,
            y: 200.0,
            width: 300.0,
            height: 150.0,
        };
        // 1000 px wide image drawn 300 pt wide: 240 dpi.
        let dpi = at.dpi_for(1000);
        assert!(close(dpi, 240.0));
        let b = word_box_pt(&w, at, dpi);
        assert!(close(b.x, 100.0) && close(b.width, 30.0) && close(b.height, 15.0));
        assert!(close(b.baseline, 200.0 + 150.0 - 15.0));
    }

    #[test]
    fn fixed_pages_centre_the_image_and_follow_its_orientation() {
        let a4 = FixedPage {
            width: 595.28,
            height: 841.89,
            orient: true,
            image: ImageFit::Fit,
        };
        // A portrait capture slightly wider than A4's ratio: full width, centred vertically.
        let (size, at) = place_on_fixed(1656, 2338, a4);
        assert!(close(size.width, 595.28) && close(size.height, 841.89));
        assert!(close(at.width, 595.28) && close(at.x, 0.0));
        assert!(at.y > 0.0 && close(at.y * 2.0 + at.height, 841.89));
        // A landscape capture turns the page (and is then height-limited, centred across).
        let (size, at) = place_on_fixed(2338, 1656, a4);
        assert!(close(size.width, 841.89) && close(size.height, 595.28));
        assert!(close(at.height, 595.28) && close(at.y, 0.0));
        assert!(at.x > 0.0 && close(at.x * 2.0 + at.width, 841.89));
        // A passport at true size on a portrait sheet that does not turn.
        let sheet = FixedPage {
            orient: false,
            image: ImageFit::LongSide(354.33),
            ..a4
        };
        let (size, at) = place_on_fixed(1250, 880, sheet);
        assert!(close(size.width, 595.28) && close(size.height, 841.89));
        assert!(close(at.width, 354.33));
        assert!(close(at.height, 354.33 * 880.0 / 1250.0));
        assert!(close(at.x, (595.28 - 354.33) / 2.0));
        // A receipt by its width (short enough to fit the sheet at that width).
        let (_, at) = place_on_fixed(
            800,
            2000,
            FixedPage {
                image: ImageFit::ShortSide(226.77),
                ..sheet
            },
        );
        assert!(close(at.width, 226.77));
        // A passport by its width: open (portrait) and as one page (landscape) alike.
        let open = FixedPage {
            image: ImageFit::Width(354.33),
            ..sheet
        };
        let (_, at) = place_on_fixed(1791, 2464, open);
        assert!(close(at.width, 354.33) && close(at.height, 354.33 * 2464.0 / 1791.0));
        let (_, at) = place_on_fixed(1250, 880, open);
        assert!(close(at.width, 354.33));
        // Too big for the sheet: shrunk to fit.
        let (_, at) = place_on_fixed(
            800,
            300,
            FixedPage {
                image: ImageFit::LongSide(5000.0),
                ..sheet
            },
        );
        assert!(close(at.width, 595.28));
    }

    #[test]
    fn dpi_validation() {
        assert!(validate_dpi(300.0).is_ok());
        assert!(validate_dpi(0.0).is_err());
        assert!(validate_dpi(f64::NAN).is_err());
        assert!(validate_dpi(5000.0).is_err());
    }
}

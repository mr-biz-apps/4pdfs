//! Splitting two-page spreads (an open book photographed as one landscape image) into two
//! portrait pages, so each half becomes its own PDF page.
//!
//! The cut is found from the OCR word boxes, not from pixels: the gutter is the widest
//! text-free vertical band near the middle of the image, which holds whatever the lighting
//! does to the spine. A landscape page whose text runs across the middle (a wide table, a
//! landscape letter) has no such band and is left alone.

use image::DynamicImage;
use image::ImageEncoder;

use crate::Error;
use crate::payload::{OcrPayload, Page, Word};

/// Pages narrower than this ratio of width to height are never spreads.
const MIN_ASPECT: f64 = 1.2;
/// The gutter must lie within this central fraction of the width (0.35 .. 0.65).
const BAND: (f64, f64) = (0.35, 0.65);
/// A text-free band narrower than this fraction of the width is not a gutter.
const MIN_GAP: f64 = 0.02;
/// Quality for the two halves. They are re-encoded again for the PDF, so this only needs to
/// avoid adding visible loss on top of the scanner's own encoding.
const HALF_QUALITY: u8 = 92;

/// Where a page would be cut, in pixels from its left edge, or `None` to keep it whole.
pub fn gutter(page: &Page) -> Option<u32> {
    let (w, h) = (page.image_width_px, page.image_height_px);
    if f64::from(w) < f64::from(h) * MIN_ASPECT {
        return None;
    }
    let wf = f64::from(w);
    let band = ((wf * BAND.0) as i32, (wf * BAND.1) as i32);
    let mut spans: Vec<(i32, i32)> = page
        .words
        .iter()
        .filter_map(|word| word.clamped(w, h))
        .map(|word| (word.left, word.right))
        .collect();
    if spans.is_empty() {
        return Some(w / 2);
    }
    spans.sort_unstable();
    // Walk the merged word spans and keep the widest gap that overlaps the central band.
    let mut best: Option<(i32, i32)> = None;
    let mut consider = |gap_start: i32, gap_end: i32| {
        let (s, e) = (gap_start.max(band.0), gap_end.min(band.1));
        if e > s && best.is_none_or(|(bs, be)| e - s > be - bs) {
            best = Some((s, e));
        }
    };
    let mut covered_to = 0;
    for (left, right) in spans {
        if left > covered_to {
            consider(covered_to, left);
        }
        covered_to = covered_to.max(right);
    }
    consider(covered_to, w as i32);
    let (s, e) = best?;
    if f64::from(e - s) < wf * MIN_GAP {
        return None;
    }
    Some(((s + e) / 2) as u32)
}

/// The outcome of [`split_spreads`]: images and OCR pages renumbered from 0, plus for each
/// output page the index of the capture it came from.
pub type Split = (Vec<Vec<u8>>, OcrPayload, Vec<usize>);

/// Split every spread in `jpegs`/`payload` into two pages. Pages that are not spreads are
/// passed through untouched (same bytes).
pub fn split_spreads(jpegs: &[impl AsRef<[u8]>], payload: &OcrPayload) -> Result<Split, Error> {
    payload.validate()?;
    if jpegs.len() != payload.pages.len() {
        return Err(Error::Payload(format!(
            "{} images but {} OCR pages",
            jpegs.len(),
            payload.pages.len()
        )));
    }
    let mut out_jpegs = Vec::with_capacity(jpegs.len());
    let mut out_pages = Vec::with_capacity(jpegs.len());
    let mut sources = Vec::with_capacity(jpegs.len());
    for (jpeg, page) in jpegs.iter().zip(&payload.pages) {
        let jpeg = jpeg.as_ref();
        let Some(cut) = gutter(page) else {
            out_jpegs.push(jpeg.to_vec());
            out_pages.push(Page {
                index: out_pages.len(),
                ..page.clone()
            });
            sources.push(page.index);
            continue;
        };
        let img =
            image::load_from_memory_with_format(jpeg, image::ImageFormat::Jpeg).map_err(|e| {
                Error::Image {
                    index: page.index,
                    message: format!("decode JPEG: {e}"),
                }
            })?;
        if (img.width(), img.height()) != (page.image_width_px, page.image_height_px) {
            return Err(Error::Image {
                index: page.index,
                message: format!(
                    "JPEG is {}x{} px but the OCR page says {}x{} px",
                    img.width(),
                    img.height(),
                    page.image_width_px,
                    page.image_height_px
                ),
            });
        }
        let (w, h) = (page.image_width_px, page.image_height_px);
        let halves = [(0, cut), (cut, w - cut)];
        for (x0, width) in halves {
            let half = img.crop_imm(x0, 0, width, h);
            let bytes = encode(&half, page.index)?;
            let shift = x0 as i32;
            let words = page
                .words
                .iter()
                .filter(|word| {
                    let centre = (word.left + word.right) / 2;
                    centre >= shift && centre < shift + width as i32
                })
                .map(|word| Word {
                    text: word.text.clone(),
                    left: word.left - shift,
                    top: word.top,
                    right: word.right - shift,
                    bottom: word.bottom,
                    line: word.line,
                    block: word.block,
                })
                .collect();
            out_jpegs.push(bytes);
            out_pages.push(Page {
                index: out_pages.len(),
                image_width_px: width,
                image_height_px: h,
                words,
            });
            sources.push(page.index);
        }
    }
    Ok((
        out_jpegs,
        OcrPayload {
            version: payload.version,
            pages: out_pages,
        },
        sources,
    ))
}

fn encode(img: &DynamicImage, index: usize) -> Result<Vec<u8>, Error> {
    let mut out = Vec::new();
    let rgb = img.to_rgb8();
    image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, HALF_QUALITY)
        .write_image(
            rgb.as_raw(),
            rgb.width(),
            rgb.height(),
            image::ExtendedColorType::Rgb8,
        )
        .map_err(|e| Error::Image {
            index,
            message: format!("encode JPEG: {e}"),
        })?;
    Ok(out)
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]
mod tests {
    use super::*;

    fn word(text: &str, left: i32, top: i32, right: i32, bottom: i32) -> Word {
        Word {
            text: text.into(),
            left,
            top,
            right,
            bottom,
            ..Word::default()
        }
    }

    fn page(w: u32, h: u32, words: Vec<Word>) -> Page {
        Page {
            index: 0,
            image_width_px: w,
            image_height_px: h,
            words,
        }
    }

    #[test]
    fn gutter_is_the_widest_central_text_free_band() {
        // Two columns of text with a 100 px gutter around x = 1000 .. 1100.
        let words = vec![
            word("left", 100, 100, 900, 150),
            word("also", 100, 200, 1000, 250),
            word("right", 1100, 100, 1900, 150),
            word("more", 1200, 200, 1900, 250),
        ];
        assert_eq!(gutter(&page(2000, 1400, words)), Some(1050));
    }

    #[test]
    fn portrait_and_straddling_pages_are_not_split() {
        assert_eq!(gutter(&page(1240, 1754, vec![])), None);
        // A landscape table: text crosses the middle on every line.
        let words = vec![
            word("a", 100, 100, 1900, 150),
            word("b", 100, 200, 1900, 250),
        ];
        assert_eq!(gutter(&page(2000, 1400, words)), None);
        // A gap that exists but sits outside the central band does not count.
        let words = vec![
            word("a", 100, 100, 300, 150),
            word("b", 500, 100, 1900, 150),
        ];
        assert_eq!(gutter(&page(2000, 1400, words)), None);
    }

    #[test]
    fn empty_landscape_page_is_cut_in_the_middle() {
        assert_eq!(gutter(&page(2000, 1400, vec![])), Some(1000));
    }

    #[test]
    fn spread_becomes_two_pages_with_shifted_words() {
        // Build a 2 x fixture spread with a 60 px gutter from the fixture page.
        let dir = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/fixtures");
        let jpeg = std::fs::read(format!("{dir}/page.jpg")).unwrap();
        let json = std::fs::read_to_string(format!("{dir}/page.json")).unwrap();
        let single = crate::payload::parse(&json).unwrap();
        let p = &single.pages[0];
        let (w, h) = (p.image_width_px, p.image_height_px);
        let gutter_px = 60;
        let one = image::load_from_memory(&jpeg).unwrap().to_rgb8();
        let mut spread =
            image::RgbImage::from_pixel(2 * w + gutter_px, h, image::Rgb([40, 40, 40]));
        image::imageops::replace(&mut spread, &one, 0, 0);
        image::imageops::replace(&mut spread, &one, i64::from(w + gutter_px), 0);
        let spread_jpeg = encode(&DynamicImage::ImageRgb8(spread), 0).unwrap();
        let shift = (w + gutter_px) as i32;
        let mut words = p.words.clone();
        words.extend(p.words.iter().map(|x| Word {
            text: x.text.clone(),
            left: x.left + shift,
            top: x.top,
            right: x.right + shift,
            bottom: x.bottom,
            ..Word::default()
        }));
        let payload = OcrPayload {
            version: 1,
            pages: vec![
                Page {
                    index: 0,
                    image_width_px: 2 * w + gutter_px,
                    image_height_px: h,
                    words,
                },
                // A plain portrait page after the spread.
                Page {
                    index: 1,
                    ..p.clone()
                },
            ],
        };
        let (jpegs, split, sources) = split_spreads(&[&spread_jpeg, &jpeg], &payload).unwrap();
        assert_eq!(jpegs.len(), 3);
        assert_eq!(sources, vec![0, 0, 1]);
        assert_eq!(
            split.pages.iter().map(|p| p.index).collect::<Vec<_>>(),
            [0, 1, 2]
        );
        // The cut falls inside the text-free band (margins plus gutter), clear of every word.
        let cut = split.pages[0].image_width_px;
        let last_left = p.words.iter().map(|x| x.right).max().unwrap();
        let first_right = p.words.iter().map(|x| x.left).min().unwrap() + shift;
        assert!(
            (cut as i32) > last_left && (cut as i32) < first_right,
            "cut at {cut}, text ends {last_left} and resumes {first_right}"
        );
        assert_eq!(split.pages[1].image_width_px, 2 * w + gutter_px - cut);
        assert_eq!(split.pages[0].words.len(), p.words.len());
        assert_eq!(split.pages[1].words.len(), p.words.len());
        assert_eq!(split.pages[0].words[0], p.words[0]);
        let moved = &split.pages[1].words[0];
        assert_eq!(moved.left, p.words[0].left + shift - cut as i32);
        assert_eq!(moved.text, p.words[0].text);
        // The halves decode to the sizes the payload claims; the plain page is untouched.
        for (jpeg, page) in jpegs.iter().zip(&split.pages) {
            let (jw, jh) = crate::jpeg::dimensions(jpeg).unwrap();
            assert_eq!((jw, jh), (page.image_width_px, page.image_height_px));
        }
        assert_eq!(jpegs[2], jpeg);
        // And the whole thing still builds a PDF with three pages.
        let pdf = crate::build_searchable_pdf(&jpegs, &split, &crate::Options::default()).unwrap();
        let text = String::from_utf8_lossy(&pdf);
        assert!(text.contains("/Count 3"), "expected three pages");
    }
}

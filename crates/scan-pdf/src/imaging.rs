//! Page image preparation: colour or greyscale JPEG re-encoding with a resolution cap, or a
//! bilevel (black and white) image compressed with CCITT Group 4, which is what makes text
//! scans small.

use fax::encoder::Encoder;
use fax::{Color, VecWriter};
use image::imageops::FilterType;
use image::{DynamicImage, GrayImage, ImageEncoder};

/// How a scanned page is stored in the PDF.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ImageMode {
    /// Colour JPEG.
    Color,
    /// Greyscale JPEG (about a third of the colour size at the same quality).
    Gray,
    /// Black and white, 1 bit per pixel, CCITT Group 4 (tens of KiB per page).
    Bilevel,
}

/// Image options for [`crate::Options`].
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ImageOptions {
    pub mode: ImageMode,
    /// JPEG quality 1–100 for re-encoded pages. `None` keeps the scanner's JPEG bytes as
    /// they are (the spec's passthrough), which only applies to [`ImageMode::Color`]
    /// without a resolution cap.
    pub jpeg_quality: Option<u8>,
    /// Downscale so the longer side is at most this many pixels.
    pub max_long_side_px: Option<u32>,
}

impl Default for ImageOptions {
    /// The spec's behaviour: the JPEG goes in untouched.
    fn default() -> Self {
        Self {
            mode: ImageMode::Color,
            jpeg_quality: None,
            max_long_side_px: None,
        }
    }
}

/// The encoded image for one page.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PageImage {
    /// JPEG bytes, embedded with DCTDecode.
    Jpeg(Vec<u8>),
    /// 1 bit per pixel, CCITT Group 4 encoded, 0 = black (PDF `BlackIs1 false`).
    Bilevel { g4: Vec<u8> },
}

impl PageImage {
    pub fn len(&self) -> usize {
        match self {
            PageImage::Jpeg(b) => b.len(),
            PageImage::Bilevel { g4 } => g4.len(),
        }
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }
}

/// A prepared page: the image to embed, its pixel size, and the factor the OCR boxes (given
/// for the original image) must be multiplied by.
#[derive(Debug, Clone, PartialEq)]
pub struct Prepared {
    pub image: PageImage,
    pub width_px: u32,
    pub height_px: u32,
    pub scale: f64,
}

/// Prepare `jpeg` (the scanner's output, `orig_w` × `orig_h` pixels) according to `opts`.
pub fn prepare(
    jpeg: &[u8],
    orig_w: u32,
    orig_h: u32,
    opts: &ImageOptions,
) -> Result<Prepared, String> {
    let long = orig_w.max(orig_h);
    let target_long = opts.max_long_side_px.filter(|m| *m < long);
    let passthrough =
        opts.mode == ImageMode::Color && opts.jpeg_quality.is_none() && target_long.is_none();
    if passthrough {
        return Ok(Prepared {
            image: PageImage::Jpeg(jpeg.to_vec()),
            width_px: orig_w,
            height_px: orig_h,
            scale: 1.0,
        });
    }

    let mut img = image::load_from_memory_with_format(jpeg, image::ImageFormat::Jpeg)
        .map_err(|e| format!("decode JPEG: {e}"))?;
    let (w0, h0) = (img.width(), img.height());
    if (w0, h0) != (orig_w, orig_h) {
        return Err(format!(
            "JPEG decodes to {w0}x{h0} px, expected {orig_w}x{orig_h}"
        ));
    }
    let mut scale = 1.0;
    if let Some(target) = target_long {
        scale = f64::from(target) / f64::from(long);
        let nw = ((f64::from(w0) * scale).round() as u32).max(1);
        let nh = ((f64::from(h0) * scale).round() as u32).max(1);
        img = img.resize_exact(nw, nh, FilterType::Triangle);
    }
    let (width_px, height_px) = (img.width(), img.height());
    let quality = opts.jpeg_quality.unwrap_or(85).clamp(1, 100);

    let image = match opts.mode {
        ImageMode::Color => PageImage::Jpeg(encode_jpeg(
            &DynamicImage::ImageRgb8(img.to_rgb8()),
            quality,
        )?),
        ImageMode::Gray => PageImage::Jpeg(encode_jpeg(
            &DynamicImage::ImageLuma8(img.to_luma8()),
            quality,
        )?),
        ImageMode::Bilevel => {
            let bits = threshold(&img.to_luma8());
            PageImage::Bilevel {
                g4: encode_g4(&bits, width_px, height_px)?,
            }
        }
    };
    Ok(Prepared {
        image,
        width_px,
        height_px,
        scale,
    })
}

fn encode_jpeg(img: &DynamicImage, quality: u8) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, quality)
        .write_image(
            img.as_bytes(),
            img.width(),
            img.height(),
            img.color().into(),
        )
        .map_err(|e| format!("encode JPEG: {e}"))?;
    Ok(out)
}

/// Adaptive (Bradley) threshold: a pixel is black when it is darker than the mean of its
/// surroundings by more than `T` percent. Works on uneven lighting, unlike a global cut.
/// Returns one `bool` per pixel, row-major, `true` = black.
pub fn threshold(img: &GrayImage) -> Vec<bool> {
    const T: f64 = 0.15;
    let (w, h) = (img.width() as usize, img.height() as usize);
    let s = (w.max(h) / 16).max(8);
    // Integral image with a zero border row and column.
    let mut integral = vec![0u64; (w + 1) * (h + 1)];
    for y in 0..h {
        let mut row = 0u64;
        for x in 0..w {
            row += u64::from(img.as_raw()[y * w + x]);
            integral[(y + 1) * (w + 1) + (x + 1)] = integral[y * (w + 1) + (x + 1)] + row;
        }
    }
    let at = |x: usize, y: usize| integral[y * (w + 1) + x];
    let mut out = vec![false; w * h];
    for y in 0..h {
        let y0 = y.saturating_sub(s);
        let y1 = (y + s + 1).min(h);
        for x in 0..w {
            let x0 = x.saturating_sub(s);
            let x1 = (x + s + 1).min(w);
            let count = ((x1 - x0) * (y1 - y0)) as f64;
            let sum = (at(x1, y1) + at(x0, y0) - at(x0, y1) - at(x1, y0)) as f64;
            let px = f64::from(img.as_raw()[y * w + x]);
            out[y * w + x] = px * count < sum * (1.0 - T);
        }
    }
    out
}

/// CCITT Group 4 (T.6) encode a bilevel image, `true` = black.
pub fn encode_g4(bits: &[bool], width: u32, height: u32) -> Result<Vec<u8>, String> {
    let w = width as usize;
    if bits.len() != w * height as usize {
        return Err("bilevel buffer does not match the image size".into());
    }
    let mut enc = Encoder::new(VecWriter::new());
    for row in bits.chunks(w) {
        enc.encode_line(
            row.iter()
                .map(|&b| if b { Color::Black } else { Color::White }),
            width,
        )
        .map_err(|_| "G4 encode failed".to_string())?;
    }
    let writer = enc.finish().map_err(|_| "G4 finish failed".to_string())?;
    Ok(writer.finish())
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]
mod tests {
    use super::*;

    fn fixture() -> (Vec<u8>, u32, u32) {
        let jpeg = std::fs::read(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/tests/fixtures/page.jpg"
        ))
        .unwrap();
        (jpeg, 1240, 1754)
    }

    #[test]
    fn default_options_pass_the_jpeg_through() {
        let (jpeg, w, h) = fixture();
        let p = prepare(&jpeg, w, h, &ImageOptions::default()).unwrap();
        assert_eq!(p.image, PageImage::Jpeg(jpeg));
        assert_eq!((p.width_px, p.height_px, p.scale), (w, h, 1.0));
    }

    #[test]
    fn gray_at_lower_resolution_is_smaller_and_scaled() {
        let (jpeg, w, h) = fixture();
        let opts = ImageOptions {
            mode: ImageMode::Gray,
            jpeg_quality: Some(60),
            max_long_side_px: Some(877),
        };
        let p = prepare(&jpeg, w, h, &opts).unwrap();
        assert_eq!((p.width_px, p.height_px), (620, 877));
        assert!((p.scale - 0.5).abs() < 1e-9);
        assert!(
            p.image.len() < jpeg.len() / 2,
            "{} vs {}",
            p.image.len(),
            jpeg.len()
        );
        assert!(matches!(p.image, PageImage::Jpeg(_)));
    }

    #[test]
    fn bilevel_is_tiny_and_mostly_white() {
        let (jpeg, w, h) = fixture();
        let opts = ImageOptions {
            mode: ImageMode::Bilevel,
            jpeg_quality: None,
            max_long_side_px: None,
        };
        let p = prepare(&jpeg, w, h, &opts).unwrap();
        let PageImage::Bilevel { g4 } = &p.image else {
            panic!("expected bilevel")
        };
        assert!(g4.len() < jpeg.len() / 4, "{} vs {}", g4.len(), jpeg.len());
        // Decode back and check the ink coverage is plausible for a page of text.
        let img = image::load_from_memory(&jpeg).unwrap().to_luma8();
        let bits = threshold(&img);
        let black = bits.iter().filter(|b| **b).count() as f64 / bits.len() as f64;
        assert!(black > 0.002 && black < 0.2, "ink coverage {black}");
        let mut decoded: Vec<bool> = Vec::with_capacity(bits.len());
        fax::decoder::decode_g4(g4.iter().copied(), w, Some(h), |line| {
            decoded.extend(fax::decoder::pels(line, w).map(|c| c == Color::Black));
        });
        assert_eq!(decoded.len(), bits.len());
        assert_eq!(decoded, bits);
    }

    #[test]
    fn rejects_mismatched_dimensions() {
        let (jpeg, w, h) = fixture();
        let opts = ImageOptions {
            mode: ImageMode::Gray,
            jpeg_quality: Some(50),
            max_long_side_px: None,
        };
        assert!(prepare(&jpeg, w + 1, h, &opts).is_err());
    }
}

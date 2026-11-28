//! Round trip through external tools: the generated PDF must pass `qpdf --check`, and
//! `pdftotext -bbox` must find every OCR word within a tolerance of its expected box.
//!
//! Both tools come from the distribution (poppler-utils, qpdf). When they are missing the
//! test is skipped with a message, unless `SCAN_PDF_REQUIRE_TOOLS` is set (CI sets it).

use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;

use scan_pdf::{Options, PagePolicy, build_searchable_pdf, geometry, payload};

const DPI: f64 = 150.0;
/// Allowed difference between an expected edge and the one pdftotext reports, in points.
const TOLERANCE_PT: f64 = 1.5;

fn fixtures() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures")
}

fn tool_available(name: &str) -> bool {
    // Only whether the binary runs at all: poppler tools exit non-zero on `-v`.
    let ok = Command::new(name).arg("-v").output().is_ok();
    if !ok {
        if std::env::var_os("SCAN_PDF_REQUIRE_TOOLS").is_some() {
            panic!("{name} is required (SCAN_PDF_REQUIRE_TOOLS is set) but not available");
        }
        eprintln!("skipping: {name} not available");
    }
    ok
}

fn build_fixture_pdf() -> (Vec<u8>, payload::OcrPayload, Vec<u8>) {
    let jpeg = fs::read(fixtures().join("page.jpg")).unwrap();
    let json = fs::read_to_string(fixtures().join("page.json")).unwrap();
    let ocr = payload::parse(&json).unwrap();
    let opts = Options {
        page: PagePolicy::Dpi(DPI),
        title: Some("Fixture scan".into()),
        ..Options::default()
    };
    let pdf = build_searchable_pdf(&[jpeg.as_slice()], &ocr, &opts).unwrap();
    (pdf, ocr, jpeg)
}

fn scratch(name: &str) -> PathBuf {
    let dir = Path::new(env!("CARGO_TARGET_TMPDIR")).join("roundtrip");
    fs::create_dir_all(&dir).unwrap();
    dir.join(name)
}

#[derive(Debug)]
struct Found {
    text: String,
    x_min: f64,
    y_min: f64,
    x_max: f64,
    y_max: f64,
}

/// Parse the `<word xMin=".." yMin=".." xMax=".." yMax="..">text</word>` lines of
/// `pdftotext -bbox` output (an XHTML document with points, origin top left).
fn parse_bbox(html: &str) -> Vec<Found> {
    let attr = |line: &str, name: &str| -> f64 {
        let key = format!("{name}=\"");
        let start = line.find(&key).map(|i| i + key.len()).unwrap();
        let end = line[start..].find('"').unwrap() + start;
        line[start..end].parse().unwrap()
    };
    html.lines()
        .filter(|l| l.trim_start().starts_with("<word "))
        .map(|l| {
            let text_start = l.find('>').unwrap() + 1;
            let text_end = l.rfind("</word>").unwrap();
            Found {
                text: html_unescape(&l[text_start..text_end]),
                x_min: attr(l, "xMin"),
                y_min: attr(l, "yMin"),
                x_max: attr(l, "xMax"),
                y_max: attr(l, "yMax"),
            }
        })
        .collect()
}

fn html_unescape(s: &str) -> String {
    s.replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
}

#[test]
fn jpeg_is_embedded_verbatim() {
    let (pdf, _, jpeg) = build_fixture_pdf();
    assert!(pdf.starts_with(b"%PDF-1.7"));
    assert!(
        pdf.windows(jpeg.len()).any(|w| w == jpeg.as_slice()),
        "JPEG bytes must pass through unchanged"
    );
    let text = String::from_utf8_lossy(&pdf);
    assert!(text.contains("/DCTDecode"));
    assert!(text.contains("/Identity-H"));
    assert!(text.contains("/GlyphLessFont"));
}

/// A scan made with OCR off: every page has no words. The PDF has no text layer at all,
/// neither text operators nor the font, and is smaller than the same scan with OCR.
#[test]
fn scan_without_ocr_has_no_text_layer() {
    let (with_ocr, ocr, jpeg) = build_fixture_pdf();
    let mut bare = ocr.clone();
    for page in &mut bare.pages {
        page.words.clear();
    }
    let opts = Options {
        page: PagePolicy::Dpi(DPI),
        title: Some("Fixture scan".into()),
        ..Options::default()
    };
    let pdf = build_searchable_pdf(&[jpeg.as_slice()], &bare, &opts).unwrap();
    let text = String::from_utf8_lossy(&pdf);
    assert!(!text.contains("/Font"), "no font resource without OCR");
    assert!(!text.contains("/GlyphLessFont"));
    assert!(!text.contains("/Text"), "no Text procset without OCR");
    assert!(pdf.windows(jpeg.len()).any(|w| w == jpeg.as_slice()));
    eprintln!(
        "with OCR {} bytes, without {} bytes",
        with_ocr.len(),
        pdf.len()
    );
    assert!(pdf.len() < with_ocr.len());

    if tool_available("qpdf") {
        let path = scratch("no-ocr.pdf");
        fs::write(&path, &pdf).unwrap();
        let out = Command::new("qpdf")
            .arg("--check")
            .arg(&path)
            .output()
            .unwrap();
        assert!(
            out.status.success(),
            "qpdf --check failed on the PDF without OCR"
        );
    }
    if tool_available("pdftotext") {
        assert_eq!(extract(&pdf, "no-ocr-text.pdf").trim(), "");
    }
}

#[test]
fn qpdf_check_passes() {
    if !tool_available("qpdf") {
        return;
    }
    let (pdf, _, _) = build_fixture_pdf();
    let path = scratch("check.pdf");
    fs::write(&path, &pdf).unwrap();
    let out = Command::new("qpdf")
        .arg("--check")
        .arg(&path)
        .output()
        .unwrap();
    assert!(
        out.status.success(),
        "qpdf --check failed:\n{}{}",
        String::from_utf8_lossy(&out.stdout),
        String::from_utf8_lossy(&out.stderr)
    );
}

#[test]
fn pdftotext_finds_every_word_in_its_box() {
    if !tool_available("pdftotext") {
        return;
    }
    let (pdf, ocr, _) = build_fixture_pdf();
    let path = scratch("bbox.pdf");
    fs::write(&path, &pdf).unwrap();

    let out = Command::new("pdftotext")
        .args(["-bbox"])
        .arg(&path)
        .arg("-")
        .output()
        .unwrap();
    assert!(
        out.status.success(),
        "{}",
        String::from_utf8_lossy(&out.stderr)
    );
    let found = parse_bbox(&String::from_utf8_lossy(&out.stdout));
    assert!(!found.is_empty(), "pdftotext found no words");

    let page = &ocr.pages[0];
    let mut misses = Vec::new();
    for w in &page.words {
        let expect = (
            geometry::px_to_pt(f64::from(w.left), DPI),
            geometry::px_to_pt(f64::from(w.top), DPI),
            geometry::px_to_pt(f64::from(w.right), DPI),
            geometry::px_to_pt(f64::from(w.bottom), DPI),
        );
        let hit = found.iter().any(|f| {
            f.text == w.text
                && (f.x_min - expect.0).abs() <= TOLERANCE_PT
                && (f.y_min - expect.1).abs() <= TOLERANCE_PT
                && (f.x_max - expect.2).abs() <= TOLERANCE_PT
                && (f.y_max - expect.3).abs() <= TOLERANCE_PT
        });
        if !hit {
            let same_text: Vec<&Found> = found.iter().filter(|f| f.text == w.text).collect();
            misses.push(format!(
                "{:?} expected {:?}, found {:?}",
                w.text, expect, same_text
            ));
        }
    }
    assert!(
        misses.is_empty(),
        "words not found within {TOLERANCE_PT} pt:\n{}",
        misses.join("\n")
    );
    assert_eq!(
        found.len(),
        page.words.len(),
        "unexpected extra words: {found:?}"
    );
}

#[test]
fn plain_text_extraction_separates_words_and_lines() {
    if !tool_available("pdftotext") {
        return;
    }
    let (pdf, _, _) = build_fixture_pdf();
    let path = scratch("plain.pdf");
    fs::write(&path, &pdf).unwrap();
    let out = Command::new("pdftotext")
        .arg(&path)
        .arg("-")
        .output()
        .unwrap();
    let text = String::from_utf8_lossy(&out.stdout);
    assert!(text.contains("Invoice 2026-10-13"), "{text}");
    assert!(text.contains("Customer: Ångström Ltd"), "{text}");
    assert!(text.contains("Total 1,234.56 EUR"), "{text}");
    assert!(text.contains("Thank you for your business"), "{text}");
}

/// The fixture with its words tilted as a curled page tilts them: each word of a line sits
/// `drop` of a line height lower than the one before, and the recogniser's line ids are
/// attached (the steep case, where overlap grouping fails, is a unit test in `layer`).
fn sloped_fixture(drop: f64) -> (Vec<u8>, payload::OcrPayload) {
    let jpeg = fs::read(fixtures().join("page.jpg")).unwrap();
    let json = fs::read_to_string(fixtures().join("page.json")).unwrap();
    let mut ocr = payload::parse(&json).unwrap();
    let page = &mut ocr.pages[0];
    let mut lines: Vec<(i32, Vec<usize>)> = Vec::new();
    for (i, w) in page.words.iter().enumerate() {
        match lines.iter_mut().find(|(top, _)| (w.top - *top).abs() < 20) {
            Some((_, members)) => members.push(i),
            None => lines.push((w.top, vec![i])),
        }
    }
    for (id, (_, members)) in lines.iter().enumerate() {
        for (k, &i) in members.iter().enumerate() {
            let w = &mut page.words[i];
            let shift = (k as f64 * drop * f64::from(w.bottom - w.top)).round() as i32;
            w.top += shift;
            w.bottom += shift;
            w.line = Some(id as u32);
            w.block = Some(0);
        }
    }
    (jpeg, ocr)
}

fn extract(pdf: &[u8], name: &str) -> String {
    let path = scratch(name);
    fs::write(&path, pdf).unwrap();
    let out = Command::new("pdftotext")
        .arg(&path)
        .arg("-")
        .output()
        .unwrap();
    String::from_utf8_lossy(&out.stdout).into_owned()
}

#[test]
fn sloped_lines_stay_in_order_with_recogniser_line_ids() {
    if !tool_available("pdftotext") {
        return;
    }
    let opts = Options {
        page: PagePolicy::Dpi(DPI),
        ..Options::default()
    };
    // Gentle, as a curled page is: a tenth of a line per word, so the words of a line no
    // longer all overlap vertically. With the recogniser's ids the layer keeps the lines, and
    // the default layout analysis extracts them whole.
    let (jpeg, ocr) = sloped_fixture(0.1);
    let pdf = build_searchable_pdf(&[jpeg.as_slice()], &ocr, &opts).unwrap();
    let text = extract(&pdf, "sloped-gentle.pdf");
    assert!(text.contains("Customer: Ångström Ltd"), "{text}");
    assert!(text.contains("Thank you for your business"), "{text}");
}

#[test]
fn page_size_follows_the_image_and_dpi() {
    let (pdf, _, _) = build_fixture_pdf();
    // 1240 x 1754 px at 150 dpi = 595.2 x 841.92 pt.
    let text = String::from_utf8_lossy(&pdf);
    assert!(
        text.contains("/MediaBox [0 0 595.2 841.92]"),
        "MediaBox not found"
    );
}

#[test]
fn mismatched_image_size_is_rejected() {
    let jpeg = fs::read(fixtures().join("page.jpg")).unwrap();
    let json = fs::read_to_string(fixtures().join("page.json")).unwrap();
    let mut ocr = payload::parse(&json).unwrap();
    ocr.pages[0].image_width_px = 1000;
    let err = build_searchable_pdf(&[jpeg], &ocr, &Options::default()).unwrap_err();
    assert!(
        matches!(err, scan_pdf::Error::Image { index: 0, .. }),
        "{err}"
    );
}

#[test]
fn page_count_must_match() {
    let jpeg = fs::read(fixtures().join("page.jpg")).unwrap();
    let json = fs::read_to_string(fixtures().join("page.json")).unwrap();
    let ocr = payload::parse(&json).unwrap();
    let err = build_searchable_pdf(&[jpeg.clone(), jpeg], &ocr, &Options::default()).unwrap_err();
    assert!(matches!(err, scan_pdf::Error::Payload(_)), "{err}");
}

/// Greyscale at half resolution and bilevel G4: both must pass qpdf, keep the page size,
/// and keep every word in its (unchanged) place on the page.
#[test]
fn processed_images_keep_the_text_layer_in_place() {
    if !tool_available("qpdf") || !tool_available("pdftotext") || !tool_available("pdfimages") {
        return;
    }
    let jpeg = fs::read(fixtures().join("page.jpg")).unwrap();
    let json = fs::read_to_string(fixtures().join("page.json")).unwrap();
    let ocr = payload::parse(&json).unwrap();
    let page = &ocr.pages[0];

    let variants = [
        (
            "gray",
            scan_pdf::ImageOptions {
                mode: scan_pdf::ImageMode::Gray,
                jpeg_quality: Some(60),
                max_long_side_px: Some(877),
            },
            "jpeg",
        ),
        (
            "bilevel",
            scan_pdf::ImageOptions {
                mode: scan_pdf::ImageMode::Bilevel,
                jpeg_quality: None,
                max_long_side_px: None,
            },
            "ccitt",
        ),
    ];
    let original = build_searchable_pdf(
        &[jpeg.as_slice()],
        &ocr,
        &Options {
            page: PagePolicy::Dpi(DPI),
            ..Options::default()
        },
    )
    .unwrap();

    for (name, image, encoding) in variants {
        let opts = Options {
            page: PagePolicy::Dpi(DPI),
            image,
            ..Options::default()
        };
        let pdf = build_searchable_pdf(&[jpeg.as_slice()], &ocr, &opts).unwrap();
        assert!(
            pdf.len() < original.len() / 2,
            "{name}: {} vs {}",
            pdf.len(),
            original.len()
        );
        let path = scratch(&format!("{name}.pdf"));
        fs::write(&path, &pdf).unwrap();

        let out = Command::new("qpdf")
            .arg("--check")
            .arg(&path)
            .output()
            .unwrap();
        assert!(
            out.status.success(),
            "{name}: qpdf: {}",
            String::from_utf8_lossy(&out.stderr)
        );

        let out = Command::new("pdfimages")
            .arg("-list")
            .arg(&path)
            .output()
            .unwrap();
        let list = String::from_utf8_lossy(&out.stdout);
        assert!(list.contains(encoding), "{name}: pdfimages:\n{list}");

        let text = String::from_utf8_lossy(&pdf);
        assert!(
            text.contains("/MediaBox [0 0 595.2 841.92]"),
            "{name}: page size changed"
        );

        let out = Command::new("pdftotext")
            .args(["-bbox"])
            .arg(&path)
            .arg("-")
            .output()
            .unwrap();
        let found = parse_bbox(&String::from_utf8_lossy(&out.stdout));
        for w in &page.words {
            let expect = (
                geometry::px_to_pt(f64::from(w.left), DPI),
                geometry::px_to_pt(f64::from(w.top), DPI),
                geometry::px_to_pt(f64::from(w.right), DPI),
                geometry::px_to_pt(f64::from(w.bottom), DPI),
            );
            let hit = found.iter().any(|f| {
                f.text == w.text
                    && (f.x_min - expect.0).abs() <= TOLERANCE_PT
                    && (f.y_min - expect.1).abs() <= TOLERANCE_PT
                    && (f.x_max - expect.2).abs() <= TOLERANCE_PT
                    && (f.y_max - expect.3).abs() <= TOLERANCE_PT
            });
            assert!(hit, "{name}: {:?} not found at {expect:?}", w.text);
        }
    }
}

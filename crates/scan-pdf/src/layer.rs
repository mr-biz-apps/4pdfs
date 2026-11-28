//! Page content: the JPEG drawn to fill the page, then the invisible text layer.

use std::fmt::Write as _;

use crate::font;
use crate::geometry::{Placement, WordBox, word_box_pt};
use crate::payload::{Page, Word};

/// XObject resource name used in page content streams.
pub const IMAGE_NAME: &str = "Im0";

/// Narrowest gap kept between two words on a line, as a fraction of the line height: the
/// distance extractors need to read a word break (poppler breaks at about a tenth).
const MIN_GAP_EM: f64 = 0.2;

/// How much of its box a word keeps at least when it is narrowed to make room for a gap.
const MIN_WORD_FRACTION: f64 = 0.7;

/// A line whose fitted baseline falls by more than this fraction of the line height across
/// its width is drawn straight (see `text_operators`); poppler splits a line at about a
/// quarter of the font size.
const STRAIGHTEN_ABOVE: f64 = 0.25;

/// Group words into lines, each line left to right. Returns indices into `words`.
///
/// When every word carries the recogniser's `line` id, those lines are used, in the order
/// the recogniser gave them (its reading order; it groups sloped lines correctly, which
/// vertical overlap cannot). Otherwise lines are inferred from the boxes by vertical overlap,
/// top to bottom.
pub fn group_lines(words: &[Word]) -> Vec<Vec<usize>> {
    if !words.is_empty() && words.iter().all(|w| w.line.is_some()) {
        let mut lines: Vec<(u32, Vec<usize>)> = Vec::new();
        for (i, w) in words.iter().enumerate() {
            let id = w.line.unwrap_or(0);
            match lines.iter_mut().find(|(l, _)| *l == id) {
                Some((_, members)) => members.push(i),
                None => lines.push((id, vec![i])),
            }
        }
        return lines
            .into_iter()
            .map(|(_, mut members)| {
                members.sort_by_key(|&i| (words[i].left, words[i].top));
                members
            })
            .collect();
    }
    let mut order: Vec<usize> = (0..words.len()).collect();
    order.sort_by_key(|&i| (words[i].top, words[i].left));

    // (top, bottom, members): the running vertical extent of each line.
    let mut lines: Vec<(i32, i32, Vec<usize>)> = Vec::new();
    for i in order {
        let w = &words[i];
        let height = w.bottom - w.top;
        let found = lines.iter_mut().find(|(top, bottom, _)| {
            let overlap = w.bottom.min(*bottom) - w.top.max(*top);
            let shortest = height.min(*bottom - *top).max(1);
            overlap * 2 > shortest
        });
        match found {
            Some((top, bottom, members)) => {
                *top = (*top).min(w.top);
                *bottom = (*bottom).max(w.bottom);
                members.push(i);
            }
            None => lines.push((w.top, w.bottom, vec![i])),
        }
    }
    lines.sort_by_key(|(top, _, _)| *top);
    lines
        .into_iter()
        .map(|(_, _, mut members)| {
            members.sort_by_key(|&i| (words[i].left, words[i].top));
            members
        })
        .collect()
}

/// The text as UTF-16BE code units in a PDF hex string, and the unit count.
fn hex_string(text: &str) -> (String, usize) {
    let units: Vec<u16> = text.encode_utf16().collect();
    let mut s = String::with_capacity(units.len() * 4 + 2);
    s.push('<');
    for u in &units {
        let _ = write!(s, "{u:04X}");
    }
    s.push('>');
    (s, units.len())
}

/// Horizontal scaling (`Tz`, percent) that makes `units` glyphs of `size` points span `width`.
fn scaling(width: f64, size: f64, units: usize) -> f64 {
    let natural = size * f64::from(font::ADVANCE) / 1000.0 * units as f64;
    if natural > 0.0 {
        width / natural * 100.0
    } else {
        100.0
    }
}

fn show(out: &mut String, text: &str, x: f64, baseline: f64, size: f64, width: f64) {
    let (hex, units) = hex_string(text);
    if units == 0 || size <= 0.0 || width <= 0.0 {
        return;
    }
    let tz = scaling(width, size, units);
    let _ = writeln!(
        out,
        "/{} {size:.3} Tf {tz:.3} Tz 1 0 0 1 {x:.3} {baseline:.3} Tm {hex} Tj",
        font::RESOURCE_NAME
    );
}

/// How far a line's baseline falls (or rises) from its first word to its last, from a
/// least-squares fit of baseline against x. Descenders scatter baselines without a
/// direction and fit to nearly nothing; the curl of a page gives a consistent slope.
fn baseline_drift(boxes: &[WordBox]) -> f64 {
    let points: Vec<(f64, f64)> = boxes
        .iter()
        .map(|b| (b.x + b.width / 2.0, b.baseline))
        .collect();
    match fit_slope(&points) {
        Some(slope) => (slope * span(&points)).abs(),
        None => 0.0,
    }
}

/// The least-squares slope of y against x, when there are two or more distinct x.
fn fit_slope(points: &[(f64, f64)]) -> Option<f64> {
    if points.len() < 2 {
        return None;
    }
    let n = points.len() as f64;
    let mean_x = points.iter().map(|p| p.0).sum::<f64>() / n;
    let mean_y = points.iter().map(|p| p.1).sum::<f64>() / n;
    let cov: f64 = points
        .iter()
        .map(|(x, y)| (x - mean_x) * (y - mean_y))
        .sum();
    let var: f64 = points.iter().map(|(x, _)| (x - mean_x).powi(2)).sum();
    (var > 0.0).then(|| cov / var)
}

/// How far the points reach across, from the leftmost to the rightmost.
fn span(points: &[(f64, f64)]) -> f64 {
    let max = points.iter().fold(f64::NEG_INFINITY, |a, p| a.max(p.0));
    let min = points.iter().fold(f64::INFINITY, |a, p| a.min(p.0));
    max - min
}

/// Lines reaching across at least this many of their own heights measure the page's tilt.
const SKEW_MIN_SPAN: f64 = 4.0;

/// With fewer measuring lines than this the page is taken as square.
const SKEW_MIN_LINES: usize = 3;

/// The lines must agree on the tilt: at least SKEW_AGREE_SHARE of their reach within
/// SKEW_AGREE_BAND of it. An error of 0.006 moves a row a third of a line height across a
/// page, well inside the half-line overlap rows need. Measured on real captures, a
/// curled book spread (whose lines slope with the curl, not a tilt: its image is square)
/// agreed 0.07; flat letters and a certificate, tilted or not, agreed 0.62 to 0.93.
const SKEW_AGREE_BAND: f64 = 0.006;
const SKEW_AGREE_SHARE: f64 = 0.5;

/// A tilt steeper than this slope (about five degrees) is not taken from the lines: the
/// recogniser's lines would not be straight rows at that angle anyway.
const SKEW_MAX: f64 = 0.09;

/// The page's tilt, as pixels down per pixel across (negative when lines rise to the
/// right). Each line of three or more words that reaches across at least SKEW_MIN_SPAN of
/// its heights gives the least-squares slope of its word centres; the tilt is the median of
/// those slopes weighted by how far each line reaches, so a few short or curled lines do
/// not move it. When the lines disagree (a curled page) the page is taken as square, as
/// it is when the tilt is implausibly steep. A capture with a small tilt (0.77 degrees on a real letter, measured from
/// its image) puts a table's right-hand amounts half a line above their labels.
pub fn page_skew(words: &[Word], lines: &[Vec<usize>]) -> f64 {
    let mut slopes: Vec<(f64, f64)> = Vec::new();
    for line in lines {
        if line.len() < 3 {
            continue;
        }
        let points: Vec<(f64, f64)> = line
            .iter()
            .map(|&i| {
                let w = &words[i];
                (
                    (f64::from(w.left) + f64::from(w.right)) / 2.0,
                    (f64::from(w.top) + f64::from(w.bottom)) / 2.0,
                )
            })
            .collect();
        let height = line
            .iter()
            .map(|&i| f64::from(words[i].bottom) - f64::from(words[i].top))
            .sum::<f64>()
            / line.len() as f64;
        let reach = span(&points);
        if height <= 0.0 || reach < SKEW_MIN_SPAN * height {
            continue;
        }
        if let Some(slope) = fit_slope(&points) {
            slopes.push((slope, reach));
        }
    }
    if slopes.len() < SKEW_MIN_LINES {
        return 0.0;
    }
    slopes.sort_by(|a, b| a.0.total_cmp(&b.0));
    let total = slopes.iter().map(|s| s.1).sum::<f64>();
    let mut reached = 0.0;
    let median = slopes
        .iter()
        .find(|s| {
            reached += s.1;
            reached >= total / 2.0
        })
        .map_or(0.0, |s| s.0);
    let agreeing = slopes
        .iter()
        .filter(|s| (s.0 - median).abs() <= SKEW_AGREE_BAND)
        .map(|s| s.1)
        .sum::<f64>();
    if median.abs() > SKEW_MAX || agreeing < SKEW_AGREE_SHARE * total {
        0.0
    } else {
        median
    }
}

/// A line taller than this many times its width runs up the page edge.
const VERTICAL_ASPECT: i32 = 3;

/// Join lines that share a row into one line: a table's label and its amount, which the
/// recogniser keeps in separate column blocks. Two lines belong to one row when their
/// vertical ranges overlap by more than half of the shorter one and their horizontal ranges
/// do not overlap. Rows are then ordered top to bottom and the words of a row left to
/// right, so stream-order extraction keeps a row such as "Monthly amount £123.45" together
/// (measured on a letter's table of figures, where the column blocks had separated them;
/// the example text is synthetic). Body text
/// set in two columns is merged the same way; layout-aware extractors still separate it.
///
/// Vertical ranges are compared with the page's tilt (`page_skew`) taken out: on a capture
/// tilted 0.77 degrees each amount sat half a line above its label and no row joined.
///
/// A line much taller than it is wide is text running up the page edge (a letter's
/// reference code); it spans many rows and stays a row of its own.
pub fn merge_rows(words: &[Word], lines: Vec<Vec<usize>>) -> Vec<Vec<usize>> {
    struct Row {
        top: f64,
        bottom: f64,
        vertical: bool,
        spans: Vec<(i32, i32)>,
        members: Vec<usize>,
    }
    let skew = page_skew(words, &lines);
    // A word's vertical range as it would sit on a square page.
    let level = |i: usize| {
        let w = &words[i];
        let lift = skew * (f64::from(w.left) + f64::from(w.right)) / 2.0;
        (f64::from(w.top) - lift, f64::from(w.bottom) - lift)
    };
    let mut rows: Vec<Row> = Vec::new();
    for line in lines {
        if line.is_empty() {
            continue;
        }
        let top = line
            .iter()
            .map(|&i| level(i).0)
            .fold(f64::INFINITY, f64::min);
        let bottom = line
            .iter()
            .map(|&i| level(i).1)
            .fold(f64::NEG_INFINITY, f64::max);
        let left = line.iter().map(|&i| words[i].left).min().unwrap_or(0);
        let right = line.iter().map(|&i| words[i].right).max().unwrap_or(0);
        let tall = line.iter().map(|&i| words[i].bottom).max().unwrap_or(0)
            - line.iter().map(|&i| words[i].top).min().unwrap_or(0);
        let vertical = tall > VERTICAL_ASPECT * (right - left);
        let height = (bottom - top).max(1.0);
        let fits = rows.iter_mut().find(|row| {
            if vertical || row.vertical {
                return false;
            }
            let overlap = bottom.min(row.bottom) - top.max(row.top);
            let shortest = height.min(row.bottom - row.top).max(1.0);
            overlap * 2.0 > shortest && row.spans.iter().all(|&(l, r)| right <= l || left >= r)
        });
        match fits {
            Some(row) => {
                row.top = row.top.min(top);
                row.bottom = row.bottom.max(bottom);
                row.spans.push((left, right));
                row.members.extend(line);
            }
            None => rows.push(Row {
                top,
                bottom,
                vertical,
                spans: vec![(left, right)],
                members: line,
            }),
        }
    }
    rows.sort_by(|a, b| a.top.total_cmp(&b.top).then(a.bottom.total_cmp(&b.bottom)));
    rows.into_iter()
        .map(|mut row| {
            row.members.sort_by_key(|&i| (words[i].left, words[i].top));
            row.members
        })
        .collect()
}

/// The invisible text operators for one page (without the surrounding `BT`/`ET`).
fn text_operators(page: &Page, at: Placement, dpi: f64) -> String {
    let words: Vec<Word> = page
        .words
        .iter()
        .filter_map(|w| w.clamped(page.image_width_px, page.image_height_px))
        .collect();
    let mut out = String::new();
    for line in merge_rows(&words, group_lines(&words)) {
        // On a curled page the words of a line step downwards. Text extractors rebuild
        // lines from glyph positions and split one whose baseline drifts by more than about
        // a quarter of the font size, whatever order the words were written in. A line that
        // drifts more than STRAIGHTEN_ABOVE is therefore drawn on one baseline at one height
        // (the line's means), keeping each word's own x and width: search and copy stay
        // whole, and the highlight drifts from the print by no more than the curl itself.
        // Lines already within the tolerance keep their exact boxes.
        let boxes: Vec<WordBox> = line
            .iter()
            .map(|&i| word_box_pt(&words[i], at, dpi))
            .collect();
        let n = boxes.len() as f64;
        let baseline = boxes.iter().map(|b| b.baseline).sum::<f64>() / n;
        let height = boxes.iter().map(|b| b.height).sum::<f64>() / n;
        let straighten = baseline_drift(&boxes) > STRAIGHTEN_ABOVE * height;
        // Leave a gap before a word whose box touches the one before it: extractors read a
        // word break from the distance between glyphs, not from space characters, so two
        // abutting boxes extract as one word ("tellme", measured on a real letter). The
        // earlier word is drawn a little narrower, never below MIN_WORD_FRACTION of its box.
        let mut boxes = boxes;
        for k in 0..boxes.len().saturating_sub(1) {
            let min_gap = MIN_GAP_EM * boxes[k].height;
            let wanted_right = boxes[k + 1].x - min_gap;
            let right = boxes[k].x + boxes[k].width;
            if right > wanted_right {
                let floor = boxes[k].width * MIN_WORD_FRACTION;
                boxes[k].width = (wanted_right - boxes[k].x).max(floor);
            }
        }
        let mut previous: Option<WordBox> = None;
        for (&i, b) in line.iter().zip(&boxes) {
            let word = &words[i];
            let b = if straighten {
                WordBox {
                    baseline,
                    height,
                    ..*b
                }
            } else {
                *b
            };
            if let Some(p) = previous {
                // A space between words on the same line, so extraction separates them.
                let right = p.x + p.width;
                let gap = (b.x - right).max(MIN_GAP_EM * p.height);
                show(&mut out, " ", right, p.baseline, p.height, gap);
            }
            show(&mut out, &word.text, b.x, b.baseline, b.height, b.width);
            previous = Some(b);
        }
    }
    out
}

/// The full content stream for a page: the image drawn at `at`, then the invisible text
/// layer at the resolution `dpi` (the image's pixels over `at.width`). The flag says whether
/// a text layer was drawn: a page without words has none.
pub fn page_content(page: &Page, at: Placement, dpi: f64) -> (Vec<u8>, bool) {
    let mut out = format!(
        "q {:.3} 0 0 {:.3} {:.3} {:.3} cm /{IMAGE_NAME} Do Q\n",
        at.width, at.height, at.x, at.y
    );
    let text = text_operators(page, at, dpi);
    let has_text = !text.is_empty();
    if has_text {
        out.push_str("BT\n3 Tr\n");
        out.push_str(&text);
        out.push_str("ET\n");
    }
    (out.into_bytes(), has_text)
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]
mod tests {
    use super::*;
    use crate::geometry::PageSize;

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

    #[test]
    fn recogniser_lines_win_over_vertical_overlap() {
        // A sloped line: "brown" sits too low to overlap "the", but the recogniser says it is
        // the same line. Lines keep the recogniser's order.
        let mut words = vec![
            word("brown", 200, 140, 260, 170),
            word("the", 0, 100, 40, 130),
            word("quick", 60, 120, 120, 150),
            word("fox", 0, 300, 40, 330),
        ];
        for (w, id) in words.iter_mut().zip([1, 1, 1, 2]) {
            w.line = Some(id);
        }
        assert_eq!(group_lines(&words), vec![vec![1, 2, 0], vec![3]]);
        // Without ids on every word, overlap grouping applies and splits the sloped line.
        words[0].line = None;
        assert!(group_lines(&words).len() > 2);
    }

    /// Word boxes measured on a real capture tilted 0.77 degrees (the slope found in its page
    /// image), text replaced: label k reads "rowk" and its amount "£k.00", paired as on the
    /// page. Each amount sits about half a line above its label, so without the tilt taken
    /// out no row overlaps enough to join.
    fn skewed_table() -> Vec<Word> {
        let payload = crate::payload::parse(include_str!("../tests/fixtures/skewed-table.json"))
            .expect("fixture parses");
        payload.pages[0].words.clone()
    }

    #[test]
    fn rows_join_across_a_tilted_table() {
        let words = skewed_table();
        let rows = merge_rows(&words, group_lines(&words));
        let texts: Vec<Vec<&str>> = rows
            .iter()
            .map(|row| row.iter().map(|&i| words[i].text.as_str()).collect())
            .collect();
        // The four paragraph lines come first, each on its own.
        for row in &texts[..4] {
            assert!(row.iter().all(|t| *t == "word"), "{texts:?}");
        }
        // Then the six table rows in order, each label with its own amount and nothing else.
        assert_eq!(texts.len(), 10, "{texts:?}");
        for (k, row) in texts[4..].iter().enumerate() {
            let label = format!("row{}", k + 1);
            let amount = format!("£{}.00", k + 1);
            assert_eq!(row.last(), Some(&amount.as_str()), "{texts:?}");
            let rest = &row[..row.len() - 1];
            let letter = usize::from(k == 1);
            assert!(rest[..letter].iter().all(|t| *t == "A"), "{texts:?}");
            assert!(rest[letter..].iter().all(|t| *t == label), "{texts:?}");
        }
    }

    #[test]
    fn the_page_tilt_comes_from_the_long_lines() {
        let words = skewed_table();
        let skew = page_skew(&words, &group_lines(&words));
        assert!((skew + 0.0135).abs() < 0.003, "{skew}");
        // The square fixture page measures square.
        let square = crate::payload::parse(include_str!("../tests/fixtures/page.json"))
            .expect("fixture parses");
        let words = &square.pages[0].words;
        assert!(page_skew(words, &group_lines(words)).abs() < 0.003);
        // Too few long lines to measure: taken as square.
        let few = vec![
            word("a", 0, 100, 100, 140),
            word("b", 150, 104, 250, 144),
            word("c", 300, 108, 400, 148),
        ];
        assert_eq!(page_skew(&few, &group_lines(&few)), 0.0);
        // Lines that each slope their own way (a curled spread): taken as square.
        let mut curled = Vec::new();
        for (k, slope) in [0.03, -0.01, 0.05, 0.0, -0.03, 0.02]
            .into_iter()
            .enumerate()
        {
            let top = 100 + 60 * k as i32;
            for j in 0..5 {
                let left = 100 * j;
                let drop = (slope * f64::from(left)) as i32;
                let mut w = word("w", left, top + drop, left + 80, top + drop + 30);
                w.line = Some(k as u32);
                curled.push(w);
            }
        }
        assert_eq!(page_skew(&curled, &group_lines(&curled)), 0.0);
    }

    #[test]
    fn rows_join_a_label_and_its_amount_but_not_stacked_lines() {
        let mut words = vec![
            word("Monthly", 100, 100, 220, 140),
            word("credit", 230, 100, 330, 140),
            word("£123.45", 900, 102, 1020, 142),
            word("Net", 100, 160, 160, 200),
            word("£120.00", 900, 162, 1020, 202),
        ];
        for (w, id) in words.iter_mut().zip([0, 0, 1, 2, 3]) {
            w.line = Some(id);
        }
        // The recogniser gives four lines (two column blocks); two rows come out, each with
        // its label before its amount, top row first.
        let rows = merge_rows(&words, group_lines(&words));
        assert_eq!(rows, vec![vec![0, 1, 2], vec![3, 4]]);
        // A reference code running up the margin spans every row and joins none.
        let mut margin = words.clone();
        margin.push(word("REF0001", 10, 60, 40, 400));
        margin[5].line = Some(4);
        let rows = merge_rows(&margin, group_lines(&margin));
        assert_eq!(rows, vec![vec![5], vec![0, 1, 2], vec![3, 4]]);
        // Lines that overlap horizontally never join, however close vertically.
        let mut stacked = vec![word("a", 100, 100, 200, 140), word("b", 150, 125, 250, 165)];
        stacked[0].line = Some(0);
        stacked[1].line = Some(1);
        assert_eq!(
            merge_rows(&stacked, group_lines(&stacked)),
            vec![vec![0], vec![1]]
        );
    }

    #[test]
    fn groups_words_into_lines_in_reading_order() {
        let words = vec![
            word("c", 300, 100, 350, 150),
            word("B", 0, 300, 50, 350),
            word("a", 0, 102, 60, 148),
            word("b", 100, 98, 160, 152),
        ];
        let lines = group_lines(&words);
        assert_eq!(lines, vec![vec![2, 3, 0], vec![1]]);
    }

    #[test]
    fn hex_string_is_utf16be() {
        assert_eq!(hex_string("A€"), ("<004120AC>".into(), 2));
        assert_eq!(hex_string("😀").1, 2); // surrogate pair
    }

    #[test]
    fn scaling_fills_the_box() {
        // 2 glyphs × 10 pt × 0.5 = 10 pt natural; a 20 pt box needs 200 %.
        assert!((scaling(20.0, 10.0, 2) - 200.0).abs() < 1e-9);
    }

    #[test]
    fn content_has_image_then_invisible_text_with_spaces() {
        let page = Page {
            index: 0,
            image_width_px: 720,
            image_height_px: 720,
            words: vec![
                word("Hello", 72, 72, 216, 108),
                word("world", 240, 72, 384, 108),
            ],
        };
        let size = PageSize {
            width: 720.0,
            height: 720.0,
        };
        let (content, has_text) = page_content(&page, Placement::full(size), 72.0);
        assert!(has_text);
        let content = String::from_utf8(content).unwrap();
        assert!(content.starts_with("q 720.000 0 0 720.000 0.000 0.000 cm /Im0 Do Q\nBT\n3 Tr\n"));
        assert!(content.contains("<00480065006C006C006F> Tj"));
        assert!(content.contains("<0020> Tj"));
        assert!(content.contains("<0077006F0072006C0064> Tj"));
        // Baseline of "Hello": 720 - 108 = 612; font size 36; x 72; width 144 over 5 glyphs.
        assert!(content.contains("/F1 36.000 Tf 160.000 Tz 1 0 0 1 72.000 612.000 Tm"));
        assert!(content.ends_with("ET\n"));
    }

    #[test]
    fn page_without_words_has_only_the_image() {
        let page = Page {
            index: 0,
            image_width_px: 10,
            image_height_px: 10,
            words: vec![],
        };
        let (content, has_text) = page_content(
            &page,
            Placement::full(PageSize {
                width: 10.0,
                height: 10.0,
            }),
            72.0,
        );
        assert!(!has_text);
        assert!(!String::from_utf8(content).unwrap().contains("BT"));
    }
}

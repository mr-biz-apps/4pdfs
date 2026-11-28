//! The versioned OCR payload exchanged between the Android side and the PDF engine.
//!
//! Coordinates are image pixels with the origin at the top left, as ML Kit reports
//! `Text.Element` bounding boxes. Boxes are word level.

use serde::{Deserialize, Serialize};

use crate::Error;

/// The only payload version this build understands.
pub const SUPPORTED_VERSION: u32 = 1;

/// OCR results for a whole scan: one entry per page.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct OcrPayload {
    pub version: u32,
    pub pages: Vec<Page>,
}

/// One scanned page: its image size and the recognised words.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Page {
    pub index: usize,
    pub image_width_px: u32,
    pub image_height_px: u32,
    #[serde(default)]
    pub words: Vec<Word>,
}

/// One recognised word and its pixel bounding box (`right` and `bottom` exclusive-ish edges).
///
/// `line` and `block` are the recogniser's own grouping (ML Kit's `Text.Line` and
/// `Text.TextBlock`), numbered per page in its reading order. When every word of a page
/// carries a `line`, the text layer keeps those lines instead of inferring them from the
/// boxes, which is what keeps sloped lines on a curled page in order. Older payloads
/// without them still work.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Word {
    pub text: String,
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub line: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub block: Option<u32>,
}

#[derive(Deserialize)]
struct VersionOnly {
    version: u32,
}

/// Parse the JSON payload, rejecting unknown versions with a clear error.
pub fn parse(json: &str) -> Result<OcrPayload, Error> {
    let VersionOnly { version } =
        serde_json::from_str(json).map_err(|e| Error::Payload(e.to_string()))?;
    if version != SUPPORTED_VERSION {
        return Err(Error::UnsupportedVersion {
            found: version,
            supported: SUPPORTED_VERSION,
        });
    }
    let payload: OcrPayload =
        serde_json::from_str(json).map_err(|e| Error::Payload(e.to_string()))?;
    payload.validate()?;
    Ok(payload)
}

impl OcrPayload {
    /// Check version, page order and image sizes. Word boxes are tolerated when slightly
    /// out of bounds (they are clamped when drawn), but every page must have a positive size.
    pub fn validate(&self) -> Result<(), Error> {
        if self.version != SUPPORTED_VERSION {
            return Err(Error::UnsupportedVersion {
                found: self.version,
                supported: SUPPORTED_VERSION,
            });
        }
        for (i, page) in self.pages.iter().enumerate() {
            if page.index != i {
                return Err(Error::Page {
                    index: page.index,
                    message: format!("expected index {i} (pages must be in order from 0)"),
                });
            }
            if page.image_width_px == 0 || page.image_height_px == 0 {
                return Err(Error::Page {
                    index: page.index,
                    message: "image size must be positive".into(),
                });
            }
        }
        Ok(())
    }
}

impl Word {
    /// The box clamped to the image and normalised so `left < right` and `top < bottom`.
    /// `None` when nothing usable remains (empty text or a degenerate box).
    pub fn clamped(&self, image_width_px: u32, image_height_px: u32) -> Option<Word> {
        if self.text.trim().is_empty() {
            return None;
        }
        let w = i32::try_from(image_width_px).unwrap_or(i32::MAX);
        let h = i32::try_from(image_height_px).unwrap_or(i32::MAX);
        let left = self.left.min(self.right).clamp(0, w);
        let right = self.left.max(self.right).clamp(0, w);
        let top = self.top.min(self.bottom).clamp(0, h);
        let bottom = self.top.max(self.bottom).clamp(0, h);
        if right <= left || bottom <= top {
            return None;
        }
        Some(Word {
            text: self.text.clone(),
            left,
            top,
            right,
            bottom,
            line: self.line,
            block: self.block,
        })
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]
mod tests {
    use super::*;

    const SAMPLE: &str = r#"{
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
    }"#;

    #[test]
    fn parses_the_spec_example() {
        let p = parse(SAMPLE).unwrap();
        assert_eq!(p.version, 1);
        assert_eq!(p.pages.len(), 1);
        assert_eq!(p.pages[0].words[0].text, "Invoice");
        assert_eq!(p.pages[0].words[0].bottom, 392);
    }

    #[test]
    fn rejects_unknown_version() {
        let json = SAMPLE.replacen("\"version\": 1", "\"version\": 2", 1);
        match parse(&json) {
            Err(Error::UnsupportedVersion {
                found: 2,
                supported: 1,
            }) => {}
            other => panic!("expected UnsupportedVersion, got {other:?}"),
        }
    }

    #[test]
    fn rejects_malformed_json() {
        assert!(matches!(parse("{"), Err(Error::Payload(_))));
        assert!(matches!(parse(r#"{"version":1}"#), Err(Error::Payload(_))));
    }

    #[test]
    fn rejects_out_of_order_pages() {
        let json = SAMPLE.replacen("\"index\": 0", "\"index\": 1", 1);
        assert!(matches!(parse(&json), Err(Error::Page { index: 1, .. })));
    }

    #[test]
    fn line_ids_are_optional_and_round_trip() {
        let json = SAMPLE.replacen(
            r#""bottom": 392 }"#,
            r#""bottom": 392, "line": 3, "block": 1 }"#,
            1,
        );
        let p = parse(&json).unwrap();
        assert_eq!(
            (p.pages[0].words[0].line, p.pages[0].words[0].block),
            (Some(3), Some(1))
        );
        let p = parse(SAMPLE).unwrap();
        assert_eq!(p.pages[0].words[0].line, None);
        let back = serde_json::to_string(&p.pages[0].words[0]).unwrap();
        assert!(!back.contains("line"), "{back}");
    }

    #[test]
    fn ignores_unknown_fields_for_forward_compatibility() {
        let json = SAMPLE.replacen("\"version\": 1,", "\"version\": 1, \"extra\": true,", 1);
        assert!(parse(&json).is_ok());
    }

    #[test]
    fn clamps_and_normalises_boxes() {
        let w = Word {
            text: "x".into(),
            left: 50,
            top: -5,
            right: 10,
            bottom: 20,
            ..Word::default()
        };
        let c = w.clamped(100, 100).unwrap();
        assert_eq!((c.left, c.top, c.right, c.bottom), (10, 0, 50, 20));
        let empty = Word {
            text: "  ".into(),
            left: 0,
            top: 0,
            right: 10,
            bottom: 10,
            ..Word::default()
        };
        assert!(empty.clamped(100, 100).is_none());
        let flat = Word {
            text: "x".into(),
            left: 0,
            top: 10,
            right: 10,
            bottom: 10,
            ..Word::default()
        };
        assert!(flat.clamped(100, 100).is_none());
        let outside = Word {
            text: "x".into(),
            left: 200,
            top: 0,
            right: 300,
            bottom: 10,
            ..Word::default()
        };
        assert!(outside.clamped(100, 100).is_none());
    }
}

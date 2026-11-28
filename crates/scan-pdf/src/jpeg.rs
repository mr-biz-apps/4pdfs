//! Just enough JPEG parsing to read the frame size from the SOF marker.

/// Pixel `(width, height)` from the first start-of-frame marker.
pub fn dimensions(bytes: &[u8]) -> Result<(u32, u32), String> {
    if bytes.len() < 4 || bytes[0] != 0xFF || bytes[1] != 0xD8 {
        return Err("not a JPEG (missing SOI marker)".into());
    }
    let mut i = 2;
    while i + 4 <= bytes.len() {
        if bytes[i] != 0xFF {
            return Err(format!("marker expected at byte {i}"));
        }
        let marker = bytes[i + 1];
        // Fill bytes before a marker are allowed.
        if marker == 0xFF {
            i += 1;
            continue;
        }
        // Standalone markers carry no length.
        if matches!(marker, 0x01 | 0xD0..=0xD9) {
            i += 2;
            continue;
        }
        let len = usize::from(u16::from_be_bytes([bytes[i + 2], bytes[i + 3]]));
        if len < 2 {
            return Err(format!("bad segment length at byte {i}"));
        }
        let is_sof = matches!(marker, 0xC0..=0xC3 | 0xC5..=0xC7 | 0xC9..=0xCB | 0xCD..=0xCF);
        if is_sof {
            let seg = bytes
                .get(i + 4..i + 2 + len)
                .ok_or("truncated SOF segment")?;
            if seg.len() < 5 {
                return Err("short SOF segment".into());
            }
            let height = u32::from(u16::from_be_bytes([seg[1], seg[2]]));
            let width = u32::from(u16::from_be_bytes([seg[3], seg[4]]));
            if width == 0 || height == 0 {
                return Err("SOF reports a zero dimension".into());
            }
            return Ok((width, height));
        }
        if marker == 0xDA {
            break; // start of scan without a frame header
        }
        i += 2 + len;
    }
    Err("no SOF marker found".into())
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]
mod tests {
    use super::*;

    fn tiny_jpeg(width: u16, height: u16) -> Vec<u8> {
        let mut v = vec![0xFF, 0xD8];
        // APP0 with 2 bytes of payload.
        v.extend_from_slice(&[0xFF, 0xE0, 0x00, 0x04, 0x4A, 0x46]);
        // SOF0: length 11, precision 8, height, width, 1 component.
        v.extend_from_slice(&[0xFF, 0xC0, 0x00, 0x0B, 0x08]);
        v.extend_from_slice(&height.to_be_bytes());
        v.extend_from_slice(&width.to_be_bytes());
        v.extend_from_slice(&[0x01, 0x01, 0x11, 0x00]);
        v.extend_from_slice(&[0xFF, 0xD9]);
        v
    }

    #[test]
    fn reads_sof_dimensions() {
        assert_eq!(dimensions(&tiny_jpeg(640, 480)).unwrap(), (640, 480));
    }

    #[test]
    fn rejects_non_jpeg() {
        assert!(dimensions(b"%PDF-1.7").is_err());
        assert!(dimensions(&[0xFF, 0xD8, 0xFF, 0xD9]).is_err());
    }
}

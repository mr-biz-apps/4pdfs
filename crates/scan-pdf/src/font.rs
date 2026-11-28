//! The invisible text layer's font: a minimal embedded Type0 font (Identity-H) over a
//! glyphless TrueType program, in the style of Tesseract's GlyphLessFont.
//!
//! Every CID is a UTF-16 code unit of the text, every CID maps to the single empty glyph, all
//! glyphs share one advance, and a ToUnicode CMap maps CIDs back to Unicode. That makes any
//! text searchable and copyable without embedding a real font, and nothing is ever drawn
//! because the layer uses text render mode 3.

use pdfcraft_cos::{Dict, Document, ObjRef, Object, PdfString, Stream};

/// Advance of every glyph in 1/1000 text space units (`/DW`).
pub const ADVANCE: u16 = 500;

/// Font resource name used in page content streams.
pub const RESOURCE_NAME: &str = "F1";

const UNITS_PER_EM: u16 = 1000;
const BASE_FONT: &str = "GlyphLessFont";

fn u16be(v: &mut Vec<u8>, x: u16) {
    v.extend_from_slice(&x.to_be_bytes());
}

fn i16be(v: &mut Vec<u8>, x: i16) {
    v.extend_from_slice(&x.to_be_bytes());
}

fn u32be(v: &mut Vec<u8>, x: u32) {
    v.extend_from_slice(&x.to_be_bytes());
}

/// TrueType table checksum: the big-endian u32 sum over the zero-padded table.
fn checksum(data: &[u8]) -> u32 {
    data.chunks(4).fold(0u32, |sum, chunk| {
        let mut w = [0u8; 4];
        w[..chunk.len()].copy_from_slice(chunk);
        sum.wrapping_add(u32::from_be_bytes(w))
    })
}

fn cmap_table() -> Vec<u8> {
    let mut t = Vec::with_capacity(36);
    u16be(&mut t, 0); // version
    u16be(&mut t, 1); // numTables
    u16be(&mut t, 3); // platform: Windows
    u16be(&mut t, 1); // encoding: Unicode BMP
    u32be(&mut t, 12); // subtable offset
    // Format 4 with the single mandatory 0xFFFF segment, mapping to glyph 0.
    u16be(&mut t, 4); // format
    u16be(&mut t, 24); // length
    u16be(&mut t, 0); // language
    u16be(&mut t, 2); // segCountX2
    u16be(&mut t, 2); // searchRange
    u16be(&mut t, 0); // entrySelector
    u16be(&mut t, 0); // rangeShift
    u16be(&mut t, 0xFFFF); // endCode[0]
    u16be(&mut t, 0); // reservedPad
    u16be(&mut t, 0xFFFF); // startCode[0]
    u16be(&mut t, 1); // idDelta[0]
    u16be(&mut t, 0); // idRangeOffset[0]
    t
}

fn head_table() -> Vec<u8> {
    let mut t = Vec::with_capacity(54);
    u32be(&mut t, 0x0001_0000); // version
    u32be(&mut t, 0x0001_0000); // fontRevision
    u32be(&mut t, 0); // checkSumAdjustment, patched after assembly
    u32be(&mut t, 0x5F0F_3CF5); // magicNumber
    u16be(&mut t, 0x0003); // flags: baseline at y=0, lsb at x=0
    u16be(&mut t, UNITS_PER_EM);
    t.extend_from_slice(&[0; 8]); // created
    t.extend_from_slice(&[0; 8]); // modified
    for _ in 0..4 {
        i16be(&mut t, 0); // xMin yMin xMax yMax
    }
    u16be(&mut t, 0); // macStyle
    u16be(&mut t, 8); // lowestRecPPEM
    i16be(&mut t, 2); // fontDirectionHint
    i16be(&mut t, 0); // indexToLocFormat: short offsets
    i16be(&mut t, 0); // glyphDataFormat
    t
}

fn hhea_table() -> Vec<u8> {
    let mut t = Vec::with_capacity(36);
    u32be(&mut t, 0x0001_0000);
    i16be(&mut t, 1000); // ascender
    i16be(&mut t, 0); // descender
    i16be(&mut t, 0); // lineGap
    u16be(&mut t, ADVANCE); // advanceWidthMax
    for _ in 0..3 {
        i16be(&mut t, 0); // minLeftSideBearing, minRightSideBearing, xMaxExtent
    }
    i16be(&mut t, 1); // caretSlopeRise
    i16be(&mut t, 0); // caretSlopeRun
    i16be(&mut t, 0); // caretOffset
    for _ in 0..4 {
        i16be(&mut t, 0); // reserved
    }
    i16be(&mut t, 0); // metricDataFormat
    u16be(&mut t, 1); // numberOfHMetrics
    t
}

fn hmtx_table() -> Vec<u8> {
    let mut t = Vec::with_capacity(4);
    u16be(&mut t, ADVANCE);
    i16be(&mut t, 0);
    t
}

fn loca_table() -> Vec<u8> {
    // One glyph of zero length: offsets [0, 0].
    vec![0, 0, 0, 0]
}

fn maxp_table() -> Vec<u8> {
    let mut t = Vec::with_capacity(32);
    u32be(&mut t, 0x0001_0000);
    u16be(&mut t, 1); // numGlyphs
    let rest: [u16; 13] = [0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0];
    for x in rest {
        u16be(&mut t, x);
    }
    t
}

fn post_table() -> Vec<u8> {
    let mut t = Vec::with_capacity(32);
    u32be(&mut t, 0x0003_0000); // no glyph names
    t.extend_from_slice(&[0; 28]);
    t
}

/// The complete glyphless TrueType program: one empty glyph, 1000 units per em.
pub fn glyphless_truetype() -> Vec<u8> {
    // Tags must be sorted for binary search by readers.
    let tables: [(&[u8; 4], Vec<u8>); 8] = [
        (b"cmap", cmap_table()),
        (b"glyf", Vec::new()),
        (b"head", head_table()),
        (b"hhea", hhea_table()),
        (b"hmtx", hmtx_table()),
        (b"loca", loca_table()),
        (b"maxp", maxp_table()),
        (b"post", post_table()),
    ];
    let n = tables.len();
    let header_len = 12 + 16 * n;

    let mut body = Vec::new();
    let mut records = Vec::with_capacity(16 * n);
    let mut head_offset = 0;
    for (tag, data) in &tables {
        let offset = header_len + body.len();
        if *tag == b"head" {
            head_offset = offset;
        }
        let mut padded = data.clone();
        while !padded.len().is_multiple_of(4) {
            padded.push(0);
        }
        records.extend_from_slice(*tag);
        u32be(&mut records, checksum(&padded));
        u32be(&mut records, offset as u32);
        u32be(&mut records, data.len() as u32);
        body.extend_from_slice(&padded);
    }

    let mut font = Vec::with_capacity(header_len + body.len());
    u32be(&mut font, 0x0001_0000); // sfnt version: TrueType outlines
    u16be(&mut font, n as u16);
    // searchRange = 16 * largest power of two <= n; entrySelector = log2 of it; rangeShift.
    let pow = (n as u16).next_power_of_two() / if n.is_power_of_two() { 1 } else { 2 };
    u16be(&mut font, pow * 16);
    u16be(&mut font, pow.trailing_zeros() as u16);
    u16be(&mut font, (n as u16) * 16 - pow * 16);
    font.extend_from_slice(&records);
    font.extend_from_slice(&body);

    let adjustment = 0xB1B0_AFBAu32.wrapping_sub(checksum(&font));
    font[head_offset + 8..head_offset + 12].copy_from_slice(&adjustment.to_be_bytes());
    font
}

/// ToUnicode CMap: every 2-byte CID is its own UTF-16 code unit.
fn to_unicode_cmap() -> &'static str {
    "/CIDInit /ProcSet findresource begin\n\
     12 dict begin\n\
     begincmap\n\
     /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n\
     /CMapName /Adobe-Identity-UCS def\n\
     /CMapType 2 def\n\
     1 begincodespacerange\n\
     <0000> <FFFF>\n\
     endcodespacerange\n\
     1 beginbfrange\n\
     <0000> <FFFF> <0000>\n\
     endbfrange\n\
     endcmap\n\
     CMapName currentdict /CMap defineresource pop\n\
     end\n\
     end\n"
}

/// Add the Type0 font and everything it references to `doc`; returns the font object to put
/// under the page's `/Resources /Font /F1`.
pub fn add_font(doc: &mut Document) -> ObjRef {
    let program = glyphless_truetype();
    let mut ff = Dict::new();
    ff.set(b"Length1".to_vec(), Object::Int(program.len() as i64));
    let font_file = doc.add(Object::Stream(Stream::flate(ff, &program)));

    let mut desc = Dict::new();
    desc.set(b"Type".to_vec(), Object::name("FontDescriptor"));
    desc.set(b"FontName".to_vec(), Object::name(BASE_FONT));
    desc.set(b"Flags".to_vec(), Object::Int(5)); // fixed pitch, symbolic
    desc.set(
        b"FontBBox".to_vec(),
        Object::Array(vec![
            0.into(),
            0.into(),
            i64::from(ADVANCE).into(),
            1000.into(),
        ]),
    );
    desc.set(b"ItalicAngle".to_vec(), Object::Int(0));
    desc.set(b"Ascent".to_vec(), Object::Int(1000));
    // Poppler ignores a zero descent and substitutes its default, so use the smallest
    // non-zero value: the box then spans exactly [baseline, baseline + size].
    desc.set(b"Descent".to_vec(), Object::Int(-1));
    desc.set(b"CapHeight".to_vec(), Object::Int(1000));
    desc.set(b"StemV".to_vec(), Object::Int(80));
    desc.set(b"FontFile2".to_vec(), Object::Ref(font_file));
    let descriptor = doc.add(desc);

    // All 65536 CIDs map to glyph 0; 128 KiB of zeros compress to a few bytes.
    let cid_to_gid = doc.add(Object::Stream(Stream::flate(
        Dict::new(),
        &vec![0u8; 131_072],
    )));

    let mut sysinfo = Dict::new();
    sysinfo.set(b"Registry".to_vec(), PdfString::literal(b"Adobe".to_vec()));
    sysinfo.set(
        b"Ordering".to_vec(),
        PdfString::literal(b"Identity".to_vec()),
    );
    sysinfo.set(b"Supplement".to_vec(), Object::Int(0));

    let mut cid = Dict::new();
    cid.set(b"Type".to_vec(), Object::name("Font"));
    cid.set(b"Subtype".to_vec(), Object::name("CIDFontType2"));
    cid.set(b"BaseFont".to_vec(), Object::name(BASE_FONT));
    cid.set(b"CIDSystemInfo".to_vec(), Object::Dict(sysinfo));
    cid.set(b"FontDescriptor".to_vec(), Object::Ref(descriptor));
    cid.set(b"DW".to_vec(), Object::Int(i64::from(ADVANCE)));
    cid.set(b"CIDToGIDMap".to_vec(), Object::Ref(cid_to_gid));
    let descendant = doc.add(cid);

    let to_unicode = doc.add(Object::Stream(Stream::flate(
        Dict::new(),
        to_unicode_cmap().as_bytes(),
    )));

    let mut type0 = Dict::new();
    type0.set(b"Type".to_vec(), Object::name("Font"));
    type0.set(b"Subtype".to_vec(), Object::name("Type0"));
    type0.set(b"BaseFont".to_vec(), Object::name(BASE_FONT));
    type0.set(b"Encoding".to_vec(), Object::name("Identity-H"));
    type0.set(
        b"DescendantFonts".to_vec(),
        Object::Array(vec![Object::Ref(descendant)]),
    );
    type0.set(b"ToUnicode".to_vec(), Object::Ref(to_unicode));
    doc.add(type0)
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]
mod tests {
    use super::*;

    #[test]
    fn truetype_program_is_well_formed() {
        let f = glyphless_truetype();
        assert_eq!(&f[0..4], &[0, 1, 0, 0]);
        assert_eq!(u16::from_be_bytes([f[4], f[5]]), 8);
        assert_eq!(u16::from_be_bytes([f[6], f[7]]), 128); // searchRange
        assert_eq!(u16::from_be_bytes([f[8], f[9]]), 3); // entrySelector
        assert_eq!(u16::from_be_bytes([f[10], f[11]]), 0); // rangeShift
        // Table records are sorted by tag.
        let tags: Vec<&[u8]> = (0..8).map(|i| &f[12 + 16 * i..16 + 16 * i]).collect();
        let mut sorted = tags.clone();
        sorted.sort();
        assert_eq!(tags, sorted);
        // With checkSumAdjustment in place the whole file sums to the magic value.
        assert_eq!(checksum(&f), 0xB1B0_AFBA);
        // Every table checksum matches its record.
        for i in 0..8 {
            let r = &f[12 + 16 * i..28 + 16 * i];
            let sum = u32::from_be_bytes([r[4], r[5], r[6], r[7]]);
            let off = u32::from_be_bytes([r[8], r[9], r[10], r[11]]) as usize;
            let len = u32::from_be_bytes([r[12], r[13], r[14], r[15]]) as usize;
            let mut data = f[off..off + len].to_vec();
            if &r[0..4] == b"head" {
                data[8..12].copy_from_slice(&[0; 4]);
            }
            while !data.len().is_multiple_of(4) {
                data.push(0);
            }
            assert_eq!(
                checksum(&data),
                sum,
                "table {}",
                String::from_utf8_lossy(&r[0..4])
            );
        }
    }

    #[test]
    fn font_objects_are_added_to_the_document() {
        let mut doc = Document::new_empty();
        let font = add_font(&mut doc);
        let obj = doc.get(font);
        let d = obj.as_dict().unwrap();
        assert_eq!(d.name(b"Subtype"), Some(&b"Type0"[..]));
        assert_eq!(d.name(b"Encoding"), Some(&b"Identity-H"[..]));
        assert!(d.reference(b"ToUnicode").is_some());
    }
}

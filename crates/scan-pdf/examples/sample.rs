//! Write the sample searchable PDF from the test fixture:
//! `cargo run -p scan-pdf --example sample -- samples/sample-searchable.pdf`

use std::fs;
use std::path::Path;

use scan_pdf::{Options, PagePolicy, payload, write_searchable_pdf};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let out = std::env::args()
        .nth(1)
        .unwrap_or_else(|| "sample-searchable.pdf".into());
    let fixtures = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures");
    let jpeg = fs::read(fixtures.join("page.jpg"))?;
    let ocr = payload::parse(&fs::read_to_string(fixtures.join("page.json"))?)?;
    let opts = Options {
        page: PagePolicy::Dpi(150.0),
        title: Some("Sample searchable scan".into()),
        ..Options::default()
    };
    write_searchable_pdf(Path::new(&out), &[jpeg], &ocr, &opts)?;
    println!("wrote {out}");
    Ok(())
}

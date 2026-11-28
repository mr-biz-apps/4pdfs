//! Build a searchable PDF from a raw-capture folder (`page-N.jpg` + `ocr.json`, as the app's
//! "Raw captures" and "Save originals" write them), with the same options JSON the app sends:
//! `cargo run -p scan-jni --example raw2pdf -- <folder> <out.pdf> ['{"page_size":"A3"}']`

use std::fs;
use std::path::Path;

use fourpdfs::{BuildOptions, build, describe};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = std::env::args().collect();
    let (dir, out) = match args.as_slice() {
        [_, dir, out, ..] => (Path::new(dir), Path::new(out)),
        _ => return Err("usage: raw2pdf <folder> <out.pdf> [options-json]".into()),
    };
    let options = BuildOptions::parse(args.get(3).map_or("{}", String::as_str))?;
    let ocr_json = fs::read_to_string(dir.join("ocr.json"))?;
    let mut pages = Vec::new();
    for i in 0.. {
        let p = dir.join(format!("page-{i}.jpg"));
        if !p.is_file() {
            break;
        }
        pages.push(fs::read(p)?);
    }
    let d = describe(pages.len(), &ocr_json, &options)?;
    let built = build(&pages, &ocr_json, &options)?;
    fs::write(out, &built.pdf)?;
    println!(
        "{}: {} capture(s) -> {} page(s), {} words, {} bytes",
        out.display(),
        d.captures,
        built.pdf_pages,
        d.words,
        built.pdf.len()
    );
    Ok(())
}

//! PDF assembly on `pdfcraft-cos` (object model and writer) and `pdfcraft-create` (JPEG
//! embedding with DCTDecode passthrough).

use pdfcraft_cos::{Dict, Document, ObjRef, Object, PdfString, SaveOptions, Stream, write_full};

use crate::Error;
use crate::font;
use crate::geometry::{MAX_PAGE_SIDE_PT, PageSize};
use crate::imaging::PageImage;
use crate::layer::IMAGE_NAME;

const PRODUCER: &str = concat!("scan-pdf ", env!("CARGO_PKG_VERSION"));

/// Accumulates pages, then serialises the document.
pub struct Builder {
    doc: Document,
    pages: ObjRef,
    /// The glyphless font, added with the first page that has text: a scan without OCR
    /// carries no font and no text resources at all.
    font: Option<ObjRef>,
}

impl Builder {
    pub fn new(title: Option<&str>, created: Option<&str>) -> Result<Self, Error> {
        let mut doc = Document::new_empty();
        let pages = doc
            .root()
            .and_then(|r| doc.get(r).as_dict().and_then(|d| d.reference(b"Pages")))
            .ok_or_else(|| Error::Pdf("new document has no page tree".into()))?;

        let mut info = Dict::new();
        if let Some(t) = title {
            info.set(b"Title".to_vec(), PdfString::text(t));
        }
        info.set(b"Producer".to_vec(), PdfString::text(PRODUCER));
        if let Some(d) = created {
            info.set(b"CreationDate".to_vec(), PdfString::text(d));
            info.set(b"ModDate".to_vec(), PdfString::text(d));
        }
        let info = doc.add(info);
        doc.trailer_mut().set(b"Info".to_vec(), Object::Ref(info));

        Ok(Self {
            doc,
            pages,
            font: None,
        })
    }

    /// Append a page whose image is `image` (`width_px` × `height_px`) and whose content
    /// stream is `content`; `has_text` when that stream draws a text layer.
    #[allow(clippy::too_many_arguments)]
    pub fn add_page(
        &mut self,
        index: usize,
        image: &PageImage,
        width_px: u32,
        height_px: u32,
        size: PageSize,
        content: &[u8],
        has_text: bool,
    ) -> Result<(), Error> {
        if !(size.width.is_finite() && size.height.is_finite())
            || size.width < 3.0
            || size.height < 3.0
            || size.width > MAX_PAGE_SIDE_PT
            || size.height > MAX_PAGE_SIDE_PT
        {
            return Err(Error::Page {
                index,
                message: format!(
                    "page size {:.1}x{:.1} pt is out of range",
                    size.width, size.height
                ),
            });
        }
        let image = match image {
            PageImage::Jpeg(jpeg) => {
                let name = format!("page-{index}.jpg");
                pdfcraft_create::image_xobject(&mut self.doc, &name, jpeg)
                    .map_err(|e| Error::Image {
                        index,
                        message: e.to_string(),
                    })?
                    .0
            }
            PageImage::Bilevel { g4 } => {
                let mut parms = Dict::new();
                parms.set(b"K".to_vec(), Object::Int(-1));
                parms.set(b"Columns".to_vec(), Object::Int(i64::from(width_px)));
                parms.set(b"Rows".to_vec(), Object::Int(i64::from(height_px)));
                let mut d = Dict::new();
                d.set(b"Type".to_vec(), Object::name("XObject"));
                d.set(b"Subtype".to_vec(), Object::name("Image"));
                d.set(b"Width".to_vec(), Object::Int(i64::from(width_px)));
                d.set(b"Height".to_vec(), Object::Int(i64::from(height_px)));
                d.set(b"ColorSpace".to_vec(), Object::name("DeviceGray"));
                d.set(b"BitsPerComponent".to_vec(), Object::Int(1));
                d.set(b"Filter".to_vec(), Object::name("CCITTFaxDecode"));
                d.set(b"DecodeParms".to_vec(), Object::Dict(parms));
                self.doc
                    .add(Object::Stream(Stream::from_raw(d, g4.clone())))
            }
        };

        let mut xobjects = Dict::new();
        xobjects.set(IMAGE_NAME.as_bytes().to_vec(), Object::Ref(image));
        let mut resources = Dict::new();
        resources.set(b"XObject".to_vec(), Object::Dict(xobjects));
        let mut procs = vec![Object::name("PDF")];
        if has_text {
            let font = match self.font {
                Some(f) => f,
                None => *self.font.insert(font::add_font(&mut self.doc)),
            };
            let mut fonts = Dict::new();
            fonts.set(font::RESOURCE_NAME.as_bytes().to_vec(), Object::Ref(font));
            resources.set(b"Font".to_vec(), Object::Dict(fonts));
            procs.push(Object::name("Text"));
        }
        procs.push(Object::name("ImageC"));
        resources.set(b"ProcSet".to_vec(), Object::Array(procs));

        let contents = self
            .doc
            .add(Object::Stream(Stream::flate(Dict::new(), content)));

        let mut page = Dict::new();
        page.set(b"Type".to_vec(), Object::name("Page"));
        page.set(b"Parent".to_vec(), Object::Ref(self.pages));
        page.set(
            b"MediaBox".to_vec(),
            Object::Array(vec![
                0.into(),
                0.into(),
                Object::Real(size.width),
                Object::Real(size.height),
            ]),
        );
        page.set(b"Resources".to_vec(), Object::Dict(resources));
        page.set(b"Contents".to_vec(), Object::Ref(contents));
        let page = self.doc.add(page);

        self.doc
            .update_dict(self.pages, |d| {
                let mut kids = d
                    .get(b"Kids")
                    .and_then(|k| k.as_array().cloned())
                    .unwrap_or_default();
                kids.push(Object::Ref(page));
                d.set(b"Count".to_vec(), Object::Int(kids.len() as i64));
                d.set(b"Kids".to_vec(), Object::Array(kids));
            })
            .map_err(|e| Error::Pdf(e.to_string()))
    }

    /// Serialise as a complete file with a classic cross-reference table, which every reader
    /// accepts (object streams are off on purpose).
    pub fn finish(self) -> Result<Vec<u8>, Error> {
        let opts = SaveOptions {
            object_streams: false,
            ..SaveOptions::default()
        };
        write_full(&self.doc, &opts).map_err(|e| Error::Pdf(e.to_string()))
    }
}

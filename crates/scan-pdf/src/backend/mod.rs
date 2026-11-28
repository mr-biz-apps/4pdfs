//! The PDF object backend, kept behind this module so it can be swapped (pdfcraft today,
//! lopdf as the fallback named in the spec).

mod pdfcraft;

pub use pdfcraft::Builder;

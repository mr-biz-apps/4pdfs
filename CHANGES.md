# Changes

What changed in each release, what was knowingly left undone and why, and how each claim was
checked. Written for someone reading this repository from outside it.

Three parts per release, every time:

- **Fixed** — one line per defect, in terms of what you would have seen.
- **Deliberately left** — each known issue with its reason. Most changelogs omit this part; it is
  the part worth reading.
- **Verified how** — unit tests, instrumented tests, or measured on a device. A claim here should
  not read stronger than its evidence, so where something was only reasoned about from the source,
  it says so.

This file starts at 0.3.9. Earlier releases are described in the release notes under `play/`.

---

## 0.3.9 (12) — 29 November 2026

Everything since 0.3.5 (8), the previous released build. Versions 0.3.6, 0.3.7 and 0.3.8 were
built and signed but never released: 0.3.6 was held because a review found it had made the
picked-folder write worse than 0.3.5, 0.3.7 because its notes overstated what it had fixed, and
0.3.8 because 0.3.9's fixes arrived before it was uploaded.

### Fixed

- **A scan that failed left its pages on your device with no way to see or remove them.** If the
  text recognition or the PDF build failed, the captured pages stayed on disk under an id the
  library would not list — no card, no *Discard*, no way to clear them short of clearing the app's
  storage. They are now removed the next time the library opens.
- **A scan that failed part way also left page copies in the app's cache**, and nothing ever
  removed them. Measured at 2.33 MB of whole page images left behind by a failure at page 3 of 5.
- **Long scans were allowed past what the device could build.** The scanner accepted up to 500
  pages on any phone, while the PDF is built with every page in memory at once — so a long scan
  failed *after* you had photographed every page. The limit now comes from the device's own memory
  when you press *Scan*, between 20 and 500.
- **Running out of memory now says so.** It used to read "Could not build the PDF:" followed by
  nothing, because an out-of-memory error carries no message.
- **Discarding a scan could report success without having deleted anything.** The internal library
  never checked whether a delete had worked. *Discard* now removes the pages, then the PDF, then
  the record, stops at the first file it cannot remove, and tells you — leaving the scan listed so
  you can try again, rather than leaving an unreachable copy of a document you were told was gone.
- **Writing to a folder you chose could lose the file.** The replacement write now reads the folder
  to see what actually happened instead of inferring it, and checks whether the folder supports
  renaming before deleting anything. A provider without rename support falls back to the older
  in-place write: worse than the safe route, and far better than losing the document.
- **Three crashes**: renaming a scan, changing a scan's page size, and moving the library out of a
  folder that cannot be read. The app now reports that the change did not take.
- **An exported scan left a complete copy in the cache** that nothing deleted, which made the
  privacy policy's sentence about *Discard* untrue for anyone who exported before discarding.
- **Exporting lost the file if the screen rotated**, leaving you with the empty file the system
  picker had already created.
- **Renaming a scan rewrote its record on every keystroke** — in a chosen folder, a delete and
  rename per character, with a window in which the scan was not in the library at all. It now
  saves once, when you finish.
- **The quality slider wrote to storage on every tick** — 26 writes for one drag, now one.
- **Deleting a cached page copy followed the path it was given.** It is now refused unless the file
  really is inside the app's own cache directory; the previous code was measured deleting five
  files placed outside it.

### Deliberately left

- **The page limit is an estimate and can be wrong in both directions.** It assumes a page of about
  800 KB, measured on an emulator rather than a phone camera. At the heaviest output settings
  (colour, quality 100, 300 dpi) it allows for a page about 28% larger than that; beyond that a
  long scan can still run out of memory, and will say so rather than crash. A real-device
  measurement replaces the assumed figure.
- **One way of running out of memory still reports the wrong thing.** When the pages fit but the
  finished PDF does not, the failure happens inside the PDF engine and arrives without a cause, so
  it still reads "Could not build the PDF". Distinguishing it needs a change in the engine's
  bridge, not in the app.
- **An export that has to rebuild a scan can end the app.** Rebuilding happens when a scan's
  output settings have changed since it was made and its originals were kept; it loads every
  original at once, and an out-of-memory error there is not caught. Found by review during this
  release and fixed in the next, deliberately not folded in late.
- **An export does not survive the app's process being stopped** while the system file picker is
  open. You are told the export was cancelled, and a file the picker had created is removed.
  Carrying it through would need the pending export to be saved and restored.
- **Moving the library records the new location only after emptying the old one.** If the app is
  stopped in that window the library opens empty while every scan sits safely at the new location,
  unreferenced. Nothing is lost — each copy is verified at the target before anything is deleted —
  but the app cannot find them, and the fix is ordered rather than rushed.
- **A library move reports success even where it could not clear copies from the old location**,
  and does not carry across the pages of a scan that never finished.
- **Unfinished scans are never cleared from a folder you chose.** It is your folder; a sweep by
  name there would sooner or later meet something that only looks like ours. In the app's own
  storage they are cleared.
- **If a scan's record cannot be deleted after its PDF already has been**, that record is left
  behind, unlisted and unreachable from the app. It holds the scan's name, date, page and word
  counts and the first twelve words of its text — not the document. It needs a storage failure
  arriving between two deletions.
- **Two of the seventeen routes through the chosen-folder write are not covered by tests**: one
  needs a storage provider that returns an existing document when asked to create one, the other
  needs the process killed inside a two-call window. **Neither deletes anything**, which is the
  rule the test coverage is held to — every route on which a document is deleted is covered.
- **The PDF engine takes every page at once**, which is why a page limit is needed at all. Building
  page by page would remove the limit and is a larger change than this release.
- **Splitting double pages still applies to passports, cards and receipts.** With that setting on,
  a bank card can be cut in two. It is off by default.
- **Text extraction reads two-column pages in the wrong order**, and one image-processing step in
  the engine is slower than it needs to be. Both were found by review of the engine and neither is
  fixed.

### Verified how

- **Unit tests: 55, all passing**, counted from the test runner's own XML output on a clean run.
  Fifteen were added in this release, covering the page-limit arithmetic at both of its limits and
  on nonsense input, the cache-path check including symbolic links, and the unfinished-scan sweep
  including the moment a scan finishes while the sweep is deciding.
- **Instrumented tests: 28, all passing**, against a fake storage provider that can refuse to
  rename, keep or change a document's id across a rename, rename and then fail, finish a name
  differently from the one asked for, and fail part way through a write. They cover fifteen of the
  seventeen routes through the chosen-folder write and every route on which a document is deleted.
  Each was shown to fail against the older code before being trusted: restored whole, two earlier
  versions of that file fail 16 and 15 of them, several leaving the folder empty — the scan
  destroyed.
- **Engine tests: 51, all passing.** Three more need a tool that was not installed on the build
  machine and did not run.
- **Measured on an emulator, with faults injected and then removed:** every fix above. The page
  limit's figures come from walking the page count up until the build failed — 170 pages built,
  180 did not — and from measuring the memory each output setting needs per page.
- **Not measured on a phone at the time of writing.** The document scanner itself cannot run on the
  build machine, so scans in those measurements went through a debug path that uses the same
  storage code. The page limit reaching the real scanner, and the size of a real camera page, are
  the two things still to be confirmed on hardware.

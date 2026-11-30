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

This file starts at 0.3.10. Earlier releases are described in the release notes under `play/`.

---

## 0.3.11 (14) — 30 November 2026

One change: a scan can now be handed to another app.

### Fixed

- **A finished scan could only go into a folder.** *Export PDF* opens Android's file picker and
  that was the only way out of 4PDFs, so getting a scan into a PDF reader or editor meant
  exporting it, leaving the app, and finding the file again. There is now a **Share** beside
  *Export PDF*, on the card and in its menu, which offers the scan to whatever on your device can
  receive a PDF. It is the same PDF either way: the same rebuild when your output settings have
  changed since the scan, under the same name you typed.

### Deliberately left

- **A shared copy stays in the app's own cache until the scan is discarded or the app is next
  opened.** Android tells an app when a share *starts*, never when the other app has finished
  reading, so deleting the copy on the way back would pull the file out from under the app you
  just chose — a mail client may hold it until the message is sent, which can be days. The copy
  lives in 4PDFs' private cache, which *Clear storage* and uninstalling already remove. **Discard
  takes it immediately**, so the privacy policy's sentence about *Discard* stays exactly true.
- **A share does not count as an export for "Originals: until exported".** A share sheet having
  opened is not evidence that anything was received, and removing your original captures cannot be
  undone, so they are kept. Export when you want that.
- **Everything left undone in 0.3.10 is still left undone**, including the library move that can
  look empty after pressing Back, and the page limit being reached silently.

### Verified how

- Share offers a chooser, a second app opened the PDF through the grant, and **the text was still
  searchable in the receiving viewer** — a share that flattened the text layer would be worthless.
- **The name a receiving app shows was measured, not assumed.** The share sheet takes the file
  name from the URI's last segment and ignores both `EXTRA_TITLE` and the provider's own
  `_display_name` — both were tried and neither worked. The copy is therefore written under the
  scan's own name, and a name that tries to climb out of its directory is reduced to its last part.
- The copy's survival and its two removals were measured on a device: it is there after a share,
  gone the moment the scan is discarded, and gone again at the next start.
- The file picker route was re-run unchanged: saved, cancelled, and a failed write all behave as
  before.
- **74 unit tests, 0 failures**, counted from the XML of a clean run (67 before this change).
  `cargo test --workspace` unchanged.

---

## 0.3.10 (13) — 29 November 2026

Everything since 0.3.5 (8), the previous released build. Versions 0.3.6 to 0.3.9 were built and
signed but never released, each superseded before it was uploaded: 0.3.6 because a review found it
had made writing to a chosen folder worse than 0.3.5, 0.3.7 because its notes claimed more than it
had fixed, 0.3.8 and 0.3.9 because further fixes arrived first. Five more rounds went into this
one, four of which came from reviews of the published source.

### Fixed

- **An export that ran out of memory closed the app.** It now says so and the scan is untouched.
- **A scan that failed left nothing behind at the moment it failed**, rather than waiting until the
  library was next opened — in a folder you chose as well, where before they stayed for good.
- **A PDF or a scan record the library can never show is removed.** A scan that failed between
  writing its PDF and writing its record left a complete, readable PDF that nothing in the app
  could see or delete; so did a record whose own deletion was refused after its PDF had gone. What
  a full storage leaves part-written goes too, and discarding a scan takes it.
- **A library move can no longer lose a scan.** Clearing up after failed scans had been taught to
  remove stray PDFs, and a move writes each scan's PDF a moment before its record — so a second
  window opening the place a move was writing into could remove a PDF the move had just verified,
  after which the move emptied the old place. Reproduced, then closed.
- **Passports, cards and receipts are never split as double pages.** With *Split double pages* on,
  a bank card was cut in two, and one with no readable text was halved down the middle every time.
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
- **A large PDF could not be exported from a folder you chose, and the app closed trying.**
  Reading a document back out of a chosen folder took about twice its size in memory, so anything
  over roughly half of what the device allows failed — and the page limit permits a scan that large
  at the heaviest output settings. Measured on a 192 MB allowance: 85 MB exported, 95 MB did not;
  afterwards 186 MB does. A document is now read in one piece of its own size, and the check that a
  written document matches is done in chunks instead of reading it whole again.
- **A failed export to a folder you chose used to leave the whole PDF behind under a temporary
  name**, silently — measured at 200 MB after two attempts. They are now removed when the write
  fails, and discarding a scan takes any temporaries of its own PDF with it, which the privacy
  policy's sentence about *Discard* requires.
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

- **Reaching the page limit is silent.** When a scan reaches the most pages this device can build,
  the scanner simply stops offering another page, with nothing to say why. The limit is passed to
  Google's scanner, which decides how to present it, so saying so would mean saying it before the
  scan starts.
- **The page limit is an estimate and can be wrong in both directions.** It assumes a page of about
  800 KB, measured on an emulator rather than a phone camera. At the heaviest output settings
  (colour, quality 100, 300 dpi) it allows for a page about 28% larger than that; beyond that a
  long scan can still run out of memory, and will say so rather than crash. A real-device
  measurement replaces the assumed figure.
- **One way of running out of memory still reports the wrong thing.** When the pages fit but the
  finished PDF does not, the failure happens inside the PDF engine and arrives without a cause, so
  it still reads "Could not build the PDF". Distinguishing it needs a change in the engine's
  bridge, not in the app.
- **An export does not survive the app's process being stopped** while the system file picker is
  open. You are told the export was cancelled, and a file the picker had created is removed.
  Carrying it through would need the pending export to be saved and restored.
- **Moving the library records the new location only after emptying the old one, and pressing Back
  during a move is enough to meet it.** The move finishes — everything copied and checked, the old
  place emptied — and then the line that saves the new location cannot run, so the library opens
  empty while every scan sits whole at the new location. **Nothing is lost**: each copy is verified
  at the target before anything at the source is deleted, and choosing that folder again in
  Settings shows them all. But the app cannot find them by itself and nothing tells you to look.
  Measured, by Back rather than by the app being stopped, which is how it was first described.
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

- **Unit tests: 67, all passing**, counted from the test runner's own XML output on a clean run —
  twenty-seven more than the previous release. They cover the page-limit arithmetic at both of its
  limits and on nonsense input, the cache-path check including symbolic links, and the
  unfinished-scan clearing, including the moment a scan finishes while the clearing is deciding.
- **Instrumented tests: 41, all passing** against a fake storage provider that can refuse to
  rename, keep or change a document's id across a rename, rename and then fail, finish a name
  differently from the one asked for, and fail part way through a write. They cover fifteen of the
  seventeen routes through the chosen-folder write and **every route on which a document is
  deleted**. Each was shown to fail against the older code before being trusted: restored whole,
  two earlier versions of that file fail 16 and 15 of them, several leaving the folder empty — the
  scan destroyed.
- **Engine tests: 56, all passing**, five of them new for the splitting fix. Three more need a tool
  that was not installed on the build machine and did not run.
- **Measured on emulators, with faults injected and then removed:** every fix above. The scan-lost
  case in the library move was reproduced before it was fixed, not merely reasoned about. The page
  limit's figures come from walking the page count up until the build failed — 170 pages built, 180
  did not — and the export limit from finding where it broke: 85 MB exported, 95 MB did not, and
  afterwards 186 MB does.
- **The page size is measured, not assumed:** 47 page images written by the real scanner on a real
  phone, from 126,495 to 1,125,497 bytes, mean 569,027. The limit assumes 1,258,291 — above every
  one of them.
- **Confirmed on a phone after the build was cut:** on a device with a 256 MB heap allowance the
  limit worked out to 53 pages, the scanner enforced it, and a 53-page scan built — 12,538 words,
  a 10 MB PDF — with the originals kept. That was the one claim with no hardware evidence behind
  it.
- **Earlier in this release's testing, no part of it had run on a phone.** The document scanner itself cannot run on the
  build machine, so every scan in those measurements went through a debug path that uses the same
  storage code. **The page limit reaching the real scanner is the one thing still unconfirmed on
  hardware**; the size of a real camera page is no longer, having been measured from the scanner's
  own output.

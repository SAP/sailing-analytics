# Local verification — 23 December 2026

* Fourteen Node behavioral tests pass: live environment discovery including unfeatured
  references, source failures, URL deduplication, truthful class evidence,
  diversity and duplicate detection, crop bounds, saved-selection validation,
  concurrent replacement collisions/retries, shared PDF/preview geometry,
  leap-year handling, font embedding with accented names and ellipsis, measured
  syllable wrapping, locale/message completeness and placeholders, all 144
  localized month labels with embedded glyphs, and weighted event sampling.
* Live local-preview discovery loaded all six environments: 10,570 unique
  candidate URLs. The relay fetched public API/image responses on demand.
* Browser checks: thirteen previews loaded; concurrent replacements changed
  exactly the two requested pages; another page's crop adjustment survived;
  export was disabled until replacements completed. JSON export/import restored
  all thirteen photographs. At 390-pixel viewport width there was no horizontal
  overflow.
* A 13-page, 23.8 MiB PDF was generated and downloaded entirely in the browser.
  Every monthly QR code was rasterized and decoded with OpenCV, then compared
  with both the saved photograph's event URL and its PDF link annotation. All
  twelve matched. A rendered page was visually checked.
* Fixed the observed `advanceWidth` export failure: pdf-lib/fontkit's subset
  glyph table can contain holes for composite/accented glyphs. Embed the complete
  fonts once at final save; embed/release JPEG buffers page by page. The regression
  test exports thirteen pages of accented text and checks the result loads and
  does not duplicate fonts on every page.
* The landing-page teaser opens the studio in a new tab. The user reviewed its
  appearance. The dedicated automation tab was closed after verification; the
  requested landing-page review and user-opened studio tabs were preserved.
* All twelve studio languages and all twelve independent month-language choices
  were switched in a live browser without replacing any photographs. All twelve
  fit a 390-pixel viewport without horizontal overflow. Chinese and Japanese
  13-page PDFs were exported; their month names and the requested
  “Schweizermeister-” / “schaft” label were checked by PDF text extraction.
  Use a static TrueType month-glyph subset to avoid pdf-lib's full CFF/OpenType
  embedding mismatch in PDF readers.

## Random-selection regression

The previous deterministic diversity score plus bounded random noise repeatedly
forced the same rare-environment photograph into calendars. In 100 different-seed
simulations on 10,570 live gallery candidates, the same Yngling photograph appeared
100 times. Weighted sampling now chooses an event first, then a photograph; large
galleries do not get proportionally more chances just because they contain more
images. Hard diversity limits still apply.

With the same 100 seeds, that photograph appeared 28 times and unique selected
URLs increased from 512 to 679. This simulation uses known image sizes and assumes
3000×2100 for missing sizes; it does not simulate download failures or perceptual
hashes. A real browser Surprise me run changed 12 of 13 photographs. A deterministic
regression samples a one-photo event against a 200-photo event and checks that
neither dominates, different seeds vary photographs, and a fixed seed reproduces.

## Async coordination review

Selection state is owned by the browser's single JavaScript event loop. A
replacement reserves its page and prospective URL synchronously, then fetches
without holding a lock. It rechecks diversity against the latest committed pages
after the await and commits synchronously. Reservations are released in `finally`,
including failed downloads. The media cache can await a shared download promise;
that download never waits on selection state. Undo/reorder/export/import are
disabled while replacements are pending, rather than awaiting one another.
There are no nested locks or reverse lock acquisition paths. Deterministic tests
release two competing downloads in reverse order, check collision retry and
unaffected crops, and verify that failed reservations can be retried.
Weighted ranking is synchronous and adds no waits or locks. Studio-language
changes are disabled during selection, import, export and replacements; initial
discovery completes before draft restoration is enabled. Locale imports never
wait on selection state, and a completed language change cannot replace photos
or overwrite their month-language setting. No reverse wait dependencies found.

## Remaining deployment check

The local live relay does not prove production CORS. Before publishing, configure
the API environments and actual image hosts for `https://docs.sapsailing.com`,
then verify discovery and export from that origin using direct requests.

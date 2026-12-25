# SAP Sailing calendar studio

A static, browser-only 13-page photo-calendar creator, linked from the landing
page's **Create your calendar** teaser. The studio opens in a new tab.

## Try it locally

From the repository root, with Python 3.11 or newer:

```sh
python3 scripts/calendar/preview.py --port 8765
```

Open **http://127.0.0.1:8765/#calendar**, then follow the teaser, or open
**http://127.0.0.1:8765/calendar/** directly. Stop the server with Ctrl+C.
There is no build/install step: the fonts and pinned browser libraries are included.

The local server serves `docs/` and relays live public GET requests to sailing
and S3 hosts. It keeps no photo library or catalog on disk. This development-only
relay makes local testing possible before the APIs/image buckets allow localhost
through Cross-Origin Resource Sharing (CORS). The studio visibly identifies relay
mode. **Selection, cropping and PDF generation run entirely in the browser.**

Use `--direct` to exercise the production request path. Allow
`http://127.0.0.1:8765` on the API/image hosts first. A generic static HTTP server
also works once CORS is configured; the development-config request may return 404.

### Portable local copy

Create a ZIP containing the documentation site, all calendar assets/notices and
a Python-only launcher:

```sh
python3 scripts/calendar/package-local.py /path/to/sap-sailing-calendar-local.zip
```

Extract it, then run `python3 start-calendar.py` (Windows: `py -3 start-calendar.py`)
from the extracted folder and open **http://127.0.0.1:8765/calendar/**. Python 3.11+
and internet access are required; no repository checkout, Node installation or
additional Python packages are needed. Use `--port 8766` if 8765 is occupied.

In production, use **Save selection**, then **Load selection** locally to open that
JSON file. Choices, crops and settings are portable; browser drafts belong to
their respective origins and do not transfer automatically. The local relay
loads live production APIs/images without requiring localhost CORS configuration.
You can also share a saved selection JSON with other people: **Load selection**
restores the same photographs, order, crops and calendar settings in their studio.
They need internet access to the original image hosts. New print settings such
as bleed require a studio version that supports them.

## Using the studio

* Opening it discovers environments and galleries live, then selects 13 photos.
* Click different photographs to replace them concurrently. Other photos/crops
  remain editable; save, export, undo and reordering wait for replacements.
* Adjust crops with the sliders, undo replacements, and move photos with arrows.
* Choose year, month-name language, A4/A3/A2 landscape, bleed per edge, panel opacity,
  selection seed, source-resolution threshold and maximum TP52 photos.
* Download the PDF or a portable JSON selection. Load selections from this studio
  or the Python prototype. An automatically saved browser draft can be restored.
* Refresh live galleries to pick up new events/images without changing your choices.
* **New selection** applies the specified seed reproducibly; **Surprise me**
  creates a fresh random seed. Use Surprise me for a different calendar.

### Bleed for print services

**Paper** is the finished size after trimming. Under **Selection & print settings**,
**Bleed per edge (mm)** adds
0–10 mm on every edge, independently of paper size; the default is 0. The studio
displays the resulting PDF dimensions. With 3 mm per edge:

| Paper | Finished trim size | PDF including bleed |
| --- | --- | --- |
| A4 landscape | 297 × 210 mm | 303 × 216 mm |
| A3 landscape | 420 × 297 mm | **426 × 303 mm** |
| A2 landscape | 594 × 420 mm | 600 × 426 mm |

Use the bleed specified for the printer's particular product: 3 mm is common,
but there is no universal amount. The photograph fills the entire enlarged page;
text, panels, logos and QR codes retain their size and position relative to the
finished sheet. Review the crop after changing bleed. The dashed trim guide is
shown only in the preview, never printed. No crop marks are added.

PDF `MediaBox` and `BleedBox` describe the full page; `TrimBox` describes the
finished sheet, inset by the selected bleed. Photo-resolution checks and the
export resolution cap include the bleed area. Saved selections/drafts preserve
`bleed_mm` separately from the finished `page_mm`; older files default to no bleed.

### Languages

The studio and month names support the same twelve languages as SAP Sailing:
English, German, Chinese, Russian, Japanese, Spanish, French, Portuguese, Italian,
Danish, Slovenian and Czech. The studio initially uses `?locale=…`, its saved
language preference, or the first supported browser language, falling back to
English. Regional tags such as `de-DE` are mapped to the supported base language.
The **Studio language** selector changes controls, help, status messages and
accessible labels. **Months** independently controls printed month names and is
stored with the selection. Loading a selection preserves its month language.

`messages/en.js` is the message-key reference. Each other locale has a complete
message bundle, loaded on demand, with English fallback for future missing keys.
Month names come from `Intl.DateTimeFormat` using the Gregorian calendar.
DejaVu Sans covers the Latin/Cyrillic month labels; a small, embedded Noto-derived
font covers Chinese/Japanese month labels in both previews and PDFs.

## Dynamic discovery and diversity

`sources.js` loads the main site's `/sailingserver/api/v1/remoteserverreference`,
then public `/events` and `/regattas` from each referenced environment. Featuring
filters (`include`/`eventIds`) do not restrict the gallery pool. Unavailable sources
are identified in the source list; missing regattas leave class evidence unknown.

Selection prefers variety across events, source years, classes and environments:
one photograph per event, at most three per source year, two per recognized series
and one TP52 by default. Mixed-event classes are explicitly unconfirmed unless
the image metadata identifies one. Downloads are validated on demand; byte hashes
and perceptual hashes reject identical and near-identical photos. Gallery URLs,
credits and catalog retrieval provenance travel with saved selections.

Each choice uses seeded, weighted random sampling of eligible events, then of
photographs within the chosen event. Diversity increases an event's probability
without making it mandatory. Sampling events first prevents a gallery with
hundreds of photographs from crowding out smaller galleries. Hard diversity
limits are checked again after each download, including concurrent replacements.

## PDF and preview

`layout.js` supplies the same geometry/text placement to the SVG preview and PDF.
`pdf.js` uses pdf-lib with embedded DejaVu Sans fonts and vector logo/QR paths.
The date numbers have equal text-edge gaps; Sundays are blue. Translucent white
panels have matching heights, balanced spacing, and event names wrap to three
lines with ellipsis while reserving space for “sapsailing.com”. QR codes and PDF
links retain each photograph's event host.

Long event-title words wrap at dictionary-pattern hyphenation points, with the
visible hyphen included in the width calculation. Since gallery titles provide
no language metadata, month/UI language does not determine their syllables:
Latin words use boundaries shared by German and English patterns, while German
umlauts/ß select German patterns. Existing and explicit soft hyphens are respected.
Unsupported scripts/acronyms are not given invented syllables; text that cannot
fit is truncated with a grapheme-safe ellipsis. For example, the QR label splits
“Schweizermeisterschaft” as “Schweizermeister-” / “schaft”.

The browser uses the original image bytes, crops/downsamples them for the chosen
paper size, and creates an `application/pdf` Blob for download. It never upscales
photos to invent detail. Page processing is sequential to limit transient memory.

## Deployment on docs.sapsailing.com

Publish the `docs/` tree through the existing SAP GitHub Pages configuration.
The browser runtime has no Python service or generated photo catalog dependency.

* Allow **`https://docs.sapsailing.com`** (no trailing slash) in **AdminConsole →
  Local Server → CORS configuration** on every participating API environment.
  Annual league environments are archived to the main site; configure remaining
  long-running environments manually as needed.
* Allow that origin for GETs on the actual image hosts/buckets too. AdminConsole
  settings do not change S3 CORS rules. Existing wildcard rules also work for
  these public, credential-free requests.
* Verify the deployed page in direct mode. A picture displayed in an `<img>`
  does not establish permission to read its bytes for PDF export.

## Development and verification

Selection, discovery, layout, locale and PDF tests use Node 20 or newer:

```sh
cd scripts/calendar
npm ci --ignore-scripts
npm test
```

To reproduce the vendored JavaScript from pinned npm dependencies:

```sh
cd scripts/calendar
npm ci --ignore-scripts
npm run vendor
```

The PDF and font bundles are rebuilt from pinned modules with esbuild; the
generator records every input and rejects unreviewed component versions. Tests
exercise the resulting browser bundles, including font embedding. Repeat
`npm run vendor` and check `git diff --exit-code -- ../../docs/calendar/vendor ../../docs/calendar/licenses.html ../../REUSE.toml` to verify reproducibility
against a committed build. Review `vendor-components.json` and the supplementary
notice provenance before upgrading dependencies.

`vendor/provenance.json` records inputs and hashes; `vendor/components.json`
records the complete incorporated npm inventory. Third-party notices are
included alongside the libraries and fonts and linked visibly from the studio.
Runtime asset paths are relative,
so this feature works beneath the existing `/calendar/` path without a framework.
See [VERIFICATION.md](VERIFICATION.md) for the live-browser/PDF checks and
[THIRD_PARTY.md](THIRD_PARTY.md) for bundled-asset attribution.

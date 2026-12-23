# Bundled assets and third-party notices

The studio serves its JavaScript and fonts locally. Project-authored code remains
Apache-2.0; the bundled components retain their own terms. These notices do not
relicense the whole project. [Read the full licenses](licenses.html), also linked
from the studio footer in every supported language.

## Browser bundles

`pdf-lib.min.js` and `fontkit.min.js` are built with pinned esbuild 0.27.2 from
the modules resolved by `scripts/calendar/package-lock.json`. They are **not** the
opaque upstream UMD bundles. In particular, upstream `fontkit` 2.0.4 replaces
`@pdf-lib/fontkit` 1.1.1. Its module build externalizes its npm dependencies;
the source map identifies its own source files and generated font-shaping data.

| Shipped file | Combined license expression | Full notices |
| --- | --- | --- |
| pdf-lib.min.js | 0BSD AND APAFML AND MIT AND Zlib | [Text](vendor/pdf-lib.min.js.LICENSE) |
| fontkit.min.js | Apache-2.0 AND ICU AND MIT AND MIT-Modern-Variant AND Unicode-3.0 AND Zlib | [Text](vendor/fontkit.min.js.LICENSE) |
| qrcode.js | MIT | [Text](vendor/qrcode.js.LICENSE) |
| hyphen.js | ISC | [Text](vendor/hyphen.js.LICENSE) |
| hyphen-de.js | ISC AND MIT | [Text](vendor/hyphen-de.js.LICENSE) |
| hyphen-en.js | ISC AND FSFAP | [Text](vendor/hyphen-en.js.LICENSE) |

### Exact npm components incorporated in those files

| Component | Version | Included in | Component terms, including derived content |
| --- | --- | --- | --- |
| pdf-lib | 1.17.1 | PDF | MIT |
| @pdf-lib/standard-fonts | 1.0.0 | PDF | MIT AND APAFML |
| @pdf-lib/upng | 1.0.1 | PDF | MIT |
| pako | 1.0.11 | PDF | MIT AND Zlib |
| tslib | 1.14.1 | PDF | 0BSD |
| fontkit | 2.0.4 | Font | MIT AND MIT-Modern-Variant AND Unicode-3.0 |
| restructure | 3.0.2 | Font | MIT |
| @swc/helpers | 0.5.24 | Font | Apache-2.0 |
| fast-deep-equal | 3.1.3 | Font | MIT |
| base64-js | 1.5.1 | Font | MIT |
| tiny-inflate | 1.0.3 | Font | MIT AND Zlib |
| unicode-trie | 2.0.0 | Font | MIT AND ICU |
| unicode-properties | 1.4.1 | Font | MIT AND Unicode-3.0 |
| dfa | 1.2.0 | Font | MIT |
| clone | 2.1.2 | Font | MIT |
| brotli | 1.3.3 | Font | MIT AND Apache-2.0 |
| qrcode-generator | 1.4.4 | QR | MIT |
| hyphen | 1.14.1 | Hyphenation engine and pattern wrappers | ISC |

[components.json](vendor/components.json) records package download URLs, npm
integrity values, individual notice paths and reviewed versions.
[provenance.json](vendor/provenance.json) records each output hash, every bundler
input hash, and the own-source inventories from upstream module source maps.
Dependencies installed solely for upstream development, such as unicode-trie's
unused pako 0.2.9, are not incorporated in the browser bundles. esbuild and its
platform executable are build tools, not shipped browser components.

### Derived code and data beyond npm metadata

* **pako:** JavaScript port of zlib 1.2.8. Both its MIT license and its
  `lib/zlib/README` Zlib permission/copyright notice are retained.
* **Standard font metrics:** Adobe's 14 PostScript AFM files were converted to
  compressed JSON by `@pdf-lib/standard-fonts`, then bundled/minified here. The
  Adobe Postscript AFM License (APAFML), modification notice and all metric
  copyright/trademark notices accompany them in [adobe-afm.txt](vendor/licenses/adobe-afm.txt).
  Andrew Dillon's MIT notice and the original repository's Christopher Brown
  attribution are retained. These metrics are distinct from the actual fonts
  embedded in the calendar PDF.
* **base64-arraybuffer:** the PDF metrics utilities and fontkit include code
  credited to Niklas von Hertzen (MIT). [Notice](vendor/licenses/base64-arraybuffer.txt).
* **Fontkit shaping:** upstream explicitly credits HarfBuzz's Arabic, Indic,
  fallback and OpenType positioning implementations. The HarfBuzz notice and
  relevant file headers are retained under MIT-Modern-Variant in
  [harfbuzz.txt](vendor/licenses/harfbuzz.txt). The 1.3.0 reference supplies notice
  evidence; it does not assert an exact version for every historical adaptation.
* **Unicode:** fontkit and unicode-properties contain generated character/shaping
  data; fontkit also includes derived Apple mapping tables. Retained
  [Unicode License v3](vendor/licenses/unicode.txt) and
  [Apple headers](vendor/licenses/apple-mappings.txt) accompany these data.
  The exact shipped snapshots are identified by package/source hashes, rather
  than an inferred Unicode database version. Unicode's published terms cover
  data under `unicode.org/Public/` under License v3 unless otherwise indicated.
* **tiny-inflate:** JavaScript port of Joergen Ibsen's tiny inflate. The port's
  MIT notice and the original [Zlib notice](vendor/licenses/tinf.txt) are retained.
* **unicode-trie:** its README identifies a port of ICU's Unicode trie. The
  [ICU copyright and permission notice](vendor/licenses/icu.txt) and source
  headers accompany the JavaScript port's MIT notice. ICU 55.1 supplies notice
  evidence, not an asserted exact version of the historical port.
* **Brotli:** npm declares MIT for the JavaScript port, but the shipped decoder
  files carry Google Apache-2.0 headers. Both are included, with each decoder
  header preserved in [brotli.txt](vendor/licenses/brotli.txt).
* **Missing standalone npm license files:** fontkit's MIT text comes from the
  upstream commit adding `LICENSE`, matching the release's declared MIT license.
  dfa and brotli declare MIT in their metadata/README but omit a standalone text;
  their notices explicitly identify that evidence and reproduce the declared
  MIT terms. QR's upstream notice is retained separately.

[notice-provenance.json](vendor/notice-provenance.json) records supplementary
notice sources and hashes. No external downloads are needed by the vendoring
script after `npm ci --ignore-scripts`. The script rejects unreviewed component
versions, nested dependency resolutions and hidden npm source-map inputs, and
generates bundle notices, the HTML notice page and vendor REUSE annotations from
the same reviewed inventory. Review this inventory when upgrading dependencies.

## Hyphenation patterns

The hyphen engine and patterns are wrapped in a local CommonJS shim with an ES
module default export, preserving upstream source. Original and wrapped hashes
are recorded. Pattern copyright notices and upstream licensing context are in
[German notice](vendor/licenses/hyphen-de-1996-upstream.txt) and
[English notice](vendor/licenses/hyphen-en-us-upstream.txt), appended to each
pattern's license. German patterns credit the Deutschsprachige
Trennmustermannschaft (MIT); English patterns credit Gerard D.C. Kuiken (FSFAP).
The wrapper's ISC license does not replace the pattern licenses.

## Fonts, logo and photographs

| Asset | Source/version | License and notice |
| --- | --- | --- |
| DejaVu Sans regular/bold | DejaVu 2.37, unmodified TrueType files | [Bitstream Vera](assets/FONT-LICENSE.txt); DejaVu changes public domain |
| Calendar Months | Renamed static month-glyph subset of Noto Sans CJK JP 2.004 | [OFL-1.1](assets/MONTH-FONT-LICENSE.txt) |
| SAP silhouette | Simple Icons, commit 521c96fd04b0ea93034db8715eda5a4de27a58bb | [CC0-1.0](assets/LOGO-LICENSE.txt) |

[Asset provenance](assets/provenance.json) records the four distributed file
hashes. Calendar Months: © 2014–2021 Adobe. The subset contains Chinese/Japanese
month-label characters, ASCII digits and space; its family is renamed to avoid
reserved names. [Month-font provenance](assets/month-font-provenance.json) and
`scripts/calendar/subset-month-font.py` reproduce it with fonttools 4.61.1.

DejaVu fonts: Copyright (c) 2003 by Bitstream, Inc. All Rights Reserved.
Bitstream Vera is a trademark of Bitstream, Inc. DejaVu changes are in the public
domain. The SVG viewport is cropped to the SAP mark and its fill is white;
CC0 does not grant trademark rights. Photographs are loaded live from the
sailing galleries and retain their supplied credits. This distribution contains
no extracted photo library or generated photo catalog.

## Publication and Eclipse review

This inventory and notice repair is not an Eclipse dependency approval. SAP
downstream publication follows SAP's applicable process. Eclipse adoption/release
needs its own due diligence for the exact components, derived datasets and assets;
a top-level npm license or successful automated scan alone does not cover them.

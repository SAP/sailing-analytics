# Bundled assets

The static studio serves these dependencies locally; it does not load executable
code from a public content-delivery network at runtime.

| Asset | Version/source | License |
| --- | --- | --- |
| pdf-lib | 1.17.1, https://github.com/Hopding/pdf-lib | MIT |
| @pdf-lib/fontkit | 1.1.1, https://github.com/Hopding/fontkit | MIT |
| qrcode-generator | 1.4.4, https://github.com/kazuhikoarase/qrcode-generator | MIT |
| hyphen engine | 1.14.1, https://github.com/ytiurin/hyphen | ISC |
| German and US English patterns | From hyphen 1.14.1; upstream TeX patterns | ISC wrapper; German MIT; English FSFAP |
| DejaVu Sans regular/bold | https://dejavu-fonts.github.io/ | Bitstream Vera; DejaVu changes public domain |
| Calendar Months | Renamed month-glyph subset of Noto Sans CJK JP 2.004, https://github.com/notofonts/noto-cjk/tree/Sans2.004 | OFL-1.1 |
| SAP silhouette | Simple Icons, https://github.com/simple-icons/simple-icons/blob/develop/icons/sap.svg | CC0-1.0 |

JavaScript versions, package URLs and SHA-256 hashes are in
`vendor/provenance.json`. Original license notices accompany the libraries;
transitive npm dependency notices are in `vendor/licenses/`. The fontkit npm
archive omits its license file: its upstream fontkit MIT notice is retained as
`vendor/fontkit.min.js.LICENSE`; the fork also declares MIT in its package and
README. That fork credits Andrew Dillon and Devon Govett.

The hyphen engine and patterns are wrapped in a local CommonJS shim with an ES
module default export, preserving upstream source. Provenance includes original
and wrapped hashes. Pattern copyright notices and upstream licensing context
are in `vendor/licenses/hyphen-*-upstream.txt` and appended to each pattern's
license file. The patterns are dictionary-based, derived from the TeX hyphenation
project; German patterns credit the Deutschsprachige Trennmustermannschaft and
English patterns credit Gerard D.C. Kuiken.

Calendar Months: © 2014–2021 Adobe. The subset contains only Chinese/Japanese
month-label characters, ASCII digits and space. It is renamed to avoid upstream
reserved names. `assets/month-font-provenance.json` records source and output
hashes; `scripts/calendar/subset-month-font.py` reproduces it with fonttools 4.61.1.
The full font license is in `assets/MONTH-FONT-LICENSE.txt`.

DejaVu fonts: Copyright (c) 2003 by Bitstream, Inc. All Rights Reserved.
Bitstream Vera is a trademark of Bitstream, Inc. DejaVu changes are in the public
domain. The complete terms are in `assets/FONT-LICENSE.txt`.

The SVG viewport is cropped to the SAP mark and its fill is white. The asset's
source/retrieval note is retained in the SVG. Photographs are loaded live from
the sailing galleries and retain their supplied credits; they are not included
in this source distribution.

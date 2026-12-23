#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Build the small embedded font for Chinese/Japanese month labels.

Requires fonttools==4.61.1. Downloads the pinned upstream release into memory;
only the renamed subset, upstream license and provenance are published.
"""

import hashlib
import io
import json
from pathlib import Path
from urllib.request import urlopen

from fontTools import __version__, subset
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / "docs/calendar/assets"
SOURCE = "https://raw.githubusercontent.com/notofonts/noto-cjk/Sans2.004/Sans/Variable/TTF/NotoSansCJKjp-VF.ttf"
LICENSE = "https://raw.githubusercontent.com/notofonts/noto-cjk/Sans2.004/LICENSE"
TEXT = " 0123456789一二三四五六七八九十月"


def main():
    with urlopen(SOURCE, timeout=60) as response:
        original = response.read()
    font = TTFont(io.BytesIO(original), recalcTimestamp=False)
    copyright_notice = font["name"].getDebugName(0)
    options = subset.Options()
    options.recalc_timestamp = False
    subsetter = subset.Subsetter(options=options)
    subsetter.populate(text=TEXT)
    subsetter.subset(font)
    # A static TrueType subset embeds cleanly in pdf-lib and PDF readers.
    instantiateVariableFont(font, {"wght": 400}, inplace=True)
    # A modified font must not retain upstream reserved font names.
    names = {1: "Calendar Months", 2: "Regular", 3: "CalendarMonths-2.004",
             4: "Calendar Months", 6: "CalendarMonths-Regular", 16: "Calendar Months", 17: "Regular"}
    for record in font["name"].names:
        if record.nameID in names:
            record.string = names[record.nameID].encode(record.getEncoding())
    target = ASSETS / "CalendarMonths.ttf"
    font.save(target)
    with urlopen(LICENSE, timeout=30) as response:
        (ASSETS / "MONTH-FONT-LICENSE.txt").write_bytes((copyright_notice + "\n\n").encode() + response.read())
    record = {"source": SOURCE, "original_sha256": hashlib.sha256(original).hexdigest(),
              "file": target.name, "sha256": hashlib.sha256(target.read_bytes()).hexdigest(),
              "fonttools": __version__, "characters": TEXT, "license": LICENSE,
              "transformation": "Subset, instantiate weight 400 and rename to Calendar Months; see scripts/calendar/subset-month-font.py"}
    (ASSETS / "month-font-provenance.json").write_text(json.dumps(record, indent=2, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()

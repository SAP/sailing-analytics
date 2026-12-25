#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Package the public documentation site and calendar relay for local use.

The ZIP contains the browser studio, its bundled libraries/fonts and notices,
and a standard-library Python launcher. Gallery images remain on their production
hosts. No Node installation or repository checkout is needed to use the archive.
"""
import argparse
import hashlib
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile


LAUNCHER = '''#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Start the local calendar studio; press Ctrl+C to stop."""
import runpy
from pathlib import Path

if __name__ == "__main__":
    runpy.run_path(str(Path(__file__).resolve().parent / "scripts/calendar/preview.py"), run_name="__main__")
'''

README = '''# SAP Sailing calendar studio — local copy

1. Extract this ZIP into a folder (do not run it from inside the ZIP).
2. Install Python 3.11 or newer if needed. No additional packages are required.
3. Open a terminal in the extracted `sap-sailing-calendar-local` folder and run:

   Linux/macOS: `python3 start-calendar.py`
   Windows:    `py -3 start-calendar.py`

4. Open http://127.0.0.1:8765/calendar/ in a modern browser.
   Keep the terminal running; press Ctrl+C there when finished.
   If the port is occupied, use `--port 8766` and open that port instead.

## Continue a selection from production

On https://docs.sapsailing.com/calendar/ choose **Save selection**. In the local
studio choose **Load selection** and select that downloaded `.manifest.json` file.
Photo choices, crop focus, year, month language and print settings are restored.
Older selections without a bleed setting use 0 mm; set **Bleed per edge (mm)**
under **Selection & print settings** as needed. A3 plus 3 mm gives 426 × 303 mm.
You can then download your PDF or save another portable selection file.
Share that JSON with others to restore the same selection in their studio.
New print settings such as bleed require an updated studio version.

Browser drafts are stored separately for each site/port, so transfer selections
using Save/Load selection rather than expecting the production draft to appear.

Internet access is required. Galleries and original photographs are loaded live
from production. The local Python server relays their public GET requests so the
hosts do not need to allow localhost through browser CORS. Calendar editing,
cropping and PDF generation run entirely in your browser. No downloaded gallery
photos, generated catalog or personal selection are included in this copy.

## Source and licenses

The complete public documentation tree is in `docs/`; runtime and third-party
notices are unchanged. See `docs/calendar/README.md`, the studio's Third-party
licenses link and `LICENSE`. `MANIFEST.sha256` lists the packaged file hashes.
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="Destination ZIP file")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    files = sorted(path for folder in ("docs", "LICENSES") for path in (root / folder).rglob("*") if path.is_file())
    files.extend(root / path for path in ("LICENSE", "REUSE.toml", "scripts/calendar/preview.py", "scripts/calendar/package-local.py"))
    payloads = {path.relative_to(root).as_posix(): path.read_bytes() for path in files}
    payloads.update({"start-calendar.py": LAUNCHER.encode(), "README.md": README.encode()})
    hashes = "".join(f"{hashlib.sha256(data).hexdigest()}  {name}\n" for name, data in sorted(payloads.items()))
    payloads["MANIFEST.sha256"] = hashes.encode()
    with ZipFile(args.output, "w", compression=ZIP_DEFLATED) as archive:
        for name, data in sorted(payloads.items()):
            archive.writestr("sap-sailing-calendar-local/" + name, data)
    print(f"Created {args.output} ({args.output.stat().st_size / 1024 / 1024:.1f} MiB)")


if __name__ == "__main__":
    main()

"""Build the offline review tool from the pinned, unmodified MPL-2.0 Mediabunny distribution."""
import base64
import hashlib
from io import BytesIO
from pathlib import Path
import sys
import tarfile
from urllib.request import urlopen
from zipfile import ZipFile, ZIP_DEFLATED

root = Path(__file__).resolve().parent
url = "https://registry.npmjs.org/mediabunny/-/mediabunny-1.66.2.tgz"
archive = Path(sys.argv[1]).read_bytes() if len(sys.argv) > 1 else urlopen(url, timeout=30).read()
if hashlib.sha256(archive).hexdigest() != "0a1a1011496a7527175bb7ada56ecc4371244f6a00f082d77fd3e668230eb01e":
    raise ValueError("Mediabunny source archive checksum mismatch")
with tarfile.open(fileobj=BytesIO(archive)) as src:
    module = src.extractfile("package/dist/bundles/mediabunny.min.mjs").read()
    license_text = src.extractfile("package/LICENSE").read()
page = (root / "page.html").read_text().replace("CUT_MODULE", (root / "cut.mjs").read_text())
page = page.replace("MEDIA_MODULE_URL", "data:text/javascript;base64," + base64.b64encode(module).decode())
with ZipFile(root.parents[1] / "distribution/ReviewSplitter.zip", "w", compression=ZIP_DEFLATED) as out:
    out.writestr("ReviewSplitter.html", page)
    out.writestr("Mediabunny-LICENSE.txt", license_text)
    out.writestr("Mediabunny-SOURCE.txt", "Mediabunny 1.66.2 source and MPL-2.0 license are available at " + url + "\n")

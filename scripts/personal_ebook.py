"""Extract a readable UTF-8 stream from self-contained EPUB and FictionBook 2 exports."""
import posixpath
import re
import zipfile
from urllib.parse import unquote, urlsplit
from xml.etree import ElementTree as ET


class EbookError(ValueError):
    pass


EPUB_TYPES = {"application/epub+zip"}
FB2_TYPES = {"application/fb2+xml", "application/x-fictionbook+xml", "text/xml", "application/xml"}
XML_LIMIT = 32 * 1024 * 1024
BLOCKS = {"address", "article", "aside", "blockquote", "body", "br", "caption", "cite", "dd", "div", "dt",
          "empty-line", "epigraph", "figcaption", "h1", "h2", "h3", "h4", "h5", "h6", "li", "p",
          "poem", "section", "stanza", "subtitle", "table", "text-author", "title", "tr", "v"}


def local(tag):
    return tag.rsplit("}", 1)[-1].lower()


def xml(data):
    # ET has no external resolver. Refuse declared entities as well as external DTDs,
    # including UTF-16/32 encodings where ASCII declaration tokens contain NUL bytes.
    declaration = data.replace(b"\x00", b"")
    if re.search(br"<!ENTITY\s|<!DOCTYPE\s+[^>]*?(?:\[|\bSYSTEM\s|\bPUBLIC\s)", declaration, re.I):
        raise EbookError("Unsupported external or entity declaration in ebook")
    try:
        return ET.fromstring(data)
    except (ET.ParseError, ValueError, LookupError):
        raise EbookError("Invalid ebook XML") from None


def paragraphs(element, fb2=False):
    blocks, parts = [], []
    skip = {"binary","description","stylesheet"} if fb2 else {"head","script","style","nav","svg","img"}
    def flush():
        line = " ".join("".join(parts).split())
        if line:
            blocks.append(line)
        parts.clear()
    def visit(node, depth):
        if depth > 180:
            raise EbookError("Ebook markup is nested too deeply")
        tag = local(node.tag)
        if tag in skip or "hidden" in node.attrib:
            return
        block = tag in BLOCKS
        if block:
            flush()
        if node.text:
            parts.append(node.text)
        for child in node:
            visit(child, depth + 1)
            if child.tail:
                parts.append(child.tail)
        if block:
            flush()
    visit(element, 0)
    flush()
    return blocks


def member(base, reference):
    value = urlsplit(reference)
    path = unquote(value.path)
    if value.scheme or value.netloc or not path or path.startswith("/") or "\\" in path or "\x00" in path:
        raise EbookError("Unsupported external EPUB resource")
    resolved = posixpath.normpath(posixpath.join(posixpath.dirname(base), path))
    if resolved == ".." or resolved.startswith("../"):
        raise EbookError("EPUB resource is outside the archive")
    return resolved


def epub(path, limit):
    consumed = 0
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        if len(names) > 8192 or len(names) != len(set(names)):
            raise EbookError("Invalid EPUB archive directory")
        def read(name):
            nonlocal consumed
            try:
                info = archive.getinfo(name)
                if info.flag_bits & 1:
                    raise EbookError("Encrypted EPUB content is unavailable")
                consumed += info.file_size
                if consumed > limit:
                    raise EbookError("EPUB readable content exceeds the configured size limit")
                return archive.read(info)
            except KeyError:
                raise EbookError("Missing required EPUB resource") from None
        if read("mimetype").strip() != b"application/epub+zip":
            raise EbookError("ZIP file is not an EPUB book")
        entries = xml(read("META-INF/container.xml"))
        package = next((r.get("full-path") for r in entries.iter() if local(r.tag)=="rootfile" and
                        r.get("media-type","application/oebps-package+xml")=="application/oebps-package+xml"), None)
        if not package:
            raise EbookError("EPUB package is missing")
        package = member("", package)
        encrypted = set()
        if "META-INF/encryption.xml" in names:
            descriptor = xml(read("META-INF/encryption.xml"))
            encrypted = {member("",n.get("URI","")) for n in descriptor.iter() if local(n.tag)=="cipherreference"}
        if package in encrypted:
            raise EbookError("Encrypted EPUB content is unavailable")
        opf = xml(read(package))
        manifest = {n.get("id"):n for n in opf.iter() if local(n.tag)=="item"}
        spine = next((s for s in opf if local(s.tag)=="spine"), None)
        if spine is None:
            raise EbookError("EPUB reading order is missing")
        out = []
        for ref in spine:
            if local(ref.tag)!="itemref" or ref.get("linear")=="no":
                continue
            entry = manifest.get(ref.get("idref"))
            if entry is None:
                raise EbookError("EPUB spine points to an unknown chapter")
            if entry.get("media-type") not in {"application/xhtml+xml","text/html"}:
                raise EbookError("EPUB spine contains an unsupported chapter format")
            chapter = member(package,entry.get("href",""))
            if chapter in encrypted:
                raise EbookError("Encrypted EPUB content is unavailable")
            page = xml(read(chapter))
            body = next((n for n in page.iter() if local(n.tag)=="body"), None)
            if body is None:
                raise EbookError("EPUB chapter has no readable body")
            out.extend(paragraphs(body))
        return out


def convert(path, max_bytes=None):
    """Return (format, UTF-8 bytes) for supported ebooks, otherwise None for ordinary TXT."""
    limit = min(max_bytes or XML_LIMIT, XML_LIMIT)
    with path.open("rb") as stream:
        prefix = stream.read(8192)
    if prefix.startswith(b"PK\x03\x04"):
        try:
            rows = epub(path, limit)
        except (zipfile.BadZipFile, RuntimeError, NotImplementedError, OSError):
            raise EbookError("Unreadable EPUB archive") from None
        kind = "epub"
    elif prefix.replace(b"\x00", b"").lstrip(b"\xef\xbb\xbf\xfe\xff \t\n\r").startswith(b"<"):
        if path.stat().st_size > limit:
            raise EbookError("FictionBook exceeds the configured size limit")
        root = xml(path.read_bytes())
        if local(root.tag) != "fictionbook":
            raise EbookError("XML document is not a FictionBook 2 publication")
        rows = []
        for body in root:
            if local(body.tag) == "body":
                rows.extend(paragraphs(body, fb2=True))
        kind = "fb2"
    else:
        return None
    if not rows:
        raise EbookError("Ebook contains no readable paragraphs")
    text = ("\n\n".join(rows)+"\n").encode("utf-8")
    if len(text)>limit:
        raise EbookError("Converted ebook exceeds the configured size limit")
    return kind, text

"""Materialize verified personal media without retaining source addresses in the pack."""
from contextlib import closing, contextmanager
import codecs
import gzip
import hashlib
import http.client
import ipaddress
import json
import os
from pathlib import Path, PureWindowsPath
import re
import socket
import ssl
import stat
import subprocess
import tempfile
import threading
from urllib.parse import quote, urljoin, urlsplit
from urllib.request import getproxies, proxy_bypass

from PIL import Image, ImageOps, ImageSequence, UnidentifiedImageError

from android_artwork import optimize_image
from personal_shape import ShapeError, rasterize_shape
from personal_ebook import EPUB_TYPES, FB2_TYPES, EbookError, convert as convert_ebook


class AssetError(ValueError):
    """A safe-to-display error. The source reference may contain a signed query."""


class AssetUnavailable(AssetError):
    """Referenced file or service is unavailable for this export."""


_IMAGE_FORMATS = {'JPEG': 'jpg', 'PNG': 'png', 'WEBP': 'webp', 'GIF': 'gif', 'BMP': 'bmp', 'AVIF': 'avif', 'HEIF': 'heif', 'HEIC': 'heif'}
_MEDIA_FORMATS = 'mov,mp4,m4a,3gp,3g2,mj2,mp3,aac,ogg,flac,wav,matroska,webm,mpegts,mpeg,amr,avi,ac3,eac3'
_HTML = re.compile(r'<\s*(?:!doctype\b|\?xml\b|/?(?:html|head|body|title|meta|script|style|link|iframe|form|div|p|a|img|pre|span|article|h[1-6]|table|svg)(?:\s|/?>))', re.I)
_DECLARED_EXTENSIONS = {
    'image/jpeg': {'jpg'}, 'image/png': {'png'}, 'image/webp': {'webp'}, 'image/gif': {'gif'},
    'image/bmp': {'bmp'}, 'image/avif': {'avif'}, 'image/heif': {'heif'}, 'image/heic': {'heif'}, 'image/svg+xml': set(),
    'audio/mpeg': {'mp3'}, 'audio/mp4': {'m4a'}, 'audio/aac': {'aac'},
    'audio/flac': {'flac'}, 'audio/wav': {'wav'}, 'audio/x-wav': {'wav'},
    'audio/ogg': {'ogg'}, 'video/ogg': {'ogg'}, 'application/ogg': {'ogg'},
    'audio/webm': {'webm'}, 'video/webm': {'webm'}, 'video/mp4': {'mp4', 'm4a'},
    'application/mp4': {'mp4', 'm4a'}, 'video/mp2t': {'ts'}, 'text/plain': {'txt'},
}
_CHUNK = 256 * 1024


def _public_ip(value):
    address = ipaddress.ip_address(value)
    if isinstance(address, ipaddress.IPv6Address) and address.ipv4_mapped is not None:
        address = address.ipv4_mapped
    return address.is_global and not address.is_multicast and not address.is_reserved


def _origin(url):
    if any(ord(char) < 32 or ord(char) == 127 for char in url) or '\\' in url:
        raise AssetError('Invalid HTTPS media address')
    parsed = urlsplit(url)
    if parsed.scheme.lower() != 'https' or not parsed.hostname or '@' in parsed.netloc:
        raise AssetError('Use a public HTTPS media URL without user information')
    host = parsed.hostname.rstrip('.').encode('idna').decode('ascii').lower()
    if '%' in host:
        raise AssetError('Invalid media host')
    try:
        address = ipaddress.ip_address(host)
    except ValueError:
        if not re.fullmatch(r'(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?', host):
            raise AssetError('A public fully qualified media host is required') from None
        if host.endswith(('.localhost', '.local', '.internal', '.lan', '.home', '.test', '.invalid', '.onion')):
            raise AssetError('The HTTPS media host is not public')
    else:
        if not _public_ip(address):
            raise AssetError('The HTTPS media host is not public')
    port = parsed.port if parsed.port is not None else 443
    if not 0 < port <= 65535:
        raise AssetError('Invalid HTTPS media port')
    path = quote(parsed.path or '/', safe="/%:!$&'()*+,;=@-._~")
    if parsed.query:
        path += '?' + quote(parsed.query, safe="%/?@:!$&'()*+,;=-._~")
    return host, port, path


def _open_https(host, port, path):
    proxy = None if proxy_bypass(host) else getproxies().get('https')
    try:
        records = socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)
    except socket.gaierror:
        if not proxy:
            raise AssetUnavailable('The public media hostname could not be resolved') from None
        # In proxy-only environments the configured egress proxy is the DNS resolver.
        records = []
    if any(not _public_ip(entry[4][0]) for entry in records):
        raise AssetError('The HTTPS destination resolves to a non-public address')
    if proxy:
        settings = urlsplit(proxy)
        if settings.scheme != 'http' or not settings.hostname or '@' in settings.netloc:
            raise AssetError('The media downloader requires an anonymous HTTP CONNECT proxy or direct HTTPS')
        tunnel = http.client.HTTPConnection(settings.hostname, settings.port or 80, timeout=35)
        # A trusted, configured proxy applies its own name-based egress policy. Origin
        # credentials, including proxy credentials or cookies from a browser, are never sent.
        tunnel.set_tunnel(host, port)
        try:
            tunnel.connect()
            connection_socket = tunnel.sock
            tunnel.sock = None
        except OSError:
            raise AssetUnavailable('The configured media proxy could not connect to the host') from None
        finally:
            tunnel.close()
    else:
        connection_socket = None
        for family, kind, proto, _, sockaddr in records:
            candidate = socket.socket(family, kind, proto)
            try:
                candidate.settimeout(35)
                candidate.connect(sockaddr)
            except OSError:
                candidate.close()
                continue
            connection_socket = candidate
            break
        if connection_socket is None:
            raise AssetUnavailable('Could not connect to the public media host')
    tls = ssl.create_default_context()
    connection = http.client.HTTPSConnection(host, port, timeout=35, context=tls)
    try:
        connection.sock = tls.wrap_socket(connection_socket, server_hostname=host)
        connection.request('GET', path, headers={'Accept-Encoding': 'identity', 'User-Agent': 'ProtoPlus personal media packer'})
        return connection, connection.getresponse()
    except BaseException:
        connection_socket.close()
        connection.close()
        raise


@contextmanager
def _remote(url, kind):
    for _ in range(6):
        host, port, path = _origin(url)
        connection, response = _open_https(host, port, path)
        with closing(connection), closing(response):
            if response.status in (301, 302, 303, 307, 308):
                location = response.getheader('Location')
                if not location:
                    raise AssetError('Media redirect is missing its destination')
                url = urljoin(url, location)
                continue
            if response.status != 200 or response.getheader('Content-Range'):
                raise AssetUnavailable(f'Media download failed (HTTP {response.status})')
            mime = (response.getheader('Content-Type') or '').partition(';')[0].strip().lower()
            generic = {'', 'application/octet-stream', 'binary/octet-stream', 'application/binary'}
            additional = {'audio': {'application/ogg', 'application/mp4', 'video/mp4'},
                          'video': {'application/mp4', 'application/ogg', 'application/x-matroska'},
                          'text': EPUB_TYPES | FB2_TYPES, 'image': set()}
            if mime not in generic | additional[kind] and not (mime == 'text/plain' if kind == 'text' else mime.startswith(kind + '/')):
                raise AssetError('HTTP media type does not match the requested asset kind')
            length = response.getheader('Content-Length')
            if length is not None and not re.fullmatch(r'[0-9]+', length):
                raise AssetError('Invalid HTTP media length')
            expected = int(length) if length is not None else None
            encoding = response.getheader('Content-Encoding', 'identity').lower()
            if encoding in ('', 'identity'):
                yield response, expected, mime
            elif encoding in ('gzip', 'x-gzip'):
                with gzip.GzipFile(fileobj=response) as decoded:
                    yield decoded, None, mime
                # http.client tracks the outstanding wire length independently of inflation.
                if expected is not None and response.length not in (0, None):
                    raise AssetError('Incomplete compressed personal asset')
            else:
                raise AssetError('Unsupported HTTP transfer encoding for personal media')
            return
    raise AssetError('Too many media redirects')


@contextmanager
def _local(ref, base_dir):
    windows = PureWindowsPath(ref)
    relative = Path(ref.replace('\\', '/'))
    if relative.is_absolute() or windows.drive or windows.root or '\x00' in ref:
        raise AssetError('Local media must be a relative path inside the export')
    if base_dir is None:
        raise AssetError('A local media reference requires an export directory')
    base = Path(base_dir).resolve(strict=True)
    source = (base / relative).resolve()
    if source == base or not source.is_relative_to(base):
        raise AssetError('Local media escapes the export directory')
    # Follow in-export symlinks during resolution, then open the resolved components
    # without following replacements. O_NONBLOCK avoids hanging on special files.
    entries = source.relative_to(base).parts
    directory = os.open(base, os.O_NOFOLLOW | os.O_DIRECTORY | os.O_RDONLY)
    try:
        for name in entries[:-1]:
            child = os.open(name, os.O_NOFOLLOW | os.O_DIRECTORY | os.O_RDONLY, dir_fd=directory)
            os.close(directory)
            directory = child
        fd = os.open(entries[-1], os.O_NOFOLLOW | os.O_NONBLOCK | os.O_RDONLY, dir_fd=directory)
    finally:
        os.close(directory)
    with os.fdopen(fd, 'rb') as stream:
        info = os.fstat(stream.fileno())
        if not stat.S_ISREG(info.st_mode):
            raise AssetError('Local media must be a regular file')
        yield stream, info.st_size, None


def _check_text(path):
    decoder = codecs.getincrementaldecoder('utf-8-sig')('strict')
    remaining = ''
    has_text = False
    with path.open('rb') as data:
        head = data.read(128).lstrip()
        if head.startswith((b'%PDF-', b'{\\rtf', b'#EXTM3U')):
            raise AssetError('Expected plain UTF-8 book text')
        data.seek(0)
        while True:
            chunk = data.read(_CHUNK)
            text = decoder.decode(chunk, final=not chunk)
            if re.search(r'[\x00-\x08\x0b\x0e-\x1f\x7f]', text) or _HTML.search(remaining + text):
                raise AssetError('Expected plain UTF-8 book text, not markup or binary data')
            has_text |= bool(text.strip())
            if not chunk:
                break
            remaining = text[-128:]
    if not has_text:
        raise AssetError('Personal text asset is empty')
    return 'txt'


def _check_media(path, kind):
    # Permit only self-contained containers; a playlist must not open another URL or file.
    args = ['ffprobe', '-v', 'error', '-protocol_whitelist', 'file', '-format_whitelist', _MEDIA_FORMATS,
            '-count_packets', '-show_entries', 'format=format_name:stream=codec_name,codec_type,nb_read_packets,width,height,sample_rate:stream_disposition=attached_pic',
            '-of', 'json', str(path)]
    try:
        result = subprocess.run(args, capture_output=True)
    except FileNotFoundError:
        raise AssetError('Install ffprobe to validate personal audio and video') from None
    if result.returncode or result.stderr:
        raise AssetError('Invalid or unsupported self-contained media')
    info = json.loads(result.stdout)
    streams = [s for s in info.get('streams', []) if str(s.get('nb_read_packets', '')).isdigit() and int(s['nb_read_packets']) > 0]
    video = [s for s in streams if s.get('codec_type') == 'video' and not s.get('disposition', {}).get('attached_pic')
             and s.get('codec_name') and s.get('width', 0) > 0 and s.get('height', 0) > 0]
    audio = [s for s in streams if s.get('codec_type') == 'audio' and s.get('codec_name') and int(s.get('sample_rate') or 0) > 0]
    if (kind == 'audio' and (not audio or video)) or (kind == 'video' and not video):
        raise AssetError('Media lacks the requested audio or video stream')
    fmt = info.get('format', {}).get('format_name', '').split(',')[0]
    if not fmt or fmt not in _MEDIA_FORMATS.split(','):
        raise AssetError('Unsupported media container')
    if fmt == 'mov':
        return 'm4a' if kind == 'audio' else 'mp4'
    if fmt == 'matroska':
        with path.open('rb') as stream:
            return 'webm' if b'webm' in stream.read(4096) else 'mkv'
    return {'mpegts': 'ts', 'mpeg': 'mpg'}.get(fmt, fmt)


def _extension(path, kind):
    if kind == 'text':
        return _check_text(path)
    if kind != 'image':
        return _check_media(path, kind)
    try:
        image = Image.open(path)
    except UnidentifiedImageError:
        with path.open('rb') as data:
            head = data.read(64)
        if head[4:8] == b'ftyp' and head[8:12] in (b'avif', b'avis', b'heic', b'heix', b'hevc', b'hevx', b'mif1', b'msf1'):
            try:
                import pillow_heif
                pillow_heif.register_heif_opener()
                image = Image.open(path)
            except (ImportError, OSError, ValueError):
                raise AssetError('Install Pillow with AVIF/HEIF decoding to import this image') from None
        else:
            raise
    with image:
        extension = _IMAGE_FORMATS.get(image.format)
        if not extension:
            raise AssetError('Unsupported personal image format')
        image.verify()
    with Image.open(path) as image:
        image.load()
    return extension


def _android26_image(path):
    with Image.open(path) as original:
        frames, durations = [], []
        loop = original.info.get('loop', 0)
        color = {'icc_profile': original.info['icc_profile']} if original.info.get('icc_profile') else {}
        for frame in ImageSequence.Iterator(original):
            pixels = ImageOps.exif_transpose(frame).convert('RGBA')
            pixels.info.clear()
            frames.append(pixels)
            durations.append(frame.info.get('duration', 0))
    # The first APNG frame is also a regular transparent PNG on older Android.
    if len(frames) > 1:
        frames[0].save(path, format='PNG', save_all=True, append_images=frames[1:], duration=durations, loop=loop, **color)
        return 'png'
    pixels = frames[0]
    if pixels.getextrema()[3][0] < 255:
        pixels.save(path, format='PNG', **color)
        return 'png'
    pixels.convert('RGB').save(path, format='JPEG', quality=94, subsampling=0, **color)
    return 'jpg'


class PersonalAssets:
    def __init__(self, asset_root, *, max_bytes=None):
        self.root = Path(asset_root).resolve()
        self.directory = self.root / 'personal' / 'assets'
        if not self.directory.resolve().is_relative_to(self.root):
            raise AssetError('Asset output directory escapes the selected root')
        self.directory.mkdir(parents=True, exist_ok=True)
        if max_bytes is not None and (not isinstance(max_bytes, int) or max_bytes < 1):
            raise AssetError('max_bytes must be a positive number of bytes per asset')
        self.max_bytes = max_bytes
        self._sizes = {}
        self._image_sources = {}
        self._lock = threading.Lock()

    @property
    def count(self):
        with self._lock:
            return len(self._sizes)

    @property
    def bytes(self):
        with self._lock:
            return sum(self._sizes.values())

    @property
    def artwork_report(self):
        with self._lock:
            rows = list(self._image_sources.values())
        return {'unique_inputs': len(rows), 'optimized': sum(row[2].optimized for row in rows),
                'source_bytes': sum(row[3] for row in rows),
                'encoder_input_bytes': sum(row[2].source_bytes for row in rows),
                'encoder_output_bytes': sum(row[2].output_bytes for row in rows)}

    def materialize(self, ref, kind, base_dir, *, expected_sha256=None):
        if kind not in ('shape', 'image', 'audio', 'video', 'text') or not isinstance(ref, str) or not ref:
            raise AssetError('A nonempty media reference and valid asset kind are required')
        temporary = None
        try:
            local = not urlsplit(ref).scheme
            if kind == 'shape':
                kind = 'image'
            source = _local(ref, base_dir) if local else _remote(ref, kind)
            checksum = hashlib.sha256()
            size = 0
            with source as (stream, expected, mime):
                if self.max_bytes is not None and expected is not None and expected > self.max_bytes:
                    raise AssetError('Personal media exceeds the configured per-asset byte limit')
                with tempfile.NamedTemporaryFile(dir=self.directory, prefix='.incoming-', delete=False) as output:
                    temporary = Path(output.name)
                    while chunk := stream.read(_CHUNK):
                        size += len(chunk)
                        if self.max_bytes is not None and size > self.max_bytes:
                            raise AssetError('Personal media exceeds the configured per-asset byte limit')
                        checksum.update(chunk)
                        output.write(chunk)
                if not size or expected is not None and expected != size:
                    raise AssetError('Empty or incomplete personal asset')
            source_hash = checksum.hexdigest()
            original_size = size
            if expected_sha256 is not None and expected_sha256 != source_hash:
                raise AssetError('Source asset hash mismatch (SHA-256)')
            if kind == 'text':
                converted = convert_ebook(temporary, self.max_bytes)
                source_format = converted[0] if converted else 'txt'
                expected_format = ('epub' if mime in EPUB_TYPES else 'fb2' if mime in FB2_TYPES
                                   else 'txt' if mime == 'text/plain' else None)
                if expected_format and source_format != expected_format:
                    raise AssetError('Book format does not match its declared HTTP type')
                if converted:
                    text = converted[1]
                    temporary.write_bytes(text)
                    size, checksum = len(text), hashlib.sha256(text)
            if kind == 'image':
                with temporary.open('rb') as data:
                    xml = data.read(1024).removeprefix(codecs.BOM_UTF8).lstrip().startswith(b'<')
                if xml and not local:
                    raise AssetError('Only local export files may supply SVG shapes')
                with self._lock:
                    cached = self._image_sources.get(source_hash)
                if cached:
                    raw_extension, uri, _, _ = cached
                    if mime in _DECLARED_EXTENSIONS and raw_extension not in _DECLARED_EXTENSIONS[mime]:
                        raise AssetError('Decoded media does not match the declared HTTP type')
                    return uri
                if xml:
                    rasterize_shape(temporary)
                    size = temporary.stat().st_size
                    if self.max_bytes is not None and size > self.max_bytes:
                        raise AssetError('Rendered SVG exceeds the configured per-asset byte limit')
            extension = _extension(temporary, kind)
            raw_extension = extension
            if mime in _DECLARED_EXTENSIONS and extension not in _DECLARED_EXTENSIONS[mime]:
                raise AssetError('Decoded media does not match the declared HTTP type')
            if extension in ('avif', 'heif'):
                extension = _android26_image(temporary)
                size = temporary.stat().st_size
                if self.max_bytes is not None and size > self.max_bytes:
                    raise AssetError('Android-compatible image exceeds the configured per-asset byte limit')
            if kind == 'image':
                artwork = optimize_image(temporary, temporary)
                extension = artwork.ext
                size = artwork.output_bytes
                if xml or raw_extension in ('avif', 'heif') or artwork.optimized:
                    with temporary.open('rb') as data:
                        checksum = hashlib.file_digest(data, 'sha256')
            digest = checksum.hexdigest()
            name = digest + '.' + extension
            os.replace(temporary, self.directory / name)
            uri = 'asset:///personal/assets/' + name
            with self._lock:
                self._sizes[digest] = size
                if kind == 'image':
                    self._image_sources[source_hash] = (raw_extension, uri, artwork, original_size)
            return uri
        except (FileNotFoundError, ConnectionError, TimeoutError, socket.gaierror):
            raise AssetUnavailable('Requested media file or service is unavailable') from None
        except (ShapeError, EbookError) as error:
            raise AssetError(str(error)) from None
        except AssetError:
            raise
        except (OSError, ValueError, RuntimeError, EOFError, http.client.HTTPException, subprocess.SubprocessError,
                Image.DecompressionBombError, SyntaxError):
            # Exception text from DNS, redirects, media tools or filesystem may include export data.
            raise AssetError('Could not read or validate the personal ' + kind + ' asset') from None
        finally:
            if temporary is not None:
                temporary.unlink(missing_ok=True)

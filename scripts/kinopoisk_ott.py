"""Read the saved Kinopoisk OTT viewer results without executing the page or loading its resources."""
import hashlib
import re
from html.parser import HTMLParser
from pathlib import Path, PurePosixPath
from urllib.parse import parse_qs, unquote, urlsplit

TYPES = {'ott-title', 'ott-showcase', 'ott-channel', 'ott-collection'}
HD_HOST = 'hd.kinopoisk.ru'
VIEWER = 'kp.viewer.mediapers.yandex.net'
HEX = re.compile(r'[a-fA-F0-9]{32}')
SLUG = re.compile(r'[A-Za-z0-9_-]+')
VOID = set('area base br col embed hr img input link meta param source track wbr'.split())


class Node:
    def __init__(self, tag, attrs):
        self.tag, self.attrs, self.parts = tag, attrs, []

    def children(self, tag=None):
        return [part for part in self.parts if isinstance(part, Node) and (not tag or part.tag == tag)]

    def descendants(self, tag=None):
        for child in self.children():
            if not tag or child.tag == tag:
                yield child
            yield from child.descendants(tag)

    def text(self):
        return ''.join(part.text() if isinstance(part, Node) else part for part in self.parts).strip()

    def classes(self):
        return self.attrs.get('class', '').split()


class Results(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.root, self.stack, self.origin = None, [], None

    def handle_comment(self, data):
        if not self.root:
            saved = re.match(r'\s*saved from url=\(\d+\)(https?://\S+)', data, re.I)
            if saved:
                self.origin = urlsplit(saved[1]).hostname

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if not self.stack and not (tag == 'div' and attrs.get('id') == 'results'):
            return
        # Keep only visible result structure, text, links and image references. Drop
        # form values, script text, event handlers, debug requests and request headers.
        allowed = ('class', 'href', 'alt', 'src', 'data-lazy', 'data-slick-index', 'title')
        node = Node(tag, {k: attrs[k] for k in allowed if isinstance(attrs.get(k), str)})
        if self.stack:
            self.stack[-1].parts.append(node)
        elif self.root:
            raise ValueError('The OTT page contains multiple result blocks')
        else:
            self.root = node
        if tag not in VOID:
            self.stack.append(node)

    def handle_endtag(self, tag):
        for i in range(len(self.stack) - 1, -1, -1):
            if self.stack[i].tag == tag:
                del self.stack[i:]
                return

    def handle_data(self, data):
        if self.stack and self.stack[-1].tag in ('h5', 'h2', 'b', 'p', 'a'):
            self.stack[-1].parts.append(data)


def canonical_film_url(link):
    """Return the public numeric film identity explicitly attached to this one object."""
    if not isinstance(link, str):
        return ""
    parts = urlsplit(link)
    if parts.scheme != "https" or parts.netloc not in ("www.kinopoisk.ru", "kinopoisk.ru"):
        return ""
    match = re.fullmatch(r"/(film|series)/([1-9][0-9]{0,17})/?", parts.path)
    return f"https://www.kinopoisk.ru/{match[1]}/{match[2]}/" if match else ""


def ott_identity(link):
    parsed = urlsplit(link)
    if parsed.scheme != 'https' or parsed.netloc != HD_HOST or parsed.fragment:
        raise ValueError('Unsupported public OTT destination')
    if not parsed.query:
        match = re.fullmatch(r'/film/([a-fA-F0-9]{32})/?', parsed.path)
        if match:
            return 'ott-title', 'hd-' + match[1].lower()
        match = re.fullmatch(r'/showcase/([A-Za-z0-9_-]+)/?', parsed.path)
        if match:
            return 'ott-showcase', 'ott-showcase-' + match[1]
    query = parse_qs(parsed.query, keep_blank_values=True)
    values = query.get('openedChannelId', [])
    if parsed.path.rstrip('/') == '/channels' and set(query) == {'openedChannelId'} and len(values) == 1 and HEX.fullmatch(values[0]):
        return 'ott-channel', 'ott-channel-' + values[0].lower()
    raise ValueError('Unsupported public OTT destination')


def image_reference(image, page):
    src = image.attrs.get('src', '').strip()
    lazy = image.attrs.get('data-lazy', '').strip()
    def remote(value):
        parsed = urlsplit(value)
        return (parsed.scheme in ('https', 'http') and parsed.netloc in {'avatars.mds.yandex.net', 'avatars.mds.yandex.com'}
                and not parsed.query and not parsed.fragment)
    if src and remote(src):
        return urlsplit(src)._replace(scheme='https').geturl()
    relative = ''
    if src and not urlsplit(src).scheme:
        path = PurePosixPath(unquote(src))
        if (not path.is_absolute() and len(path.parts) >= 2 and '..' not in path.parts
                and not any(c in src for c in ('\\', '?', '#', '\x00', ':'))
                and path.parts[0] in {page.stem + '_files', page.stem + '.files'}):
            if not path.name.lower().startswith(('not_found', 'not-found')):
                target = (page.parent / path).resolve()
                if target.is_relative_to(page.parent):
                    relative = path.as_posix()
                    if target.is_file():
                        return relative
    return urlsplit(lazy)._replace(scheme="https").geturl() if lazy and remote(lazy) else relative


def _card(card, page, shelf_key, position):
    images = list(card.descendants('img'))
    if len(images) != 1:
        raise ValueError('OTT card must have one title illustration')
    image = images[0]
    title = image.attrs.get('alt', '').strip()
    if not title:
        raise ValueError('OTT card is missing its visible title')
    links = {anchor.attrs.get('href', '') for anchor in card.descendants('a')
             if urlsplit(anchor.attrs.get('href', '')).hostname == HD_HOST}
    if len(links) > 1:
        raise ValueError('OTT card refers to multiple different titles')
    if links:
        link = links.pop()
        if link.startswith('http://hd.kinopoisk.ru/'):
            link = 'https:' + link[5:]
        kind, key = ott_identity(link)
        item = {'id': key, 'type': kind, 'title': title, 'url': link}
    else:
        if not card.attrs.get('data-slick-index') or card.children('table'):
            raise ValueError('Unrecognized OTT card without a public link')
        # The viewer supplies a display title and illustration, without an entity ID.
        digest = hashlib.sha256(f'{shelf_key}\0{position}\0{title}'.encode()).hexdigest()[:24]
        item = {'id': 'ott-collection-' + digest, 'type': 'ott-collection', 'title': title}
    artwork = image_reference(image, page)
    if artwork:
        item['image'] = artwork
    return item


def load_ott_html(path, uid):
    page = Path(path).resolve()
    parsed = Results()
    parsed.feed(page.read_text(encoding='utf-8-sig'))
    parsed.close()
    root = parsed.root
    if not root or parsed.origin not in (None, VIEWER):
        raise ValueError('This file is not a saved Kinopoisk OTT result page')
    headings = root.children('h5')
    if len(headings) != 1:
        raise ValueError('The saved result does not identify its request')
    # The form input is editable and is never treated as evidence of ownership.
    request = re.match(r'^GOT\s+(/data_v3\?\S+)(?:\s|$)', headings[0].text())
    if not request or not re.fullmatch(r'[1-9][0-9]{0,19}', str(uid)):
        raise ValueError('The OTT result has no observed numeric owner')
    owners = parse_qs(urlsplit(request[1]).query).get('uid', [])
    if owners != ['p:' + str(uid)]:
        raise ValueError('The OTT result is for a different owner')
    result = []
    shelf = None
    consumed = True
    for row in root.children('div'):
        if 'row' not in row.classes():
            continue
        header = row.children('h2')
        if header:
            if len(header) != 1 or not consumed:
                raise ValueError('Unrecognized OTT section order')
            shelf = {'title': header[0].text(), 'items': []}
            key = header[0].attrs.get('title', '').strip()
            if not shelf['title']:
                raise ValueError('OTT shelf is missing its heading')
            if key:
                shelf['id'] = key
            result.append(shelf)
            consumed = False
            continue
        if shelf is None or consumed:
            raise ValueError('OTT rows do not alternate headings and content')
        slides = [n for n in row.descendants() if 'data-slick-index' in n.attrs and 'slick-cloned' not in n.classes()]
        if slides:
            indices = [n.attrs['data-slick-index'] for n in slides]
            if indices != [str(i) for i in range(len(slides))]:
                raise ValueError('OTT slider has missing or reordered source indices')
            cards = slides
        else:
            cards = list(row.descendants('table'))
        if not cards and list(row.descendants('img')):
            raise ValueError('Unsupported OTT card markup')
        for i, card in enumerate(cards):
            shelf['items'].append(_card(card, page, shelf.get('id', shelf['title']), i))
        consumed = True
    if not result or not consumed:
        raise ValueError('Incomplete OTT result document')
    return {'cinema': result}

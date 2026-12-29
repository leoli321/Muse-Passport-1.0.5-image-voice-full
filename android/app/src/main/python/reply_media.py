"""Find the picture, voice or audio file attached to a Muse reply.

Muse does not document how it attaches files, so accept the usual shapes: a
typed attachment, an image_url style field, inline base64, or a link in text.
"""
import base64
import re
from collections import namedtuple
from urllib.parse import urlsplit

MIME_KEYS = {"mime", "mime_type", "mimetype", "content_type", "media_type"}
TYPE_KEYS = {"type", "kind"}
NAME_KEYS = {"name", "filename", "file_name"}
TEXT_KEYS = {"display_text", "content", "text", "caption", "transcript"}
DATA_KEYS = {"data", "base64", "data_base64", "b64", "content", "bytes", "audio", "voice", "audio_data",
             "audio_base64", "image", "image_data", "image_base64"}
OTHER_MESSAGE = ("reply_to", "parent", "quote", "user", "request")
INLINE_LIMIT = 6 * 1024 * 1024
Kind = namedtuple("Kind", "mime extensions word skip")
AUDIO = Kind(("audio/", "application/ogg"), {"mp3", "m4a", "aac", "wav", "ogg", "oga", "opus", "flac", "amr", "weba"},
             re.compile(r"(?:^|_)(?:audio|voice|music|sound)(?:_|$)"), re.compile(r"image|cover|thumb|avatar|icon", re.I))
IMAGE = Kind(("image/",), {"jpg", "jpeg", "png", "webp", "gif", "bmp"},
             re.compile(r"(?:^|_)(?:image|photo|picture|img)(?:_|$)"), re.compile(r"thumb|avatar|icon", re.I))
# Chinese punctuation right after a link is not part of it.
_LINK = re.compile(r"https?://[^\s<>\"')\]\u2018-\u201d\u2026\u3000-\u303f\uff00-\uff0f\uff1a-\uff20\uff3b-\uff40\uff5b-\uff65]+(?<![.,;:!?*])", re.I)
# Muse serves its generated files here; messages may leave out the host.
# Not re.I: the "i" of muse.ai would then match the Turkish dotless i in the range.
_SITE = "https://muse.ai"
_SITE_FILE = re.compile(r"(?:^|(?<=[\s(\[<\"'\u0080-\uffff]))/files/[^\s<>\"')\]]+")
_WHOLE_LINK = re.compile(r"https?://(?:(?!(?<=[^\x00-\x7f])https?://)[^\s<>\"])+", re.I)
_BASE64 = re.compile(r"[A-Za-z0-9+/_-]{64}")


def _named(kind, value):
    return bool(kind.word.search(re.sub(r"(?<=[a-z])(?=[A-Z])", "_", value).lower().replace("-", "_")))


def _extension(value):
    try:
        return urlsplit(value).path.rpartition(".")[2].lower()
    except ValueError:
        return ""


def _decode(value):
    try:
        value = re.sub(r"\s+", "", value).replace("-", "+").replace("_", "/")
        data = base64.b64decode(value + "=" * (-len(value) % 4), validate=True)
        return data if 0 < len(data) <= INLINE_LIMIT else None
    except ValueError:
        return None


def _string(kind, key, value, typed):
    value = _SITE_FILE.sub(lambda match: _SITE + match.group(0), value) if len(value) < 100000 else value
    if key.lower() in TEXT_KEYS and not (typed and (value[:5].lower() == "data:" or _BASE64.match(value) or _WHOLE_LINK.fullmatch(value.strip()))):
        for match in _WHOLE_LINK.finditer(value):
            link = _LINK.match(match.group(0))
            if link and _extension(link.group(0)) in kind.extensions:
                return link.group(0)
            # The file name itself may contain Chinese punctuation.
            link = re.match(r"[^)\]]+?\.(?:%s)(?![A-Za-z0-9])" % "|".join(kind.extensions), match.group(0), re.I)
            if link:
                return link.group(0)
        return None
    if value[:5].lower() == "data:":
        if not value[5:30].lower().startswith(kind.mime):
            return None
        head, _, body = value.partition(",")
        return _decode(body) if head.lower().endswith(";base64") else None
    link = _WHOLE_LINK.fullmatch(value.strip())
    if link:
        return link.group(0) if typed or _extension(link.group(0)) in kind.extensions else None
    if typed and key.lower() in DATA_KEYS and _BASE64.match(value):
        return _decode(value)
    return None


def find_media(kind, value, key="", typed=False, depth=0):
    """An https link (str), the encoded file itself (bytes), or None."""
    if depth > 7:
        return None
    if isinstance(value, str):
        return _string(kind, key, value, typed)
    if isinstance(value, list):
        items = [(key, item) for item in value[:20]]
    elif isinstance(value, dict):
        strings = {name.lower(): item for name, item in value.items() if isinstance(item, str)}
        mime = next((strings[name] for name in MIME_KEYS if name in strings), "")
        if "/" in mime and not mime.lower().startswith(("application/octet-stream", "multipart/")):
            typed = mime.lower().startswith(kind.mime)  # a cover image inside "audio" is not audio
        else:
            typed = (typed or any(_named(kind, strings.get(name, "")) for name in TYPE_KEYS)
                     or any(_extension(strings.get(name, "")) in kind.extensions for name in NAME_KEYS))
        items = [(name, item) for name, item in value.items()
                 if not name.lower().startswith(OTHER_MESSAGE) and name.lower() not in MIME_KEYS | TYPE_KEYS | NAME_KEYS]
    else:
        return None
    for name, item in items:
        named = isinstance(value, dict) and _named(kind, name)
        if isinstance(value, dict) and kind.skip.search(name):
            continue
        found = find_media(kind, item, name, typed or named, depth + 1)
        if found:
            return found
    return None

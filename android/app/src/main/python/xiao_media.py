"""Extract media references, never treat a webpage or arbitrary text as audio."""
import re
from urllib.parse import urlsplit

_LINK = re.compile(r'(!?)\[([^\]\n]{0,160})\]\((https://[^\s<>"]+?)\)|https://[^\s<>"，。！？；、）】]+', re.I)
_EXT = {"image": (".jpg", ".jpeg", ".webp", ".png"), "audio": (".mp3", ".m4a", ".wav", ".aac", ".ogg", ".opus", ".flac")}


def classify(url, hint=None):
    if not isinstance(url, str) or len(url) > 4096 or "\\" in url or any(c.isspace() for c in url):
        return None
    try:
        u = urlsplit(url)
        if (u.scheme != "https" or not u.hostname or "." not in u.hostname
                or u.username is not None or u.port not in (None, 443)
                or u.hostname.endswith((".local", ".internal", ".metaaivm.com"))
                or re.fullmatch(r"[\d.]+", u.hostname)):
            return None
    except ValueError:
        return None
    for kind, extensions in _EXT.items():
        if u.path.lower().endswith(extensions):
            return kind
    return hint if hint in _EXT else None


def collect(event, media):
    for kind in _EXT:
        url = event.get(kind + "_url")
        if not url and event.get("type") == kind:
            url = event.get("url")
        if url and classify(url, kind) == kind:
            media.setdefault(kind, url)


def parse(text, media):
    def replace(match):
        url = match[3] or match[0].rstrip(".,;!?)")
        kind = classify(url, "image" if match[1] else None)
        if not kind:
            return match[0]
        media.setdefault(kind, url)
        return (match[2] or "") + ("" if match[3] else match[0][len(url):])
    clean = _LINK.sub(replace, text).strip()
    if media and not clean.strip(" .,;，。；"):
        return " · ".join(label for key, label in (("image", "图片"), ("audio", "音频")) if key in media)
    return clean

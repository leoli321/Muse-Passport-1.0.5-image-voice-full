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


def picture_query(transcript):
    """Only explicit requests with a subject, never arbitrary conversation."""
    text = (transcript or "").strip(" ，。！!？?、")
    text = re.sub(r"^(?:小智|你好小智|小智小智)[，,、 ]*", "", text)
    if len(text) > 72 or re.search(r"不要|不用|别发|为什么|怎么|不能|无法|https?[:：]|[，。；！？]", text):
        return None
    m = re.fullmatch(r"(?:小智)?(?:请|麻烦)?(?:帮我|给我|我想|我想要|我想看|我要|能不能|能否|可以)?"
                     r"(?:搜索|搜一下|搜|找一下|查找|找|发给我|发来|发|看一下|看看|看|展示|显示|来|生成|画|给我)"
                     r"(?:给我|一下)?(?:一|1)?(?:张|幅|个)?(.{1,32}?)(?:的)?(?:图片|照片|相片|图像|图)(?:吧|吗|好吗)?", text)
    if not m:
        return None
    subject = m[1].strip(" 的")
    if not subject or subject in ("一", "个", "张", "一张", "一幅", "一个") or re.search(r"\d{6}",subject):
        return None
    return subject


def thumbnails(page):
    import html
    # Only public Bing thumbnails, never arbitrary full-resolution URLs in HTML.
    body = html.unescape(page).replace("\\/", "/")
    seen = set()
    for match in re.finditer(r"https://(?:tse[1-4]\.mm\.bing\.net|th\.bing\.com)/th\?id=OIP\.[A-Za-z0-9_-]+", body):
        url = match[0]
        if url not in seen:
            seen.add(url)
            yield url + "&w=480&h=320&c=6&pid=Api"
            if len(seen) == 3:
                return

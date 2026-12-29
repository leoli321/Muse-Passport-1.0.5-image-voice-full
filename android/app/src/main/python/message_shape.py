"""Describe Muse events by structure only, to learn how audio is delivered.

Message text, IDs, tokens and full links never leave this module: strings are
reduced to a length and a kind. Only short values of TYPE_KEYS are kept.
"""
import base64
from collections import OrderedDict
import json
import re
import threading
from urllib.parse import urlsplit

LIMIT = 40
TYPE_KEYS = {"type", "kind", "event", "mime", "mime_type", "mimetype", "content_type", "media_type",
             "format", "codec", "encoding", "modality", "output_modality", "role", "status"}
# Digits usually mean an ID, so only known names such as mp3 or data_base64 may have them.
_TYPE = re.compile(r"(?:[a-z][a-z_.+-]{0,30}(?:/[a-z0-9][a-z0-9_.+-]{0,30})?|mp[34]|m4a|m3u8|base64|pcm[a-z0-9_]{0,12}"
                   r"|(?:opus|aac|wav|mp3)_[0-9]{1,6}(?:_[0-9]{1,6})?)\Z", re.I)
_KEY = re.compile(r"(?=.{1,40}\Z)(?:[A-Za-z_]|(?<![A-Za-z0-9])(?:mp[34]|m4a|m3u8)(?![A-Za-z0-9])|(?<=[Bb]ase)64|(?<=[Bb])64)+\Z")
_LINK = re.compile(r"https?://[^\s\"'<>)\]]+", re.I)
_EXTENSIONS = {"mp3", "m4a", "aac", "wav", "ogg", "oga", "opus", "flac", "webm", "mp4", "amr", "m3u8",
               "jpg", "jpeg", "png", "webp", "gif", "pdf", "html"}


def _magic(head):
    for prefix, name in ((b"ID3", "mp3"), (b"OggS", "ogg"), (b"fLaC", "flac"), (b"RIFF", "wav/webp"),
                         (b"\x1aE\xdf\xa3", "webm"), (b"#!AMR", "amr"), (b"\xff\xd8\xff", "jpeg"), (b"\x89PNG", "png")):
        if head.startswith(prefix):
            return name
    if head[4:8] == b"ftyp":
        return "mp4/m4a"
    if len(head) > 1 and head[0] == 0xff and head[1] & 0xe0 == 0xe0:
        return "aac" if head[1] & 0x06 == 0 else "mp3"
    return ""


def _link(url):
    try:
        parts = urlsplit(url)
        extension = parts.path.rpartition(".")[2].lower()
        return "%s://…%s%s" % (parts.scheme.lower(), "." + extension if extension in _EXTENSIONS else "(无扩展名)",
                               " 带参数" if parts.query else "")
    except ValueError:
        return "无效链接"


def _string(key, value):
    if key.lower() in TYPE_KEYS and _TYPE.match(value):
        return value
    result = "文字(%d)" % len(value)
    if value.startswith("data:"):
        mime = value[5:60].split(";")[0].split(",")[0]
        return "data:%s(%d)" % (mime if _TYPE.match(mime) else "?", len(value))
    files = re.findall(r"\[file:([a-z]+/[a-z0-9.+-]{1,30})", value)
    if files:
        result += " 附件标记[" + ", ".join(files[:4]) + "]"
    elif re.match(r"/[^\s]+\Z", value):
        result += " 相对路径"
    links = _LINK.findall(value)
    if links:
        return result + " 链接[" + ", ".join(_link(link) for link in links[:4]) + "]"
    if len(value) >= 64 and re.match(r"[A-Za-z0-9+/_-]{64}", value):
        try:
            magic = _magic(base64.b64decode(value[:64], altchars=b"-_" if re.search("[-_]", value[:64]) else None))
        except ValueError:
            magic = ""
        result = "编码数据(%d%s)" % (len(value), " " + magic if magic else "")
    return result


def shape(value, key="", depth=0):
    if isinstance(value, dict):
        if depth >= 7:
            return "{…}"
        fields = [(name if _KEY.match(name) else "<键>", name, item) for name, item in list(value.items())[:40]]
        return "{" + ", ".join("%s: %s" % (label, shape(item, name, depth + 1)) for label, name, item in fields) + "}"
    if isinstance(value, list):
        if depth >= 7:
            return "[…]"
        return "[%d 项%s]" % (len(value), "".join(" " + shape(item, key, depth + 1) for item in value[:4]))
    if isinstance(value, str):
        return _string(key, value)
    if isinstance(value, bool):
        return "是/否"
    return "空" if value is None else "数字"


class ShapeLog:
    def __init__(self):
        self.lock = threading.Lock()
        self.entries = OrderedDict()   # shape without lengths -> [count, latest shape]

    def clear(self):
        with self.lock:
            self.entries.clear()

    def add(self, item):
        payload = item.get("payload")
        # Text deltas are one entry per word; their start and end are enough.
        if item.get("event") == "delta.text_append" and isinstance(payload, dict) and set(payload) <= {
                "message_id", "text", "reply_to_message_id"}:
            return
        self._add(shape(item))

    def note(self, text):
        self._add(text)

    def _add(self, text):
        key = re.sub(r"\(\d+", "(", text)
        with self.lock:
            count = self.entries.pop(key, [0])[0] + 1
            self.entries[key] = [count, text]
            while len(self.entries) > LIMIT:
                self.entries.popitem(last=False)

    def report(self):
        with self.lock:
            return "\n\n".join("%d. ×%d %s" % (n, count, text)
                               for n, (count, text) in enumerate(self.entries.values(), 1))


LOG = ShapeLog()


def report():
    return LOG.report()


def clear():
    LOG.clear()


def line_too_long(size):
    LOG.note("单条消息超过上限(%d 字节)" % size)


def record(item):
    """Diagnostics must never break the reply path."""
    try:
        LOG.add(item)
    except Exception as error:
        LOG.note("无法解析的消息：%s" % type(error).__name__)

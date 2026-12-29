"""Bounded per-connection reply cache from Muse's public NDJSON subscription."""
import hashlib
import json
import re
from collections import OrderedDict
from urllib.parse import urlsplit, parse_qs

import message_shape
from reply_media import AUDIO, IMAGE, find_media


TEXT_LIMIT = 64 * 1024  # full text remains on the phone, not on the ESP32
CAPTION_PREVIEW = 768   # reply bytes sent to the Passport caption (mirror row)
AUDIO_ONLY = "[语音消息]"
IMAGE_ONLY = "[图片]"
AUDIO_FOUND = "音频：已识别，等待 Passport 读取"
AUDIO_SERVED = "音频：Passport 已读取这条回复"
AUDIO_FAILED = "收到一条语音，但播放失败。"
APPROVAL = "需要授权，请到手机上确认"
APPROVAL_FOUND = "授权：收到授权请求，等待 Passport 读取"
APPROVAL_SERVED = "授权：Passport 已读取提醒"
CAPTION_LIMIT = 1000    # firmware chat-row text is 1024 bytes including NUL


def _image_link(text):
    """First picture URL in a reply: ![alt](url), <img src=...> or a bare link."""
    for match in re.finditer(r'!\[[^\]]*\]\(\s*<?(https?://[^\s)>\'"]+)', text):
        return match.group(1)
    match = re.search(r'<img\b[^>]*?\ssrc=[\'"]?(https?://[^\s\'"<>]+)', text, re.I)
    if match:
        return match.group(1)
    for match in re.finditer(r'https?://[^\s)>\'"]+', text):
        url = match.group(0)
        if re.search(r'\.(?:jpe?g|png|webp|gif|bmp)(?:[?#]|$)', url, re.I):
            return url
    return None


def _row_image(row):
    if row["event_name"] != "message.assistant" or not row["display_text_ready"]:
        return None
    return _image_link(row.get("reader_text", row["display_text"])) or row.get("image_file")


def caption_text(text):
    """Caption bytes for the Passport, keeping the reply's picture link.

    Muse often ends a reply with ![alt](url); the firmware only reads the
    caption, so a picture link past the preview budget used to be dropped and
    the Passport never saw it."""
    raw = text.encode('utf-8')
    if len(raw) <= CAPTION_PREVIEW:
        return text
    cut = raw[:CAPTION_PREVIEW].decode('utf-8', errors='ignore')
    link = _image_link(text)
    if not link or link in cut:
        return cut
    suffix = "\n![img](%s)" % link
    size = len(suffix.encode('utf-8'))
    if size >= CAPTION_LIMIT:
        return cut  # a cut-off URL is useless; the row's image flag still works
    head = raw[:min(CAPTION_PREVIEW, CAPTION_LIMIT - size)].decode('utf-8', errors='ignore')
    return head + suffix


def _approval_id(item):
    value = item.get("approval_id") if isinstance(item, dict) else None
    return value if isinstance(value, str) and value else None


def _undecided(item):
    return (not item.get("decision") and not item.get("decided_at_ms")
            and item.get("status") in (None, "", "pending", "requested", "waiting"))


class ReplyCache:
    def __init__(self, diagnostic=None, reminded=None):
        self.diagnostic = diagnostic
        # Approvals the device has shown. Shared across reconnects, since Muse
        # lists every open approval again on each new subscription.
        self.reminded = OrderedDict() if reminded is None else reminded
        self.buffer = bytearray()
        self.rows = OrderedDict()
        self.seq = 0
        self.mark = 0
        self.note_id = ""
        self.note_ids = set()
        self.agent_busy = False

    def begin(self):
        self.mark = self.seq
        self.note_id = ""
        self.rows.clear()
        self.note_ids.clear()
        self.agent_busy = False

    def note(self, identifier, reply_identifier=""):
        self.note_id = identifier
        self.note_ids = {value for value in (identifier, reply_identifier) if value}
        if identifier and identifier not in self.rows:
            self._row(identifier, "message.user", "[Voice note]", True, "")

    def _row(self, identifier, event, text, ready, parent):
        # Real Muse delta events may put the assistant's own stream/message
        # ID in reply_to_message_id. This is not a parent link. Treat it like
        # an absent parent and never overwrite a genuine earlier user link.
        if event == "message.assistant" and parent == identifier:
            parent = ""
        if identifier not in self.rows:
            self.seq += 1
            self.rows[identifier] = {"seq": self.seq, "message_id": identifier,
                "event_name": event, "reply_to_message_id": parent,
                "display_text": "", "display_text_ready": ready}
        row = self.rows[identifier]
        writing = not row["display_text_ready"]
        raw = text.encode('utf-8')
        truncated = len(raw) > TEXT_LIMIT
        text = raw[:TEXT_LIMIT].decode('utf-8', errors='ignore')
        finished = row.get("finished", False)
        if finished and not ready:
            text = row.get("reader_text", row["display_text"])
        text = text or row.get("reader_text", row.get("display_text", ""))
        row.update(event_name=event, reader_text=text,
                   truncated=bool(truncated or row.get("truncated", False)),
                   display_text=text.encode('utf-8')[:8000].decode('utf-8', errors='ignore'),
                   display_text_ready=bool(ready or finished))
        if ready and event == "message.assistant":
            row["finished"] = True
            if writing and any(other.get("served") and other["seq"] > row["seq"] for other in self.rows.values()):
                # The device is past this row (a sound card overtook the text)
                # and only reads higher numbers.
                self.seq += 1
                row["seq"] = self.seq
                self.rows.move_to_end(identifier)
        if parent:
            row["reply_to_message_id"] = parent
        while len(self.rows) > 32:
            self.rows.popitem(last=False)

    def _media(self, identifier, payload):
        """Remember what a reply attaches: its picture, and the sound to play instead of TTS."""
        row = self.rows.get(identifier)
        if not row or row["event_name"] != "message.assistant":
            return
        for field, kind in (("audio", AUDIO), ("image_file", IMAGE)):
            found = find_media(kind, payload)
            if not found:
                continue
            if field == "audio":
                message_shape.LOG.note(AUDIO_FOUND)
            if isinstance(found, bytes):
                for other in self.rows.values():    # files are large: keep only the newest
                    if isinstance(other.get(field), bytes):
                        other[field] = None
            # Muse repeats messages, and may sign the same link anew each time.
            key = (field, found.split("?")[0] if isinstance(found, str) else hash(found))
            known = row.setdefault("media", {})
            late = "%s#%d" % (identifier[:66], self.seq + 1)
            if known.get(key, identifier if not row.get("served") else None) == identifier:
                row[field] = found
                known[key] = identifier
            elif key in known:
                if known[key] in self.rows:
                    self.rows[known[key]][field] = found
            else:
                known[key] = late
                # Muse shows its voice bubble below a text the device already
                # has. The device never rereads a row, so make it a reply of its own.
                self._row(late, "message.assistant", AUDIO_ONLY if field == "audio" else IMAGE_ONLY, True, row["reply_to_message_id"])
                self.rows[late][field] = found
        if row["display_text_ready"] and not row["display_text"] and (row.get("audio") or row.get("image_file")):
            # The device ignores replies without text.
            row["display_text"] = row["reader_text"] = AUDIO_ONLY if row.get("audio") else IMAGE_ONLY

    def _card(self, identifier, payload):
        """Muse sends a voice, song or picture as a card of its own: it has no
        start or done event, and its message_id may be the user's message."""
        for field, kind, label in (("audio", AUDIO, AUDIO_ONLY), ("image_file", IMAGE, IMAGE_ONLY)):
            found = find_media(kind, payload)
            if found:
                if field == "audio":
                    message_shape.LOG.note(AUDIO_FOUND)
                self._row(identifier, "message.assistant", label, True, "")
                self.rows[identifier][field] = found
                return

    def _approvals(self, event, payload):
        """Remind once per open approval; it can only be answered on the phone."""
        if event == "approvals.snapshot":
            pending = payload.get("pending_approvals")
            if not isinstance(pending, list):
                return
            waiting = {_approval_id(item) for item in pending if _approval_id(item) and _undecided(item)}
            closed = {row["approval"] for row in self.rows.values() if "approval" in row} - waiting
        else:
            item = payload if _approval_id(payload) else payload.get("approval")
            identifier = _approval_id(item)
            if not identifier:
                return
            asked = _undecided(item) and (item.get("status") or "request" in event or "pending" in event)
            waiting, closed = ({identifier}, set()) if asked else (set(), {identifier})
        for identifier in closed:
            row = self.rows.get(self._approval_row(identifier))
            if row and not row.get("served"):
                del self.rows[row["message_id"]]
        for identifier in sorted(waiting):
            name = self._approval_row(identifier)
            if identifier in self.reminded or name in self.rows:
                continue
            message_shape.LOG.note(APPROVAL_FOUND)
            self._row(name, "message.assistant", APPROVAL, True, "")
            self.rows[name]["approval"] = identifier

    @staticmethod
    def _approval_row(identifier):
        # The firmware keeps short message IDs; an approval ID has 82 characters.
        return "approval-" + hashlib.sha256(identifier.encode()).hexdigest()[:24]

    def feed(self, data):
        self.buffer.extend(data)
        # Inline audio makes long lines.
        if len(self.buffer) > 8 * 1024 * 1024:
            message_shape.line_too_long(len(self.buffer))
            raise ValueError("Subscription line limit")
        while b'\n' in self.buffer:
            line, _, rest = self.buffer.partition(b'\n')
            self.buffer = bytearray(rest)
            if not line.strip():
                continue
            item = json.loads(line)
            message_shape.record(item)
            if item.get("type") != "event":
                continue
            payload = item.get("payload") or {}
            event = item.get("event", "")
            if event in ("agent.status", "task.status"):
                code = payload.get("activity_code")
                status = payload.get("status")
                if isinstance(code, str):
                    self.agent_busy = bool(code and code not in ("online", "idle"))
                elif isinstance(status, str):
                    self.agent_busy = bool(status and status not in ("completed", "failed"))
                continue
            if event.startswith("approval"):
                self._approvals(event, payload)
                continue
            if event == "delta.presentation":
                identifier = payload.get("id") or payload.get("message_id")
                if identifier and payload.get("role") != "user":
                    self._card(identifier, payload)
                continue
            identifier = payload.get("message_id") or item.get("message_id") or payload.get("id")
            if not identifier:
                continue
            parent = payload.get("reply_to_message_id") or payload.get("parent_message_id") or ""
            text = payload.get("display_text") or payload.get("content") or ""
            if isinstance(text, list):      # typed parts: [{"type": "text", "text": ...}, {"type": "audio", ...}]
                text = "\n".join(part["text"] for part in text if isinstance(part, dict) and isinstance(part.get("text"), str))
            elif not isinstance(text, str) or re.match(r"data:[a-z]+/[^,\s]*;base64,|[A-Za-z0-9+/_-]{200}", text, re.I):
                # An attached file, not words to show or read.
                text = ""
            if event in ("message.user", "message.assistant"):
                self._row(identifier, event, text, payload.get("display_text_ready") is not False, parent)
            elif event == "delta.message_start":
                self._row(identifier, "message.assistant", "", False, parent)
            elif event == "delta.text_append":
                old = self.rows.get(identifier, {})
                self._row(identifier, "message.assistant", old.get("reader_text", old.get("display_text", "")) + payload.get("text", ""), False, parent)
            elif event == "delta.message_done":
                old = self.rows.get(identifier, {})
                self._row(identifier, "message.assistant", text or old.get("reader_text", old.get("display_text", "")), True, parent)
            elif (event.startswith(("message.", "delta.")) and "user" not in event
                  and payload.get("role") != "user" and (find_media(AUDIO, payload) or find_media(IMAGE, payload))):
                # An attachment must not finish a reply that is still being written.
                ready = self.rows.get(identifier, {}).get("display_text_ready", event.startswith("message."))
                self._row(identifier, "message.assistant", "" if self.rows.get(identifier, {}).get("display_text") else text, ready, parent)
            if event.startswith(("message.", "delta.")) and event != "delta.text_append":
                self._media(identifier, payload)
            if self.diagnostic and self.note_id and event in ("message.user", "message.assistant", "delta.message_start", "delta.message_done"):
                row = self.rows.get(identifier, {})
                self.diagnostic(event, len(row.get("display_text", "")), bool(parent in self.note_ids), len(self.note_ids))

    def _related(self, note):
        """Assistant messages belonging to `note`, or to the device's turn."""
        related = set(self.note_ids)
        if note:
            related.add(note)
        for _ in self.rows:
            for row in self.rows.values():
                if row["event_name"] == "message.assistant" and (
                        not row["reply_to_message_id"] or row["reply_to_message_id"] in related):
                    related.add(row["message_id"])
        return related

    def _anchor(self, note):
        """`note` is the device turn's note, or a cached message (phone mirror)."""
        return bool(note) and (note == self.note_id or note in self.rows)

    def speech_text(self, note, message):
        if not self._anchor(note):
            return None
        related = self._related(note)
        row = self.rows.get(message)
        if message not in related or not row or row["event_name"] != "message.assistant" or not row["display_text_ready"]:
            return None
        text = row.get("reader_text", row["display_text"])
        # A lone "。" has nothing to read, so speech ends normally.
        return {AUDIO_ONLY: AUDIO_FAILED, IMAGE_ONLY: "。"}.get(text, text)

    def speech_audio(self, note, message):
        """Call after speech_text() accepted the same message."""
        return self.rows[message].get("audio")

    def _reading_order(self, after):
        """Rows past `after`. The device waits at a reply that is still being
        written, and Muse may not finish it before the approval is answered, so
        a reminder goes first. _row() renumbers the reply once it is done."""
        rows = [row for row in self.rows.values() if row["seq"] > after]
        for row in rows:
            if row["event_name"] == "message.assistant" and row["display_text_ready"]:
                return [row] + rows if "approval" in row else rows
        return rows

    def page(self, path):
        query = parse_qs(urlsplit(path).query)
        # v5 idle watcher: mirror the phone's conversation, not only this turn.
        mirror = query.get("mirror") == ["1"]
        if "after_seq" not in query:
            # Mark the start of this turn, rather than a user event which can
            # arrive before the upload ACK and the firmware's first poll.
            rows = [{"seq": self.mark, "event_name": "marker"}] if self.mark else []
        else:
            after = int(query["after_seq"][0])
            rows = []
            # Assistant replies can form chains, and ACK may name both the
            # uploaded note and the message it replies to (upstream SDK).
            related = self._related("")
            for row in self._reading_order(after):
                own_user = row["event_name"] == "message.user" and row["message_id"] in self.note_ids
                parent = row["reply_to_message_id"]
                own_reply = row["event_name"] == "message.assistant" and self.note_id and (
                    parent in self.note_ids or parent in related or not parent)
                mirrored = mirror and row["event_name"] == "message.assistant" and (
                    row["display_text_ready"] or row["display_text"])
                if row["seq"] > after and (own_user or own_reply or mirrored):
                    visible = {k: v for k, v in row.items() if k not in ("finished", "reader_text", "truncated", "audio", "image_file", "served", "media", "approval")}
                    row["served"] = row["display_text_ready"]
                    if row["served"] and row.get("audio"):
                        message_shape.LOG.note(AUDIO_SERVED)
                    if row.get("approval") and row["approval"] not in self.reminded:
                        message_shape.LOG.note(APPROVAL_SERVED)
                        self.reminded[row["approval"]] = True
                        while len(self.reminded) > 64:
                            self.reminded.popitem(last=False)
                    if query.get("caption") == ["1"]:
                        visible["display_text"] = caption_text(visible["display_text"])
                        # The device names the picture by seq; its URL stays here.
                        visible["image"] = _row_image(row) is not None
                    if own_reply:
                        visible["reply_to_message_id"] = self.note_id
                    elif own_user:
                        visible["message_id"] = self.note_id
                    elif mirrored:
                        # Self-anchored: the device uses message_id as its note
                        # for speech and reader requests. The phone's own parent
                        # row may never have reached this cache.
                        visible["reply_to_message_id"] = row["message_id"]
                    rows = [visible]
                    break
        return json.dumps({"ok": True, "result": {"chat_events": rows, "agent_busy": self.agent_busy}},
                          ensure_ascii=False, separators=(",", ":")).encode()

    def image_url(self, seq):
        for row in self.rows.values():
            if row["seq"] == seq:
                return _row_image(row)
        return None

    def reader_page(self, path):
        """Local BLE reader endpoint. Never forwarded to the Muse VM."""
        query = parse_qs(urlsplit(path).query)
        note = query.get("note", [""])[0]
        if not self._anchor(note):
            return b'{"ok":false}'
        anchor = self.note_ids | {note}
        cols = max(1, min(12, int(query.get("cols", [12])[0])))
        lines = max(1, min(7, int(query.get("lines", [6])[0])))
        related = self._related(note)
        users = []
        replies = []
        reply_starts = {}
        reply_length = 0
        truncated = False
        ready = True
        for identifier, row in self.rows.items():
            text = row.get("reader_text", row["display_text"])
            if row["event_name"] == "message.user" and identifier in anchor:
                text = text.split("\n[file:", 1)[0].strip()
                if text and text != "[Voice note]":
                    users.append(text)
                    truncated |= row.get("truncated", False)
            elif row["event_name"] == "message.assistant" and identifier in related:
                ready &= row["display_text_ready"]
                # Stable completed messages: their page boundaries cannot move
                # under the reader as more streaming tokens arrive.
                if row["display_text_ready"] and text:
                    reply_starts[identifier] = reply_length + (2 if replies else 0)
                    reply_length = reply_starts[identifier] + len(text)
                    replies.append(text)
                    truncated |= row.get("truncated", False)
        user_pages = wrap_pages(users[0] if users else "", cols, lines)
        reply_text = "\n\n".join(replies).encode('utf-8')
        truncated |= len(reply_text) > TEXT_LIMIT
        reply_pages, starts = wrap_page_layout(reply_text[:TEXT_LIMIT].decode('utf-8', errors='ignore'), cols, lines)
        pages = user_pages + reply_pages
        selected = int(query.get("page", [-1])[0])
        if query.get("message") and query.get("offset"):
            message = query["message"][0]
            offset = int(query["offset"][0])
            row = self.rows.get(message)
            if message not in reply_starts or not row or not 0 <= offset < len(row.get("reader_text", "")):
                return b'{"ok":false}'
            source = reply_starts[message] + offset
            selected = len(user_pages) + max((i for i, start in enumerate(starts) if start <= source), default=0)
        elif selected < 0:
            selected = len(user_pages) if reply_pages else 0
        selected = max(0, min(len(pages) - 1, selected))
        is_reply = selected >= len(user_pages)
        offset = len(user_pages) if is_reply else 0
        result = {"ok": True, "page": selected, "pages": len(pages),
                  "role": "assistant" if is_reply else "user",
                  "role_page": selected - offset + 1 if pages else 0,
                  "role_pages": len(reply_pages) if is_reply else len(user_pages),
                  "text": pages[selected] if pages else "",
                  "truncated": truncated, "ready": bool(reply_pages and ready)}
        return json.dumps(result, ensure_ascii=False, separators=(",", ":")).encode()


def wrap_pages(text, cols=12, lines=6):
    return wrap_page_layout(text, cols, lines)[0]


def wrap_page_layout(text, cols=12, lines=6):
    """Display pages and their original scalar starts, using the same wrapping.

    CR is omitted and tab becomes a space. Explicit/blank lines count, soft
    wrap spaces are omitted, and source offsets remain in the original text.
    """
    if not text:
        return [], []
    paragraphs = [[]]
    positions = [0]
    for at, cp in enumerate(text):
        if cp == "\r":
            continue
        if cp == "\n":
            paragraphs.append([])
            positions.append(at + 1)
        else:
            paragraphs[-1].append((" " if cp == "\t" else cp, at))
    wrapped, starts = [], []
    for paragraph, position in zip(paragraphs, positions):
        while len(paragraph) > cols:
            end = max((i for i, (cp, _) in enumerate(paragraph[:cols + 1]) if cp == " "), default=0)
            if end <= 0:
                end = cols
            wrapped.append("".join(cp for cp, _ in paragraph[:end]))
            starts.append(paragraph[0][1])
            position = paragraph[end - 1][1] + 1
            paragraph = paragraph[end:]
            if paragraph and paragraph[0][0] == " ":
                paragraph = paragraph[1:]
        wrapped.append("".join(cp for cp, _ in paragraph))
        starts.append(paragraph[0][1] if paragraph else position)
    return (["\n".join(wrapped[i:i + lines]) for i in range(0, len(wrapped), lines)],
            [starts[i] for i in range(0, len(starts), lines)])

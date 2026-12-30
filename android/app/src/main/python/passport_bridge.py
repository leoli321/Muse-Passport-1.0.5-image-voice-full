"""Android BLE relay using the unchanged Muse SDK Noise and control protocol.

Credentials live only in memory. Rotated credentials are committed on Passport
before the bridge resumes; neither logs nor APKs contain account credentials.
"""
import asyncio
from collections import OrderedDict
import json
import math
import os
import re
import struct
import sys
import threading
import time
from urllib.parse import parse_qs, urlsplit
import message_shape
import xz_companion
from reply_cache import ReplyCache
from audio_codec import AudioUpload, HEAD
from musegadget.link_client import LinkSession, DeviceDescription, Outcome
from musegadget.noise import Header

HELLO, CREDENTIALS, READY, OPEN, DATA, CANCEL, RESPONSE, ACK, TOKENS, ERROR = range(1, 11)
MAX_RESPONSE = 1024 * 1024
MAX_FILE = 16 * 1024 * 1024
FILE_TIMEOUT = 45
# Protocol version, independent of the Android app's release version.
API_VERSION = "1.0.0"


class MuseConnectionError(ConnectionError):
    """Only locally generated, credential-free descriptions may be displayed."""


class RateLimited(MuseConnectionError):
    def __init__(self, message="", retry_after=0):
        super().__init__(message)
        self.retry_after = retry_after


class RateLimit:
    """Muse answered 429. Shared by all bridges: a Bluetooth reconnect makes a
    new Bridge, which must not start asking again at once. Kept in a file, so
    restarting the app does not skip the wait either. Always one minute, unless
    Muse asks for longer."""
    WAIT, LONGEST = 60, 900

    def __init__(self, path=None):
        self.path = path
        self.until, self.stage = 0, ""     # stage: the request Muse refused
        try:
            with open(path, encoding="utf-8") as file:
                saved = json.load(file)
            left = float(saved["until"]) - time.time()
            # Up to 1.0.20 the file had a growing "delay", of up to 15 minutes.
            longest = self.WAIT if "delay" in saved else self.LONGEST
            if left > 0:
                self.stage = str(saved.get("stage") or "")
                # Longer than any wait: the phone's clock was set back meanwhile.
                self.until = time.monotonic() + min(left, longest)
                if left > longest:
                    self._save()
        except (OSError, TypeError, ValueError, KeyError):
            pass    # nothing saved, or unreadable: start fresh

    def _save(self):
        if self.path:
            try:
                with open(self.path, "w", encoding="utf-8") as file:
                    json.dump({"until": time.time() + self.remaining(), "stage": self.stage}, file)
            except OSError:
                pass

    def hit(self, retry_after=0, stage=""):
        self.stage = stage
        self.until = time.monotonic() + min(self.LONGEST, max(self.WAIT, retry_after))
        self._save()

    def clear(self):
        changed, self.until = self.until, 0
        if changed:
            self._save()

    def remaining(self):
        return max(0, self.until - time.monotonic())


class Pace:
    """Spaces out sign-ins to Muse. Shared by all bridges, because an unstable
    Bluetooth link makes a new Bridge, and a new sign-in, at every reconnect."""
    FIRST, OFFLINE, LONGEST = 2, 30, 60

    def __init__(self):
        self.clear()

    def clear(self):
        self.next, self.delay = 0, self.FIRST

    def begin(self):
        self.next = time.monotonic() + self.delay
        self.delay = min(self.LONGEST, self.delay * 2)

    def offline(self):
        """The try never reached Muse, so it need not be spaced out as much."""
        self.delay = min(self.OFFLINE, self.delay)
        self.next = min(self.next, time.monotonic() + self.OFFLINE)

    def remaining(self):
        return max(0, self.next - time.monotonic())


class KnownVM:
    """The last VM lookup, so a reconnect needs one request to Muse less. Shared
    by all bridges and kept only in memory, because it holds the VM's token."""
    KEEP = 600

    def __init__(self):
        self.clear()

    def clear(self):
        self.key, self.vm, self.until = None, None, 0

    @staticmethod
    def _key(credentials):
        return tuple(credentials.get(name) for name in ("access_token", "api_url_v2", "vm_id"))

    def get(self, credentials):
        return self.vm if self.key == self._key(credentials) and time.monotonic() < self.until else None

    def set(self, credentials, vm):
        self.key, self.vm, self.until = self._key(credentials), vm, time.monotonic() + self.KEEP


KNOWN_VM = KnownVM()
RATE_LIMIT = RateLimit(os.path.join(os.environ["HOME"], "muse_rate_limit.json")
                       if hasattr(sys, "getandroidapilevel") and os.environ.get("HOME") else None)
FILE_LIMIT = RateLimit()     # files only: a refused picture must not hold up reconnecting
PACE = Pace()
STABLE_SECONDS = 60


def connection_failure(stage, error):
    if isinstance(error, MuseConnectionError):
        reason = str(error)
    elif isinstance(error, (TimeoutError, asyncio.TimeoutError)):
        reason = "等待 Muse 响应超时"
    else:
        # Chaquopy wraps Java exceptions. Match only our fixed markers; never
        # display or log their raw text, HTTP bodies, URLs or credentials.
        raw = str(error)
        reasons = {
            "PASSPORT_NET_DNS": "域名解析失败，请检查 Muse Passport 的网络及 VPN 分应用规则",
            "PASSPORT_NET_TIMEOUT": "网络请求超时，请检查 Muse Passport 的网络及 VPN 分应用规则",
            "PASSPORT_NET_TLS": "TLS 安全连接失败，请检查手机时间及 VPN 设置",
            "PASSPORT_NET_CONNECT": "无法建立网络连接，请检查 Muse Passport 的网络及 VPN 分应用规则",
            "PASSPORT_NET_IO": "网络传输中断，请检查 Muse Passport 的网络及 VPN 分应用规则",
        }
        reason = next((text for marker, text in reasons.items() if marker in raw), None)
        if reason is None:
            match = re.search(r"PASSPORT_WS_HTTP_([1-5][0-9]{2})(?![0-9])", raw)
            reason = "Muse WebSocket HTTP " + match[1] if match else "连接协议异常 (%s)" % type(error).__name__
    return "%s失败：%s；正在重试" % (stage, reason)


def compact(obj):
    return json.dumps(obj, separators=(",", ":"), ensure_ascii=False)


class AndroidSocket:
    def __init__(self, channel):
        self.channel = channel

    async def send(self, data):
        self.channel.send(bytes(data))

    async def recv(self):
        while True:
            value = await asyncio.to_thread(self.channel.receive)
            if value is not None:
                return bytes(value)

    async def close(self):
        self.channel.close()


class PassportDevice(DeviceDescription):
    def register_params(self):
        params = super().register_params()
        params.update(platform="esp32", model_id="esp-link", device_family="link")
        return params


class ForwardResponse:
    def __init__(self, bridge, identifier):
        self.bridge, self.identifier = bridge, identifier
        self.received = 0
        self.ack_body = bytearray()
        self.done = asyncio.get_running_loop().create_future()

    def on_frame(self, frame):
        if self.done.done():
            return
        if frame.kind == "reset":
            status, data, end = -1, b"", True
        elif frame.kind == "response":
            status, data, end = frame.value.status, frame.value.body, frame.value.end_body
        else:
            status, data, end = 0, frame.value.data, frame.value.end_body
        self.received += len(data)
        if self.identifier == getattr(self.bridge.session, "note_request", None) and status >= 0:
            if len(self.ack_body) + len(data) <= 4096:
                self.ack_body.extend(data)
            if end:
                ack = json.loads(self.ack_body)
                result = ack.get("result", ack)
                self.bridge.session.cache.note(result.get("message_id", ""), result.get("reply_to_message_id", ""))
                if hasattr(self.bridge.session, "show_inbox"):
                    self.bridge.session.show_inbox()
        if self.received > MAX_RESPONSE:
            raise ValueError("Muse response limit")
        for offset in range(0, max(1, len(data)), 1800):
            part = data[offset:offset + 1800]
            last = end and offset + len(part) >= len(data)
            self.bridge.responses.put_nowait((RESPONSE, self.identifier,
                struct.pack("<hB", status if offset == 0 else 0, int(last)) + part))
        if end:
            self.done.set_result(None)


def vm_path(url):
    """Path of a file that Muse keeps on the account's own VM. Such a VM has no
    public DNS name, so its files can only be fetched over the Noise session."""
    try:
        parts = urlsplit(url)
        host = parts.hostname or ""
    except (TypeError, ValueError):
        return None
    if not host.endswith(".metaaivm.com") or not parts.path.startswith("/media/"):
        return None
    return parts.path + ("?" + parts.query if parts.query else "")


class FileResponse:
    """Collects one file as (status, body); status -1 is a web page, not a file."""
    def __init__(self):
        self.status, self.body, self.retry_after = 0, bytearray(), 0
        self.done = asyncio.get_running_loop().create_future()

    def on_frame(self, frame):
        if self.done.done():
            return
        if frame.kind == "reset":
            self.done.set_result((0, b""))
            return
        if frame.kind == "response":
            self.status = frame.value.status
            for header in frame.value.headers:
                if header.key.lower() == "retry-after" and header.value.isdecimal():
                    self.retry_after = int(header.value)
            if self.status == 200 and any(h.key.lower() == "content-type" and h.value.lower().startswith("text/")
                                          for h in frame.value.headers):
                self.status = -1
            data = frame.value.body
        else:
            data = frame.value.data
        if self.status == 200:
            self.body += data
        if len(self.body) > MAX_FILE:
            self.done.set_result((413, b""))
        elif frame.value.end_body or self.status != 200:
            self.done.set_result((self.status, bytes(self.body)))


REMINDED = OrderedDict()     # approvals already shown on the Passport


class Subscription:
    def __init__(self, session):
        self.session = session
        self.done = asyncio.get_running_loop().create_future()
        self.ready = False
        self.done.add_done_callback(lambda f: None if f.cancelled() else f.exception())

    def on_frame(self, frame):
        if frame.kind == "reset":
            raise MuseConnectionError("Muse 重置了回复订阅")
        if frame.kind == "response":
            if frame.value.status != 200:
                if frame.value.status == 429:
                    raise RateLimited()
                message = "Muse 拒绝回复订阅 (HTTP %d)" % frame.value.status
                if frame.value.status in (401, 403):
                    raise PermissionError(message)
                raise MuseConnectionError(message)
            data, end = frame.value.body, frame.value.end_body
            if not self.ready:
                self.ready = True
                capability = (bytes(self.session.bridge.callbacks.speechReady())
                              if hasattr(self.session.bridge.callbacks, "speechReady") else b"")
                self.session.bridge.responses.put_nowait((READY, 0, capability))
                self.session.bridge.status("Muse 已连接，可以按住 Passport 的 OK 键说话")
        else:
            data, end = frame.value.data, frame.value.end_body
        self.session.cache.feed(data)
        if hasattr(self.session, "show_inbox"):
            self.session.show_inbox()
        relay = getattr(self.session, "picture_cache", None)
        if relay is not None:
            relay.feed(data)
        if end:
            raise MuseConnectionError("Muse 回复订阅已结束")


class PhoneSession(LinkSession):
    def __init__(self, bridge, **kwargs):
        super().__init__(**kwargs)
        self.bridge = bridge
        self.ids = {}
        self.cache = ReplyCache(lambda event, chars, parent_known, aliases:
            print("PassportBridge reply event=%s chars=%d parent_known=%s ack_ids=%d" %
                  (event, chars, parent_known, aliases)), REMINDED)
        self.note_request = None
        self.image = None  # (key, download task) of the latest reply picture
        self.audio = {}

    def _handle(self, message):
        # Avoid the upstream logger emitting the server's raw error object.
        if (message.get("id") == self._register_id and message.get("method") is None
                and message.get("error")):
            raise MuseConnectionError("Muse 拒绝设备注册，请检查设备的账号绑定")
        result = super()._handle(message)
        if message.get("id") == self._register_id and message.get("method") is None:
            task = asyncio.create_task(self.subscribe())
            self._tasks.add(task)
            task.add_done_callback(self._tasks.discard)
        return result

    async def _handshake(self, ws):
        self.bridge.connection_stage = "Muse 加密握手"
        return await super()._handshake(ws)

    async def _open_control_stream(self):
        self.bridge.connection_stage = "Muse 设备注册"
        await super()._open_control_stream()
        # The upstream session reports every refusal as an ordinary close.
        decrypt = self._transport.decrypt_frame
        def checked(data):
            frame = decrypt(data)
            if (frame is not None and frame.kind == "response" and frame.stream_id == self._stream_id
                    and frame.value.status == 429):
                raise RateLimited()
            return frame
        self._transport.decrypt_frame = checked

    async def subscribe(self):
        self.bridge.connection_stage = "Muse 回复订阅"
        async with self._send_lock:
            frames = self._transport.encrypt_http_request("POST", "/chat/subscribe", b"{}",
                headers=[Header("Content-Type", "application/json"), Header("Accept", "application/x-ndjson"),
                         Header("x-app-id", "hatch-web")])
            self._requests[frames.stream_id] = Subscription(self)
            for packet in frames.frames:
                await self._ws.send(packet)

    async def _respond(self, identifier, data):
        for offset in range(0, max(1, len(data)), 1800):
            part = data[offset:offset + 1800]
            await self.bridge.responses.put((RESPONSE, identifier,
                struct.pack("<hB", 200 if offset == 0 else 0, int(offset + len(part) == len(data))) + part))

    async def fetch_file(self, url):
        """(status, body) of a file on the VM; status 0 means the link failed."""
        path = vm_path(url)
        if path is None or self.registered_at is None:
            return 0, b""
        if FILE_LIMIT.remaining():
            return 429, b""     # the device asks again by itself; Muse must not see that
        response = FileResponse()
        async with self._send_lock:
            frames = self._transport.encrypt_http_request("GET", path, headers=[
                Header("Accept", "*/*"), Header("x-app-id", "hatch-web")])
            self._requests[frames.stream_id] = response
            for packet in frames.frames:
                await self._ws.send(packet)
        ended = False
        try:
            status, body = await asyncio.wait_for(response.done, FILE_TIMEOUT)
            ended = status == 200
            if status == 429:
                FILE_LIMIT.hit(response.retry_after)
            return status, body
        except (asyncio.TimeoutError, ConnectionError):
            return 0, b""
        finally:
            self._requests.pop(frames.stream_id, None)
            if not ended:
                try:
                    async with self._send_lock:
                        for packet in self._transport.encrypt_reset(frames.stream_id):
                            await self._ws.send(packet)
                except Exception:
                    pass    # the session is already gone

    async def relay_picture(self, pcm):
        """Isolate the second ACK and picture from the board's XiaoZhi turn."""
        import base64
        from audio_codec import WAV, TAIL
        if not pcm or getattr(self, "picture_cache", None) is not None:
            return None
        response = FileResponse()
        cache = self.picture_cache = ReplyCache()
        stream = None
        try:
            async with self._send_lock:
                request = self._transport.start_stream_request("POST", "/chat/stream",
                    headers=[Header("Content-Type", "application/json"), Header("x-app-id", "hatch-web")])
                stream = request.stream_id
                self._requests[stream] = response
                for packet in request.frames:
                    await self._ws.send(packet)
            payload = HEAD + base64.b64encode(WAV + pcm) + TAIL
            for start in range(0, len(payload), 8192):
                async with self._send_lock:
                    for packet in self._transport.encrypt_body_chunk(stream, payload[start:start+8192],
                            end_body=start+8192 >= len(payload)):
                        await self._ws.send(packet)
            code, body = await asyncio.shield(response.done)
            if code != 200:
                return None
            ack = json.loads(body)
            result = ack.get("result", ack)
            note = result.get("message_id")
            if not note:
                return None
            cache.note(note, result.get("reply_to_message_id", ""))
            while self.bridge.session is self:
                related = cache._related(note)
                for key, row in list(cache.rows.items()):
                    if row["event_name"] == "message.user" and key not in cache.note_ids:
                        return None
                    if row["event_name"] != "message.assistant" or key not in related:
                        continue
                    url = cache.image_url(row["seq"])
                    if url:
                        jpeg = await self._picture(url)
                        return bytes(jpeg) if jpeg else None
                await asyncio.sleep(.15)
        finally:
            self.picture_cache = None
            if stream is not None:
                self._requests.pop(stream, None)
                if not response.done.done():
                    response.done.cancel()
                    try:
                        async with self._send_lock:
                            for packet in self._transport.encrypt_reset(stream):
                                await self._ws.send(packet)
                    except Exception:
                        pass

    def show_inbox(self):
        cache = self.cache
        callbacks = self.bridge.callbacks
        if not cache.note_id or not hasattr(callbacks, "inbox") or getattr(self.bridge, "xiao_mode", False):
            return
        try:
            related = cache._related(cache.note_id)
            user = cache.rows.get(cache.note_id, {}).get("display_text", "")
            rows = [r for k,r in cache.rows.items() if k in related and r["event_name"] == "message.assistant" and r["display_text_ready"]]
            row = max(rows, key=lambda r:r["seq"], default={})
            text = row.get("display_text","")
            audio = row.get("audio")
            video = re.search(r"https://[^\s<>\]()]+" + r"\.(?:mp4|webm|m4v)(?:\?[^\s<>\]()]*)?", text, re.I)
            url = video[0] if video else audio if isinstance(audio,str) else ""
            key = (cache.note_id, user, text, url, row.get("seq"), bool(audio))
            if getattr(self, "_inbox_key", None) != key:
                self._inbox_key = key
                callbacks.inbox("Muse", "" if user=="[Voice note]" else user, text, url,
                                audio if isinstance(audio,bytes) else None, bool(video), self.bridge.connection_epoch)
            if not row:
                return
            picture = cache.image_url(row["seq"])
            if not picture:
                return
            tag = ("row", row["seq"], picture if isinstance(picture,str) else len(picture))
            if self.image is None or self.image[0] != tag:
                async def preview():
                    try:
                        data = await self._picture(picture)
                        if data and self.image and self.image[0] == tag and cache.note_id == key[0]:
                            callbacks.previewPicture(bytes(data), self.bridge.connection_epoch)
                        return data
                    except Exception:
                        return None
                self.image = tag, asyncio.create_task(preview())
        except Exception as exc:
            print("Phone preview unavailable:", type(exc).__name__)

    async def _picture(self, url):
        callbacks = self.bridge.callbacks
        if isinstance(url, str) and vm_path(url):
            status, body = await self.fetch_file(url)
            if status != 200 or not body:
                if hasattr(callbacks, "replyImageFailed"):
                    callbacks.replyImageFailed(status)
                return None
            url = body
        return await asyncio.to_thread(callbacks.replyImage if isinstance(url, str) else callbacks.replyImageFile, url)

    async def _send_image(self, identifier, path):
        """One chunk of a reply picture. Firmware v8 names the row (id) and pulls
        off/n slices; v6 and v7 send the URL (u) and take the whole JPEG."""
        query = {key: values[0] for key, values in parse_qs(urlsplit(path).query).items()}
        jpeg = None
        try:
            url = query.get("u") or self.cache.image_url(int(query["id"]))
            # Per reply, not per URL: a URL can serve a different picture later.
            key = ("request", identifier) if "u" in query else ("row", query["id"], url if isinstance(url, str) else len(url or b""))
            if url:
                if self.image is None or self.image[0] != key:
                    self.image = key, asyncio.create_task(self._picture(url))
                download = self.image
                # Shielded: every chunk of the picture shares this download.
                jpeg = await asyncio.shield(download[1])
                if not jpeg and self.image is download:
                    self.image = None   # let the device's retry download again
        except Exception as error:
            self.image = None
            print("PassportBridge reply image failed: %s" % type(error).__name__)
        if not jpeg:
            await self.bridge.responses.put((RESPONSE, identifier, struct.pack("<hB", 404, 1)))
            return
        jpeg = bytes(jpeg)
        if query.get("off", "0") == "0" and hasattr(self.bridge.callbacks, "previewPicture"):
            try:
                self.bridge.callbacks.previewPicture(jpeg, self.bridge.connection_epoch)
            except Exception:
                pass
        if "n" in query:
            start = int(query.get("off", 0))
            jpeg = jpeg[start:start + min(1800, int(query["n"]))]
        await self._respond(identifier, jpeg)

    async def command(self, kind, identifier, data):
        if self.registered_at is None:
            raise ConnectionError("Muse 尚未连接")
        if kind == OPEN:
            info = json.loads(data)
            local = info.get("path", "").split("?")[0]
            if local not in ("/chat/history", "/chat/stream", "/passport/reader", "/passport/image"):
                raise ValueError("Unsupported request path")
            if local in ("/chat/history", "/passport/reader", "/passport/image"):
                if info["verb"] != "GET":
                    raise ValueError("Local endpoints require GET")
                if local == "/passport/image":
                    # Downloading takes seconds. Commands are handled one at a time,
                    # so waiting here would hold up speech, polling and a new note.
                    task = asyncio.create_task(self._send_image(identifier, info["path"]))
                    self._tasks.add(task)
                    task.add_done_callback(self._tasks.discard)
                    return
                if local == "/passport/reader":
                    data = self.cache.reader_page(info["path"])
                else:
                    data = self.cache.page(info["path"])
                await self._respond(identifier, data)
                return
            self.cache.begin()
            self.note_request = identifier
            if len(self.ids) >= 4 or identifier in self.ids:
                raise ValueError("Request limit")
            encoding = info.get("audio")
            if encoding and encoding != "ima-adpcm-16000-v1":
                raise ValueError("Unsupported audio format; update Passport Bridge")
            if encoding:
                self.audio[identifier] = AudioUpload()
            headers = [Header(str(k), str(v)) for k, v in info.get("headers", [])
                       if k.lower() in ("content-type", "x-request-id", "x-app-id")]
            async with self._send_lock:
                if info["end"]:
                    frames = self._transport.encrypt_http_request(info["verb"], info["path"], headers=headers)
                else:
                    frames = self._transport.start_stream_request(info["verb"], info["path"], headers=headers)
                reply = ForwardResponse(self.bridge, identifier)
                self.ids[identifier] = frames.stream_id
                self._requests[frames.stream_id] = reply
                for packet in frames.frames:
                    await self._ws.send(packet)
            if encoding:
                async with self._send_lock:
                    for packet in self._transport.encrypt_body_chunk(frames.stream_id, HEAD, end_body=False):
                        await self._ws.send(packet)
            def done(future):
                if not future.cancelled():
                    future.exception()
                self.ids.pop(identifier, None)
                self.audio.pop(identifier, None)
                self._requests.pop(frames.stream_id, None)
            reply.done.add_done_callback(done)
        elif kind == DATA:
            stream = self.ids.get(identifier)
            if not stream or not data:
                raise ConnectionError("Request already ended")
            audio = self.audio.get(identifier)
            body = audio.feed(data[1:], bool(data[0])) if audio else data[1:]
            async with self._send_lock:
                for packet in self._transport.encrypt_body_chunk(stream, body, end_body=bool(data[0])):
                    await self._ws.send(packet)
        elif kind == CANCEL:
            stream = self.ids.pop(identifier, None)
            self.audio.pop(identifier, None)
            if stream:
                pending = self._requests.pop(stream, None)
                if pending and not pending.done.done():
                    pending.done.cancel()
                async with self._send_lock:
                    for packet in self._transport.encrypt_reset(stream):
                        await self._ws.send(packet)


class Bridge:
    def __init__(self, callbacks, network, connection_epoch=0):
        self.callbacks, self.network = callbacks, network
        self.connection_epoch = int(connection_epoch)
        self.loop = asyncio.new_event_loop()
        self.commands = asyncio.Queue(maxsize=32)
        self.responses = asyncio.Queue(maxsize=32)
        self.credentials = None
        self.session = None
        self.connection_task = None
        self.token_committed = None
        self.stopping = False
        self.connection_stage = "Muse 账号信息获取"
        self.xiao = xz_companion.XiaoClient(callbacks, network, self.connection_epoch)
        self.xiao.muse_picture = self._muse_picture
        self.xiao_task = None
        self.xiao_mode = False
        self.thread = threading.Thread(target=self._run, daemon=True, name="MuseBridge")
        self.thread.start()

    async def _muse_picture(self, turn, pcm):
        session = self.session
        if (not self.xiao_mode or self.xiao.current_turn is not turn
                or not getattr(self, "_muse_ready", False) or not session):
            return None
        return await session.relay_picture(pcm)

    def status(self, text):
        self.callbacks.setStatus(text)

    def log(self, text):
        try:
            self.callbacks.bridgeLog(str(text))
        except Exception:
            pass

    def feed(self, kind, identifier, data):
        # Never let Java BLE callbacks block on HTTP, TLS or Noise.
        def enqueue():
            try:
                self.commands.put_nowait((int(kind), int(identifier), bytes(data)))
            except asyncio.QueueFull:
                self.status("蓝牙接收队列已满，请重连")
                self.stop()
        self.loop.call_soon_threadsafe(enqueue)

    def fetch(self, url):
        """For the speech thread: a concurrent future of (status, body)."""
        async def run():
            return await self.session.fetch_file(url) if self.session else (0, b"")
        return asyncio.run_coroutine_threadsafe(run(), self.loop)

    def stop(self):
        self.stopping = True
        def cancel():
            for task in asyncio.all_tasks(self.loop):
                task.cancel()
        self.loop.call_soon_threadsafe(cancel)

    async def emit(self, kind, identifier, data):
        if not await asyncio.to_thread(self.callbacks.sendMessage, kind, identifier, bytes(data)):
            raise ConnectionError("Bluetooth disconnected")

    async def _writer(self):
        while True:
            await self.emit(*await self.responses.get())

    async def _http(self, method, path, auth, body=None):
        root = (self.credentials.get("api_url_v2") or "https://api.muse.ai").rstrip("/")
        result = json.loads(await asyncio.to_thread(self.network.http, method, root + path,
            compact({"Authorization": auth, "X-API-Version": API_VERSION, "User-Agent": "MusePassport/1.0.33"}),
            compact(body) if body is not None else ""))
        try:
            payload = json.loads(result["body"])
        except (ValueError, KeyError):
            if result["status"] == 200:
                raise MuseConnectionError("Muse API 返回了无效的 JSON 响应") from None
            payload = {}
        if result["status"] == 429:
            raise RateLimited(retry_after=int(result.get("retry_after", 0)))
        if not isinstance(payload, dict):
            raise MuseConnectionError("Muse API 返回了无效的响应格式")
        if result["status"] != 200:
            detail = ""
            if isinstance(payload, dict):
                detail = str(payload.get("error_title") or payload.get("backend_error_code")
                             or payload.get("error") or "")[:80]
            self.log("muse %s %s status=%s detail=%s" % (
                method, path, result["status"], detail))
        return result["status"], payload

    async def _refresh(self, auth):
        # Firmware refreshes with identity_node_id() (homelink-xxxxxx); the
        # server rejects hatch-link:<mac> here with HTTP 401.
        body = {"device_id": self.credentials.get("node_id") or self.credentials["device_id"]}
        if self.credentials.get("sdk_token"):
            body["sdk_token"] = self.credentials["sdk_token"]
        return await self._http("POST", "/device_token/refresh", auth, body)

    async def _vms(self):
        self.connection_stage = "Muse 账号信息获取"
        status, payload = await self._http("GET", "/fetch_vms", "Bearer " + self.credentials["access_token"])
        self.log("muse fetch_vms initial status=%d" % status)
        if status == 401:
            # Follow the firmware: when /fetch_vms has already refused the
            # access token, refresh ONLY with the refresh token. Presenting the
            # refused access token to /device_token/refresh can return 200 and
            # mint a replacement that every endpoint then rejects.
            self.connection_stage = "Muse 设备凭据更新"
            code, tokens, last_error = 0, {}, None
            attempts = []
            access = self.credentials.get("access_token", "")
            raw = self.credentials.get("refresh_token", "").rsplit(":", 1)[-1]
            if raw:
                attempts.append(("refresh token", "Bearer hatch_refresh:" + raw))
            elif access:
                attempts.append(("access token", "Bearer " + access))
            if not attempts:
                raise PermissionError("设备配对已过期，请在 Muse App 中重新配对")
            for label, auth in attempts:
                self.log("muse refresh trying=%s device=%s sdk_token=%s" % (
                    label, str(self.credentials.get("node_id") or self.credentials.get("device_id") or "")[:48],
                    "yes" if self.credentials.get("sdk_token") else "no"))
                code, tokens = await self._refresh(auth)
                self.log("muse refresh %s status=%d" % (label, code))
                if code == 200:
                    last_error = None
                    break
                last_error = code
                if code not in (401, 403):
                    raise MuseConnectionError("Muse 凭据更新 HTTP %d" % code)
            if last_error is not None:
                raise PermissionError(
                    "Muse 凭据更新失败 (HTTP %d)，请在 Muse App 中检查配对；"
                    "如果仍失败，请清除后重新设置 SDK token 或重新配对 Passport" % last_error)
            tokens = tokens.get("payload", tokens)
            if not isinstance(tokens, dict) or not tokens.get("access_token") or not tokens.get("refresh_token"):
                raise MuseConnectionError("Muse 凭据响应不完整")
            self.token_committed = self.loop.create_future()
            await self.emit(TOKENS, 0, compact({k: tokens[k] for k in ("access_token", "refresh_token")}).encode())
            self.connection_stage = "Passport 凭据保存"
            await asyncio.wait_for(self.token_committed, 15)
            self.credentials.update(tokens)
            self.connection_stage = "Muse 账号信息获取"
            status, payload = await self._http("GET", "/fetch_vms", "Bearer " + self.credentials["access_token"])
            self.log("muse fetch_vms after_refresh status=%d" % status)
        if status != 200:
            if status == 401:
                raise PermissionError("Muse 更新后的凭据仍被拒绝 (HTTP 401)，请在 Muse App 中检查配对或重新设置 SDK token")
            raise MuseConnectionError("Muse API HTTP %d" % status)
        vm_list = payload.get("vm_list")
        if not isinstance(vm_list, list):
            raise MuseConnectionError("Muse API 响应缺少有效的 vm_list")
        candidates = [v for v in vm_list if isinstance(v, dict) and v.get("vm_id") and v.get("vm_auth_token")]
        if not candidates:
            raise MuseConnectionError("账号没有可用的 Muse VM，请在 Muse App 中检查账号状态")
        wanted = self.credentials.get("vm_id", "")
        return next((v for v in candidates if v["vm_id"] == wanted),
                    next((v for v in candidates if v.get("default")), candidates[0]))

    async def _connect(self, url, headers):
        self.connection_stage = "Muse WebSocket 连接"
        return AndroidSocket(await asyncio.to_thread(self.network.open, url, compact(headers)))

    @staticmethod
    def _lasted(session):
        return bool(session and session.registered_at
                    and time.monotonic() - session.registered_at >= STABLE_SECONDS)

    async def _connections(self):
        failed = False
        while not self.stopping:
            while RATE_LIMIT.remaining():
                self.status("Muse 请求过于频繁（HTTP 429%s），约 %d 分钟后自动重试，请不要反复重连" % (
                    "，" + RATE_LIMIT.stage if RATE_LIMIT.stage else "", math.ceil(RATE_LIMIT.remaining() / 60)))
                await asyncio.sleep(min(30, RATE_LIMIT.remaining()))
            if PACE.remaining():
                if not failed:      # otherwise keep showing why the last try failed
                    self.status("正在等待重新连接 Muse…")
                await asyncio.sleep(PACE.remaining())
            PACE.begin()
            session = None
            try:
                self.status("正在通过手机连接 Muse…")
                vm = KNOWN_VM.get(self.credentials)
                if vm is None:
                    vm = await self._vms()
                    KNOWN_VM.set(self.credentials, vm)
                device = PassportDevice(self.credentials["node_id"], "FoloToy AI Passport",
                                        self.credentials.get("version", "0.1"), {})
                self.session = session = PhoneSession(self, noise_host=self.credentials.get("noise_host") or "hatch.metaaivm.com",
                    vm_id=vm["vm_id"], vm_auth_token=vm["vm_auth_token"], device=device,
                    run_command=lambda *_: {"error": {"code": "unsupported", "message": "Remote commands are not supported"}},
                    connect=self._connect)
                outcome = await self.session.run(asyncio.Event())
                if outcome == Outcome.UNPAIRED:
                    raise PermissionError("Muse 已移除此设备，请重新配对")
                if outcome == Outcome.FORBIDDEN:
                    raise MuseConnectionError("Muse 拒绝设备会话")
                if outcome == Outcome.AUTH_REJECTED:
                    raise MuseConnectionError("Muse VM 凭据被拒绝")
                raise MuseConnectionError("Muse 会话已结束")
            except asyncio.CancelledError:
                raise
            except PermissionError as error:
                KNOWN_VM.clear()
                self.log("muse permission error=%s" % str(error)[:160])
                self.status(str(error))
                await self.emit(ERROR, 0, str(error).encode())
                return
            except Exception as error:
                refused = re.search(r"PASSPORT_WS_HTTP_429(?:_RETRY_([0-9]{1,9}))?", str(error))
                if isinstance(error, RateLimited):
                    RATE_LIMIT.hit(error.retry_after, self.connection_stage)
                elif refused:
                    RATE_LIMIT.hit(int(refused[1] or 0), self.connection_stage)
                else:
                    failure = connection_failure(self.connection_stage, error)
                    self.log("muse connection error stage=%s error=%s" % (
                        self.connection_stage, str(error)[:120]))
                    self.status(failure)
                    if "PASSPORT_NET_" in str(error) and not (session and session.registered_at):
                        PACE.offline()
                    # Muse may have refused an outdated VM. A failure of the phone's
                    # own network, or of a session that worked, says nothing about it.
                    if "PASSPORT_NET_" not in str(error) and not self._lasted(session):
                        KNOWN_VM.clear()
            finally:
                self.session = None
                # Only a session that lasted earns a quick reconnect; one that Muse
                # ends at once would otherwise be retried every two seconds. Also
                # runs when Bluetooth drops, which cancels this task.
                if self._lasted(session):
                    PACE.clear()
                    PACE.begin()
                    if not RATE_LIMIT.remaining():
                        RATE_LIMIT.clear()
            if RATE_LIMIT.remaining():
                message_shape.LOG.note("HTTP 429：%s，等待 %d 秒" % (self.connection_stage, math.ceil(RATE_LIMIT.remaining())))
            failed = True
            await self.emit(ERROR, 0, b"MUSE CONNECTION LOST")

    async def _reader(self):
        while True:
            kind, identifier, data = await self.commands.get()
            if kind == CREDENTIALS:
                if self.credentials is not None:
                    continue
                self.credentials = json.loads(data)
                creds = self.credentials
                refresh = str(creds.get("refresh_token") or "")
                api = str(creds.get("api_url_v2") or "https://api.muse.ai")
                self.log("muse credentials device=%s node=%s api_host=%s access=%d refresh=%d refresh_kind=%s sdk=%d" % (
                    str(creds.get("device_id") or "")[:48],
                    str(creds.get("node_id") or "")[:32],
                    urlsplit(api).hostname or "",
                    len(str(creds.get("access_token") or "")),
                    len(refresh),
                    refresh.split(":", 1)[0] if ":" in refresh else "raw",
                    len(str(creds.get("sdk_token") or ""))))
                # XiaoZhi connects independently from Muse: even an unpaired
                # Muse account or a Muse HTTP 401 must not hold up XiaoZhi.
                if self.xiao.available():
                    self.xiao.attach(self.credentials)
                    if self.xiao_task is None:
                        self.xiao_task = asyncio.create_task(self.xiao.keeper())
                if not self.credentials.get("access_token"):
                    self.status("Passport 尚未在 Muse App 中配对")
                    continue
                self.connection_task = asyncio.create_task(self._connections())
            elif kind == TOKENS:
                if self.token_committed and not self.token_committed.done():
                    if json.loads(data).get("ok"):
                        self.token_committed.set_result(None)
                    else:
                        self.token_committed.set_exception(MuseConnectionError("Passport 无法保存更新后的凭据"))
            elif kind == 13:
                request = json.loads(data)
                note = request.get("note", "")
                if isinstance(note, str) and note.startswith(xz_companion.PREFIX):
                    text = self.xiao.speech_text(note, request.get("message", ""))
                    if text and hasattr(self.callbacks, "replyXiao"):
                        try:
                            args = (int(request["session"]), text, int(request["limit"]),
                                    self.connection_epoch, request.get("speech_follow") == "source-v1")
                            audio = self.xiao.speech_audio(note, request.get("message", ""))
                            if audio and hasattr(self.callbacks, "replyXiaoAudio"):
                                self.callbacks.replyXiaoAudio(*args, audio)
                            else:
                                self.callbacks.replyXiao(*args)
                        except Exception:
                            pass
                    continue
                cache = self.session.cache if self.session else None
                text = cache.speech_text(note, request.get("message", "")) if cache else None
                audio = cache.speech_audio(note, request.get("message", "")) if text else None
                message_shape.LOG.note("朗读请求：" + ("播放 Muse 音频" if audio else "朗读文字" if text else "找不到对应的回复"))
                if audio and hasattr(self.callbacks, "replyAudio"):
                    link = isinstance(audio, str)
                    self.callbacks.replyAudio(int(request["session"]), audio if link else None, None if link else audio, text,
                                              int(request["limit"]), self.connection_epoch, request.get("speech_follow") == "source-v1")
                elif hasattr(self.callbacks, "replySpeech"):
                    self.callbacks.replySpeech(int(request["session"]), text or "", int(request["limit"]), self.connection_epoch, request.get("speech_follow") == "source-v1")
            elif kind in (OPEN, DATA, CANCEL):
                try:
                    await self._command(kind, identifier, data)
                except Exception:
                    await self.responses.put((RESPONSE, identifier, struct.pack("<hB", -1, 1)))

    async def _respond(self, identifier, data):
        for offset in range(0, max(1, len(data)), 1800):
            part = data[offset:offset + 1800]
            await self.responses.put((RESPONSE, identifier,
                struct.pack("<hB", 200 if offset == 0 else 0, int(offset + len(part) == len(data))) + part))

    async def _command(self, kind, identifier, data):
        if kind == OPEN:
            info = json.loads(data)
            path = info.get("path", "")
            local = path.split("?")[0]
            if local == "/chat/stream" and self.xiao.available() and self.xiao.enabled():
                if info.get("verb") != "POST" or info.get("audio") != "ima-adpcm-16000-v1":
                    raise ValueError("Unsupported XiaoZhi stream")
                self.xiao_mode = True
                note_id = self.xiao.begin(identifier)
                ack = compact({"ok": True, "result": {"message_id": note_id}}).encode()
                await self.responses.put((RESPONSE, identifier,
                    struct.pack("<hB", 200, 1) + ack))
                return
            if local == "/chat/history" and self.xiao_mode:
                await self._respond(identifier, self.xiao.history_page(path))
                return
            if local == "/passport/reader" and self.xiao.owns_reader(path):
                await self._respond(identifier, self.xiao.reader_page(path))
                return
            if local == "/chat/stream":
                self.xiao_mode = False
            if self.session is None:
                raise ConnectionError("Muse disconnected")
            await self.session.command(kind, identifier, data)
        elif kind == DATA:
            if self.xiao_mode and self.xiao.feed(identifier, data):
                return
            if self.session is None:
                raise ConnectionError("Muse disconnected")
            await self.session.command(kind, identifier, data)
        elif kind == CANCEL:
            if self.xiao.cancel(identifier):
                return
            if self.session is None:
                raise ConnectionError("Muse disconnected")
            await self.session.command(kind, identifier, data)

    def _run(self):
        asyncio.set_event_loop(self.loop)
        self.log("bridge start version=1.0.33")
        try:
            self.loop.run_until_complete(asyncio.gather(self._reader(), self._writer()))
        except (asyncio.CancelledError, Exception):
            if not self.stopping:
                self.status("桥接已停止，请重新连接 Passport")
        finally:
            for task in asyncio.all_tasks(self.loop):
                task.cancel()
            self.loop.run_until_complete(asyncio.gather(*asyncio.all_tasks(self.loop), return_exceptions=True))
            self.credentials = None
            self.session = None
            self.xiao.shutdown()
            self.network.close()
            self.loop.close()

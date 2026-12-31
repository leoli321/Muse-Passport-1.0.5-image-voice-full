"""XiaoZhi routing for the 1.0.33 Passport bridge. The Muse client is unchanged."""
import asyncio
import json
import struct
from urllib.parse import parse_qs, urlsplit

from passport_bridge import Bridge as MuseBridge, ERROR, READY, OPEN, DATA, CANCEL, RESPONSE


class BoardCast:
    """Serve local video through the Passport idle watcher, without a voice turn."""
    def __init__(self):
        self.token = self.seq = self.index = self.done = self.cycle = 0
        self.frames = ()
        self.prime = False
        self.multi = False
        self.activity = 0

    def load(self, cb, token, motion=False):
        frames = cb.boardFrames(token)
        if frames is None or len(frames) != 12:
            return False
        frames = tuple(bytes(f) for f in frames)
        if any(not (0 < len(f) <= 6144) for f in frames):
            return False
        self.token, self.frames = token, frames
        self.index = self.seq = self.done = self.cycle = 0
        self.multi = False
        self.motion = motion
        self.live = hasattr(cb, "boardLive") and cb.boardLive(token) is True
        self.rounds = 3 if cb.boardReef(token) else 1
        self.pinned = None
        self.last_frame = -1
        self.activity = asyncio.get_running_loop().time()
        return True

    async def history(self, bridge, identifier, query):
        cb = bridge.callbacks
        try:
            after = int(query["after_seq"][0])
            if not 0 <= after < 1 << 53:
                raise ValueError()
        except (ValueError, IndexError):
            await bridge.responses.put((RESPONSE, identifier, struct.pack("<hB", 400, 1)))
            return
        now = asyncio.get_running_loop().time()
        rows = []
        if self.prime:
            # The first empty page after the marker arms the firmware watcher.
            self.prime = False
            await bridge._respond(identifier, b'{"ok":true,"result":{"chat_events":[],"agent_busy":false}}')
            return
        if self.motion and self.seq and after >= self.seq:
            # Acknowledged motion streams advance on image requests, not polls.
            if now - self.activity > 18:
                cb.boardEnd(self.token, "板子取帧超时，已停止投送")
                self.frames = ()
        elif self.seq and after >= self.seq and self.done == len(self.frames):
            if self.live or self.cycle + 1 < self.rounds:
                self.cycle += 1
                self.seq = self.index = self.done = 0
                self.last_frame = -1
            else:
                cb.boardEnd(self.token, "板子已取完全部压缩帧")
                self.frames = ()
        elif self.seq and after >= self.seq and now - self.activity >= 2.5:
            if not self.multi and self.done == self.index + 1:
                # Old single-picture firmware never asks for f=1. Advance one
                # still per idle poll, never replace an unfinished transfer.
                self.index += 1
                self.seq = 0
            elif now - self.activity > 15:
                cb.boardEnd(self.token, "板子取帧超时，请检查连接后重新投送")
                self.frames = ()
        if self.frames and not self.seq:
            # Keep the 0x15a tag and 12-frame count even after a longer clip.
            base = ((0x15b << 40) | (255 << 32)) if self.motion else ((0x15a << 40) | (12 << 32))
            self.seq = max(base + (self.token & 0xffffff), after + 1)
            if self.seq >= base + (1 << 32):
                cb.boardEnd(self.token, "板子游标已过期，请重新连接")
                self.frames = ()
            self.activity = now
        if self.frames and self.seq and after < self.seq:
            # No message_id: do not trigger TTS or block the JPEG decoder.
            rows = [dict(seq=self.seq, event_name="message.assistant",
                         display_text="Aquarium" if self.rounds > 1 else "Video",
                         display_text_ready=True, image=True)]
        page = {"ok": True, "result": {"chat_events": rows, "agent_busy": False}}
        await bridge._respond(identifier, json.dumps(page).encode())

    async def picture(self, bridge, identifier, query):
        try:
            offset = int(query.get("off", ["0"])[0])
            size = int(query.get("n", ["1800"])[0])
            frame = int(query.get("f", ["0"])[0])
            index = frame + self.index
            if (not self.frames or frame < 0 or (not self.motion and index >= len(self.frames))
                    or not 0 < size <= 1800 or not 0 <= offset <= 6144
                    or bridge.callbacks.boardToken() != self.token):
                raise ValueError()
        except (ValueError, IndexError):
            await bridge.responses.put((RESPONSE, identifier, struct.pack("<hB", 404, 1)))
            return
        if self.motion or self.live:
            # The capture thread can replace the latest frame between two
            # chunk reads. Pin one immutable JPEG per frame number.
            if index != self.last_frame:
                if offset or index != self.last_frame + 1:
                    await bridge.responses.put((RESPONSE, identifier, struct.pack("<hB", 404, 1)))
                    return
                fresh = bridge.callbacks.boardMotion(self.token, index)
                if not fresh or len(fresh) > 6144:
                    bridge.callbacks.boardEnd(self.token, "本段播放数据已发送")
                    self.frames = ()
                    await bridge.responses.put((RESPONSE, identifier, struct.pack("<hB", 410, 1)))
                    return
                self.pinned, self.last_frame = bytes(fresh), index
            jpeg = self.pinned
        else:
            jpeg = self.frames[index]
        if offset > len(jpeg):
            await bridge.responses.put((RESPONSE, identifier, struct.pack("<hB", 404, 1)))
            return
        self.activity = asyncio.get_running_loop().time()
        self.multi |= frame > 0
        await bridge._respond(identifier, jpeg[offset:offset + size])
        if offset + size >= len(jpeg):
            if index == self.done:
                self.done += 1
            bridge.callbacks.boardProgress(self.token, self.done, self.cycle + 1, self.index > 0)


class Bridge(MuseBridge):
    _cast = None

    def __init__(self, *args, **kwargs):
        self._board_ready = False
        self._muse_ready = False
        self._route_lock = asyncio.Lock()
        self._reload = 0
        self._pending_reload = False
        super().__init__(*args, **kwargs)

    def _selected(self):
        return self.xiao.available() and self.xiao.enabled()

    async def _sync_xiao(self):
        async with self._route_lock:
            selected = self._selected()
            # Pending history, reader and TTS requests must survive a Muse failure.
            protect = self.xiao_mode and self.xiao.current_turn is not None
            if (selected and self.xiao.online()) or protect:
                if not self._board_ready:
                    cap = bytes(self.callbacks.speechReady()) if hasattr(self.callbacks, "speechReady") else b""
                    await super().emit(READY, 0, cap)
                    self._board_ready = True
            elif self._board_ready and not self._muse_ready:
                await super().emit(ERROR, 0, b"XIAO OFFLINE")
                self._board_ready = False

    async def emit(self, kind, identifier, data):
        if kind not in (READY, ERROR) or not self.xiao.available():
            return await super().emit(kind, identifier, data)
        async with self._route_lock:
            self._muse_ready = kind == READY
            if kind == ERROR and (self._selected() or self.xiao_mode):
                # This error is for Muse only. It would drop all board requests.
                return
            if kind == READY and self._board_ready:
                return
            await super().emit(kind, identifier, data)
            self._board_ready = kind == READY

    async def _watch_xiao(self):
        while not self.stopping:
            if self.xiao.device:
                if hasattr(self.callbacks, "xiaoReloadId"):
                    serial = self.callbacks.xiaoReloadId()
                    if serial != self._reload:
                        self._reload = serial
                        self._pending_reload = True
                        if self.xiao.busy():
                            self.xiao.status("本次对话结束后重新连接小智")
                    if self._pending_reload and not self.xiao.busy():
                        if await self.xiao.reload_config():
                            self._pending_reload = False
                await self._sync_xiao()
            await asyncio.sleep(.25)

    async def _reader(self):
        if self.xiao.available():
            if hasattr(self.callbacks, "xiaoReloadId"):
                self._reload = self.callbacks.xiaoReloadId()
            watcher = asyncio.create_task(self._watch_xiao())
            try:
                await super()._reader()
            finally:
                watcher.cancel()
                await asyncio.gather(watcher, return_exceptions=True)
        else:
            await super()._reader()

    async def _serve_picture(self, turn, identifier, query):
        try:
            off = int(query.get("off", ["0"])[0])
            size = int(query.get("n", ["1800"])[0])
            if off < 0 or not 0 < size <= 1800:
                raise ValueError()
            frame = int(query.get("f", ["0"])[0])
            frames = turn.get("clip")
            if frame < 0 or (frame and (not frames or frame >= len(frames))):
                raise ValueError()
            jpeg = frames[frame] if frames else turn.get("local_jpeg")
            if not jpeg:
                if "jpeg" not in turn:
                    url = turn["media"]["image"]
                    turn["jpeg"] = asyncio.create_task(asyncio.to_thread(self.callbacks.xiaoImage, url))
                jpeg = await asyncio.shield(turn["jpeg"])
            if jpeg and self.xiao.current_turn is turn and off <= len(jpeg):
                if frames and off == 0 and hasattr(self.callbacks, "previewPicture"):
                    try:
                        self.callbacks.previewPicture(bytes(jpeg), self.connection_epoch)
                    except Exception:
                        pass
                await self._respond(identifier, bytes(jpeg)[off:off + size])
                if off + size >= len(jpeg):
                    self.xiao.status("已发送图片数据，请在朗读结束后查看板子")
                return
        except Exception:
            pass
        if self.xiao.current_turn is turn:
            turn.pop("jpeg", None)
            self.xiao.status("小智图片加载失败，请检查链接是否可直接下载")
        await self.responses.put((RESPONSE, identifier, struct.pack("<hB", 404, 1)))

    async def _command(self, kind, identifier, data):
        if kind == OPEN:
            request = json.loads(data)
            path = request.get("path", "")
            local = path.partition("?")[0]
            if self._cast is None:
                self._cast = BoardCast()
            cast = self._cast
            if local == "/chat/stream" and request.get("verb") == "POST" and cast.frames:
                self.callbacks.boardEnd(cast.token, "开始对话，已停止投送")
                cast.frames = ()
            if local in ("/chat/history", "/passport/image") and request.get("verb") == "GET":
                query = parse_qs(urlsplit(path).query)
                if local == "/passport/image" and cast.frames and cast.seq and query.get("id") == [str(cast.seq)]:
                    if not self.xiao.enabled():
                        cast.frames = ()
                    return await cast.picture(self, identifier, query)
                if local == "/chat/history" and query.get("mirror") == ["1"]:
                    if "after_seq" not in query:
                        cast.prime = True
                    elif self.xiao.enabled() and hasattr(self.callbacks, "boardToken"):
                        token = self.callbacks.boardToken()
                        if token and not self.xiao.busy():
                            if token != cast.token and not cast.load(self.callbacks, token, query.get("motion") == ["1"]):
                                self.callbacks.boardEnd(token, "压缩帧异常，请重新投送")
                            elif cast.frames:
                                return await cast.history(self, identifier, query)
                        if not token:
                            cast.frames = ()
                        cast.prime = False
            if local == "/passport/tool":
                if request.get("verb") != "GET":
                    raise ValueError("Local endpoints require GET")
                query = parse_qs(urlsplit(path).query)
                tool = (query.get("id") or [""])[0]
                ok = False
                if self._selected() and hasattr(self.callbacks, "armXiaoTool"):
                    try:
                        ok = bool(self.callbacks.armXiaoTool(tool))
                    except Exception:
                        ok = False
                await self._respond(identifier, json.dumps({"ok": ok}, ensure_ascii=False).encode())
                return
            if local == "/passport/image" and self.xiao_mode:
                query = parse_qs(urlsplit(path).query)
                turn = self.xiao.current_turn
                if turn and turn.get("image_seq") and query.get("id") == [str(turn["image_seq"])]:
                    task = asyncio.create_task(self._serve_picture(turn, identifier, query))
                    pending = turn.setdefault("image_tasks", set())
                    pending.add(task)
                    task.add_done_callback(pending.discard)
                else:
                    await self.responses.put((RESPONSE, identifier, struct.pack("<hB", 404, 1)))
                return
            if local == "/chat/stream" and self._selected():
                if request.get("verb") != "POST" or request.get("audio") != "ima-adpcm-16000-v1":
                    raise ValueError("Unsupported XiaoZhi stream")
                self.xiao_mode = True
                # Android ACKs each transport packet separately. A final HTTP
                # response frees the ESP32 audio slot, so wait for DATA.end.
                self.xiao.begin(identifier)
                return
            if local == "/chat/history" and self._selected() and not self.xiao_mode and not self._muse_ready:
                await self._respond(identifier, self.xiao.history_page(path))
                return
        if kind in (DATA, CANCEL) and self.xiao_mode:
            # Never pass a stale or misnumbered XiaoZhi audio chunk into Muse.
            turn = self.xiao.current_turn
            if turn is None or turn["identifier"] != identifier:
                return
            if kind == CANCEL:
                self.xiao.cancel(identifier)
                return
            if turn["ended"]:
                return
            if not data:
                self.xiao.cancel(identifier)
                raise ValueError("Missing XiaoZhi DATA flag")
            self.xiao.feed(identifier, data)
            if turn["ended"]:
                # A final packet can also carry the last ADPCM samples.
                # Return the note immediately, without waiting for cloud STT.
                reply = {"ok": True, "result": {"message_id": turn["note_id"]}}
                await self._respond(identifier, json.dumps(reply).encode())
            return
        await super()._command(kind, identifier, data)

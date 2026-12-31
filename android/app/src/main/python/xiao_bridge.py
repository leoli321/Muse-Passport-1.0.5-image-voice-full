"""XiaoZhi routing for the 1.0.33 Passport bridge. The Muse client is unchanged."""
import asyncio
import json
import struct
from urllib.parse import parse_qs, urlsplit

from passport_bridge import Bridge as MuseBridge, ERROR, READY, OPEN, DATA, CANCEL, RESPONSE


class Bridge(MuseBridge):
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

import asyncio
import base64
import json
import queue
from pathlib import Path
import struct
import tempfile
import threading
import time
import unittest
import passport_bridge
from passport_bridge import (Bridge, CREDENTIALS, READY, OPEN, DATA, CANCEL, RESPONSE, TOKENS,
                             ERROR, FILE_LIMIT, KNOWN_VM, PACE, RATE_LIMIT, RateLimit, connection_failure, MuseConnectionError)
from musegadget.noise import Header
from musegadget.link_client import MessageDecoder, encode_message
from musegadget.noise.noise_xx import NoiseXXResponder
from musegadget.noise.framing import NoiseFrameDecoder, encode_noise_frames
from musegadget.noise.envelope import (
    decode_service_request, decode_service_frame, ServiceFrame, ApplicationResponse,
    BodyChunk, encode_service_response, ServiceResponse, encode_service_frame,
)


VOICE = bytes(range(251)) * 1200
VM_FILES = "https://e288e3cf-b951.metaaivm.com/media/raw/workspace/your_files/"


class Channel:
    """Real official Noise responder; a fake Muse VM, not a fake cipher."""
    def __init__(self):
        self.queue = queue.Queue()
        self.phase = 0
        self.responder = NoiseXXResponder()
        self.responder.initialize()
        self.decoder = NoiseFrameDecoder()
        self.control = MessageDecoder()
        self.requests = {}
        self.uploads = []
        self.closed = False
        self.subscription = None

    def reply(self, frame):
        body = encode_service_response(ServiceResponse(payload=encode_service_frame(frame)))
        for plain in encode_noise_frames(body):
            self.queue.put(self.tx.encrypt_with_ad(b"", plain))

    def send(self, raw):
        if self.phase == 0:
            self.queue.put(self.responder.read_message1_and_write_message2(bytes(raw)))
            self.phase = 1
            return
        if self.phase == 1:
            self.responder.read_message3(bytes(raw))
            self.tx, self.rx = self.responder.split()
            self.phase = 2
            return
        envelope = self.decoder.decode(self.rx.decrypt_with_ad(b"", bytes(raw)))
        if envelope is None:
            return
        frame = decode_service_frame(decode_service_request(envelope).payload)
        if frame.kind == "request":
            self.requests[frame.stream_id] = [frame.value.path, bytearray(frame.value.body)]
            if frame.value.path == "/link-control":
                self.reply(ServiceFrame.response(frame.stream_id, ApplicationResponse(status=200, end_body=False)))
            elif frame.value.path.startswith("/media/"):
                self.media(frame.stream_id, frame.value)
            elif frame.value.end_body:
                self.complete(frame.stream_id)
        elif frame.kind == "body_chunk":
            path, body = self.requests[frame.stream_id]
            if path == "/link-control":
                for message in self.control.feed(frame.value.data):
                    if message.get("method") == "link.register":
                        assert message["params"]["platform"] == "esp32"
                        self.reply(ServiceFrame.body_chunk(frame.stream_id,
                            BodyChunk(data=encode_message({"id": message["id"], "result": {"ok": True}}))))
            else:
                body.extend(frame.value.data)
                if frame.value.end_body:
                    self.complete(frame.stream_id)

    def media(self, identifier, request):
        assert request.verb == "GET"
        name = request.path.rpartition("/")[2]
        if name == "silent.mp3":
            return
        if name == "refused.mp3":
            self.reply(ServiceFrame.response(identifier, ApplicationResponse(status=403, body=b"no", end_body=True)))
            return
        if name == "busy.mp3":
            self.reply(ServiceFrame.response(identifier, ApplicationResponse(status=429,
                headers=[Header("Retry-After", "120")], body=b"", end_body=True)))
            return
        kind = "text/html" if name == "page.mp3" else "audio/mpeg"
        self.reply(ServiceFrame.response(identifier, ApplicationResponse(status=200,
            headers=[Header("Content-Type", kind)], body=VOICE[:1000], end_body=False)))
        for at in range(1000, len(VOICE), 30000):
            self.reply(ServiceFrame.body_chunk(identifier, BodyChunk(data=VOICE[at:at + 30000],
                                                                     end_body=at + 30000 >= len(VOICE))))

    def complete(self, identifier):
        path, body = self.requests[identifier]
        if path == "/chat/subscribe":
            self.subscription = identifier
            self.reply(ServiceFrame.response(identifier, ApplicationResponse(status=200,
                body=b'{"type":"ack"}\n', end_body=False)))
            return
        if path == "/chat/stream":
            self.uploads.append(bytes(body))
            result = {"result": {"message_id": "voice-note-123"}}
        else:
            result = {"result": {"chat_events": [{"display_text": "你好，蓝牙已连接", "seq": 2}]}}
        self.reply(ServiceFrame.response(identifier,
            ApplicationResponse(status=200, body=json.dumps(result, ensure_ascii=False).encode(), end_body=True)))
        if path == "/chat/stream":
            events = [
                {"type": "event", "event": "message.user", "payload": {"message_id": "voice-note-123", "display_text": "你好"}},
                {"type": "event", "event": "message.assistant", "payload": {"message_id": "assistant-456",
                    "reply_to_message_id": "assistant-456", "display_text": "你好，蓝牙已连接", "display_text_ready": True}}]
            ndjson = b"".join(json.dumps(e, ensure_ascii=False).encode() + b'\n' for e in events)
            self.reply(ServiceFrame.body_chunk(self.subscription, BodyChunk(data=ndjson)))

    def receive(self):
        if self.closed:
            raise ConnectionError("closed")
        try:
            return self.queue.get(timeout=0.1)
        except queue.Empty:
            return None

    def close(self):
        self.closed = True


class Network:
    def __init__(self, expired=False):
        self.channel = Channel()
        self.expired = expired
        self.refreshed = False
        self.access_refresh_seen = False
        self.closed = False

    def http(self, method, url, headers, body):
        assert json.loads(headers)["X-API-Version"] == "1.0.0"
        if url.endswith("/device_token/refresh"):
            auth = json.loads(headers)["Authorization"]
            if auth == "Bearer test-access":
                self.access_refresh_seen = True
                return json.dumps({"status": 401, "body": "{}"})
            assert auth == "Bearer hatch_refresh:refresh-test"
            assert json.loads(body)["device_id"] == "test-node"
            self.refreshed = True
            return json.dumps({"status": 200, "body": json.dumps({"access_token": "new-access", "refresh_token": "new-refresh"})})
        if self.expired and not self.refreshed:
            return json.dumps({"status": 401, "body": "{}"})
        return json.dumps({"status": 200, "body": json.dumps({"vm_list": [{"vm_id": "test-vm", "vm_auth_token": "test-bearer", "default": True}]})})

    def open(self, url, headers):
        assert url == "wss://hatch.metaaivm.com/v1/noise?vm_id=test-vm"
        return self.channel

    def close(self):
        self.channel.close()
        self.closed = True


class Callbacks:
    def __init__(self):
        self.messages = queue.Queue()
        self.status = []
        self.bridge = None

    def setStatus(self, text):
        self.status.append(text)

    def sendMessage(self, kind, identifier, data):
        if kind == TOKENS:
            self.bridge.feed(TOKENS, 0, b'{"ok":true}')
        self.messages.put((kind, identifier, bytes(data)))
        return True

    def wait(self, kind, identifier=0):
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            message = self.messages.get(timeout=5)
            if message[:2] == (kind, identifier):
                return message[2]
        raise TimeoutError()


class BackendTest(unittest.TestCase):
    def setUp(self):
        PACE.clear()
        KNOWN_VM.clear()
        self.addCleanup(FILE_LIMIT.clear)
        self.addCleanup(PACE.clear)
        self.addCleanup(KNOWN_VM.clear)

    def start(self, expired=False):
        callbacks, network = Callbacks(), Network(expired)
        bridge = Bridge(callbacks, network)
        callbacks.bridge = bridge
        bridge.feed(CREDENTIALS, 0, json.dumps({"access_token": "test-access",
            "refresh_token": "hatch_refresh:refresh-test", "device_id": "test-device",
            "node_id": "test-node"}).encode())
        callbacks.wait(READY)
        self.addCleanup(self.stop, bridge)
        return bridge, callbacks, network

    def stop(self, bridge):
        bridge.stop()
        bridge.thread.join(3)
        self.assertFalse(bridge.thread.is_alive())
        self.assertIsNone(bridge.credentials)

    def test_files_on_the_muse_server_come_through_the_session(self):
        bridge, callbacks, network = self.start()
        self.assertEqual(bridge.fetch(VM_FILES + "voice.mp3").result(5), (200, VOICE))
        self.assertIn("/media/raw/workspace/your_files/voice.mp3", [path for path, _ in network.channel.requests.values()])
        self.assertEqual(bridge.fetch(VM_FILES + "refused.mp3").result(5)[0], 403)
        self.assertEqual(bridge.fetch(VM_FILES + "page.mp3").result(5), (-1, b""))
        pending = bridge.fetch(VM_FILES + "silent.mp3")
        time.sleep(.3)
        pending.cancel()
        self.assertEqual(bridge.fetch(VM_FILES + "voice.mp3").result(5), (200, VOICE))
        self.assertFalse(any(isinstance(r, passport_bridge.FileResponse) for r in bridge.session._requests.values()))

    def test_a_rate_limited_picture_is_not_asked_for_again(self):
        bridge, callbacks, network = self.start()
        failed = []
        callbacks.replyImageFailed = failed.append
        for identifier in (8, 9, 10):
            bridge.feed(OPEN, identifier, json.dumps({"verb": "GET", "path": "/passport/image?u=" + VM_FILES + "busy.mp3", "end": True}).encode())
            self.assertEqual(struct.unpack_from('<hB', callbacks.wait(RESPONSE, identifier)), (404, 1))
        self.assertEqual(failed, [429, 429, 429])
        self.assertEqual(sum(path.startswith("/media/") for path, _ in network.channel.requests.values()), 1)
        self.assertGreater(FILE_LIMIT.remaining(), 100)
        self.assertEqual(RATE_LIMIT.remaining(), 0)
        FILE_LIMIT.clear()
        self.assertEqual(bridge.fetch(VM_FILES + "voice.mp3").result(5), (200, VOICE))

    def test_only_media_on_the_muse_server_uses_the_session(self):
        self.assertEqual(passport_bridge.vm_path(VM_FILES + "a%20b.mp3?v=1"), "/media/raw/workspace/your_files/a%20b.mp3?v=1")
        for url in ("https://muse.ai/files/a.mp3", "https://evilmetaaivm.com/media/a.mp3",
                    "https://x.metaaivm.com/chat/history", "https://[bad", None, b"x"):
            self.assertIsNone(passport_bridge.vm_path(url), url)

    def test_picture_on_the_muse_server(self):
        bridge, callbacks, _ = self.start()
        given, failed = [], []
        callbacks.replyImageFile = lambda raw: (given.append(bytes(raw)), b"jpeg")[1]
        callbacks.replyImageFailed = failed.append
        for identifier, name, answer in ((8, "voice.mp3", (200, 1)), (9, "refused.mp3", (404, 1))):
            bridge.feed(OPEN, identifier, json.dumps({"verb": "GET", "path": "/passport/image?u=" + VM_FILES + name, "end": True}).encode())
            self.assertEqual(struct.unpack_from('<hB', callbacks.wait(RESPONSE, identifier)), answer)
        self.assertEqual((given, failed), ([VOICE], [403]))

    def test_voice_upload_and_unicode_response(self):
        bridge, cb, net = self.start()
        pcm = bytes(range(256)) * 16
        voice = json.dumps({"attachments": [{"content_base64": base64.b64encode(pcm).decode()}]}).encode()
        bridge.feed(OPEN, 2, b'{"verb":"POST","path":"/chat/stream","headers":[["Content-Type","application/json"]],"end":false}')
        bridge.feed(DATA, 2, b'\x00' + voice[:2000])
        bridge.feed(DATA, 2, b'\x01' + voice[2000:])
        response = cb.wait(RESPONSE, 2)
        self.assertEqual(struct.unpack_from('<hB', response), (200, 1))
        self.assertEqual(net.channel.uploads, [voice])
        bridge.feed(OPEN, 3, b'{"verb":"GET","path":"/chat/history?limit=1&after_seq=1","end":true}')
        reply = cb.wait(RESPONSE, 3)
        self.assertIn("你好，蓝牙已连接", reply[3:].decode())
        self.assertFalse(any(p.startswith("/chat/history") for p, _ in net.channel.requests.values()))
        bridge.feed(OPEN, 4, b'{"verb":"GET","path":"/passport/reader?note=voice-note-123&page=-1","end":true}')
        page = cb.wait(RESPONSE, 4)
        self.assertEqual(struct.unpack_from('<hB', page), (200, 1))
        result = json.loads(page[3:])
        self.assertEqual(result['role'], 'assistant')
        self.assertEqual(result['text'], '你好，蓝牙已连接')
        bridge.feed(OPEN, 5, b'{"verb":"GET","path":"/passport/reader?note=voice-note-123&page=0","end":true}')
        result = json.loads(cb.wait(RESPONSE, 5)[3:])
        self.assertEqual(result['role'], 'user')
        self.assertEqual(result['text'], '你好')
        self.assertFalse(any(p.startswith("/passport/") for p, _ in net.channel.requests.values()))

    def test_compressed_audio_becomes_real_wav_through_noise(self):
        bridge, cb, net = self.start()
        bridge.feed(OPEN, 2, b'{"verb":"POST","path":"/chat/stream","audio":"ima-adpcm-16000-v1","end":false}')
        for seq in range(10):
            block=struct.pack('<hBHI',0,0,320,seq)+bytes(160)
            bridge.feed(DATA,2,b'\x00'+block)
        bridge.feed(DATA,2,b'\x01')
        cb.wait(RESPONSE,2)
        body=json.loads(net.channel.uploads[0])
        wav=base64.b64decode(body['items'][0]['data_base64'],validate=True)
        self.assertEqual(wav[:4],b'RIFF')
        self.assertEqual(struct.unpack_from('<I',wav,24)[0],16000)
        self.assertEqual(len(wav),44+3200*2)
        self.assertEqual(wav[44:],bytes(6400))

    def test_expired_token_commit_before_register(self):
        bridge, cb, net = self.start(expired=True)
        # Firmware skips the refused access-token leg and refreshes with the
        # refresh token only; the access leg can mint a dead credential pair.
        self.assertFalse(net.access_refresh_seen)
        self.assertTrue(net.refreshed)
        self.assertEqual(bridge.credentials['refresh_token'], 'new-refresh')

    def test_picture_is_pulled_in_chunks_without_blocking_other_requests(self):
        bridge, cb, net = self.start()
        release, downloads = threading.Event(), []
        jpeg = bytes(range(256)) * 12   # exactly two 1536-byte chunks
        def download(url):
            downloads.append(url)
            release.wait(5)
            return jpeg
        cb.replyImage = download
        cb.replySpeech = lambda *args: cb.messages.put((13, 0, args[1]))
        url = 'https://cdn.example/p.webp?sig=' + 'a' * 900
        event = {"type": "event", "event": "message.assistant", "payload": {"message_id": "pic",
                 "display_text": "看图 ![x](%s)" % url}}
        bridge.loop.call_soon_threadsafe(bridge.session.cache.feed, json.dumps(event).encode() + b'\n')
        def get(identifier, path):
            bridge.feed(OPEN, identifier, json.dumps({"verb": "GET", "path": path, "end": True}).encode())
        get(2, '/chat/history?limit=1&after_seq=0&caption=1&mirror=1')
        row = json.loads(cb.wait(RESPONSE, 2)[3:])['result']['chat_events'][0]
        self.assertIs(row['image'], True)
        path = '/passport/image?id=%d&off=%%d&n=1536' % row['seq']
        get(3, path % 0)
        # The download hangs: polling and speech must still be served.
        get(4, '/chat/history?limit=1&after_seq=9')
        cb.wait(RESPONSE, 4)
        bridge.feed(13, 0, json.dumps({"session": 1, "limit": 8, "note": "pic", "message": "pic"}).encode())
        self.assertIn('看图', cb.wait(13))
        release.set()
        self.assertEqual(cb.wait(RESPONSE, 3), struct.pack('<hB', 200, 1) + jpeg[:1536])
        for identifier, offset, expected in ((5, 1536, jpeg[1536:]), (6, 3072, b'')):
            get(identifier, path % offset)
            self.assertEqual(cb.wait(RESPONSE, identifier), struct.pack('<hB', 200, 1) + expected)
        self.assertEqual(downloads, [url])
        get(7, '/passport/image?id=99&off=0&n=1536')
        self.assertEqual(cb.wait(RESPONSE, 7), struct.pack('<hB', 404, 1))

    def test_inline_picture_is_converted(self):
        bridge, cb, net = self.start()
        cb.replyImageFile = lambda file: b'jpeg' + file[:2]
        event = {"type": "event", "event": "message.assistant", "payload": {"message_id": "p", "display_text": "图",
                 "image": {"data": base64.b64encode(b'PN' + bytes(99)).decode()}}}
        bridge.loop.call_soon_threadsafe(bridge.session.cache.feed, json.dumps(event).encode() + b'\n')
        bridge.feed(OPEN, 2, json.dumps({"verb": "GET", "path": "/passport/image?id=1&off=0&n=1536", "end": True}).encode())
        self.assertEqual(cb.wait(RESPONSE, 2)[3:], b'jpegPN')

    def test_reply_audio_replaces_speech(self):
        bridge, cb, net = self.start()
        cb.replySpeech = lambda *args: cb.messages.put((13, 0, ("text",) + args))
        cb.replyAudio = lambda *args: cb.messages.put((13, 0, ("audio",) + args))
        for payload in ({"message_id": "a", "display_text": "你好", "audio_url": "https://x/a"},
                        {"message_id": "b", "audio": {"data": base64.b64encode(bytes(99)).decode()}},
                        {"message_id": "c", "display_text": "只有文字"}):
            event = {"type": "event", "event": "message.assistant", "payload": payload}
            bridge.loop.call_soon_threadsafe(bridge.session.cache.feed, json.dumps(event).encode() + b'\n')
        results = []
        for session, message in enumerate("abc", 1):
            bridge.feed(13, 0, json.dumps({"session": session, "limit": 8, "note": message, "message": message}).encode())
            results.append(cb.wait(13))
        self.assertEqual(results[0], ("audio", 1, "https://x/a", None, "你好", 8, 0, False))
        self.assertEqual(results[1][:4], ("audio", 2, None, bytes(99)))
        self.assertEqual(results[2][:3], ("text", 3, "只有文字"))

    def test_new_reply_downloads_a_reused_url_again(self):
        bridge, cb, net = self.start()
        pictures = [b'first', b'second']
        cb.replyImage = lambda url: pictures.pop(0)
        for message in ('one', 'two'):
            event = {"type": "event", "event": "message.assistant", "payload": {"message_id": message,
                     "display_text": "![x](https://cdn.example/latest.jpg)"}}
            bridge.loop.call_soon_threadsafe(bridge.session.cache.feed, json.dumps(event).encode() + b'\n')
        def get(identifier, path):
            bridge.feed(OPEN, identifier, json.dumps({"verb": "GET", "path": path, "end": True}).encode())
            return cb.wait(RESPONSE, identifier)[3:]
        seqs, after = [], 0
        for identifier in (2, 3):
            row = json.loads(get(identifier, '/chat/history?limit=1&after_seq=%d&caption=1&mirror=1' % after))
            after = row['result']['chat_events'][0]['seq']
            seqs.append(after)
        self.assertEqual([get(4 + i, '/passport/image?id=%d&off=0&n=1536' % seq) for i, seq in enumerate(seqs)],
                         [b'first', b'second'])

    def test_failed_picture_download_is_retried(self):
        bridge, cb, net = self.start()
        answers = [None, OSError("offline"), b'jpeg']
        def download(url):
            answer = answers.pop(0)
            if isinstance(answer, Exception):
                raise answer
            return answer
        cb.replyImage = download
        for identifier, expected in ((2, (404, b'')), (3, (404, b'')), (4, (200, b'jpeg'))):
            bridge.feed(OPEN, identifier, b'{"verb":"GET","path":"/passport/image?u=https%3A%2F%2Fx%2Fa.jpg","end":true}')
            self.assertEqual(cb.wait(RESPONSE, identifier), struct.pack('<hB', expected[0], 1) + expected[1])

    def test_disallowed_path_fails_closed(self):
        bridge, cb, net = self.start()
        bridge.feed(OPEN, 9, b'{"verb":"GET","path":"/private/unsupported","end":true}')
        self.assertEqual(cb.wait(RESPONSE, 9), struct.pack('<hB', -1, 1))
        self.assertEqual(net.channel.uploads, [])

    def failed_connection(self, network):
        callbacks = Callbacks()
        bridge = Bridge(callbacks, network)
        callbacks.bridge = bridge
        self.addCleanup(self.stop, bridge)
        bridge.feed(CREDENTIALS, 0, b'{"access_token":"test-access","node_id":"test-node"}')
        callbacks.wait(ERROR)
        return callbacks.status[-1]

    def test_api_http_failure_does_not_blame_phone_network(self):
        network = Network()
        network.http = lambda *_: json.dumps({"status": 503, "body": "service unavailable"})
        status = self.failed_connection(network)
        self.assertIn("账号信息获取", status)
        self.assertIn("HTTP 503", status)
        self.assertNotIn("检查手机网络", status)

    def test_rate_limit_waits_and_survives_a_bluetooth_reconnect(self):
        self.addCleanup(RATE_LIMIT.clear)
        network, calls = Network(), []
        def http(*_):
            calls.append(1)
            return json.dumps({"status": 429, "retry_after": 200, "body": "slow down"})
        network.http = http
        self.failed_connection(network)
        self.assertGreater(RATE_LIMIT.remaining(), 190)
        callbacks = Callbacks()
        bridge = Bridge(callbacks, network)
        callbacks.bridge = bridge
        self.addCleanup(self.stop, bridge)
        bridge.feed(CREDENTIALS, 0, b'{"access_token":"test-access","node_id":"test-node"}')
        time.sleep(.5)
        self.assertEqual(len(calls), 1)
        self.assertIn("429", callbacks.status[-1])
        self.assertIn("4 分钟", callbacks.status[-1])
        self.assertIn("Muse 账号信息获取", callbacks.status[-1])
        RATE_LIMIT.clear()
        waits = []
        for asked in (0, 0, 30, 300, 5000, 0):
            RATE_LIMIT.hit(asked)
            waits.append(round(RATE_LIMIT.remaining()))
        self.assertEqual(waits, [60, 60, 60, 300, 900, 60])

    def test_rate_limit_survives_an_app_restart(self):
        with tempfile.TemporaryDirectory() as directory:
            path = str(Path(directory) / "limit.json")
            RateLimit(path).hit(300, "Muse WebSocket 连接")
            again = RateLimit(path)
            self.assertEqual(again.stage, "Muse WebSocket 连接")
            self.assertTrue(290 < again.remaining() <= 300)
            again.clear()
            self.assertEqual(RateLimit(path).remaining(), 0)
            for saved in ('', '{}', 'null', '{"until": 0, "delay": 900}'):
                Path(path).write_text(saved)
                self.assertEqual(RateLimit(path).remaining(), 0, saved)
            # A long wait left by an older version.
            Path(path).write_text(json.dumps({"until": time.time() + 800, "delay": 900}))
            self.assertTrue(50 < RateLimit(path).remaining() <= 60)

    def test_rate_limit_survives_the_clock_being_set_back(self):
        with tempfile.TemporaryDirectory() as directory:
            path = str(Path(directory) / "limit.json")
            Path(path).write_text(json.dumps({"until": time.time() + 7200}))
            self.assertTrue(890 < RateLimit(path).remaining() <= 900)
            self.assertLessEqual(json.loads(Path(path).read_text())["until"], time.time() + 900)

    def test_slow_sign_in_is_not_a_stable_session(self):
        async def drop(task):
            task.cancel()
            await asyncio.wait({task})

        for connected, delay in ((5, 16), (61, 4)):
            bridge, _, _ = self.start()
            PACE.clear()
            PACE.delay = 16
            bridge.session.registered_at = time.monotonic() - connected
            asyncio.run_coroutine_threadsafe(drop(bridge.connection_task), bridge.loop).result(3)
            self.assertEqual(PACE.delay, delay)

    def test_repeated_drops_slow_down_unless_the_phone_is_offline(self):
        PACE.clear()
        delays = []
        for _ in range(8):
            PACE.begin()
            delays.append(round(PACE.remaining()))
        self.assertEqual(delays, [2, 4, 8, 16, 32, 60, 60, 60])
        PACE.offline()
        self.assertLessEqual(PACE.remaining(), 30)
        self.assertEqual(PACE.delay, 30)

    def test_bluetooth_reconnects_do_not_sign_in_at_once(self):
        network, calls = Network(), []
        http = network.http
        network.http = lambda *args: (calls.append(1), http(*args))[1]
        for expected in (1, 1):
            callbacks = Callbacks()
            bridge = Bridge(callbacks, network)
            callbacks.bridge = bridge
            bridge.feed(CREDENTIALS, 0, b'{"access_token":"test-access","node_id":"test-node"}')
            time.sleep(.5)
            self.stop(bridge)
            self.assertEqual(len(calls), expected)
        self.assertEqual(callbacks.status[-1], "正在等待重新连接 Muse…")

    def test_reconnect_reuses_the_vm_until_muse_refuses_it(self):
        self.addCleanup(RATE_LIMIT.clear)
        calls = []
        def connect(error=None, token="test-access"):
            PACE.clear()
            RATE_LIMIT.clear()
            network, callbacks = Network(), Callbacks()
            http = network.http
            network.http = lambda *args: (calls.append(1), http(*args))[1]
            if error:
                def refuse(*_):
                    raise OSError(error)
                network.open = refuse
            bridge = Bridge(callbacks, network)
            callbacks.bridge = bridge
            bridge.feed(CREDENTIALS, 0, json.dumps({"access_token": token, "node_id": "test-node"}).encode())
            callbacks.wait(ERROR if error else READY)
            self.stop(bridge)
            return len(calls)
        self.assertEqual(connect(), 1)
        self.assertEqual(connect(), 1)
        self.assertEqual(connect("PASSPORT_NET_TLS"), 1)
        self.assertEqual(connect("PASSPORT_WS_HTTP_429"), 1)
        self.assertEqual(connect("PASSPORT_WS_HTTP_401"), 1)
        self.assertEqual(connect(), 2)      # refused, so looked up again
        self.assertEqual(connect(token="other"), 3)
        KNOWN_VM.until = 0
        self.assertEqual(connect(token="other"), 4)

    def test_websocket_rate_limit(self):
        self.addCleanup(RATE_LIMIT.clear)
        network = Network()
        def refuse(*_):
            raise OSError("PASSPORT_WS_HTTP_429_RETRY_300")
        network.open = refuse
        self.failed_connection(network)
        self.assertGreater(RATE_LIMIT.remaining(), 290)

    def test_control_stream_rate_limit(self):
        self.addCleanup(RATE_LIMIT.clear)
        network = Network()
        reply = network.channel.reply
        def refuse(frame):
            if frame.kind == "response":
                frame = ServiceFrame.response(frame.stream_id, ApplicationResponse(status=429, end_body=True))
            reply(frame)
        network.channel.reply = refuse
        self.failed_connection(network)
        self.assertGreater(RATE_LIMIT.remaining(), 50)

    def test_empty_vm_list_reports_account_state(self):
        network = Network()
        network.http = lambda *_: json.dumps({"status": 200, "body": '{"vm_list":[]}'})
        status = self.failed_connection(network)
        self.assertIn("账号没有可用的 Muse VM", status)

    def test_websocket_failure_reports_stage_and_sanitized_http_status(self):
        network = Network()
        def fail(*_):
            raise OSError("PASSPORT_WS_HTTP_403 wss://private/?token=secret-bearer")
        network.open = fail
        status = self.failed_connection(network)
        self.assertIn("WebSocket", status)
        self.assertIn("HTTP 403", status)
        self.assertNotIn("secret-bearer", status)

    def test_invalid_api_response_does_not_become_empty_account(self):
        network = Network()
        network.http = lambda *_: json.dumps({"status": 200, "body": "<html>private-token</html>"})
        status = self.failed_connection(network)
        self.assertIn("无效的 JSON", status)
        self.assertNotIn("private-token", status)


class ConnectionFailureTest(unittest.TestCase):
    def test_transport_markers_do_not_expose_raw_java_exception(self):
        status = connection_failure("Muse 账号信息获取",
            OSError("java.io.IOException: PASSPORT_NET_DNS https://private/?token=secret"))
        self.assertIn("域名解析失败", status)
        self.assertIn("VPN 分应用规则", status)
        self.assertNotIn("secret", status)

    def test_unknown_exception_and_timeout_are_safe(self):
        status = connection_failure("Muse 加密握手", ValueError("Bearer private-token"))
        self.assertIn("ValueError", status)
        self.assertNotIn("private-token", status)
        self.assertIn("超时", connection_failure("Muse 加密握手", TimeoutError()))

    def test_locally_generated_account_error_is_preserved(self):
        status = connection_failure("Muse 账号信息获取", MuseConnectionError("账号没有可用的 Muse VM"))
        self.assertIn("账号没有可用的 Muse VM", status)


if __name__ == '__main__':
    unittest.main()

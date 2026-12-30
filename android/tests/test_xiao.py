import json
import queue
import struct
import time
import unittest

from xiao_bridge import Bridge
from passport_bridge import (READY, CREDENTIALS, DATA, ERROR, OPEN, RESPONSE, TOKENS)
from test_backend import PACE, KNOWN_VM, RATE_LIMIT
import xz_companion


class FakeChannel:
    def __init__(self):
        self.events = queue.Queue()
        self.sent = []
        self.pcm = None
        self.closed = False
        self.events.put(json.dumps({"type": "hello", "session_id": "sess-1"}))

    def sendText(self, text):
        obj = json.loads(text)
        self.sent.append(obj)
        if obj.get("type") == "listen" and obj.get("state") == "stop":
            for event in (
                {"type": "stt", "text": "今天天气怎么样"},
                {"type": "llm", "emotion": "neutral", "text": "今天晴天。"},
                {"type": "tts", "state": "sentence_start", "text": "今天晴天。"},
                {"type": "tts", "state": "stop"},
            ):
                self.events.put(json.dumps(event, ensure_ascii=False))
        return True

    def sendPcm(self, pcm):
        self.pcm = bytes(pcm)
        return True

    def receive(self, timeout_ms):
        try:
            return self.events.get(timeout=max(0, timeout_ms) / 1000)
        except queue.Empty:
            return '{"type":"__closed__"}' if self.closed else None

    def close(self):
        if not self.closed:
            self.closed = True
            self.events.put('{"type":"__closed__"}')


class XiaoNetwork:
    def __init__(self):
        self.calls = []

    def http(self, method, url, headers, body):
        self.calls.append((method, url, headers, body))
        if "ota" in url:
            return json.dumps({"status": 200, "body": json.dumps({
                "websocket": {"url": "wss://api.tenclass.net/xiaozhi/v1/", "token": "ws-token"}
            })})
        if url.endswith("/fetch_vms"):
            return json.dumps({"status": 401, "body": "{}"})
        if url.endswith("/device_token/refresh"):
            return json.dumps({"status": 401, "body": "{}"})
        raise AssertionError(url)

    def open(self, url, headers):
        raise AssertionError("Muse must not be opened")

    def close(self):
        pass


class Callbacks:
    def __init__(self):
        self.messages = queue.Queue()
        self.status = []
        self.xiao_status = []
        self.xiao_sources = []
        self.replies = []
        self.channel = FakeChannel()
        self.xiao_on = True
        self.bridge = None
        self.logs = []
        self.xiao_client_device = None

    def setStatus(self, text):
        self.status.append(text)

    def sendMessage(self, kind, identifier, data):
        if kind == TOKENS:
            self.bridge.feed(TOKENS, 0, b'{"ok":true}')
        self.messages.put((kind, identifier, bytes(data)))
        return True

    def wait(self, kind, identifier=0, timeout=5):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            message = self.messages.get(timeout=timeout)
            if message[:2] == (kind, identifier):
                return message[2]
        raise TimeoutError((kind, identifier))

    def xiaoEnabled(self):
        return self.xiao_on

    def xiaoSearch(self):
        return False

    def xiaoClient(self, device):
        self.xiao_client_device = device
        return "client-test"

    def bridgeLog(self, text):
        self.logs.append(text)

    def xiaoStatus(self, text):
        self.xiao_status.append(text)

    def xiaoSources(self, text):
        self.xiao_sources.append(text)

    def xiaoOpen(self, url, headers):
        assert url == "wss://api.tenclass.net/xiaozhi/v1/"
        assert json.loads(headers)["Authorization"] == "Bearer ws-token"
        assert json.loads(headers)["Device-Id"] == "aa:bb:cc:dd:ee:ff"
        return self.channel

    def replyXiao(self, session, text, limit, epoch, follow):
        self.replies.append((session, text, limit, epoch, follow))


class XiaoTest(unittest.TestCase):
    def setUp(self):
        PACE.clear()
        KNOWN_VM.clear()
        RATE_LIMIT.clear()
        self.addCleanup(PACE.clear)
        self.addCleanup(KNOWN_VM.clear)
        self.addCleanup(RATE_LIMIT.clear)

    def test_xiao_turn_works_while_muse_is_rejected_with_401(self):
        callbacks, network = Callbacks(), XiaoNetwork()
        bridge = Bridge(callbacks, network)
        callbacks.bridge = bridge
        self.addCleanup(self.stop, bridge)
        bridge.feed(CREDENTIALS, 0, json.dumps({
            "access_token": "expired", "refresh_token": "hatch_refresh:old",
            "device_id": "hatch-link:AA:BB:CC:DD:EE:FF", "node_id": "test-node",
        }).encode())
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline and not any("小智已在线" in s for s in callbacks.xiao_status):
            time.sleep(.05)
        self.assertTrue(any("小智已在线" in s for s in callbacks.xiao_status))
        self.assertTrue(any("401" in s for s in callbacks.status))
        # The Muse connection failed and stopped, but the Xiao bridge is alive.
        # The real firmware requires a READY packet before it opens a stream.
        callbacks.wait(READY)
        self.assertFalse(bridge._muse_ready)
        # 1. Recording goes to Xiao only, acknowledged with a synthetic note id.
        bridge.feed(OPEN, 7, b'{"verb":"POST","path":"/chat/stream","audio":"ima-adpcm-16000-v1","end":false}')
        # 2. Passport ADPCM audio is decoded and sent to Xiao.
        block = struct.pack("<hBHI", 0, 0, 320, 0) + bytes(160)
        bridge.feed(DATA, 7, b"\x00" + block)
        bridge.feed(DATA, 7, b"\x01")
        response = callbacks.wait(RESPONSE, 7)
        status, last = struct.unpack_from("<hB", response)
        self.assertEqual((status, last), (200, 1))
        ack = json.loads(response[3:])
        self.assertEqual(ack["result"]["message_id"], "xz-7")
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline and not any("小智已回复" in s for s in callbacks.xiao_status):
            time.sleep(.05)
        hello = [m for m in callbacks.channel.sent if m.get("type") == "hello"]
        listens = [m for m in callbacks.channel.sent if m.get("type") == "listen"]
        self.assertEqual(len(hello), 1)
        self.assertEqual((listens[0]["state"], listens[0]["mode"]), ("start", "manual"))
        self.assertEqual(len(callbacks.channel.pcm), 640)
        # 3. The synthetic chat history reaches Passport in its normal format.
        bridge.feed(OPEN, 8, b'{"verb":"GET","path":"/chat/history?limit=1&caption=1","end":true}')
        marker = json.loads(callbacks.wait(RESPONSE, 8)[3:])
        self.assertEqual(marker["result"]["chat_events"][0]["event_name"], "marker")
        bridge.feed(OPEN, 9, b'{"verb":"GET","path":"/chat/history?limit=1&after_seq=1&caption=1","end":true}')
        user = json.loads(callbacks.wait(RESPONSE, 9)[3:])["result"]["chat_events"][0]
        self.assertEqual((user["event_name"], user["message_id"], user["display_text"]),
                         ("message.user", "xz-7", "今天天气怎么样"))
        bridge.feed(OPEN, 10, b'{"verb":"GET","path":"/chat/history?limit=1&after_seq=2&caption=1","end":true}')
        assistant = json.loads(callbacks.wait(RESPONSE, 10)[3:])["result"]["chat_events"][0]
        self.assertEqual((assistant["event_name"], assistant["reply_to_message_id"],
                          assistant["display_text"]), ("message.assistant", "xz-7", "今天晴天。"))
        # 4. Firmware asks for speech by synthetic note id; Xiao reply is read.
        bridge.feed(13, 0, json.dumps({
            "session": 5, "limit": 64, "note": "xz-7", "message": "xz-7-r",
            "speech_follow": "source-v1",
        }).encode())
        deadline = time.monotonic() + 3
        while time.monotonic() < deadline and not callbacks.replies:
            time.sleep(.05)
        self.assertEqual(callbacks.replies[0][:3], (5, "今天晴天。", 64))
        self.assertTrue(callbacks.replies[0][4])

    def stop(self, bridge):
        bridge.stop()
        bridge.thread.join(3)
        self.assertFalse(bridge.thread.is_alive())


class DeviceMacTest(unittest.TestCase):
    def test_passport_hatch_link_id_becomes_mac(self):
        self.assertEqual(xz_companion.device_mac("hatch-link:ac:a2:6a:fa:36:54"),
                         "ac:a2:6a:fa:36:54")

    def test_plain_mac_is_kept_and_invalid_is_stable(self):
        self.assertEqual(xz_companion.device_mac("AA:BB:CC:DD:EE:FF"), "aa:bb:cc:dd:ee:ff")
        one = xz_companion.device_mac("some-other-id")
        two = xz_companion.device_mac("some-other-id")
        self.assertEqual(one, two)
        self.assertRegex(one, r"^02(:[0-9a-f]{2}){5}$")


if __name__ == "__main__":
    unittest.main()
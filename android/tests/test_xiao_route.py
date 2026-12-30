"""Offline tests for the XiaoZhi-only extension. No account or network used."""
import asyncio
import json
import time
import unittest
from unittest.mock import patch

import xz_companion
from passport_bridge import CREDENTIALS, OPEN, DATA, CANCEL, READY, ERROR, RESPONSE, PACE, KNOWN_VM, RATE_LIMIT
from xiao_bridge import Bridge
from test_xiao import FakeChannel, Callbacks, XiaoNetwork


def eventually(check, seconds=5):
    deadline = time.monotonic()+seconds
    while time.monotonic()<deadline:
        if check():
            return
        time.sleep(.025)
    raise AssertionError("condition timed out")


class Device(Callbacks):
    def __init__(self):
        super().__init__()
        self.packets, self.texts, self.connections = [], [], []
        self.reload = 0

    def sendMessage(self, kind, identifier, data):
        self.packets.append((kind, identifier))
        return super().sendMessage(kind, identifier, data)

    def xiaoReloadId(self):
        return self.reload

    def xiaoReplyText(self, reply, epoch):
        self.texts.append((reply, epoch))

    def xiaoOpen(self, url, headers):
        self.channel = FakeChannel()
        self.connections.append(self.channel)
        return super().xiaoOpen(url, headers)


class Route(unittest.TestCase):
    def setUp(self):
        PACE.clear()
        RATE_LIMIT.clear()
        KNOWN_VM.clear()
        self.device = Device()
        self.net = XiaoNetwork()
        self.bridge = self.device.bridge = Bridge(self.device, self.net, 42)
        self.addCleanup(self.cleanup_bridge)

    def cleanup_bridge(self):
        self.bridge.stop()
        self.bridge.thread.join(4)
        self.assertFalse(self.bridge.thread.is_alive())
        PACE.clear()
        RATE_LIMIT.clear()
        KNOWN_VM.clear()

    def start(self, paired=True):
        creds = {"device_id":"hatch-link:aa:bb:cc:dd:ee:ff", "node_id":"test-node"}
        if paired:
            creds.update(access_token="expired",refresh_token="hatch_refresh:old")
        self.bridge.feed(CREDENTIALS, 0, json.dumps(creds).encode())
        eventually(lambda:self.bridge.xiao.online())

    def record(self):
        self.bridge.feed(OPEN, 7, b'{"verb":"POST","path":"/chat/stream","audio":"ima-adpcm-16000-v1"}')
        eventually(lambda: self.bridge.xiao.active_note()=="xz-7")
        self.assertNotIn((RESPONSE, 7), self.device.packets)

    def finish(self):
        import struct
        block = struct.pack("<hBHI", 0, 0, 320, 0) + bytes(160)
        self.bridge.feed(DATA, 7, bytes([0])+block)
        self.bridge.feed(DATA, 7, bytes([1]))
        self.assertIn(b"xz-7", self.device.wait(RESPONSE, 7))
        eventually(lambda: self.device.texts)
        self.assertEqual(self.device.texts, [("今天晴天。", 42)])

    def test_audio_slot_stays_open_until_last_payload_exactly_once(self):
        import struct
        self.start(False)
        self.device.wait(READY)
        self.record()
        def packet(n):
            return struct.pack("<hBHI", 0, 0, 320, n)+bytes(160)
        # 200 x 20ms, packed as on the board in blocks of eight.
        for first in range(0, 200, 8):
            self.bridge.feed(DATA, 7, bytes([0])+b"".join(packet(i) for i in range(first, first+8)))
        eventually(lambda: len(self.bridge.xiao.current_turn["payload"])==200*640)
        time.sleep(.1)
        self.assertNotIn((RESPONSE,7),self.device.packets)
        self.bridge.feed(DATA, 7, bytes([1])+packet(200))
        self.bridge.feed(DATA, 7, bytes([1]))
        result=self.device.wait(RESPONSE,7)
        self.assertEqual(struct.unpack_from("<hB",result),(200,1))
        self.assertEqual(json.loads(result[3:])["result"]["message_id"],"xz-7")
        eventually(lambda:self.device.texts)
        self.assertEqual(len(self.device.channel.pcm),201*640)
        self.assertEqual(self.device.packets.count((RESPONSE,7)),1)

    def test_cancel_and_stale_end_do_not_ack_or_send_audio(self):
        self.start(False)
        self.device.wait(READY)
        self.record()
        self.bridge.feed(CANCEL,7,b"")
        self.bridge.feed(DATA,7,b"\x01")
        self.bridge.feed(OPEN,8,b'{"verb":"POST","path":"/chat/stream","audio":"ima-adpcm-16000-v1"}')
        self.bridge.feed(DATA,7,b"\x01")
        eventually(lambda:self.bridge.xiao.active_note()=="xz-8")
        time.sleep(.1)
        self.assertNotIn((RESPONSE,7),self.device.packets)
        self.assertNotIn((RESPONSE,8),self.device.packets)
        self.assertIsNone(self.device.channel.pcm)
        self.assertFalse(self.bridge.xiao.current_turn["ended"])

    def test_no_muse_pairing_xiao_is_ready(self):
        self.start(False)
        self.device.wait(READY)
        self.assertFalse(any("/fetch_vms" in c[1] for c in self.net.calls))
        self.record()
        self.finish()

    def test_muse_auth_cannot_drop_xiao(self):
        self.start()
        self.device.wait(READY)
        eventually(lambda: any("401" in x for x in self.device.status))
        self.assertNotIn((ERROR, 0),self.device.packets)
        self.assertFalse(any("aa:bb" in x for x in self.device.logs if "xiao" in x))

    def test_switch_after_muse_failure_without_repairing(self):
        self.device.xiao_on=False
        self.start()
        self.device.wait(ERROR)
        self.assertNotIn((READY,0),self.device.packets)
        self.device.xiao_on=True
        self.device.wait(READY)
        self.device.xiao_on=False
        self.device.wait(ERROR)
        self.assertEqual(len(self.device.connections),1)

    def test_switch_mid_recording_preserves_current_route(self):
        self.start()
        self.device.wait(READY)
        self.record()
        self.device.xiao_on=False
        time.sleep(.4)
        self.finish()
        self.assertEqual(len(self.device.channel.pcm),640)
        self.assertNotIn((ERROR,0),self.device.packets)
        self.assertEqual(len(self.device.connections),1)
        self.assertFalse(any("chat/stream" in c[1] for c in self.net.calls))

    def test_console_reload_defers_until_finished_and_obtains_new_config(self):
        self.start()
        self.device.wait(READY)
        self.record()
        self.device.reload+=1
        time.sleep(.55)
        self.assertEqual(len(self.device.connections),1)
        self.finish()
        eventually(lambda:len(self.device.connections)>1,6)
        self.assertTrue(self.device.connections[0].closed)
        self.assertEqual(sum("ota" in c[1] for c in self.net.calls),2)
        self.assertEqual(sum("/fetch_vms" in c[1] for c in self.net.calls),1)
        self.assertIsNone(self.device.connections[1].pcm)


class Protocol(unittest.IsolatedAsyncioTestCase):
    async def test_silent_socket_never_announces_online(self):
        device, net=Device(), XiaoNetwork()
        def silent(*args):
            ch=FakeChannel()
            ch.events.get_nowait()
            return ch
        device.xiaoOpen=silent
        client=xz_companion.XiaoClient(device,net)
        client.attach({"device_id":"aa:bb:cc:dd:ee:ff"})
        with patch.object(xz_companion,"HELLO_TIMEOUT",.05):
            with self.assertRaisesRegex(xz_companion.XiaoError,"握手超时"):
                await client.ensure_connected()
        self.assertFalse(client.online())
        self.assertFalse(any("已在线" in x for x in device.xiao_status))
        client.shutdown()

    async def test_activation_takes_priority_over_websocket(self):
        device, net=Device(), XiaoNetwork()
        net.http=lambda *_:json.dumps({"status":200,"body":json.dumps({
            "activation":{"code":"123456"}, "websocket":{"url":"wss://api.tenclass.net/xiaozhi/v1/"}})})
        client=xz_companion.XiaoClient(device,net)
        client.attach({"device_id":"aa:bb:cc:dd:ee:ff"})
        with self.assertRaises(xz_companion.XiaoBindError):
            await client.ensure_connected()
        self.assertTrue(any("123456" in x for x in device.xiao_status))
        self.assertFalse(any("123456" in x for x in device.logs))
        self.assertFalse(device.connections)
        client.shutdown()

    async def test_xiao_websocket_401_fetches_new_ota_once(self):
        device,net=Device(),XiaoNetwork()
        attempts=[]
        def connect(*args):
            attempts.append(1)
            if len(attempts)==1:
                raise OSError("PASSPORT_XZ_HTTP_401")
            return FakeChannel()
        device.xiaoOpen=connect
        client=xz_companion.XiaoClient(device,net)
        client.attach({"device_id":"aa:bb:cc:dd:ee:ff"})
        await client.ensure_connected()
        self.assertTrue(client.online())
        self.assertEqual(len(attempts),2)
        self.assertEqual(len(net.calls),2)
        await client._drop_locked()
        client.shutdown()

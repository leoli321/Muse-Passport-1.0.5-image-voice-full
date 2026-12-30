import asyncio
import json
import unittest
from unittest.mock import AsyncMock, Mock
import test_xiao_route as route
from xz_companion import XiaoClient


class FastMedia(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.device = route.Device()
        self.device.xiaoPictureSearch = lambda: True
        self.client = XiaoClient(self.device, route.XiaoNetwork())
        self.client.ensure_connected = AsyncMock()
        self.client._picture_search = AsyncMock(return_value=b"jpeg")

    async def ask(self, text, normal=False):
        c = self.client
        c.begin(len(c.histories)+1)
        turn = c.current_turn
        turn.update(ended=True, payload=bytearray(640))
        c.channel = Mock()
        c.channel.receivingVoice.return_value = False
        async def send(event):
            if event.get("state") == "stop":
                c.turn_queue.put_nowait({"type":"stt","text":text})
                if normal:
                    for part in ("第一句。", "第二句。"):
                        c.turn_queue.put_nowait({"type":"tts","state":"sentence_start","text":part})
                    if normal == "closed":
                        c.turn_queue.put_nowait({"type":"__closed__"})
                    elif normal != "missing":
                        c.turn_queue.put_nowait({"type":"tts","state":"stop"})
            return True
        c._send_event = send
        await asyncio.wait_for(c._finish(turn), 9 if normal == "missing" else 2)
        return turn

    async def test_missing_stop_keeps_text(self):
        self.device.sentText = Mock()
        for event in ("closed", "missing"):
            turn = await self.ask("说两句", event)
            self.device.sentText.assert_called_with("说两句", self.client.connection_epoch)
            self.assertEqual(self.client.speech_text(turn["note_id"]), "第一句。第二句。")

    async def test_clip_frames_are_scoped_and_seekable(self):
        from xiao_bridge import Bridge
        self.device.takeXiaoClip = lambda: [b"first",b"second"]
        c = self.client
        c.begin(10)
        turn = c.current_turn
        await c._finish(turn)
        self.assertEqual(turn["image_seq"] >> 40, 0x15a)
        self.assertEqual((turn["image_seq"] >> 32)&255, 2)
        self.assertLess(turn["image_seq"], 2**53)
        bridge = Mock(xiao=c, callbacks=self.device, connection_epoch=1)
        bridge._respond = AsyncMock()
        bridge.responses = asyncio.Queue()
        await Bridge._serve_picture(bridge,turn,7,{})
        bridge._respond.assert_awaited_with(7,b"first")
        await Bridge._serve_picture(bridge,turn,7,{"f":["1"],"off":["2"],"n":["3"]})
        bridge._respond.assert_awaited_with(7,b"con")
        await Bridge._serve_picture(bridge,turn,7,{"f":["2"]})
        self.assertFalse(bridge.responses.empty())
        self.client.ensure_connected.assert_not_awaited()

    async def test_image_without_tts(self):
        self.device.previewPicture = Mock()
        turn = await self.ask("发一张熊猫图片给我")
        self.device.previewPicture.assert_called_once_with(b"jpeg", self.client.connection_epoch)
        self.assertEqual(turn["local_jpeg"],b"jpeg")
        self.client._picture_search.assert_awaited_once_with("熊猫")
        self.assertTrue(turn["image_seq"])

    async def test_queued_music_skips_upload(self):
        self.device.takeXiaoTrack = Mock(return_value="a"*36)
        self.device.trackTitle = Mock(return_value="雨声")
        self.client.begin(99)
        turn = self.client.current_turn
        turn["payload"] = b"recorded"
        await self.client._finish(turn)
        self.assertFalse(turn["payload"])
        self.client.ensure_connected.assert_not_awaited()
        self.assertEqual(self.client.speech_audio(turn["note_id"]), "local-track:"+"a"*36)
        self.assertIn("雨声", turn["history"]["rows"][-1]["display_text"])

    async def test_queued_photo_preview(self):
        self.device.takeXiaoPicture = lambda: b"photo"
        self.device.previewPicture = Mock()
        self.client.begin(81)
        turn = self.client.current_turn
        await self.client._finish(turn)
        self.device.previewPicture.assert_called_once_with(b"photo", self.client.connection_epoch)
        self.assertTrue(turn["image_seq"])
        self.client.ensure_connected.assert_not_awaited()

    async def test_direct_preview_reuses_download(self):
        self.device.xiaoImage = Mock(return_value=b"link-image")
        self.device.previewPicture = Mock()
        self.client.begin(88)
        turn = self.client.current_turn
        turn["payload"] = bytes(640)
        self.client.converse = AsyncMock(return_value=("你好", "https://example.org/test.jpg"))
        await self.client._finish(turn)
        await turn["preview"]
        self.device.previewPicture.assert_called_once_with(b"link-image", self.client.connection_epoch)
        self.assertEqual(await turn["jpeg"], b"link-image")
        self.device.xiaoImage.assert_called_once()

    async def test_time_without_tts_and_normal_question(self):
        turn = await self.ask("现在几点了？")
        self.assertRegex(self.client.speech_text(turn["note_id"]), r"现在是\d\d点\d\d分")
        other = await self.ask("纽约现在几点了", True)
        self.assertEqual(self.client.speech_text(other["note_id"]), "第一句。第二句。")

    async def test_track_and_next_turn(self):
        self.device.xiaoLocalTrack = Mock(return_value="a"*36)
        turn = await self.ask("播放《雨声》")
        self.device.xiaoLocalTrack.assert_called_once_with("《雨声》")
        self.assertEqual(self.client.speech_audio(turn["note_id"]),"local-track:"+"a"*36)
        other = await self.ask("你好", True)
        self.assertIsNone(self.client.speech_audio(other["note_id"]))
        self.assertEqual(self.client.speech_text(other["note_id"]), "第一句。第二句。")

    async def test_no_autoplay(self):
        self.device.xiaoLocalTrack = Mock(return_value="a"*36)
        for text in ("不要播放音乐","停止播放","播放图片","为什么播放不了"):
            self.assertIsNone(self.client._track(text))
        self.device.xiaoLocalTrack.assert_not_called()

    async def test_parallel_images(self):
        c = XiaoClient(self.device,route.XiaoNetwork())
        c.network.http = lambda *args:json.dumps({"status":200,"body":" ".join(
            "https://ts1.mm.bing.net/th?id=OIP."+n for n in ("a","b"))})
        import threading
        ready = threading.Event()
        def image(url):
            if "OIP.a" in url:
                ready.wait(2)
                return None
            ready.set()
            return b"second"
        self.device.xiaoImage = image
        self.assertEqual(await asyncio.wait_for(c._picture_search("熊猫"),1),b"second")

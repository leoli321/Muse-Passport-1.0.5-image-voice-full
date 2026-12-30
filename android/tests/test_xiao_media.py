"""Offline testing with synthetic references only; no network requests."""
import json
import struct
import unittest
from unittest.mock import patch

import xiao_media
import test_xiao_route as route
from passport_bridge import OPEN, READY, RESPONSE, DATA


class Media(unittest.TestCase):
    def test_links(self):
        media = {}
        text = xiao_media.parse("![照片](https://assets.example/a.JPG?sig=1) [声音](https://assets.example/b.mp3)", media)
        self.assertEqual(text, "照片 声音")
        self.assertEqual(media, {"image": "https://assets.example/a.JPG?sig=1", "audio": "https://assets.example/b.mp3"})

    def test_structured(self):
        media = {}
        xiao_media.collect({"type": "audio", "url": "https://media.example/f?id=1"}, media)
        xiao_media.collect({"image_url": "https://images.example/render"}, media)
        self.assertEqual(xiao_media.parse("", media), "图片 · 音频")

    def test_no_untrusted_or_unrelated_links(self):
        media = {}
        for url in ("https://127.0.0.1/test.jpg", "https://host.local/test.jpg", "http://media.example/a.mp3",
                    "https://a:b@media.example/test.png", "https://media.example/article", "https://[broken/test.jpg"):
            self.assertEqual(xiao_media.parse(url, media), url)
        self.assertFalse(media)


class Delivery(unittest.TestCase):
    setUp = route.Route.setUp
    cleanup_bridge = route.Route.cleanup_bridge
    start = route.Route.start
    record = route.Route.record

    def request(self, request_id, path):
        self.bridge.feed(OPEN, request_id, json.dumps({"verb":"GET", "path":path}).encode())
        return self.device.wait(RESPONSE, request_id)

    def test_picture_chunks_and_audio_without_muse(self):
        self.start(False)
        self.device.wait(READY)
        self.record()
        calls, sounds = [], []
        jpeg = bytes(range(256)) * 8
        def image(url):
            calls.append(url)
            return jpeg
        self.device.xiaoImage = image
        self.device.replyXiaoAudio = lambda *args: sounds.append(args)
        async def sample(pcm):
            return "test", "![photo](https://assets.example/a.png) https://assets.example/tone.wav"
        with patch.object(self.bridge.xiao, "converse", sample):
            block = struct.pack("<hBHI", 0, 0, 320, 0) + bytes(160)
            self.bridge.feed(DATA, 7, bytes([1])+block)
            self.device.wait(RESPONSE, 7)
            route.eventually(lambda: self.device.texts)
        row = json.loads(self.request(8, "/chat/history?after_seq=2")[3:])["result"]["chat_events"][0]
        self.assertTrue(row["image"])
        self.assertNotIn("https", str(row))
        url = "/passport/image?id=%s&n=1536&off=" % row["seq"]
        first = self.request(9, url+"0")
        last = self.request(10, url+"1536")
        self.assertEqual(first[3:] + last[3:], jpeg)
        self.assertEqual(calls, ["https://assets.example/a.png"])
        self.assertEqual(struct.unpack("<hB", self.request(11, "/passport/image?id=123")), (404, 1))
        self.bridge.feed(13, 0, json.dumps({"note":"xz-7", "message":"xz-7-r","session":13,"limit":64}).encode())
        route.eventually(lambda: sounds)
        self.assertEqual(sounds[0][-1], "https://assets.example/tone.wav")
        self.assertIsNone(self.bridge.xiao.speech_audio("xz-8"))
        self.assertIsNone(self.bridge.xiao.speech_audio("xz-7", "xz-8-r"))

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

    def test_prepared_picture_without_cloud(self):
        self.start(False)
        self.device.wait(READY)
        image = bytes(range(256))*6
        self.device.takeXiaoPicture = lambda: image
        self.record()
        self.bridge.feed(DATA, 7, bytes([1]))
        self.device.wait(RESPONSE, 7)
        route.eventually(lambda: self.device.texts)
        self.assertIsNone(self.device.channel.pcm)
        row = json.loads(self.request(8, "/chat/history?after_seq=1")[3:])["result"]["chat_events"][0]
        self.assertTrue(row["image"])
        path = "/passport/image?id=%s&n=1536&off=" % row["seq"]
        self.assertEqual(self.request(9, path+"0")[3:], image)
        self.assertEqual(self.request(10, path+"1536"), struct.pack("<hB", 200, 1))

    def refusal(self, enabled):
        self.start(False)
        self.device.wait(READY)
        self.device.xiaoPictureSearch = lambda: enabled
        self.record()
        async def answer(pcm):
            return "找一张熊猫图片。", "没法发图片。"
        self.bridge.xiao.converse = answer
        self.device.xiaoImage = lambda link: b"picture"
        fetched = []
        def search(method, url, headers, body):
            fetched.append(url)
            return json.dumps({"status":200, "body": "https://tse1.mm.bing.net/th?id=OIP.abc_123&amp;pid=Api"})
        self.net.http = search
        self.bridge.feed(DATA, 7, bytes([1])+struct.pack("<hBHI",0,0,320,0)+bytes(160))
        self.device.wait(RESPONSE, 7)
        route.eventually(lambda: self.device.texts)
        row = json.loads(self.request(8, "/chat/history?after_seq=2")[3:])["result"]["chat_events"][0]
        return row, fetched

    def test_explicit_search_on_refusal(self):
        row, fetched = self.refusal(True)
        self.assertEqual(len(fetched), 1)
        self.assertTrue(row["image"])
        self.assertEqual(row["display_text"], "熊猫的图片")
        self.assertEqual(self.request(9, "/passport/image?id=%s&off=0&n=1536"%row["seq"])[3:], b"picture")

    def test_disabled_search_does_not_send_transcript(self):
        row, fetched = self.refusal(False)
        self.assertFalse(fetched)
        self.assertNotIn("image", row)
        self.assertIn("手机端开启", row["display_text"])


class Keyword(unittest.TestCase):
    def test_subjects(self):
        for phrase in ("小智，帮我发一张熊猫的图片。", "帮我找一张熊猫的图片", "发一张熊猫图片。", "给我一张熊猫照片", "显示熊猫图", "我想看熊猫图片"):
            self.assertEqual(xiao_media.picture_query(phrase), "熊猫", phrase)

    def test_ignore_unrelated(self):
        for phrase in ("怎么没法发图片", "不用发给我图片", "今天的天气", "发一张图片", "请不要发图片"):
            self.assertIsNone(xiao_media.picture_query(phrase), phrase)

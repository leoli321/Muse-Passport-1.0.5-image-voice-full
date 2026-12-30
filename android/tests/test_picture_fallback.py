import asyncio
import base64
import json
import unittest
from unittest.mock import AsyncMock, Mock
import test_backend as backend
import test_xiao_route as route
import xiao_media
from xz_companion import XiaoClient, web_search


class RealShapes(unittest.TestCase):
    def test_bing_hosts(self):
        for host in ("ts1.mm.bing.net", "ts2.mm.bing.net", "ts3.mm.bing.net", "ts4.mm.bing.net",
                     "tse1.mm.bing.net", "th.bing.com"):
            link = "https://" + host + "/th?id=OIP.qx-1_Z"
            page = '<img src="' + link + '&amp;pid=Api"><img src="' + link + '">'
            self.assertEqual(list(xiao_media.thumbnails(page)), [link+"&w=480&h=320&c=6&pid=Api"])
        self.assertEqual(list(xiao_media.thumbnails("https://ts1.mm.bing.net.example.org/th?id=OIP.bad")), [])

    def test_web_uses_regional_endpoint(self):
        net = Mock()
        net.http.return_value = json.dumps({"status":200, "body":
            '<li class="b_algo"><h2><a href="https://example.org/">Title</a></h2><p>Details</p></li>'})
        self.assertEqual(web_search(net, "hello")[0]["title"], "Title")
        self.assertEqual(net.http.call_args.args[1], "https://cn.bing.com/search?q=hello")

    def test_requests(self):
        for s in ("发一张熊猫图片给我", "能给我看一张熊猫图片吗", "给我一张熊猫图片"):
            self.assertEqual(xiao_media.picture_query(s), "熊猫")
        self.assertEqual(xiao_media.picture_query("画一只猫的图片"), "猫")
        self.assertEqual(xiao_media.picture_query("搜索图片"), "")
        for s in ("别给我发图片", "手机没法发图片", "怎么搜索图片", "找一张图片给他", "看看地图"):
            self.assertIsNone(xiao_media.picture_query(s), s)


class Transfer(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.device = route.Device()
        self.device.xiaoPictureSearch = lambda: True
        self.device.xiaoMusePictures = lambda: True
        self.client = XiaoClient(self.device,route.XiaoNetwork())
        self.client.muse_picture = AsyncMock(return_value=b"MuseJPEG")
        self.client._picture_search = AsyncMock(return_value=None)

    async def ask(self, text, reply="没有搜索图片的功能"):
        self.client.begin(len(self.client.histories)+1)
        turn = self.client.current_turn
        turn["ended"] = True
        turn["payload"] = bytearray(640)
        self.client.converse = AsyncMock(return_value=(text,reply))
        await self.client._finish(turn)
        return turn

    async def test_only_failed_picture_falls_back(self):
        turn = await self.ask("发一张熊猫图片给我")
        self.assertEqual(turn["local_jpeg"], b"MuseJPEG")
        self.client.muse_picture.assert_awaited_once_with(turn, bytes(640))
        self.assertFalse(turn["payload"])
        next_turn = await self.ask("现在几点", "三点")
        self.assertNotIn("local_jpeg", next_turn)
        self.assertEqual(next_turn["history"]["rows"][-1]["display_text"],"三点")
        self.assertEqual(self.client.muse_picture.await_count,1)

    async def test_disabled_and_missing_subject(self):
        turn = await self.ask("搜索图片")
        self.assertIn("想看什么", turn["history"]["rows"][-1]["display_text"])
        self.client._picture_search.assert_not_awaited()
        self.device.xiaoMusePictures = lambda: False
        await self.ask("画一只猫的图片")
        self.client.muse_picture.assert_not_awaited()

    async def test_search_success_never_resends(self):
        self.client._picture_search.return_value = b"img"
        turn = await self.ask("能给我看一张熊猫图片吗")
        self.assertEqual(turn["local_jpeg"], b"img")
        self.client.muse_picture.assert_not_awaited()

    async def test_mcp_picture_provided_by_phone(self):
        c = self.client
        c.channel = self.device.channel
        c.turn_queue = asyncio.Queue()
        c.begin(9)
        self.client._picture_search.return_value = b"img"
        await c._handle_mcp(c.channel, {"method":"tools/list","id":1})
        tools = c.channel.sent[-1]["payload"]["result"]["tools"]
        self.assertIn("show_picture", [tool["name"] for tool in tools])
        await c._handle_mcp(c.channel, {"method":"tools/call","id":2,"params":
            {"name":"show_picture","arguments":{"query":"熊猫"}}}, c.current_turn)
        self.assertEqual(c.current_turn["local_jpeg"], b"img")
        self.assertFalse(c.channel.sent[-1]["payload"]["result"]["isError"])
        self.device.xiaoPictureSearch = lambda: False
        await c._handle_mcp(c.channel, {"method":"tools/list","id":3})
        self.assertNotIn("show_picture", [t["name"] for t in c.channel.sent[-1]["payload"]["result"]["tools"]])


class RelayProtocol(unittest.TestCase):
    setUp = backend.BackendTest.setUp
    start = backend.BackendTest.start
    stop = backend.BackendTest.stop

    def test_muse_upload_is_single_and_ack_is_private(self):
        bridge, cb, net = self.start()
        channel = net.channel
        old = channel.complete
        def send(stream):
            old(stream)
            if channel.requests[stream][0] == "/chat/stream":
                event = {"type":"event","event":"message.assistant","payload":{
                    "message_id":"picture-789","reply_to_message_id":"voice-note-123",
                    "display_text":"ok","display_text_ready":True,
                    "attachments":[{"type":"image","url":"https://example.org/p.png"}]}}
                channel.reply(backend.ServiceFrame.body_chunk(channel.subscription,
                    backend.BodyChunk(data=json.dumps(event).encode()+b"\n")))
        channel.complete = send
        cb.replyImage = lambda url: b"jpeg" if url == "https://example.org/p.png" else None
        pcm = bytes(range(256))*96
        result = asyncio.run_coroutine_threadsafe(bridge.session.relay_picture(pcm),bridge.loop)
        self.assertEqual(result.result(5), b"jpeg")
        self.assertEqual(len(channel.uploads),1)
        data = json.loads(channel.uploads[0])["items"][0]["data_base64"]
        self.assertEqual(base64.b64decode(data)[44:],pcm)
        self.assertIsNone(bridge.session.picture_cache)
        self.assertFalse(any(t[0]==backend.RESPONSE for t in cb.messages.queue))

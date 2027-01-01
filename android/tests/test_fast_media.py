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
        await asyncio.wait_for(c._finish(turn), 9 if normal in ("missing","promise") else 2)
        return turn

    async def test_tv_voice_queues_live_player_not_still(self):
        from xz_companion import TV_NAMES
        self.device.xiaoPlayTv = Mock(return_value=True)
        self.device.xiaoTvFrame = Mock()
        for command, name in (("播放凤凰卫视", "凤凰卫视中文台"), ("打开凤凰台直播投送到板子", "凤凰卫视中文台"),
                              ("播放凤凰卫视资讯台", "凤凰卫视资讯台"), ("播放凤凰香港台", "凤凰卫视香港台"),
                              ("播放CNA新闻", "新加坡 CNA 新闻"), ("播放NHK", "NHK WORLD-JAPAN"),
                              ("打开央视综合频道", "CCTV-1 综合")):
            self.device.xiaoPlayTv.reset_mock()
            await self.ask(command)
            self.device.xiaoPlayTv.assert_called_once_with(TV_NAMES.index(name))
        self.device.xiaoTvFrame.assert_not_called()

    def test_direct_international_channels(self):
        from xz_companion import _tv_request, TV_NAMES
        self.assertEqual((len(TV_NAMES), TV_NAMES[53], TV_NAMES[57], TV_NAMES[58]),
                         (62, "凤凰卫视中文台", "凤凰卫视资讯台", "凤凰卫视香港台"))
        self.assertEqual(TV_NAMES[59:], ("HBO", "HBO 2", "卫视中文台"))
        for command, label in (("打开凤凰香港台","凤凰卫视香港台"),("看CNA新闻","新加坡 CNA 新闻"),
                               ("播放CNA纪录","CNA 纪录频道"),("打开NHK","NHK WORLD-JAPAN"),
                               ("播放HBO","HBO"),("看HBO 2","HBO 2"),
                               ("打开卫视中文台","卫视中文台"),
                               ("播放凤凰卫视中文台","凤凰卫视中文台")):
            channel = _tv_request(command)
            self.assertGreaterEqual(channel, 0)
            self.assertEqual(TV_NAMES[channel], label)
        self.assertEqual(_tv_request("介绍一下NHK"), -1)

    async def test_extra_station_names_and_wraparound(self):
        names = ("文艺之声", "中国乡村之声", "湾区之声", "香港之声", "民族之声", "中国交通广播", "中华之声", "神州之声")
        for index, name in enumerate(names, 4):
            turn = await self.ask("播放" + name)
            self.assertEqual(self.client.speech_audio(turn["note_id"]), "radio:" + str(index))
            self.assertEqual(self.client._radio_index("换台", index - 1), index)
        self.assertEqual(self.client._radio_index("换台", 11), 0)

    async def test_station_voice_and_no_music_hijack(self):
        for phrase,index in (("小智，打开收音机。",0),("播放经济之声",1),("听中国之声",0),("播放广播中国之声。",0),("打开收音机，经济之声",1),("播放经济之声广播",1)):
            turn=await self.ask(phrase)
            self.assertEqual(self.client.speech_audio(turn["note_id"]), "radio:"+str(index))
            self.assertEqual(len(turn["history"]["rows"]),2)
        for phrase in ("不要打开收音机","介绍广播的历史","打开电台然后找图片","播放歌曲"):
            self.assertIsNone(self.client._radio_index(phrase))

    async def test_station_and_study_avoid_upload(self):
        for value in ("radio:0","radio:1","study:数学 · 平方差公式"):
            self.device.takeXiaoTrack=lambda:value
            self.client.converse=AsyncMock(side_effect=AssertionError("unexpected upload"))
            self.client.begin(len(self.client.histories)+1)
            turn=self.client.current_turn
            turn.update(ended=True,payload=bytearray(640))
            await self.client._finish(turn)
            self.client.converse.assert_not_called()
            self.assertEqual(len(turn["history"]["rows"]),2)
            self.assertFalse(turn["payload"])
            if value.startswith("radio"):
                self.assertEqual(self.client.speech_audio(turn["note_id"]),value)
            else:
                self.assertEqual(turn["history"]["rows"][-1]["display_text"],value[6:])

    async def test_board_volume_command(self):
        self.device.xiaoVolume=Mock(return_value=True)
        for phrase, value in (("把音量调到35%。",35), ("小智，把音量调到50%",50), ("设置音量到60",60),
                              ("设置音量50",50), ("把音量设置到70",70), ("请帮我将板子音量设为25",25),
                              ("把语音音量调到80吧",80), ("声音调到100",100)):
            self.device.xiaoVolume.reset_mock()
            await self.ask(phrase)
            self.device.xiaoVolume.assert_called_once_with(value)
        self.device.xiaoVolume.reset_mock()
        turn=await self.ask("设置音量")
        self.assertEqual(turn["history"]["rows"][-1]["display_text"],"请说音量调到多少，例如：把音量调到 50。")
        self.device.xiaoVolume.assert_not_called()
        for q in ("不要把音量调到80","音量调到110","音量降到-20","把音乐音量调到50","音量调到五十"):
            self.device.xiaoVolume.reset_mock()
            await self.ask(q,True)
            self.device.xiaoVolume.assert_not_called()

    async def test_repeat_song_does_not_capture_compound(self):
        self.assertEqual(self.client._music_query("再放一次音乐试试。"),"")
        self.assertIsNone(self.client._music_query("再放一次音乐，然后发图片。"))

    async def test_actual_request_plays_first_selected_track(self):
        self.device.xiaoLocalTrack = Mock(return_value="a"*36)
        turn = await self.ask("简单发一个音乐吧。")
        self.device.xiaoLocalTrack.assert_called_once_with("")
        self.assertEqual(self.client.speech_audio(turn["note_id"]), "local-track:"+"a"*36)

    async def test_transcript_before_reply_and_no_false_playback(self):
        self.device.xiaoLocalTrack = Mock(return_value="")
        job = asyncio.create_task(self.ask("简单发一个音乐吧。", "promise"))
        def row(cursor):
            return json.loads(self.client.history_page("/chat/history?after_seq="+str(cursor)))["result"]["chat_events"][0]
        # Wait for STT, but require it to arrive before playback finishes.
        async def first_row():
            while not job.done():
                try:
                    return row(1)
                except IndexError:
                    await asyncio.sleep(.01)
            self.fail("Reply completed before the transcript was visible")
        sent = await asyncio.wait_for(first_row(), 2)
        self.assertFalse(job.done())
        self.assertEqual(sent["event_name"], "message.user")
        self.assertEqual(sent["display_text"], "简单发一个音乐吧。")
        turn = await job
        self.assertEqual(len(turn["history"]["rows"]), 2)
        self.assertIn("没有收到可播放的音频",row(sent["seq"])["display_text"])
        self.assertIsNone(self.client.speech_audio(turn["note_id"]))

    async def test_voice_failure_after_stt_is_visible(self):
        self.client.begin(19)
        turn = self.client.current_turn
        self.client._heard(turn,"已识别的话")
        self.client._store_reply(turn,"连接断开")
        self.assertEqual([r["display_text"] for r in turn["history"]["rows"]],["已识别的话","连接断开"])

    async def test_non_music_is_not_hijacked(self):
        for words in ("播放新闻", "播放故事", "不要播放音乐", "播放语音", "能不能播放音乐", "给我发一个图片"):
            self.assertIsNone(self.client._music_query(words))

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

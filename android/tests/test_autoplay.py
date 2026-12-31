"""Protocol tests for local, silent Passport casts. No account or BLE required."""
import asyncio
import json
import unittest
from unittest.mock import Mock

from passport_bridge import OPEN, RESPONSE
from xiao_bridge import Bridge


class Autoplay(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        b = self.b = Bridge.__new__(Bridge)
        b.xiao_mode = False
        b.responses = asyncio.Queue()
        b.callbacks = cb = Mock()
        b.xiao = Mock()
        b.xiao.busy.return_value = False
        b.xiao.enabled.return_value = True
        cb.boardToken.return_value = 9
        cb.boardFrames.return_value = [bytes([i])*3050 for i in range(12)]
        cb.boardReef.return_value = False
        cb.boardEnd.side_effect = lambda *_: setattr(cb.boardToken, 'return_value', 0)

    async def get(self, path, status=200):
        req = json.dumps(dict(verb="GET", path=path)).encode()
        await self.b._command(OPEN, 21, req)
        kind, ident, data = self.b.responses.get_nowait()
        self.assertEqual((kind, ident, data[:3]), (RESPONSE, 21, status.to_bytes(2, "little")+b"\x01"))
        return data[3:]

    async def rows(self, after):
        body = await self.get("/chat/history?mirror=1&caption=1&after_seq="+str(after))
        return json.loads(body)["result"]["chat_events"]

    async def frame(self, seq, index, expected):
        path = "/passport/image?id=%d&f=%d&n=1536" % (seq, index)
        data = await self.get(path) + await self.get(path+"&off=1536")
        self.assertEqual(data, bytes([expected])*3050)

    async def test_silent_and_scoped(self):
        self.b.xiao_mode = True
        self.b.xiao.history_page.return_value = b"old"
        self.assertEqual(await self.get("/chat/history?mirror=1"), b"old")
        self.assertEqual(await self.rows(0), [])
        row, = await self.rows(0)
        seq = row["seq"]
        self.assertNotIn("message_id", row)
        self.assertEqual((seq >> 40, (seq >> 32) & 255), (0x15a, 12))
        self.assertEqual(await self.rows(0), [row])
        self.assertEqual(await self.rows(seq), [])
        await self.get("/passport/image?id=%d&f=12" % seq, 404)
        await self.get("/passport/image?id=%d&off=-1" % seq, 404)
        for f in range(12):
            await self.frame(seq, f, f)
        self.assertEqual(await self.rows(seq), [])
        self.b.callbacks.boardEnd.assert_called_once()
        self.b.xiao.begin.assert_not_called()

    async def test_legacy_single_image_polling(self):
        seq = 0
        for index in range(12):
            row, = await self.rows(seq)
            self.assertGreater(row["seq"], seq)
            seq = row["seq"]
            await self.frame(seq, 0, index)
            self.b._cast.activity -= 3
        self.assertEqual(await self.rows(seq), [])
        self.assertTrue(self.b.callbacks.boardProgress.call_args.args[-1])

    async def test_reef_three_loops(self):
        self.b.callbacks.boardReef.return_value = True
        seq = 0
        for _ in range(3):
            row, = await self.rows(seq)
            self.assertGreater(row["seq"], seq)
            seq = row["seq"]
            for f in range(12):
                await self.frame(seq, f, f)
        self.assertEqual(await self.rows(seq), [])
        self.b.callbacks.boardEnd.assert_called_once()

    async def test_cancel_and_muse_switch(self):
        row, = await self.rows(1)
        self.b.callbacks.boardToken.return_value = 0
        await self.get("/passport/image?id=%d" % row["seq"], 404)
        self.b.xiao.enabled.return_value = False
        self.b.session = Mock()
        from unittest.mock import AsyncMock
        self.b.session.command = AsyncMock()
        await self.b._command(OPEN, 9, b'{"verb":"GET","path":"/chat/history?mirror=1&after_seq=1"}')
        self.b.session.command.assert_awaited_once()

    async def test_live_pin_and_rollover(self):
        cb = self.b.callbacks
        cb.boardLive.return_value = True
        cb.boardMotion.side_effect = [b'a'*4090, b'b'*3000]
        body = await self.get('/chat/history?mirror=1&motion=1&after_seq=0')
        seq = json.loads(body)['result']['chat_events'][0]['seq']
        self.assertEqual(seq >> 40, 0x15b)
        self.assertEqual((seq >> 32) & 255, 255)
        path = '/passport/image?id=%d&n=1536' % seq
        self.assertEqual(await self.get(path), b'a'*1536)
        self.assertEqual(await self.get(path+'&off=1536'), b'a'*1536)
        self.assertEqual(await self.get(path+'&off=3072'), b'a'*1018)
        self.assertEqual(await self.get(path+'&f=1'), b'b'*1536)
        self.assertEqual(await self.get(path+'&f=1&off=1536'), b'b'*1464)
        self.assertEqual(cb.boardMotion.call_count, 2)
        self.assertEqual(await self.rows(seq), [])
        self.assertEqual(cb.boardEnd.call_count, 0)
        cb.boardToken.return_value = 0
        await self.get(path+'&f=2', 404)

    async def test_motion_end_and_bounds(self):
        cb = self.b.callbacks
        cb.boardLive.return_value = False
        cb.boardMotion.side_effect = [b'x'*6144, None]
        body = await self.get('/chat/history?mirror=1&motion=1&after_seq=0')
        seq = json.loads(body)['result']['chat_events'][0]['seq']
        path = '/passport/image?id=%d&n=1536' % seq
        await self.get(path+'&f=9', 404)
        for off in (0, 1536, 3072, 4608):
            self.assertEqual(await self.get(path+'&off=%d' % off), b'x'*1536)
        await self.get(path+'&f=1', 410)
        cb.boardEnd.assert_called_once()

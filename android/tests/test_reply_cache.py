import json
import unittest
from reply_cache import ReplyCache


def event(name, **payload):
    return json.dumps({"type": "event", "event": name, "payload": payload}, ensure_ascii=False).encode() + b'\n'


class ReplyCacheTest(unittest.TestCase):
    def test_chunked_unicode_delta_and_completion(self):
        c = ReplyCache(); c.begin(); c.note('note')
        data = event('delta.message_start', message_id='reply', reply_to_message_id='note')
        data += event('delta.text_append', message_id='reply', text='你好，')
        data += event('delta.text_append', message_id='reply', text='Passport')
        data += event('delta.message_done', message_id='reply')
        for offset in range(0, len(data), 7):
            c.feed(data[offset:offset+7])
        row = json.loads(c.page('/chat/history?after_seq=1'))['result']['chat_events'][0]
        self.assertEqual(row['display_text'], '你好，Passport')
        self.assertTrue(row['display_text_ready'])
        self.assertEqual(row['reply_to_message_id'], 'note')

    def test_mark_is_before_ack_race(self):
        c = ReplyCache(); c.begin(); c.note('note')
        self.assertEqual(json.loads(c.page('/chat/history?limit=1'))['result']['chat_events'], [])
        self.assertEqual(json.loads(c.page('/chat/history?after_seq=0'))['result']['chat_events'][0]['message_id'], 'note')

    def test_other_chat_reply_not_displayed(self):
        c = ReplyCache(); c.begin(); c.note('note')
        c.feed(event('message.assistant', message_id='other', reply_to_message_id='another-note', display_text='private other reply'))
        self.assertEqual(json.loads(c.page('/chat/history?after_seq=1'))['result']['chat_events'], [])

    def test_memory_limits(self):
        c = ReplyCache()
        for n in range(100):
            c.feed(event('message.user', message_id=str(n), display_text='x'*9000))
        self.assertEqual(len(c.rows), 32)
        self.assertLessEqual(max(len(r['display_text']) for r in c.rows.values()), 8000)
        with self.assertRaises(ValueError):
            c.feed(b'x'*(8*1024*1024+1))


class MirrorTest(unittest.TestCase):
    """v5: the device idle watcher mirrors the phone's conversation."""

    def test_legacy_filter_kept_without_mirror_flag(self):
        c=ReplyCache();c.begin();c.note('note')
        c.feed(event('message.user',message_id='phone-user',display_text='手机发的'))
        c.feed(event('message.assistant',message_id='phone-reply',reply_to_message_id='phone-user',display_text='手机回复'))
        self.assertEqual(json.loads(c.page('/chat/history?after_seq=1&caption=1'))['result']['chat_events'],[])

    def test_mirror_serves_phone_reply_and_anchors(self):
        c=ReplyCache();c.begin();c.note('note')
        c.feed(event('message.user',message_id='phone-user',display_text='手机发的'))
        c.feed(event('message.assistant',message_id='phone-reply',reply_to_message_id='phone-user',display_text='小猫来了 ![cat](https://x/cat.jpg)'))
        rows=json.loads(c.page('/chat/history?after_seq=1&caption=1&mirror=1'))['result']['chat_events']
        self.assertEqual(len(rows),1)
        self.assertEqual(rows[0]['message_id'],'phone-reply')
        # Always self-anchored so TTS works even if the phone's user row never reached the cache.
        self.assertEqual(rows[0]['reply_to_message_id'],'phone-reply')
        self.assertTrue(rows[0]['display_text_ready'])
        self.assertIn('cat.jpg',rows[0]['display_text'])
        # The device asks speech with note = reply_to (its own message id) and the reader with the same anchor.
        self.assertIn('小猫来了',c.speech_text('phone-reply','phone-reply'))
        page=json.loads(c.reader_page('/passport/reader?note=phone-reply&page=0&cols=12&lines=6'))
        self.assertTrue(page['ok'])
        self.assertIn('小猫来了',page['text'])
        # offset lookup from speech follow uses message + offset
        off=json.loads(c.reader_page('/passport/reader?note=phone-reply&page=0&cols=12&lines=6&message=phone-reply&offset=0'))
        self.assertTrue(off['ok'])
        self.assertIn('小猫来了',off['text'])
        # An unknown parent row must not break the anchor.
        d=ReplyCache();d.feed(event('message.assistant',message_id='r9',reply_to_message_id='lost-user',display_text='仍然可读'))
        row=json.loads(d.page('/chat/history?after_seq=0&mirror=1'))['result']['chat_events'][0]
        self.assertEqual(row['reply_to_message_id'],'r9')
        self.assertEqual(d.speech_text('r9','r9'),'仍然可读')

    def test_mirror_waits_for_streamed_text_then_serves(self):
        c=ReplyCache();c.begin();c.note('note')
        c.feed(event('delta.text_append',message_id='r',text='小猫',parent_message_id='u'))
        rows=json.loads(c.page('/chat/history?after_seq=1&mirror=1'))['result']['chat_events']
        self.assertEqual(rows[0]['message_id'],'r')
        self.assertFalse(rows[0]['display_text_ready'])
        c.feed(event('delta.message_done',message_id='r',parent_message_id='u',display_text='小猫来了'))
        rows=json.loads(c.page('/chat/history?after_seq=1&mirror=1'))['result']['chat_events']
        self.assertTrue(rows[0]['display_text_ready'])
        self.assertEqual(rows[0]['display_text'],'小猫来了')

    def test_mirror_orphan_reply_works_with_and_without_device_note(self):
        # With a device note the legacy own-reply rewrite anchors it to that note.
        c=ReplyCache();c.begin();c.note('note')
        c.feed(event('message.assistant',message_id='orphan',reply_to_message_id='orphan',display_text='孤儿的回复'))
        row=json.loads(c.page('/chat/history?after_seq=1&mirror=1'))['result']['chat_events'][0]
        self.assertEqual(row['reply_to_message_id'],'note')
        self.assertEqual(c.speech_text('note','orphan'),'孤儿的回复')
        self.assertTrue(json.loads(c.reader_page('/passport/reader?note=note&page=0'))['ok'])
        # On a fresh bridge (no device turn yet) it anchors to its own message id.
        f=ReplyCache()
        f.feed(event('message.assistant',message_id='orphan2',reply_to_message_id='orphan2',display_text='孤儿二号'))
        row=json.loads(f.page('/chat/history?after_seq=0&mirror=1'))['result']['chat_events'][0]
        self.assertEqual(row['reply_to_message_id'],'orphan2')
        self.assertEqual(f.speech_text('orphan2','orphan2'),'孤儿二号')
        self.assertTrue(json.loads(f.reader_page('/passport/reader?note=orphan2&page=0'))['ok'])


if __name__ == '__main__':
    unittest.main()

class ReplyAssociationTest(unittest.TestCase):
    def test_ack_second_id_and_assistant_chain(self):
        c=ReplyCache();c.begin();c.note('uploaded-note','thread-parent')
        c.feed(event('message.assistant',message_id='first',reply_to_message_id='thread-parent',display_text='第一条回复'))
        c.feed(event('message.assistant',message_id='second',parent_message_id='first',display_text='继续回复'))
        first=json.loads(c.page('/chat/history?after_seq=1'))['result']['chat_events'][0]
        self.assertEqual(first['display_text'],'第一条回复')
        self.assertEqual(first['reply_to_message_id'],'uploaded-note')
        second=json.loads(c.page('/chat/history?after_seq=2'))['result']['chat_events'][0]
        self.assertEqual(second['display_text'],'继续回复')
        self.assertEqual(second['reply_to_message_id'],'uploaded-note')

    def test_completion_cannot_be_reversed_by_pending_snapshot(self):
        c=ReplyCache();c.begin();c.note('note')
        c.feed(event('delta.text_append',message_id='r',text='中文回复',reply_to_message_id='note'))
        c.feed(event('delta.message_done',message_id='r'))
        c.feed(event('message.assistant',message_id='r',display_text_ready=False))
        row=json.loads(c.page('/chat/history?after_seq=1'))['result']['chat_events'][0]
        self.assertTrue(row['display_text_ready'])
        self.assertEqual(row['display_text'],'中文回复')

    def test_chinese_text_limit_is_bytes_and_valid_utf8(self):
        c=ReplyCache();c.feed(event('message.assistant',message_id='r',display_text='中文😀'*4000))
        text=c.rows['r']['display_text']
        self.assertLessEqual(len(text.encode()),8000)
        self.assertTrue(('中文😀'*4000).startswith(text))

class RealMuseAssociationTest(unittest.TestCase):
    def test_self_referential_assistant_ids_from_real_muse_delta(self):
        c=ReplyCache();c.begin();c.note('uploaded-note')
        # Regression for the actual Muse stream observed on Pixel: the
        # assistant points at itself, not at the upload ACK's message ID.
        c.feed(event('message.user',message_id='uploaded-note',display_text='你好，请回复一句中文'))
        c.feed(event('delta.message_start',message_id='assistant-msg-real',reply_to_message_id='assistant-msg-real'))
        c.feed(event('delta.text_append',message_id='assistant-msg-real',text='你好，已经收到你的消息。'))
        c.feed(event('delta.message_done',message_id='assistant-msg-real',reply_to_message_id='assistant-msg-real'))
        row=json.loads(c.page('/chat/history?after_seq=1'))['result']['chat_events'][0]
        self.assertEqual(row['event_name'],'message.assistant')
        self.assertEqual(row['reply_to_message_id'],'uploaded-note')
        self.assertEqual(row['display_text'],'你好，已经收到你的消息。')
        self.assertTrue(row['display_text_ready'])

    def test_self_id_at_completion_preserves_explicit_parent(self):
        c=ReplyCache();c.begin();c.note('note')
        c.feed(event('delta.message_start',message_id='r',reply_to_message_id='note'))
        c.feed(event('delta.text_append',message_id='r',text='中文回复'))
        c.feed(event('delta.message_done',message_id='r',reply_to_message_id='r'))
        self.assertEqual(c.rows['r']['reply_to_message_id'],'note')
        self.assertTrue(json.loads(c.page('/chat/history?after_seq=1'))['result']['chat_events'])

    def test_self_id_does_not_erase_explicit_other_turn_parent(self):
        c=ReplyCache();c.begin();c.note('note')
        c.feed(event('delta.message_start',message_id='other',reply_to_message_id='someone-else'))
        c.feed(event('delta.message_done',message_id='other',reply_to_message_id='other',display_text='其他对话'))
        self.assertEqual(c.rows['other']['reply_to_message_id'],'someone-else')
        self.assertFalse(json.loads(c.page('/chat/history?after_seq=1'))['result']['chat_events'])

class AgentBusyTest(unittest.TestCase):
    def test_explicit_idless_status_and_new_turn_reset(self):
        cache=ReplyCache();cache.begin();cache.note('note')
        def busy(): return json.loads(cache.page('/chat/history'))['result']['agent_busy']
        self.assertFalse(busy())
        cache.feed(event('agent.status',activity_code='working'));self.assertTrue(busy())
        cache.feed(event('agent.status'));self.assertTrue(busy())
        cache.feed(event('agent.status',activity_code='idle'));self.assertFalse(busy())
        cache.feed(event('task.status',status='running'));self.assertTrue(busy())
        cache.feed(event('task.status',status='failed'));self.assertFalse(busy())
        cache.feed(event('task.status',status='running'));cache.begin();self.assertFalse(busy())


class CaptionPictureTest(unittest.TestCase):
    """The firmware finds reply pictures only inside the caption text."""

    def test_long_reply_keeps_picture_link_inside_caption(self):
        c=ReplyCache();c.begin();c.note('note')
        text='长回复文本'*450+'\n![猫](https://cdn.example/cat.jpg)'
        c.feed(event('message.assistant',message_id='long',reply_to_message_id='note',display_text=text))
        row=json.loads(c.page('/chat/history?after_seq=1&caption=1'))['result']['chat_events'][0]
        self.assertIn('https://cdn.example/cat.jpg',row['display_text'])
        self.assertLessEqual(len(row['display_text'].encode('utf-8')),1000)
        self.assertTrue(row['display_text'].startswith('长回复文本'))

    def test_short_reply_untouched(self):
        c=ReplyCache();c.begin();c.note('note')
        text='看这张 ![猫](https://x/cat.jpg)'
        c.feed(event('message.assistant',message_id='s',reply_to_message_id='note',display_text=text))
        row=json.loads(c.page('/chat/history?after_seq=1&caption=1'))['result']['chat_events'][0]
        self.assertEqual(row['display_text'],text)

    def test_link_already_in_preview_not_duplicated(self):
        c=ReplyCache();c.begin();c.note('note')
        text='![猫](https://x/cat.jpg) '+'尾巴'*500
        c.feed(event('message.assistant',message_id='t',reply_to_message_id='note',display_text=text))
        row=json.loads(c.page('/chat/history?after_seq=1&caption=1'))['result']['chat_events'][0]
        self.assertEqual(row['display_text'].count('cat.jpg'),1)

    def test_img_tag_and_bare_link_also_preserved(self):
        from reply_cache import caption_text
        long='正文'*600
        self.assertIn('![img](https://x/a.webp)',caption_text(long+'<img src="https://x/a.webp">'))
        self.assertIn('https://x/b.png',caption_text(long+' https://x/b.png'))
        self.assertNotIn('https://x/noimage',caption_text(long+' https://x/noimage'))

    def test_img_tag_uses_src_not_data_src(self):
        from reply_cache import _image_link
        for tag in ('<img src="https://x/a.png" data-src="https://x/b.png">',
                    '<img data-src="https://x/b.png" alt="x" src="https://x/a.png">'):
            self.assertEqual(_image_link(tag),'https://x/a.png')

    def test_row_flags_picture_and_resolves_long_url_by_seq(self):
        c=ReplyCache();c.begin();c.note('note')
        url='https://cdn.example/p.webp?sig='+'a'*1500
        c.feed(event('message.assistant',message_id='l',reply_to_message_id='note',display_text='看图 ![x]('+url+')'))
        c.feed(event('message.assistant',message_id='p',reply_to_message_id='note',display_text='没有图'))
        row=json.loads(c.page('/chat/history?after_seq=1&caption=1'))['result']['chat_events'][0]
        self.assertIs(row['image'],True)
        self.assertEqual(c.image_url(row['seq']),url)
        self.assertTrue(row['display_text'].startswith('看图'))
        row=json.loads(c.page('/chat/history?after_seq=%d&caption=1' % row['seq']))['result']['chat_events'][0]
        self.assertIs(row['image'],False)
        self.assertIsNone(c.image_url(row['seq']))
        self.assertIsNone(c.image_url(99))

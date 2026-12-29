import base64
from collections import OrderedDict
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from reply_media import AUDIO, IMAGE, find_media
import message_shape
from reply_cache import APPROVAL, APPROVAL_FOUND, APPROVAL_SERVED, AUDIO_FAILED, AUDIO_FOUND, AUDIO_ONLY, AUDIO_SERVED, ReplyCache
from test_empty_speech import JAVAC, ROOT

LINK = "https://cdn.example/v1/abc?sig=1"
FILE = b'ID3' + bytes(range(256))
B64 = base64.b64encode(FILE).decode()


def event(name, **payload):
    return json.dumps({"type": "event", "event": name, "payload": payload}).encode() + b'\n'


class FindAudioTest(unittest.TestCase):
    def test_usual_attachment_shapes(self):
        for payload in (
                {"attachments": [{"type": "audio", "url": LINK}]},
                {"attachments": [{"mime_type": "audio/mpeg", "download_url": LINK}]},
                {"items": [{"type": "file", "filename": "song.MP3", "url": LINK}]},
                {"items": [{"mime_type": "application/octet-stream", "filename": "a.m4a", "url": LINK}]},
                {"audio_url": LINK}, {"audioUrl": LINK}, {"voice": {"url": LINK}},
                {"content": [{"type": "input_audio", "audio": {"url": LINK}}]},
                {"attachments": [{"mime_type": "audio/ogg", "thumbnail": "https://x/a.png", "url": LINK}]}):
            self.assertEqual(find_media(AUDIO, payload), LINK, payload)
        for payload in (
                {"items": [{"mime_type": "audio/wav", "data_base64": B64}]},
                {"content": [{"type": "audio", "audio": {"format": "mp3", "data": B64}}]},
                {"attachments": [{"type": "audio", "content": "data:audio/mpeg;base64," + B64}]},
                {"audio": "data:audio/mpeg;base64," + B64}):
            self.assertEqual(find_media(AUDIO, payload), FILE, payload)

    def test_links_in_text(self):
        for text in ("听 [这首](https://x/a.mp3?t=1)。", '<audio src="https://x/a.mp3?t=1">', "https://x/a.mp3?t=1",
                     "听故事：https://x/a.mp3?t=1。", "（https://x/a.mp3?t=1），好听", "**https://x/a.mp3?t=1**", "Try https://x/a.mp3?t=1."):
            self.assertEqual(find_media(AUDIO, {"display_text": text}), "https://x/a.mp3?t=1")

    def test_chinese_punctuation_in_file_names(self):
        link = "https://x/歌（一）.mp3"
        self.assertEqual(find_media(AUDIO, {"attachments": [{"type": "audio", "url": link + "?t=1"}]}), link + "?t=1")
        for text in (link, "听 " + link + "。好听", "[歌](%s)" % link):
            self.assertEqual(find_media(AUDIO, {"display_text": text}), link)
        self.assertEqual(find_media(AUDIO, {"display_text": "https://x/about。https://x/b.mp3"}), "https://x/b.mp3")

    def test_muse_file_without_host(self):
        for payload in ({"attachments": [{"type": "audio", "url": "/files/1/2/x/a.mp3"}]}, {"display_text": "[听](/files/1/2/x/a.mp3)"}):
            self.assertEqual(find_media(AUDIO, payload), "https://muse.ai/files/1/2/x/a.mp3")
        for link in ("https://x/files/a.mp3", "https://x/get?path=/files/a.mp3", "https://x/a.mp3?p=/files/b"):
            self.assertEqual(find_media(AUDIO, {"audio_url": link}), link)

    def test_real_muse_links_are_kept_as_they_are(self):
        for link in ("https://muse.ai/files/1527423227118367/4815215225420387/u7e7u69kzzktyztrbp8vjo3g/story-zh-20251225.mp3",
                     "https://muse.ai/files/1527423227118367/1745729646989477/mh8g8obb5542hh6vnr2tnmrm/voice-test-20261228-0936.mp3"):
            for text in ("%s", "语音来了。%s", "语音来了：%s。", "[语音](%s)", "![语音](%s)", "`%s`", "<%s>", "**%s**", "听\n%s\n好听"):
                self.assertEqual(find_media(AUDIO, {"display_text": text % link}), link, text)
            for payload in ({"audio_url": link}, {"attachments": [{"type": "audio", "url": link}]},
                            {"attachments": [{"mime_type": "audio/mpeg", "content": link}]}, {"files": [{"url": link}]}):
                self.assertEqual(find_media(AUDIO, payload), link, payload)
        for host in "abcdefghijklmnopqrstuvwxyz0123456789":     # no letter before the path may look like a separator
            link = "https://x.%s/files/a.mp3" % host
            self.assertEqual(find_media(AUDIO, {"display_text": link}), link)

    def test_other_content_is_not_audio(self):
        for payload in (
                {"display_text": "看 https://x/a.jpg 和 https://x/about 的 audio"},
                {"attachments": [{"mime_type": "image/png", "url": LINK, "data_base64": B64}]},
                {"audio": {"cover_url": LINK, "image": {"mime_type": "image/png", "url": LINK}}},
                {"reply_to_message": {"audio_url": LINK}}, {"message_id": "audio", "status": "voice"},
                {"audio": None}, {"audio": {"data": "bad base64"}}, {"attachments": [{"type": "video", "url": LINK}]}):
            self.assertIsNone(find_media(AUDIO, payload), payload)


class FindImageTest(unittest.TestCase):
    def test_attached_pictures(self):
        for payload, expected in (
                ({"attachments": [{"type": "image", "url": LINK}]}, LINK),
                ({"content": [{"type": "image_url", "image_url": {"url": LINK}}]}, LINK),
                ({"items": [{"mime_type": "image/png", "thumbnail_url": "https://x/t.png", "url": LINK}]}, LINK),
                ({"items": [{"mime_type": "image/webp", "data_base64": B64}]}, FILE),
                ({"attachments": [{"type": "audio", "url": LINK}], "avatar_url": "https://x/a.png"}, None),
                ({"display_text": "没有图"}, None)):
            self.assertEqual(find_media(IMAGE, payload), expected, payload)


class CacheTest(unittest.TestCase):
    def cache(self, *events):
        cache = ReplyCache()
        cache.begin()
        cache.note('note')
        for item in events:
            cache.feed(item)
        return cache

    def test_audio_only_reply_reaches_the_device(self):
        for name in ('message.assistant', 'message.attachment'):
            cache = self.cache(event(name, message_id='a', attachments=[{"type": "audio", "url": LINK}]))
            row = json.loads(cache.page('/chat/history?after_seq=1&caption=1&mirror=1'))['result']['chat_events'][0]
            self.assertEqual(row['display_text'], AUDIO_ONLY)
            self.assertNotIn('audio', row)
            self.assertEqual(cache.speech_text('note', 'a'), AUDIO_FAILED)
            self.assertEqual(cache.speech_audio('note', 'a'), LINK)

    def test_attached_picture_is_offered_to_the_device(self):
        cache = self.cache(event('message.assistant', message_id='a', display_text='看图', attachments=[{"type": "image", "url": LINK}]),
                           event('message.assistant', message_id='b', attachments=[{"mime_type": "image/png", "data_base64": B64}]))
        after, rows = 1, []
        for _ in 'ab':
            rows.append(json.loads(cache.page('/chat/history?after_seq=%d&caption=1&mirror=1' % after))['result']['chat_events'][0])
            after = rows[-1]['seq']
        self.assertEqual([(row['display_text'], row['image']) for row in rows], [('看图', True), ('[图片]', True)])
        self.assertEqual([cache.image_url(row['seq']) for row in rows], [LINK, FILE])
        self.assertEqual(cache.speech_text('note', 'b'), '。')

    def test_audio_after_streamed_text_and_plain_text(self):
        cache = self.cache(event('delta.message_start', message_id='a'), event('delta.text_append', message_id='a', text='你好'),
                           event('delta.message_done', message_id='a', audio={"data": B64}),
                           event('message.assistant', message_id='b', display_text='只有文字'))
        self.assertEqual((cache.speech_text('note', 'a'), cache.speech_audio('note', 'a')), ('你好', FILE))
        self.assertIsNone(cache.speech_audio('note', 'b'))

    def test_voice_bubble_after_the_text_was_read(self):
        bubble = event('message.assistant', message_id='a', display_text='语音来了。', attachments=[{"type": "audio", "url": LINK}])
        cache = self.cache(event('delta.message_start', message_id='a'), event('delta.text_append', message_id='a', text='语音来了。'),
                           event('delta.message_done', message_id='a'))
        def page(after):
            return json.loads(cache.page('/chat/history?after_seq=%d&caption=1&mirror=1' % after))['result']['chat_events']
        first = page(1)[0]
        self.assertEqual((first['display_text'], cache.speech_audio('note', 'a')), ('语音来了。', None))
        cache.feed(bubble)
        cache.feed(bubble)      # delivered twice, played once
        second = page(first['seq'])[0]
        self.assertEqual((second['display_text'], second['reply_to_message_id']), (AUDIO_ONLY, 'note'))
        self.assertEqual((cache.speech_text('note', second['message_id']), cache.speech_audio('note', second['message_id'])), (AUDIO_FAILED, LINK))
        self.assertEqual(page(second['seq']), [])
        for url in (LINK.replace("sig=1", "sig=2"), "https://cdn.example/v1/other"):
            cache.feed(event('message.assistant', message_id='a', display_text='语音来了。', audio_url=url))
        third = page(second['seq'])[0]      # a second bubble; the re-signed link is not one
        self.assertEqual(cache.speech_audio('note', third['message_id']), "https://cdn.example/v1/other")
        self.assertEqual(page(third['seq']), [])

    def test_audio_card_as_muse_sends_it(self):
        # Shape taken from a diagnostic report; the card arrives before the text is done.
        def card(name, url=LINK, kind='audio', mime='audio/mpeg', **more):
            return event('delta.presentation', id=name, message_id='note', kind=kind, display_text='语音', reply_to_text='好的',
                         fallback_text='[audio] voice.mp3', state={"data": {}, "version": 1}, chat_event_seq=5,
                         data={kind: {"byte_len": 9, "label": "语音", "mime": mime, "missing": False,
                                      "path": "/home/agent/voice.mp3", "variants": {"original": url}}}, **more)
        cache = self.cache(event('delta.message_start', message_id='a', reply_to_message_id=''), card('p1'),
                           event('delta.text_append', message_id='a', text='语音来了。', presentations=[]))
        def page(after):
            return json.loads(cache.page('/chat/history?after_seq=%d&caption=1&mirror=1' % after))['result']['chat_events']
        self.assertFalse(page(1)[0]['display_text_ready'])
        cache.feed(event('delta.message_done', message_id='a', presentations=[]))
        text = page(1)[0]
        self.assertEqual((text['display_text'], cache.speech_audio('note', 'a')), ('语音来了。', None))
        sound = page(text['seq'])[0]
        self.assertEqual((sound['display_text'], sound['display_text_ready'], sound['reply_to_message_id']), (AUDIO_ONLY, True, 'note'))
        self.assertEqual((cache.speech_text('note', 'p1'), cache.speech_audio('note', 'p1')), (AUDIO_FAILED, LINK))
        cache.feed(card('p1', LINK.replace("sig=1", "sig=2")))      # an update is not a second sound
        self.assertEqual(page(sound['seq']), [])
        cache.feed(card('p2', 'https://cdn.example/a.png', 'image', 'image/png'))
        picture = page(sound['seq'])[0]
        self.assertEqual((picture['display_text'], picture['image']), ('[图片]', True))
        self.assertEqual(cache.rows['note']['event_name'], 'message.user')
        cache.feed(event('delta.presentation', id='p3', message_id='note', kind='poll', display_text='投票', data={"poll": {}}))
        cache.feed(card('p4', role='user'))
        self.assertEqual(page(picture['seq']), [])

    def test_open_approval_reminds_once(self):
        def approval(name, **more):
            return {"approval_id": name * 82, "display": {"action_label": "Upload secret.mp4"}, "requested_at_ms": 1, **more}
        def snapshot(*pending, recent=()):
            return event('approvals.snapshot', emitted_at_ms=1, pending_approvals=list(pending), recent_approvals=list(recent))
        def page(cache, after):
            return json.loads(cache.page('/chat/history?after_seq=%d&caption=1&mirror=1' % after))['result']['chat_events']
        done = approval('d', status='approved', decision='allow_once', decided_at_ms=2)
        reminded = OrderedDict()
        cache = ReplyCache(reminded=reminded)
        message_shape.clear()
        cache.feed(snapshot(recent=[done]))
        cache.feed(event('approval.resolved', **done))
        cache.feed(event('approval.resolved', approval_id='x' * 82))
        self.assertEqual(page(cache, 0), [])
        # The reply cannot be finished before the approval is answered.
        cache.feed(event('delta.message_start', message_id='a'))
        cache.feed(event('delta.text_append', message_id='a', text='我来上传'))
        self.assertEqual(page(cache, 0)[0]['message_id'], 'a')
        cache.feed(snapshot(approval('p', status='pending'), recent=[done]))
        self.assertIn(APPROVAL_FOUND, message_shape.report())
        self.assertNotIn(APPROVAL_SERVED, message_shape.report())
        card = page(cache, 0)[0]
        self.assertEqual((card['display_text'], card['display_text_ready']), (APPROVAL, True))
        self.assertLess(len(card['message_id']), 40)
        self.assertNotIn('approval', card)
        self.assertEqual(cache.speech_text(card['message_id'], card['message_id']), APPROVAL)
        self.assertIn(APPROVAL_SERVED, message_shape.report())
        cache.feed(snapshot(approval('p', status='pending')))
        self.assertEqual(page(cache, card['seq']), [])
        cache.feed(snapshot(recent=[done]))
        cache.feed(event('delta.message_done', message_id='a', display_text='上传好了'))
        self.assertEqual(page(cache, card['seq'])[0]['display_text'], '上传好了')
        # A new connection lists the same open approval again.
        again = ReplyCache(reminded=reminded)
        again.feed(snapshot(approval('p', status='pending')))
        self.assertEqual(page(again, 0), [])
        # Single events; one answered before the device looked is dropped.
        again.feed(event('approval.requested', **approval('q')))
        again.feed(event('approval.resolved', **approval('q', status='approved')))
        self.assertEqual(page(again, 0), [])
        again.feed(event('approval.requested', approval=approval('r')))
        self.assertEqual(page(again, 0)[0]['display_text'], APPROVAL)
        message_shape.clear()

    def test_reminder_does_not_skip_a_finished_reply(self):
        cache = ReplyCache()
        cache.feed(event('message.assistant', message_id='a', display_text='好的'))
        cache.feed(event('approvals.snapshot', pending_approvals=[{"approval_id": "p", "status": "pending"}]))
        def page(after):
            return json.loads(cache.page('/chat/history?after_seq=%d&caption=1&mirror=1' % after))['result']['chat_events'][0]
        self.assertEqual(page(0)['display_text'], '好的')
        self.assertEqual(page(page(0)['seq'])['display_text'], APPROVAL)

    def test_report_shows_how_far_a_sound_got(self):
        message_shape.clear()
        cache = ReplyCache()
        cache.feed(event('delta.presentation', id='p', kind='audio', data={"audio": {"mime": "audio/mpeg", "variants": {"original": LINK}}}))
        self.assertIn(AUDIO_FOUND, message_shape.report())
        self.assertNotIn(AUDIO_SERVED, message_shape.report())
        cache.page('/chat/history?after_seq=0&caption=1&mirror=1')
        self.assertIn(AUDIO_SERVED, message_shape.report())
        self.assertNotIn(LINK, message_shape.report())
        message_shape.clear()

    def test_text_overtaken_by_a_card_is_still_read(self):
        cache = ReplyCache()        # mirroring the phone's chat, no turn of the device
        def page(after):
            return json.loads(cache.page('/chat/history?after_seq=%d&caption=1&mirror=1' % after))['result']['chat_events']
        cache.feed(event('delta.message_start', message_id='a'))
        cache.feed(event('delta.presentation', id='p', kind='audio', data={"audio": {"mime": "audio/mpeg", "variants": {"original": LINK}}}))
        sound = page(0)[0]
        self.assertEqual(sound['message_id'], 'p')
        cache.feed(event('delta.text_append', message_id='a', text='语音来了。'))
        cache.feed(event('delta.message_done', message_id='a'))
        text = page(sound['seq'])[0]
        self.assertEqual(text['display_text'], '语音来了。')
        cache.feed(event('message.assistant', message_id='a', display_text='语音来了。'))
        self.assertEqual(page(text['seq']), [])

    def test_typed_content_parts(self):
        cache = self.cache(event('message.assistant', message_id='a', content=[{"type": "text", "text": "听"}, {"type": "audio", "url": LINK}]),
                           event('message.attachment', message_id='b', content=[{"type": "audio", "url": LINK}]))
        self.assertEqual((cache.speech_text('note', 'a'), cache.speech_audio('note', 'a')), ('听', LINK))
        self.assertEqual((cache.speech_text('note', 'b'), cache.speech_audio('note', 'b')), (AUDIO_FAILED, LINK))

    def test_attachment_during_streaming(self):
        for name in ('message.attachment', 'delta.attachment'):
            cache = self.cache(event('delta.message_start', message_id='a'), event('delta.text_append', message_id='a', text='前半'),
                               event(name, message_id='a', audio_url=LINK), event('delta.text_append', message_id='a', text='后半'))
            self.assertIsNone(cache.speech_text('note', 'a'))
            cache.feed(event('delta.message_done', message_id='a'))
            self.assertEqual((cache.speech_text('note', 'a'), cache.speech_audio('note', 'a')), ('前半后半', LINK))
        cache = self.cache(event('delta.message_start', message_id='a', audio_url=LINK), event('delta.message_done', message_id='a'))
        self.assertEqual(cache.rows['a']['display_text'], AUDIO_ONLY)
        cache = self.cache(event('delta.message_start', message_id='a'), event('message.attachment', message_id='a', content='说明', audio_url=LINK),
                           event('delta.message_done', message_id='a'))
        self.assertEqual(cache.speech_text('note', 'a'), '说明')

    def test_encoded_file_is_not_shown_as_text(self):
        for content in ("data:audio/mpeg;base64," + B64, B64):
            cache = self.cache(event('message.assistant', message_id='a', mime_type='audio/mpeg', content=content))
            self.assertEqual((cache.rows['a']['display_text'], cache.speech_audio('note', 'a')), (AUDIO_ONLY, FILE))

    def test_users_own_voice_is_not_played_back_and_old_files_are_dropped(self):
        cache = self.cache(event('message.user', message_id='u', audio_url=LINK), event('message.attachment', message_id='v', role='user', audio_url=LINK))
        self.assertNotIn('audio', cache.rows['u'])
        self.assertNotIn('v', cache.rows)
        for name in 'ab':
            cache.feed(event('message.assistant', message_id=name, audio=B64))
        self.assertIsNone(cache.rows['a']['audio'])
        self.assertEqual(cache.rows['b']['audio'], FILE)


@unittest.skipUnless(JAVAC, 'Java toolchain unavailable')
class ResamplerTest(unittest.TestCase):
    def test_tones_keep_length_and_level_without_aliases(self):
        source = r'''
import ai.muse.passport.MonoResampler;
class ResamplerHarness {
    static double level(int rate,double hz,int chunk) {
        MonoResampler r=new MonoResampler(rate);float[] all=new float[rate];
        for(int i=0;i<rate;i++)all[i]=(float)(.5*Math.sin(2*Math.PI*hz*i/rate));
        short[] out=new short[16100];int n=0;
        for(int at=0;at<rate;at+=chunk){short[] s=r.feed(java.util.Arrays.copyOfRange(all,at,Math.min(rate,at+chunk)));System.arraycopy(s,0,out,n,s.length);n+=s.length;}
        short[] s=r.finish();System.arraycopy(s,0,out,n,s.length);n+=s.length;
        if(n!=16000)throw new AssertionError(rate+" gave "+n);
        double sum=0;for(int i=1000;i<15000;i++){double v=out[i]/32768.0;sum+=v*v;
            if(hz<4000 && Math.abs(v-.5*Math.sin(2*Math.PI*hz*i/16000))>.02)throw new AssertionError(rate+" distorted at "+i);}
        return Math.sqrt(sum/14000);
    }
    public static void main(String[] a) {
        for(int rate:new int[]{8000,16000,22050,24000,44100,48000})for(int chunk:new int[]{7,1152})
            if(Math.abs(level(rate,1000,chunk)-.3535)>.01)throw new AssertionError("level "+rate);
        for(int rate:new int[]{44100,48000})if(level(rate,12000,1024)>.01)throw new AssertionError("alias "+rate);
    }
}
'''
        with tempfile.TemporaryDirectory() as directory:
            java = Path(directory) / 'ResamplerHarness.java'
            java.write_text(source)
            subprocess.run([JAVAC, '-d', directory, str(java), str(ROOT / 'android/app/src/main/java/ai/muse/passport/MonoResampler.java')], check=True)
            subprocess.run([str(Path(JAVAC).with_name('java')), '-cp', directory, 'ResamplerHarness'], check=True)

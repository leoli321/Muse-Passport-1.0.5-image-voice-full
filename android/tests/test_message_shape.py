import base64
import json
import unittest
import message_shape
from message_shape import ShapeLog, shape
from reply_cache import ReplyCache


class MessageShapeTest(unittest.TestCase):
    def setUp(self):
        message_shape.clear()

    def test_audio_fields_visible_and_content_hidden(self):
        secret = 'SECRETsecret'
        item = {"type": "event", "event": "message.assistant", "payload": {
            "message_id": secret, "display_text": "私密内容 https://cdn.example/%s/a.mp3?sig=%s" % (secret, secret),
            "status": secret + "1", secret + "-9": 5, "caption": "data:私密,abc",
            "attachments": [{"type": "audio", "mime_type": "audio/mpeg", "url": "https://%s.example/x?t=1" % secret,
                             "filename": secret + ".mp3", "data_base64": base64.b64encode(b'ID3' + bytes(200)).decode()}]}}
        text = shape(item)
        for visible in ("message.assistant", "attachments: [1 项", "mime_type: audio/mpeg", "https://….mp3 带参数",
                        "https://…(无扩展名) 带参数", "data_base64: 编码数据(272 mp3)", "<键>: 数字"):
            self.assertIn(visible, text)
        for hidden in (secret, secret.lower(), "私密", "example", "sig="):
            self.assertNotIn(hidden, text)

    def test_audio_names_with_digits_stay_readable(self):
        for key in ("data_base64", "audioBase64", "audio_b64", "mp3", "mp3_url", "m4a_url"):
            self.assertIn(key + ": ", shape({key: "x"}))
        for value in ("mp3", "mp4", "m4a", "pcm16", "pcm_s16le", "opus_48000", "mp3_44100_128", "audio/mp3"):
            self.assertIn("format: " + value, shape({"format": value}))
        for identifier in ("msg_9f3a21", "a1b2c3", "user123", "f47ac10b"):
            self.assertNotIn(identifier, shape({identifier: 1, "type": identifier}))

    def test_repeats_are_counted_and_log_is_bounded(self):
        log = ShapeLog()
        for text in ("a", "bb"):
            log.add({"event": "message.assistant", "payload": {"display_text": text}})
        self.assertIn("×2", log.report())
        self.assertIn("文字(2)", log.report())
        for n in range(100):
            log.add({"payload": {"x" * (n % 30 + 1) + "y" * (n // 30): 1}})
        self.assertEqual(len(log.entries), message_shape.LIMIT)

    def test_cache_records_events_it_ignores_and_survives_large_inline_audio(self):
        c = ReplyCache()
        audio = base64.b64encode(b'OggS' + bytes(1500000)).decode()
        line = json.dumps({"type": "event", "event": "message.audio", "payload": {"audio": audio}}).encode() + b'\n'
        for offset in range(0, len(line), 65536):
            c.feed(line[offset:offset + 65536])
        self.assertIn("message.audio", message_shape.report())
        self.assertIn(" ogg)", message_shape.report())
        with self.assertRaises(ValueError):
            c.feed(bytes(9 * 1024 * 1024))
        self.assertIn("超过上限", message_shape.report())

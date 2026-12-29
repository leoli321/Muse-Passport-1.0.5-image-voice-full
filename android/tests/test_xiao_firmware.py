"""Exercise XiaoZhi history against the actual 1.0.33 Passport text parser."""
import asyncio
from pathlib import Path
import subprocess
import tempfile
import unittest
from xz_companion import XiaoClient

ROOT = Path(__file__).resolve().parents[2]


class XiaoFirmwareTest(unittest.TestCase):
    def test_board_reads_xiao_text_and_matches_voice_note(self):
        source = (ROOT / "esp32/components/muse/muse_chat_link.c").read_text(encoding="utf8")
        row = source[source.index("typedef struct {", source.index("/* The one row")):source.index("enum { RX_NOTE")]
        parser = source[source.index("typedef struct {", source.index("/* ---- History pages")):source.index("/* A page in one frame")]
        harness = """#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#define TEXT_MAX 1024
""" + row + parser + """
int main(void) {
    char input[12288]; size_t n=fread(input,1,sizeof(input),stdin); row_t r;
    if(!parse_page(input,n,&r) || !r.found || !r.ready) return 1;
    if(strcmp(r.event,"message.assistant") || strcmp(r.msg,"xz-7-r")) return 2;
    if(strcmp(r.reply_to,"xz-7") || r.seq!=3) return 3;
    fwrite(r.text,1,strlen(r.text),stdout);
    return 0;
}
"""
        async def generate():
            client = XiaoClient(object(), object())
            client.begin(7)
            turn = client.current_turn
            turn["payload"] = bytes(640)
            turn["ended"] = True
            async def converse(pcm):
                return "请回答", "已收到，小智回复。"
            client.converse = converse
            await client._finish(turn)
            return client.history_page("/chat/history?limit=1&after_seq=2&caption=1")

        response = asyncio.run(generate())
        with tempfile.TemporaryDirectory() as out:
            exe = Path(out) / "xiao"
            file = exe.with_suffix(".c")
            file.write_text(harness, encoding="utf8")
            subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror", str(file), "-o", str(exe)], check=True)
            received = subprocess.run([str(exe)], input=response, check=True, capture_output=True)
            self.assertEqual(received.stdout.decode("utf8"), "已收到，小智回复。")

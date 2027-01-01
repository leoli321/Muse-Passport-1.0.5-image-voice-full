"""Official XiaoZhi companion that runs independently from the Muse connection.

The Passport firmware records one ADPCM stream and asks the phone to forward it
either to Muse or to XiaoZhi.  This module owns the XiaoZhi side: it fetches the
official endpoint configuration, keeps a WebSocket online independently of Muse,
decodes the Passport recording, runs one XiaoZhi conversation turn, and exposes
synthetic chat-history/reader pages so the Passport screen can display and read
the reply through its normal speech path.

Only a short-lived, local device id and client id are used.  No Muse tokens are
read or sent here.
"""
import asyncio
import xiao_media
import hashlib
import html as html_lib
import json
import re
import struct
import time
import uuid
from urllib.parse import parse_qs, quote_plus, urlsplit

from audio_codec import INDEX, STEPS
from reply_cache import TEXT_LIMIT, wrap_page_layout, wrap_pages

PREFIX = "xz-"
SITES = (
    "https://api.tenclass.net/xiaozhi/ota/",
    "https://api.xiaozhi.me/ota/",
    "https://api.xiaozhi.me/xiaozhi/ota/",
)
APP_VERSION = "1.0.5"
DEFAULT_CLIENT_VERSION = "1.0.49"
HELLO_TIMEOUT = 8
MAX_SAMPLES = 16000 * 30
SEARCH_UA = ("Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 "
             "(KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36")


EXTRA_STATIONS = ("文艺之声", "中国乡村之声", "湾区之声", "香港之声", "民族之声", "中国交通广播", "中华之声", "神州之声")
RADIO_COUNT = 4 + len(EXTRA_STATIONS)


def _station_of(text):
    for index, name in enumerate(EXTRA_STATIONS, 4):
        if name in text:
            return index
    if "经典音乐" in text or "经典广播" in text:
        return 3
    if "音乐之声" in text or "音乐广播" in text:
        return 2
    if "经济之声" in text or "财经广播" in text:
        return 1
    if "中国之声" in text or "新闻广播" in text:
        return 0
    return 0


TV_NAMES = ("CCTV-1 综合", "CCTV-2 财经", "CCTV-3 综艺", "CCTV-4 中文国际", "CCTV-5 体育", "CCTV-5+ 体育赛事", "CCTV-6 电影", "CCTV-7 国防军事", "CCTV-8 电视剧", "CCTV-9 纪录", "CCTV-10 科教", "CCTV-11 戏曲", "CCTV-12 社会与法", "CCTV-13 新闻", "CCTV-14 少儿", "CCTV-15 音乐", "CCTV-16 奥林匹克", "CCTV-17 农业农村", "北京卫视", "湖南卫视", "浙江卫视", "东方卫视", "江苏卫视", "安徽卫视", "山东卫视", "湖北卫视", "广东卫视", "深圳卫视", "四川卫视", "河南卫视", "江西卫视", "天津卫视", "重庆卫视", "东南卫视", "黑龙江卫视", "辽宁卫视", "吉林卫视", "河北卫视", "山西卫视", "陕西卫视", "甘肃卫视", "贵州卫视", "云南卫视", "广西卫视", "海南卫视", "宁夏卫视", "青海卫视", "新疆卫视", "西藏卫视", "内蒙古卫视", "兵团卫视", "延边卫视", "金鹰卡通", "凤凰卫视中文台", "新加坡 CNA 新闻", "CNA 纪录频道", "NHK WORLD-JAPAN", "凤凰卫视资讯台", "凤凰卫视香港台", "HBO", "HBO 2", "卫视中文台")

_TV_SATELLITE = ("北京","湖南","浙江","东方","江苏","安徽","山东","湖北","广东","深圳","四川","河南","江西","天津","重庆","东南","黑龙江","辽宁","吉林","河北","山西","陕西","甘肃","贵州","云南","广西","海南","宁夏","青海","新疆","西藏","内蒙古","兵团","延边")
_TV_CN = ("一","二","三","四","五","六","七","八","九","十","十一","十二","十三","十四","十五","十六","十七")


def _tv_number(number, plus=False):
    prefix = "CCTV-%d" % number
    for i, name in enumerate(TV_NAMES):
        if not name.startswith("CCTV-"):
            continue
        rest = name[5:]
        if plus:
            if rest.startswith("%d+" % number):
                return i
        else:
            digits = ""
            for ch_ in rest:
                if ch_.isdigit():
                    digits += ch_
                else:
                    break
            if digits and int(digits) == number:
                return i
    return -1


def _tv_channel(text):
    t = (text or "").upper().replace(" ", "").replace("　", "")
    for aliases, name in (
        (("凤凰卫视","凤凰台","鳳凰衛視","凤凰卫视中文台","凤凰中文台","鳳凰衛視中文台"),"凤凰卫视中文台"),
        (("卫视中文台","衛視中文台","卫视中文","衛視中文"),"卫视中文台"),
        (("凤凰资讯台","凤凰卫视资讯台","凤凰资讯","鳳凰資訊台","鳳凰衛視資訊台"),"凤凰卫视资讯台"),
        (("凤凰卫视香港台","凤凰香港台","鳳凰衛視香港台","香港凤凰台"),"凤凰卫视香港台"),
        (("CNA","新加坡CNA新闻","CNA新闻"),"新加坡 CNA 新闻"),
        (("CNA纪录","CNA纪录频道"),"CNA 纪录频道"),
        (("NHK","NHKWORLD","NHKWORLD-JAPAN"),"NHK WORLD-JAPAN"),
    ):
        if t in aliases:
            return TV_NAMES.index(name)
    if "HBO" in t:
        if "2" in t or "二" in t:
            return TV_NAMES.index("HBO 2")
        return TV_NAMES.index("HBO")
    if "5+" in t or "五加" in t or "体育赛事" in t:
        i = _tv_number(5, True)
        if i >= 0:
            return i
    m = re.search(r"CCTV[-_]?(\d{1,2})", t)
    if m:
        n = int(m.group(1))
        if 1 <= n <= 17:
            i = _tv_number(n)
            if i >= 0:
                return i
    if "CGTN" in t or "中国国际电视台" in t:
        return -1
    for n in _TV_SATELLITE:
        if n + "卫视" in t or n + "台" in t:
            name = n + "卫视"
            if name in TV_NAMES:
                return TV_NAMES.index(name)
    if "金鹰卡通" in t or "卡通" in t:
        return TV_NAMES.index("金鹰卡通")
    for i in reversed(range(len(_TV_CN))):
        cn = _TV_CN[i]
        if cn + "套" in t or "中央" + cn + "台" in t:
            return _tv_number(i + 1)
    for words, number in (("新闻频道", 13), ("中文国际", 4), ("综合频道", 1), ("农业农村", 17), ("奥林匹克", 16),
                          ("国防军事", 7), ("社会与法", 12), ("戏曲", 11), ("少儿", 14), ("音乐频道", 15),
                          ("电影频道", 6), ("纪录", 9), ("科教", 10), ("电视剧频道", 8), ("体育", 5), ("财经", 2)):
        if words in t:
            return _tv_number(number)
    if "央视" in t or "CCTV" in t or "电视" in t:
        return 0
    return -1


_VOLUME_RE = re.compile(
    r"(?:小智[，, ]*)?(?:请|麻烦)?(?:帮我|给我)?(?:把|将)?"
    r"(?:(?:设置|设定|调整|调节|调|改)(?:一下)?)?"
    r"(?:板子)?(?:的)?(?:语音)?(?:音量|声音|喇叭)"
    r"(?:(?:设置|设定|调整|调节|调|设|改)(?:一下)?)?"
    r"(?:(?:调到|调成|调至|设为|设置到|设置为|设置成|调整到|调整成|调整至|改到|改成|到|至|为|成))?"
    r"(?:百分之)?(100|[0-9]{1,2})[%％]?(?:吧|啊|呀)?")
_VOLUME_HELP_RE = re.compile(
    r"(?:小智[，, ]*)?(?:请|麻烦)?(?:帮我|给我)?(?:(?:设置|设定|调整|调节|调)(?:一下)?)?"
    r"(?:板子)?(?:的)?(?:语音)?(?:音量|声音)(?:设置|调整|调节)?")


def _volume_request(text):
    """Returns (percent, help_only) for a board speaker volume command."""
    t = (text or "").strip(" ，。！？!?")
    m = _VOLUME_RE.fullmatch(t)
    if m:
        return int(m.group(1)), False
    if _VOLUME_HELP_RE.fullmatch(t):
        return None, True
    return None, False


def _tv_request(text):
    """Returns the channel index when the sentence is a TV channel request."""
    t = re.sub(r"\s+", "", (text or "").upper()).strip("，。！？!?、")
    t = re.sub(r"^(?:小智|你好小智)[，,、]?", "", t)
    rest = re.sub(
        r"^(?:请|帮我|给我|我要|我想|想)?(?:播放|打开|收看|看|放|切到|切换到|换到|换台到|来|调出|调)?(?:一下|下)?",
        "", t)
    rest = re.sub(r"(?:吧|啊|呀)+$", "", rest)
    rest = re.sub(r"(?:直播)?(?:投送到板子|投到板子|投屏到板子)$", "", rest)
    if rest.endswith("直播"):
        rest = rest[:-2]
    if not rest or len(rest) > 16:
        return -1
    return _tv_channel(rest)


class XiaoError(Exception):
    pass


class XiaoBindError(XiaoError):
    """The official service returned an activation code for this device."""


def compact(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def decode_adpcm(blocks, state):
    """Decode Passport IMA-ADPCM blocks, preserving state across BLE chunks."""
    out = bytearray()
    position = 0
    length = len(blocks)
    while position < length:
        if length - position < 9:
            raise ValueError("Short audio header")
        pred, index, count, sequence = struct.unpack_from("<hBHI", blocks, position)
        position += 9
        if (index > 88 or count == 0 or count > 320 or count % 2
                or sequence != state["sequence"] or length - position < count // 2):
            raise ValueError("Invalid audio block")
        if state["samples"] + count > MAX_SAMPLES:
            raise ValueError("Audio too long")
        state["sequence"] += 1
        state["samples"] += count
        for packed in blocks[position:position + count // 2]:
            for code in (packed & 15, packed >> 4):
                step = STEPS[index]
                diff = ((step >> 3) + (step if code & 4 else 0)
                        + (step >> 1 if code & 2 else 0)
                        + (step >> 2 if code & 1 else 0))
                pred = max(-32768, min(32767, pred + (-diff if code & 8 else diff)))
                index = max(0, min(88, index + INDEX[code & 7]))
                out.extend(struct.pack("<h", pred))
        position += count // 2
    return bytes(out)


def device_mac(value):
    """XiaoZhi requires Device-Id and mac_address to be a real MAC.

    Passport's credential id is ``hatch-link:<mac>``. Sending that raw makes
    the OTA server answer 400 Invalid MAC address, so extract the MAC when it
    is present and otherwise derive a stable locally-administered MAC.
    """
    raw = str(value or "").strip()
    match = re.search(r"(?i)(?:^|[^0-9a-f])([0-9a-f]{2}(?::[0-9a-f]{2}){5})(?:$|[^0-9a-f])", raw)
    if match:
        return match.group(1).lower()
    digest = hashlib.sha256((raw or "muse-passport").encode("utf-8")).digest()
    return "02:" + ":".join("%02x" % byte for byte in digest[:5])


def identity_headers(device, client, version=DEFAULT_CLIENT_VERSION, token=None):
    headers = {
        "Device-Id": device or "",
        "Client-Id": client or "",
        "User-Agent": "MusePassport/" + version,
        "Accept-Language": "zh-CN",
    }
    if token:
        headers["Authorization"] = "Bearer " + token
    return headers


def _strip_tags(value):
    return html_lib.unescape(re.sub(r"<[^>]+>", "", value or "")).strip()


def web_search(network, query, limit=4):
    """Very small Bing HTML search used by the optional XiaoZhi search tool."""
    query = (query or "").strip()
    if not query:
        return []
    headers = {
        "User-Agent": SEARCH_UA,
        "Accept": "text/html,application/xhtml+xml",
        "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.6",
    }
    result = json.loads(network.http(
        "GET", "https://cn.bing.com/search?q=" + quote_plus(query),
        compact(headers), ""))
    if int(result.get("status", 0)) != 200:
        raise XiaoError("搜索服务返回 HTTP %d" % int(result.get("status", 0)))
    body = result.get("body") or ""
    items = []
    for block in re.findall(r'<li[^>]*class="[^"]*b_algo[^"]*"[^>]*>.*?</li>',
                            body, re.S):
        # Bing has used both <h2><a href> and <a href><h2> orders.
        link = (re.search(r'<h2[^>]*>.*?<a[^>]+href="([^"]+)"[^>]*>(.*?)</a>', block, re.S)
                or re.search(r'<a[^>]+href="([^"]+)"[^>]*>.*?<h2[^>]*>(.*?)</h2>', block, re.S))
        if not link:
            continue
        url = html_lib.unescape(link.group(1))
        title = _strip_tags(link.group(2))
        snippet = re.search(r"<p[^>]*>(.*?)</p>", block, re.S)
        text = _strip_tags(snippet.group(1)) if snippet else ""
        if title and url.startswith(("http://", "https://")):
            items.append({"title": title, "url": url, "snippet": text[:300]})
        if len(items) >= limit:
            break
    return items


def source_summary(items):
    return "联网结果：" + "；".join(item.get("title", "") for item in items if item.get("title"))


class XiaoClient:
    """One persistent XiaoZhi WebSocket plus at most one conversation turn."""

    def __init__(self, callbacks, network, connection_epoch=0,
                 version=DEFAULT_CLIENT_VERSION):
        self.callbacks = callbacks
        self.network = network
        self.connection_epoch = int(connection_epoch)
        self.version = version
        self.device = ""
        self.client = ""
        self.websocket_url = ""
        self.token = ""
        self.activation = ""
        self.config_at = 0.0
        self.channel = None
        self.recv_task = None
        self.closed_event = None
        self.hello_event = None
        self.session_id = ""
        self.connect_lock = asyncio.Lock()
        self.turn_lock = asyncio.Lock()
        self.turn_queue = None
        self.current_turn = None
        self.finish_task = None
        self.stopping = False
        self.histories = {}
        self.reply_texts = {}
        self.last_error = ""
        self.radio_station = 0

    # ---- Java callback helpers -------------------------------------------
    def available(self):
        return (hasattr(self.callbacks, "xiaoOpen")
                and hasattr(self.callbacks, "xiaoEnabled")
                and hasattr(self.callbacks, "replyXiao"))

    def attach(self, credentials):
        credentials = credentials or {}
        raw_device = str(credentials.get("device_id") or credentials.get("node_id")
                         or "muse-passport")
        self.device = device_mac(raw_device)
        try:
            self.client = str(self.callbacks.xiaoClient(raw_device) or "")
        except Exception:
            self.client = ""
        if not self.client:
            self.client = uuid.uuid5(uuid.NAMESPACE_URL,
                                     "muse-passport:" + raw_device).hex
        self.log("xiao identity prepared")

    def online(self):
        return bool(self.channel is not None and getattr(self.channel, "isLive", lambda: True)() and self.hello_event and self.hello_event.is_set()
                    and self.closed_event and not self.closed_event.is_set())

    def busy(self):
        return bool((self.current_turn and not self.current_turn["ended"])
                    or (self.finish_task and not self.finish_task.done()) or self.turn_lock.locked())

    async def reload_config(self):
        # Called only by the explicit console-reconnect action, never during a turn.
        async with self.connect_lock:
            if self.busy():
                return False
            self.status("正在重新读取小智控制台配置…")
            self.config_at = 0
            self.websocket_url = self.token = self.activation = self.session_id = ""
            await self._drop_locked()
            return True

    def enabled(self):
        try:
            return bool(self.callbacks.xiaoEnabled())
        except Exception:
            return False

    def search_enabled(self):
        try:
            return bool(self.callbacks.xiaoSearch())
        except Exception:
            return False

    def status(self, text):
        try:
            if hasattr(self.callbacks, "xiaoStateFor"):
                self.callbacks.xiaoStateFor(str(text), self.connection_epoch)
            else:
                self.callbacks.xiaoStatus(str(text))
        except Exception:
            pass

    def sources(self, text):
        try:
            self.callbacks.xiaoSources(str(text))
        except Exception:
            pass

    def log(self, text):
        try:
            self.callbacks.bridgeLog(str(text))
        except Exception:
            pass

    async def _send_event(self, event):
        channel = self.channel
        if channel is None:
            return False
        try:
            return bool(await asyncio.to_thread(channel.sendText, compact(event)))
        except Exception:
            return False

    # ---- Configuration and WebSocket lifetime ----------------------------
    async def _load_config(self, force=False):
        if not self.device:
            raise XiaoError("小智缺少设备标识，请重新连接 Passport")
        if (not force and self.websocket_url
                and time.time() - self.config_at < 240):
            return
        if force:
            self.websocket_url = ""
            self.token = ""
        self.status("正在获取小智配置…")
        headers = identity_headers(self.device, self.client, self.version)
        headers["Content-Type"] = "application/json"
        body = compact({
            "application": {
                "name": "muse-passport",
                "version": APP_VERSION,
                "uuid": self.client,
                "language": "zh-CN",
            },
            "board": {"type": "muse-passport"},
            "mac_address": self.device,
        })
        last_error = None
        for url in SITES:
            host = urlsplit(url).hostname or url
            try:
                raw = await asyncio.to_thread(
                    self.network.http, "POST", url, compact(headers), body)
                result = json.loads(raw)
            except Exception as error:
                last_error = error
                self.log("xiao ota %s transport=%s" % (host, type(error).__name__))
                continue
            status = int(result.get("status", 0))
            if status != 200:
                self.log("xiao ota %s status=%d" % (host, status))
                last_error = XiaoError("小智配置请求 HTTP %d" % status)
                continue
            try:
                payload = json.loads(result.get("body") or "{}")
            except ValueError:
                last_error = XiaoError("返回格式异常")
                continue
            if not isinstance(payload, dict):
                last_error = XiaoError("返回格式异常")
                continue
            activation = payload.get("activation")
            websocket = payload.get("websocket")
            self.activation = ""
            if isinstance(activation, dict) and activation.get("code"):
                self.activation = str(activation["code"])
            ws_url, ws_token = "", ""
            if isinstance(websocket, dict):
                ws_url = str(websocket.get("url") or "")
                ws_token = str(websocket.get("token") or "")
            elif isinstance(websocket, str):
                ws_url = websocket
            if self.activation:
                self.status("小智待绑定 · 绑定码 %s（请到 xiaozhi.me 添加设备）" % self.activation)
                raise XiaoBindError("请在小智控制台绑定设备")
            if ws_url.startswith("wss://"):
                self.websocket_url = ws_url
                self.token = ws_token
                self.config_at = time.time()
                self.log("xiao ota %s ok ws_host=%s token=%s" % (
                    host, urlsplit(ws_url).hostname or "", "yes" if ws_token else "no"))
                return
            last_error = XiaoError("响应缺少小智服务地址")
        if isinstance(last_error, XiaoError):
            raise last_error
        raise XiaoError("无法连接小智服务，请检查网络")

    def _friendly_open_error(self, text):
        upper = (text or "").upper()
        if "HTTP_401" in upper or "HTTP_403" in upper:
            if self.activation:
                return "小智待绑定 · 绑定码 %s（请到 xiaozhi.me 添加设备）" % self.activation
            code = "401" if "HTTP_401" in upper else "403"
            return "小智服务拒绝了设备连接 (HTTP %s)，请到 xiaozhi.me 检查绑定" % code
        if "TIMEOUT" in upper:
            return "连接小智服务超时，稍后自动重试"
        if "HOST" in upper or "TLS" in upper or "URL" in upper:
            return "小智服务地址异常，稍后自动重试"
        return "无法连接小智服务，请检查网络"

    async def _drop_locked(self):
        channel, self.channel = self.channel, None
        if self.closed_event is not None:
            self.closed_event.set()
        task, self.recv_task = self.recv_task, None
        if task is not None and task is not asyncio.current_task():
            task.cancel()
            try:
                await task
            except (asyncio.CancelledError, Exception):
                pass
        if channel is not None:
            try:
                channel.close()
            except Exception:
                pass

    async def ensure_connected(self):
        async with self.connect_lock:
            if self.online():
                return
            await self._drop_locked()
            self.status("正在连接小智…")
            last_error = None
            for attempt in (0, 1):
                try:
                    await self._load_config(force=(attempt == 1))
                except XiaoBindError:
                    raise
                except Exception as error:
                    last_error = error if isinstance(error, XiaoError) else XiaoError(str(error))
                    if attempt == 0:
                        continue
                    raise
                if not self.websocket_url:
                    continue
                headers = identity_headers(self.device, self.client, self.version,
                                           self.token or None)
                headers["Protocol-Version"] = "1"
                try:
                    channel = await asyncio.to_thread(
                        self.callbacks.xiaoOpen, self.websocket_url, compact(headers))
                except Exception as error:
                    text = str(error)
                    self.log("xiao ws open attempt=%d error=%s" % (attempt, self._friendly_open_error(text)))
                    if attempt == 0 and ("HTTP_401" in text.upper()
                                         or "HTTP_403" in text.upper()):
                        self.config_at = 0
                        self.websocket_url = ""
                        self.token = ""
                        continue
                    last_error = XiaoError(self._friendly_open_error(text))
                    continue
                closed = asyncio.Event()
                self.channel = channel
                self.closed_event = closed
                self.hello_event = asyncio.Event()
                self.session_id = ""
                self.recv_task = asyncio.create_task(self._receive_loop(channel, closed))
                # The client speaks first with its hello; the server answers
                # with its own hello carrying the session id and audio params.
                if not await self._send_event({
                        "type": "hello", "version": 1, "transport": "websocket",
                        "audio_params": {"format": "opus", "sample_rate": 16000,
                                         "channels": 1, "frame_duration": 60},
                        "features": {"mcp": True}}):
                    last_error = XiaoError("小智连接已断开，请稍后重试")
                    await self._drop_locked()
                    continue
                try:
                    await asyncio.wait_for(self.hello_event.wait(), HELLO_TIMEOUT)
                except asyncio.TimeoutError:
                    last_error = XiaoError("小智握手超时，未收到服务确认")
                    await self._drop_locked()
                    continue
                if closed.is_set():
                    last_error = XiaoError("小智连接被服务关闭，请稍后重试")
                    await self._drop_locked()
                    continue
                self.last_error = ""
                self.status("小智已在线 · 按住 OK 说话")
                return
            raise last_error or XiaoError("小智连接失败，请稍后重试")

    async def keeper(self):
        """Keep XiaoZhi online even when the Muse connection fails with 401."""
        while not self.stopping:
            try:
                await self.ensure_connected()
                event = self.closed_event
                if event is not None:
                    await event.wait()
                if self.stopping:
                    break
                self.status("小智连接已断开，正在重连…")
                await asyncio.sleep(2)
            except asyncio.CancelledError:
                raise
            except XiaoBindError:
                await asyncio.sleep(8)
            except Exception as error:
                if self.stopping:
                    break
                self.last_error = str(error) if isinstance(error, XiaoError) else "网络异常，请检查手机网络"
                self.log("xiao keeper error=%s" % type(error).__name__)
                if not self.activation:
                    self.status("小智连接失败：%s" % self.last_error[:56])
                await asyncio.sleep(8)

    async def _receive_loop(self, channel, closed):
        try:
            while True:
                raw = await asyncio.to_thread(channel.receive, 500)
                if self.channel is not channel:
                    return
                if raw is None:
                    continue
                try:
                    event = json.loads(raw)
                except ValueError:
                    continue
                if not isinstance(event, dict):
                    continue
                kind = event.get("type")
                if kind == "hello":
                    if event.get("transport", "websocket") != "websocket":
                        break
                    self.session_id = str(event.get("session_id") or self.session_id
                                          or uuid.uuid4().hex)
                    if self.hello_event is not None:
                        self.hello_event.set()
                    continue
                if kind == "mcp":
                    asyncio.create_task(self._handle_mcp(channel, event.get("payload"), self.current_turn))
                    continue
                if kind == "__closed__":
                    break
                if kind == "error":
                    message = str(event.get("message") or event.get("description") or "小智服务返回错误")
                    self.last_error = message[:120]
                    self.status("小智：" + self.last_error[:60])
                    event = {"type": "error", "message": message}
                queue = self.turn_queue
                if queue is not None:
                    try:
                        queue.put_nowait(event)
                    except asyncio.QueueFull:
                        pass
                if kind == "close":
                    break
        except asyncio.CancelledError:
            raise
        except Exception:
            pass
        finally:
            if self.channel is channel:
                self.channel = None
                closed.set()
                if self.hello_event is not None:
                    self.hello_event.set()
                queue = self.turn_queue
                if queue is not None:
                    try:
                        queue.put_nowait({"type": "__closed__"})
                    except asyncio.QueueFull:
                        pass
            try:
                channel.close()
            except Exception:
                pass

    def _drop_current(self):
        channel, self.channel = self.channel, None
        if self.closed_event is not None:
            self.closed_event.set()
        if channel is not None:
            try:
                channel.close()
            except Exception:
                pass

    # ---- Optional MCP web search ----------------------------------------
    async def _handle_mcp(self, channel, payload, origin=None):
        if not isinstance(payload, dict):
            return
        if "id" not in payload:
            return      # JSON-RPC notification (e.g. notifications/initialized)
        method = payload.get("method")
        request_id = payload.get("id")
        reply = {"jsonrpc": "2.0", "id": request_id}
        if method == "initialize":
            reply["result"] = {
                "protocolVersion": "2024-11-05",
                "capabilities": {"tools": {}},
                "serverInfo": {"name": "muse-passport", "version": self.version},
            }
        elif method == "tools/list":
            tools = []
            if self.search_enabled():
                tools.append({
                    "name": "web_search",
                    "description": "Search the web for current facts when the user asks for news or fresh information.",
                    "inputSchema": {
                        "type": "object",
                        "properties": {"query": {"type": "string", "description": "Search query"}},
                        "required": ["query"],
                    },
                })
            if self.picture_enabled():
                tools.append({
                    "name": "show_picture",
                    "description": "当用户明确要求看图片时搜索并在 Passport 屏幕显示图片。只传图片主题，不能用于私人照片或其他任务。",
                    "inputSchema": {"type": "object", "properties": {
                        "query": {"type": "string", "maxLength": 32}}, "required": ["query"]},
                })
            reply["result"] = {"tools": tools}
        elif method == "tools/call":
            params = payload.get("params") or {}
            name = str(params.get("name") or "")
            arguments = params.get("arguments") or {}
            query = str(arguments.get("query") or arguments.get("q") or "").strip()
            if name == "show_picture":
                ok = False
                active = self.current_turn
                if (active and active is origin and channel is self.channel and self.turn_queue is not None
                        and self.picture_enabled() and query and len(query) <= 32
                        and not re.search(r"https?[:：]|\d{6}", query)):
                    ok = bool(await self._find_once(active, query))
                    ok = ok and self.current_turn is active
                reply["result"] = {"content": [{"type": "text", "text":
                    "图片已准备，结束本轮后由手机发给屏幕。" if ok else "未找到图片。请简短回答，手机可继续处理。"}],
                    "isError": not ok}
            elif self.search_enabled() and name in ("web_search", "search") and query:
                self.status("小智正在搜索：" + query[:32])
                try:
                    items = await asyncio.to_thread(web_search, self.network, query)
                    self.sources(source_summary(items))
                    reply["result"] = {"content": [{
                        "type": "text",
                        "text": compact({"query": query, "results": items}),
                    }]}
                except Exception as error:
                    self.sources("联网搜索失败，请稍后再试")
                    reply["result"] = {
                        "content": [{"type": "text",
                                     "text": compact({"query": query, "results": [],
                                                      "error": str(error)[:100]})}],
                        "isError": True,
                    }
                if self.current_turn is not None:
                    self.status("小智正在思考…")
            else:
                reply["result"] = {
                    "content": [{"type": "text",
                                 "text": compact({"results": [], "error": "search disabled"})}],
                    "isError": True,
                }
        else:
            reply["error"] = {"code": -32601, "message": "Method not found"}
        try:
            await asyncio.to_thread(channel.sendText, compact({
                "session_id": self.session_id, "type": "mcp", "payload": reply}))
        except Exception:
            pass

    # ---- One conversation turn ------------------------------------------
    async def converse(self, pcm):
        async with self.turn_lock:
            await self.ensure_connected()
            channel = self.channel
            if channel is None:
                raise XiaoError("小智尚未连接")
            queue = asyncio.Queue(maxsize=128)
            self.turn_queue = queue
            session_id = self.session_id or ""
            self.status("小智正在听…")
            if not await self._send_event({
                    "session_id": session_id, "type": "listen",
                    "state": "start", "mode": "manual"}):
                self._drop_current()
                raise XiaoError("小智连接已断开，请再试一次")
            try:
                sent = await asyncio.to_thread(channel.sendPcm, bytes(pcm))
            except Exception:
                sent = False
            if not sent:
                self._drop_current()
                raise XiaoError("小智发送音频失败，请再试一次")
            if not await self._send_event({
                    "session_id": session_id, "type": "listen", "state": "stop"}):
                self._drop_current()
                raise XiaoError("小智连接已断开，请再试一次")
            self.status("小智正在思考…")
            media = self.current_turn.setdefault("media", {}) if self.current_turn else {}
            transcript, sentences, llm_text = "", [], ""
            tts_started = False
            start = last_progress = time.monotonic()
            deadline = start + 45
            try:
                while True:
                    now = time.monotonic()
                    remaining = deadline - now
                    active = self.current_turn or {}
                    if active.get("music_deadline"):
                        if media.get("audio") or now >= active["music_deadline"]:
                            self._drop_current()
                            return transcript, "收到音频。" if media.get("audio") else self._no_music(transcript)
                        remaining = min(remaining, active["music_deadline"] - now)
                    voice = getattr(channel, "receivingVoice", lambda: False)()
                    if voice:
                        last_progress = now
                    has_answer = bool(sentences or llm_text or media or active.get("local_jpeg"))
                    if has_answer and (now-last_progress >= 6 or now-start >= 150):
                        self._drop_current()
                        break
                    if remaining <= 0:
                        if has_answer and now-start < 150:
                            deadline = now + 10
                            continue
                        self._drop_current()
                        if transcript and xiao_media.picture_query(transcript):
                            return transcript, "正在检查图片。"
                        raise XiaoError("已识别语音，小智回复超时，正在重连" if transcript else "小智未返回语音识别结果，正在重连")
                    try:
                        active = self.current_turn or {}
                        if active.get("prefetch") and active.get("local_jpeg"):
                            self._drop_current()
                            return transcript, "图片已准备好。"
                        interval = 0.12 if active.get("prefetch") and not active["prefetch"].done() else 2.0
                        event = await asyncio.wait_for(queue.get(), min(remaining, interval))
                    except asyncio.TimeoutError:
                        if self.closed_event is not None and self.closed_event.is_set():
                            if has_answer:
                                break
                            raise XiaoError("小智连接已断开，请再试一次")
                        continue
                    kind = event.get("type")
                    if kind in ("stt", "tts", "image", "audio", "llm"):
                        last_progress = time.monotonic()
                    if kind in ("image", "audio", "tts", "llm"):
                        xiao_media.collect(event, media)
                    if kind in ("__closed__", "goodbye"):
                        if active.get("music_deadline") and not media.get("audio"):
                            return transcript, self._no_music(transcript)
                        if sentences or llm_text or media or active.get("local_jpeg"):
                            break
                        if transcript and xiao_media.picture_query(transcript):
                            return transcript, "正在检查图片。"
                        raise XiaoError("小智连接已断开，请再试一次")
                    if kind == "stt":
                        transcript = str(event.get("text") or transcript)
                        turn = self.current_turn
                        if hasattr(self.callbacks, "sentText"):
                            self.callbacks.sentText(transcript, self.connection_epoch)
                        if turn and event.get("final") is not False:
                            self._heard(turn, transcript)
                            station = self._radio_index(transcript, self.radio_station)
                            if station is not None:
                                turn["radio"] = station
                                self._drop_current()
                                return transcript, ""
                            card_cmd = re.fullmatch(
                                r"(?:小智[，, ]*)?(?:播放|打开|看看|看|来|换|继续|听)?(?:一下)?(?:学习卡|学习卡片)(?:下一张|下一条|下一题)?|(?:小智[，, ]*)?(?:下一张|下一条|下一题)(?:学习卡|学习卡片)",
                                transcript.strip(" ，。！？!?"))
                            if card_cmd and hasattr(self.callbacks, "xiaoStudyNext"):
                                text = str(self.callbacks.xiaoStudyNext() or "")
                                if text.startswith("study:") and 6 < len(text) <= 600:
                                    turn["study"] = text[6:]
                                    self._drop_current()
                                    return transcript, ""
                            channel = _tv_request(transcript)
                            if channel >= 0 and hasattr(self.callbacks, "xiaoPlayTv"):
                                queued = self.callbacks.xiaoPlayTv(channel)
                                self._drop_current()
                                if not queued:
                                    return transcript, "请先用小智模式连接板子。"
                                return transcript, "已请求播放" + TV_NAMES[channel] + "，请保持伴侣在前台。"
                            volume, volume_help = _volume_request(transcript)
                            if hasattr(self.callbacks, "xiaoVolume"):
                                if volume is not None:
                                    ok = self.callbacks.xiaoVolume(volume)
                                    self._drop_current()
                                    return transcript, ("已请求调整板子音量到" + str(volume) + "%") if ok else "请先连接板子。"
                                if volume_help:
                                    self._drop_current()
                                    return transcript, "请说音量调到多少，例如：把音量调到 50。"
                            quick = self._clock_reply(transcript)
                            if quick:
                                self._drop_current()
                                return transcript, quick
                            track = self._track(transcript)
                            if track:
                                media.clear()
                                media["audio"] = track
                                self._drop_current()
                                return transcript, "本地音乐播放失败，请检查文件或重新选择。"
                            if self._music_query(transcript) is not None:
                                # A spoken promise isn't playable audio. Allow a short
                                # window for an actual media event, even after TTS.
                                turn["music_deadline"] = time.monotonic() + 5
                                self.status("已识别点歌，等待音频…")
                            query = xiao_media.picture_query(transcript)
                            if query and self.picture_enabled() and "picture_search" not in turn:
                                turn["prefetch"] = asyncio.create_task(self._find_once(turn, query))
                    elif kind == "llm":
                        text = str(event.get("text") or "")
                        # Official server uses this event for an emoji/emotion;
                        # keep it only as a fallback when it contains real words.
                        if text and re.search(r"[0-9A-Za-z\u4e00-\u9fff]", text):
                            llm_text = text
                    elif kind == "tts":
                        state = event.get("state")
                        if state == "start":
                            tts_started = True
                        elif state == "sentence_start":
                            text = str(event.get("text") or "")
                            # Tool-call debug placeholders such as
                            # "% get_weather..." are not part of the answer.
                            if text and not (text.lstrip().startswith("%")
                                             and text.rstrip().endswith("...")):
                                sentences.append(text)
                        elif state == "stop":
                            if active.get("music_deadline") and not media.get("audio"):
                                # Parse any audio link embedded in the text before waiting.
                                xiao_media.parse("".join(sentences) or llm_text, media)
                                if not media.get("audio"):
                                    continue
                            if sentences or llm_text or media or active.get("local_jpeg"):
                                break
                            if transcript and xiao_media.picture_query(transcript):
                                return transcript, "正在检查图片。"
                            if tts_started:
                                break
                    elif kind == "error":
                        raise XiaoError(str(event.get("message") or "小智服务返回错误"))
            except asyncio.CancelledError:
                await self._send_event({"session_id": session_id, "type": "abort"})
                raise
            except XiaoError:
                await self._send_event({"session_id": session_id, "type": "abort"})
                raise
            finally:
                if self.turn_queue is queue:
                    self.turn_queue = None
            xiao_media.parse(llm_text, media)
            reply = xiao_media.parse("".join(sentences).strip() or llm_text.strip(), media)
            if not reply and self.current_turn and self.current_turn.get("local_jpeg"):
                reply = "图片已准备好。"
            if not reply:
                raise XiaoError("小智未返回可朗读文字，请重新提问")
            self.status("小智已回复")
            return transcript.strip(), reply

    # ---- Passport recording + synthetic history pages --------------------
    def _new_history(self, note_id):
        history = {"mark": 1, "next_seq": 2, "rows": []}
        self.histories[note_id] = history
        return history

    def _append_row(self, history, row):
        row["seq"] = history["next_seq"]
        history["next_seq"] += 1
        history["rows"].append(row)
        return row

    def begin(self, identifier):
        if self.finish_task is not None and not self.finish_task.done():
            self.finish_task.cancel()
        note_id = "%s%d" % (PREFIX, identifier)
        history = self._new_history(note_id)
        turn = {
            "identifier": identifier,
            "note_id": note_id,
            "history": history,
            "payload": bytearray(),
            "decoder": {"sequence": 0, "samples": 0},
            "error": "",
            "ended": False,
        }
        if hasattr(self.callbacks, "takeXiaoPicture"):
            local = self.callbacks.takeXiaoPicture()
            if local is not None:
                turn["local_jpeg"] = bytes(local)
        if not turn.get("local_jpeg") and hasattr(self.callbacks, "takeXiaoClip"):
            clip = self.callbacks.takeXiaoClip()
            if clip is not None and 1 <= len(clip) <= 12:
                turn["clip"] = [bytes(frame) for frame in clip]
                turn["local_jpeg"] = turn["clip"][0]
        if not turn.get("local_jpeg") and hasattr(self.callbacks, "takeXiaoTrack"):
            track = self.callbacks.takeXiaoTrack()
            if track and re.fullmatch(r"radio:[0-9]{1,2}", str(track)) and int(str(track)[6:]) < RADIO_COUNT:
                turn["radio"] = int(str(track)[6:])
            elif track and str(track).startswith("study:") and 6 < len(str(track)) <= 600:
                turn["study"] = str(track)[6:]
            elif track and re.fullmatch(r"[a-f0-9-]{36}", str(track)):
                turn["picked_track"] = str(track)
        self.current_turn = turn
        if hasattr(self.callbacks, "sentText"):
            self.callbacks.sentText("", self.connection_epoch)
        self.finish_task = None
        self.status("小智正在听…")
        return note_id

    def feed(self, identifier, data):
        turn = self.current_turn
        if turn is None or turn["identifier"] != identifier:
            return False
        if turn["ended"] or not data:
            return True
        end = bool(data[0])
        chunk = data[1:]
        if chunk and not turn["error"]:
            try:
                pcm = decode_adpcm(chunk, turn["decoder"])
                if len(pcm):
                    turn["payload"].extend(pcm)
            except Exception:
                turn["error"] = "录音无效或超过 30 秒，请重新按住 OK 说话"
                self.status(turn["error"])
        if end:
            turn["ended"] = True
            self.finish_task = asyncio.create_task(self._finish(turn))
        return True

    def cancel(self, identifier):
        turn = self.current_turn
        if turn is None or turn["identifier"] != identifier:
            return False
        turn["ended"] = True
        if self.finish_task is not None and not self.finish_task.done():
            self.finish_task.cancel()
        self.status("等待小智对话")
        return True

    def picture_enabled(self):
        return bool(getattr(self.callbacks, "xiaoPictureSearch", lambda: False)())

    @staticmethod
    def _clock_reply(transcript):
        text = re.sub(r"^(?:小智[，, ]*)?(?:请问)?", "", transcript.strip(" ，。！？!?"))
        if text in ("几点了", "现在几点", "现在几点了", "现在是几点", "现在是几点了"):
            return time.strftime("现在是%H点%M分。")
        if text in ("今天几号", "今天几月几号", "今天是几月几号", "今天星期几"):
            now = time.localtime()
            return time.strftime("今天是%m月%d日，星期", now) + "一二三四五六日"[now.tm_wday] + "。"
        return None

    @staticmethod
    def _music_query(transcript):
        text = (transcript or "").strip(" ，。！？!?")
        if re.fullmatch(r"(?:请)?再放(?:一次|一遍)(?:音乐|歌曲|歌)(?:试试|吧)?", text):
            return ""
        if re.search(r"不要|不用|别|不想|停止|取消|然后|[。？]|图片|视频|怎么|为什么|能否|能不能|可以吗|会不会|不能|没有|歌词|介绍|推荐|讲解|暂停", text):
            return None
        text = re.sub(r"^(?:小智[，, ]*)?(?:请|麻烦)?(?:简单|随便|随机)?(?:帮我|给我|为我)?(?:随便|随机)?", "", text)
        text = re.sub(r"(?:给我听|听听|一下|吧|好吗|可以吗)+$", "", text)
        if re.fullmatch(r"(?:播放|放|来|发|发送|点播|听|我想听)(?:给我)?(?:一首|首|一个|个|一段|段|点|一些|一下|一曲)?(?:本地)?(?:音乐|歌|歌曲|乐曲)",text):
            return ""
        match = re.fullmatch(r"(?:播放|放一首|来一首|点播)(.{1,64})", text)
        if not match or re.search(r"[，,]|新闻|广播|故事|视频|语音|录音|播客|笑话|天气|电台|提醒|闹钟|电影", text):
            return None
        return re.sub(r"^(?:一首|一下|本地音乐|歌曲)+", "", match[1]).strip()

    @staticmethod
    def _no_music(transcript):
        return "没有收到可播放的音频，也没有搜到在线音乐。可以换一首歌名再试，或在手机选择本地音乐。"

    async def _online_music(self, query):
        """Find a public playable track: NetEase public search, then iTunes preview."""
        term = (query or "").strip()
        if not term:
            picks = ("陈奕迅 十年", "邓紫棋 泡沫", "周杰伦 晴天", "林俊杰 江南", "王菲 红豆", "毛不易 消愁")
            term = picks[time.time_ns() % len(picks)]
        headers = compact({"User-Agent": SEARCH_UA, "Accept": "application/json", "Referer": "https://music.163.com/"})
        try:
            url = "https://music.163.com/api/search/get/web?s=" + quote_plus(term) + "&type=1&limit=5&offset=0"
            response = json.loads(await asyncio.to_thread(self.network.http, "GET", url, headers, ""))
            if response.get("status") == 200:
                data = json.loads(response.get("body") or "{}")
                for song in ((data.get("result") or {}).get("songs") or [])[:5]:
                    sid = song.get("id")
                    name = str(song.get("name") or "").strip()
                    if not sid or not name:
                        continue
                    artists = "、".join(str(a.get("name") or "") for a in (song.get("artists") or [])[:2] if a.get("name"))
                    return ("https://music.163.com/song/media/outer/url?id=%s.mp3" % sid, name, artists or "网易云音乐")
        except Exception:
            pass
        try:
            url = ("https://itunes.apple.com/search?term=" + quote_plus(term)
                   + "&media=music&entity=song&limit=8&country=us")
            response = json.loads(await asyncio.to_thread(self.network.http, "GET", url,
                                                             {"User-Agent": SEARCH_UA, "Accept": "application/json"}, ""))
            if response.get("status") == 200:
                data = json.loads(response.get("body") or "{}")
                for row in data.get("results") or []:
                    link = str(row.get("previewUrl") or "")
                    name = str(row.get("trackName") or "").strip()
                    artist = str(row.get("artistName") or "").strip()
                    if link.startswith("https://") and ".itunes.apple.com/" in link and name:
                        return (link, name, artist)
        except Exception:
            pass
        return None

    def _track(self, transcript):
        query = self._music_query(transcript)
        if query is None:
            return None
        try:
            token = str(self.callbacks.xiaoLocalTrack(query) or "")
            if re.fullmatch(r"[a-f0-9-]{36}", token):
                return "local-track:" + token
        except Exception:
            pass
        return None

    async def _find_once(self, turn, query):
        async def find():
            self.status("手机正在查找图片…")
            try:
                return await asyncio.wait_for(self._picture_search(query), 9)
            except Exception:
                return None
        if "picture_search" not in turn:
            turn["picture_search"] = asyncio.create_task(find())
        jpeg = await asyncio.shield(turn["picture_search"])
        if self.current_turn is turn and jpeg:
            turn["local_jpeg"] = jpeg
            self.sources("图片来源：必应图片搜索")
            return jpeg
        return None

    async def _picture_search(self, query):
        headers = compact({"User-Agent": SEARCH_UA, "Accept": "text/html", "Accept-Language": "zh-CN"})
        pages = []
        for site in ("https://www.bing.com/images/search?adlt=strict&count=16&mkt=zh-CN&q=",
                     "https://cn.bing.com/images/search?adlt=strict&count=16&q="):
            try:
                response = json.loads(await asyncio.to_thread(self.network.http, "GET",
                                                              site + quote_plus(query), headers, ""))
            except Exception:
                continue
            if response.get("status") == 200 and response.get("body"):
                pages.append(response.get("body"))
                if list(xiao_media.thumbnails(response.get("body"), 1)):
                    break
        async def fetch(thumb, link):
            try:
                if thumb:
                    jpeg = await asyncio.to_thread(getattr(self.callbacks, "xiaoBingImage", self.callbacks.xiaoImage), link)
                else:
                    jpeg = await asyncio.to_thread(self.callbacks.xiaoImage, link)
                if jpeg:
                    return bytes(jpeg)
            except Exception:
                return None
        for page in pages:
            links = [(True, u) for u in xiao_media.thumbnails(page, 5)]
            if not links:
                links = [(False, u) for u in xiao_media.originals(page, 4)]
            tasks = [asyncio.create_task(fetch(thumb, url)) for thumb, url in links]
            try:
                for completed in asyncio.as_completed(tasks):
                    jpeg = await completed
                    if jpeg:
                        return jpeg
            finally:
                for task in tasks:
                    task.cancel()
        return None

    def _publish_radio(self, turn, transcript, index):
        self.radio_station = 0 if index not in range(RADIO_COUNT) else index
        turn["media"] = {"audio": "radio:" + str(self.radio_station)}
        labels = ("新闻广播 · 中国之声", "财经广播 · 经济之声", "音乐广播 · 音乐之声", "经典音乐广播") + EXTRA_STATIONS
        self._publish(turn, transcript, "网络广播 · " + labels[self.radio_station])
        note = turn["note_id"]
        self.reply_texts[note] = self.reply_texts[note+"-r"] = "电台暂时无法播放，请稍后重试。"

    @staticmethod
    def _radio_index(text, current=None):
        text = re.sub(r"^(?:小智[，, ]*)?(?:请)?(?:帮我|给我)?", "", text.strip(" ，。！？!?"))
        if re.fullmatch(r"(?:换|切|换一下|切一下|切换|换一个|换个|下一|下个)?(?:台|频道|电台|广播)", text):
            cur = 0 if current not in range(RADIO_COUNT) else current
            return (cur + 1) % RADIO_COUNT
        words = r"(?:播放|收听|打开|听|我想听|切到|换到|放|来点|来个|来段|来一段|开启)"
        tail = r"(?:吧|一下)?"
        stations = r"(?:中国之声|新闻广播|经济之声|财经广播|音乐之声|音乐广播|经典音乐广播|经典音乐|" + "|".join(EXTRA_STATIONS) + ")"
        radio = r"(?:网络)?(?:收音机|广播|电台)"
        if re.fullmatch(words + r"(?:一下)?" + radio + r"(?:[，,、 ]*" + stations + r")?" + tail, text):
            return _station_of(text)
        if re.fullmatch(words + r"(?:一下)?(?:网络)?" + stations + r"(?:广播|电台|收音机)?" + tail, text):
            return _station_of(text)
        return None

    def _publish_track(self, turn, transcript, token):
        title = str(getattr(self.callbacks, "trackTitle", lambda _: "")(token) or "")
        turn["media"] = {"audio": "local-track:" + token}
        self._publish(turn, transcript, "本地音乐 · " + (title[:80] or "已选择"))
        note = turn["note_id"]
        self.reply_texts[note] = self.reply_texts[note+"-r"] = "本地音乐播放失败，请检查文件或重新选择。"

    async def _finish(self, turn):
        try:
            await self._finish_impl(turn)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            if self.current_turn is turn:
                self._store_reply(turn, "手机处理回复失败，请检查伴侣连接。")
                self.log("reply processing failed: " + type(exc).__name__)
        finally:
            turn["payload"] = b""

    async def _finish_impl(self, turn):
        if self.current_turn is not turn:
            return
        if turn.get("local_jpeg"):
            turn["payload"] = b""
            self._publish(turn, "", turn.get("local_title") or ("手机视频预览" if turn.get("clip") else "手机图片"))
            return
        if "study" in turn or "radio" in turn:
            turn["payload"] = b""
            if "study" in turn:
                self._publish(turn, "学习卡片", turn["study"])
            else:
                self._publish_radio(turn, "手机选择电台", turn["radio"])
            return
        if turn.get("picked_track"):
            turn["payload"] = b""
            self._heard(turn, "已收到手机点歌请求")
            self._publish_track(turn, "", turn["picked_track"])
            return
        try:
            await self._finish_cloud(turn)
        finally:
            turn["payload"] = b""

    async def _finish_cloud(self, turn):
        pcm = bytes(turn["payload"])
        error = turn["error"]
        if not error and len(pcm) < 320:
            error = "录音无效或超过 30 秒，请重新按住 OK 说话"
        if error:
            if self.current_turn is turn:
                self._store_reply(turn, error)
            return
        self.status("小智正在思考…")
        try:
            transcript, reply = await self.converse(pcm)
        except asyncio.CancelledError:
            raise
        except XiaoBindError as bind:
            if self.current_turn is turn:
                self._store_reply(turn, str(bind))
            return
        except Exception as failure:
            message = str(failure) if isinstance(failure, XiaoError) else "小智暂时不可用，请稍后重试"
            if self.current_turn is turn:
                self.status(message[:60])
                self._store_reply(turn, message)
            return
        if self.current_turn is not turn:
            return
        media = turn.setdefault("media", {})
        if "radio" in turn:
            self._publish_radio(turn, transcript, turn["radio"])
            return
        if str(media.get("audio", "")).startswith("local-track:"):
            self._publish_track(turn, transcript, media["audio"][12:])
            return
        reply = xiao_media.parse(reply, media)
        music_query = self._music_query(transcript)
        if music_query is not None:
            if media.get("audio"):
                reply = "收到音乐音频。"
            else:
                self.status("正在搜索在线音乐…")
                online = None
                try:
                    online = await asyncio.wait_for(self._online_music(music_query), 8)
                except Exception:
                    online = None
                if online and self.current_turn is turn:
                    media["audio"] = online[0]
                    reply = "正在播放 " + ((online[2] + "的") if online[2] else "") + online[1]
                elif self.current_turn is turn:
                    reply = self._no_music(transcript)
        if not turn.get("local_jpeg") and hasattr(self.callbacks, "xiaoVideoClip"):
            video = re.search(r"https://[^\s<>\]()]+\.(?:mp4|webm|m4v)(?:\?[^\s<>\]()]*)?", reply, re.I)
            if video:
                self.status("正在准备视频预览…")
                try:
                    frames = await asyncio.wait_for(asyncio.to_thread(
                        self.callbacks.xiaoVideoClip, video.group(0)), 20)
                    clip = [bytes(frame) for frame in (frames or [])][:12]
                    if clip and self.current_turn is turn:
                        turn["clip"] = clip
                        turn["local_jpeg"] = clip[0]
                        reply = "视频预览"
                except Exception:
                    pass
        query = xiao_media.picture_query(transcript)
        if turn.get("prefetch") and not turn["prefetch"].done():
            await turn["prefetch"]
            if self.current_turn is not turn:
                return
        if turn.get("picture_search") and not turn.get("local_jpeg"):
            await self._find_once(turn, query)
            if self.current_turn is not turn:
                return
        if turn.get("local_jpeg") and not query:
            reply = "视频已自动播放。" if turn.get("clip") else "图片已准备好。"
        if query == "" and not media and not turn.get("local_jpeg"):
            reply = "想看什么图片？请说，例如，找一张熊猫图片。"
        if media.get("image") and not query and not turn.get("local_jpeg") and hasattr(self.callbacks, "xiaoImage"):
            turn["jpeg"] = asyncio.create_task(asyncio.to_thread(self.callbacks.xiaoImage, media["image"]))
            async def preview():
                try:
                    data = await turn["jpeg"]
                    if data and self.current_turn is turn and hasattr(self.callbacks, "previewPicture"):
                        self.callbacks.previewPicture(bytes(data), self.connection_epoch)
                except Exception:
                    pass
            turn["preview"] = asyncio.create_task(preview())
        if query and not media.get("audio"):
            if media.get("image") and not turn.get("local_jpeg") and hasattr(self.callbacks, "xiaoImage"):
                try:
                    data = await asyncio.wait_for(asyncio.to_thread(
                        self.callbacks.xiaoImage, media["image"]), 10)
                    if data:
                        turn["local_jpeg"] = bytes(data)
                except Exception:
                    pass
                if not turn.get("local_jpeg"):
                    media.pop("image", None)
            if self.current_turn is not turn:
                return
            if not turn.get("local_jpeg") and not turn.get("picture_search") and self.picture_enabled():
                await self._find_once(turn, query)
            if self.current_turn is not turn:
                return
            if turn.get("local_jpeg"):
                reply = query + "的图片"
            elif (getattr(self.callbacks, "xiaoMusePictures", lambda: False)()
                    and hasattr(self, "muse_picture") and not turn.get("forwarded")):
                turn["forwarded"] = True
                self.status("小智未取得图片，本次录音转给 Muse…")
                try:
                    jpeg = await asyncio.wait_for(self.muse_picture(turn, pcm), 32)
                except Exception:
                    jpeg = None
                if self.current_turn is not turn:
                    return
                if jpeg:
                    turn["local_jpeg"] = jpeg
                    reply = "Muse 返回了" + query + "的图片。"
                    self.sources("本次图片来自 Muse，下一轮继续使用小智")
                else:
                    reply = "未取得图片，请确认 Muse 在线或换一个关键词。"
            elif self.picture_enabled():
                reply = "手机没找到可用图片，请换关键词或在手机上选图。"
            else:
                reply = "小智没有返回图片。请在手机端开启必应图片搜索，或直接选图。"
        self._publish(turn, transcript, reply)

    def _heard(self, turn, transcript):
        # The ESP32 polls /chat/history while the model is still thinking.
        # Publish one user row now so it can leave the "sending" caption.
        if not transcript or turn is not self.current_turn:
            return
        history = turn["history"]
        if history["rows"]:
            return
        self._append_row(history, {
            "event_name":"message.user", "message_id":turn["note_id"],
            "display_text":transcript, "display_text_ready":True, "reply_to_message_id":"",
        })

    def _publish(self, turn, transcript, reply):
        media = turn.get("media", {})
        history = turn["history"]
        self._heard(turn, transcript)
        reply_id = turn["note_id"] + "-r"
        if hasattr(self.callbacks, "inbox"):
            try:
                url = media.get("audio", "")
                if url.startswith("radio:"):
                    url = ""
                video = re.search(r"https://[^\s<>\]()]+" + r"\.(?:mp4|webm|m4v)(?:\?[^\s<>\]()]*)?", reply, re.I)
                self.callbacks.inbox("小智", transcript, reply, video[0] if video else url,
                                     None, bool(video), self.connection_epoch)
            except Exception:
                pass
        self._append_row(history, {
            "event_name": "message.assistant",
            "message_id": reply_id,
            "display_text": reply,
            "display_text_ready": True,
            "reply_to_message_id": turn["note_id"],
        })
        if media.get("image") or turn.get("local_jpeg"):
            row = history["rows"][-1]
            # Image IDs must differ across turns, even when both histories start at 1.
            row["seq"] = (1 << 48) + turn["identifier"] * 4 + row["seq"]
            if turn.get("clip"):
                row["seq"] = (0x15a << 40) | (len(turn["clip"]) << 32) | (row["seq"] & 0xffffffff)
            row["image"] = True
            turn["image_seq"] = row["seq"]
        if turn.get("local_jpeg") and hasattr(self.callbacks, "previewPicture"):
            try:
                self.callbacks.previewPicture(turn["local_jpeg"], self.connection_epoch)
            except Exception:
                pass
        self.reply_texts[reply_id] = reply
        self.reply_texts[turn["note_id"]] = reply
        if hasattr(self.callbacks, "xiaoReplyText"):
            self.callbacks.xiaoReplyText(reply, self.connection_epoch)
        self.status("图片已准备，等待板子请求" if turn.get("image_seq") else "小智已回复 · 可在 Passport 上翻阅")

    def _store_reply(self, turn, text):
        history = turn["history"]
        if any(r["event_name"] == "message.assistant" for r in history["rows"]):
            return
        reply_id = turn["note_id"] + "-r"
        self._append_row(history, {
            "event_name": "message.assistant",
            "message_id": reply_id,
            "display_text": text,
            "display_text_ready": True,
            "reply_to_message_id": turn["note_id"],
        })
        self.reply_texts[reply_id] = text
        self.reply_texts[turn["note_id"]] = text
        if hasattr(self.callbacks, "xiaoReplyText"):
            self.callbacks.xiaoReplyText(text, self.connection_epoch)

    def active_note(self):
        return self.current_turn["note_id"] if self.current_turn else ""

    def history_page(self, path):
        note = self.active_note()
        history = self.histories.get(note)
        query = parse_qs(urlsplit(path).query)
        if history is None:
            rows = []
            payload = {"ok": True, "result": {"chat_events": rows, "agent_busy": False}}
            return compact(payload).encode()
        if "after_seq" not in query:
            rows = [{"seq": history["mark"], "event_name": "marker"}]
        else:
            try:
                after = int(query["after_seq"][0])
            except (ValueError, IndexError):
                after = 0
            rows = []
            for row in history["rows"]:
                if row["seq"] <= after:
                    continue
                if row["event_name"] == "message.assistant" and not row.get("display_text_ready"):
                    break
                visible = {key: value for key, value in row.items() if key != "reader_text"}
                rows = [visible]
                break
        busy = bool(self.finish_task and not self.finish_task.done())
        payload = {"ok": True, "result": {"chat_events": rows, "agent_busy": busy}}
        return compact(payload).encode()

    def owns_reader(self, path):
        query = parse_qs(urlsplit(path).query)
        note = query.get("note", [""])[0]
        return note.startswith(PREFIX) and note in self.histories

    def reader_page(self, path):
        query = parse_qs(urlsplit(path).query)
        note = query.get("note", [""])[0]
        history = self.histories.get(note)
        if history is None:
            return b'{"ok":false}'
        cols = max(1, min(12, int(query.get("cols", [12])[0])))
        lines = max(1, min(7, int(query.get("lines", [6])[0])))
        users, replies, reply_starts = [], [], {}
        reply_length = 0
        ready = True
        for row in history["rows"]:
            if row["event_name"] == "message.user" and row["message_id"] == note:
                text = (row.get("display_text") or "").split("\n[file:", 1)[0].strip()
                if text and text != "[Voice note]":
                    users.append(text)
            elif row["event_name"] == "message.assistant":
                text = row.get("display_text") or ""
                ready &= bool(row.get("display_text_ready"))
                if row.get("display_text_ready") and text:
                    reply_starts[row["message_id"]] = reply_length + (2 if replies else 0)
                    reply_length = reply_starts[row["message_id"]] + len(text)
                    replies.append(text)
        user_pages = wrap_pages(users[0] if users else "", cols, lines)
        reply_text = "\n\n".join(replies).encode("utf-8")
        truncated = len(reply_text) > TEXT_LIMIT
        reply_pages, starts = wrap_page_layout(
            reply_text[:TEXT_LIMIT].decode("utf-8", errors="ignore"), cols, lines)
        pages = user_pages + reply_pages
        try:
            selected = int(query.get("page", [-1])[0])
        except (ValueError, IndexError):
            selected = -1
        if query.get("message") and query.get("offset"):
            message = query["message"][0]
            try:
                offset = int(query["offset"][0])
            except ValueError:
                offset = -1
            if message not in reply_starts or offset < 0:
                return b'{"ok":false}'
            source = reply_starts[message] + offset
            selected = len(user_pages) + max(
                (i for i, start in enumerate(starts) if start <= source), default=0)
        elif selected < 0:
            selected = len(user_pages) if reply_pages else 0
        selected = max(0, min(len(pages) - 1, selected)) if pages else 0
        is_reply = selected >= len(user_pages)
        offset = len(user_pages) if is_reply else 0
        result = {
            "ok": True, "page": selected, "pages": len(pages),
            "role": "assistant" if is_reply else "user",
            "role_page": selected - offset + 1 if pages else 0,
            "role_pages": len(reply_pages) if is_reply else len(user_pages),
            "text": pages[selected] if pages else "",
            "truncated": truncated, "ready": bool(reply_pages and ready),
        }
        return compact(result).encode()

    def speech_audio(self, note, message=""):
        turn = self.current_turn
        if turn and note == turn["note_id"] and message in ("", note + "-r"):
            return turn.get("media", {}).get("audio")
        return None

    def speech_text(self, note, message=""):
        if not str(note).startswith(PREFIX):
            return None
        text = self.reply_texts.get(message) or self.reply_texts.get(note)
        return text if text else "。"

    def shutdown(self):
        self.stopping = True
        if self.finish_task is not None and not self.finish_task.done():
            self.finish_task.cancel()
        channel, self.channel = self.channel, None
        if channel is not None:
            try:
                channel.close()
            except Exception:
                pass


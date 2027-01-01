package ai.muse.passport;

import java.util.Locale;

/** Curated public CCTV / satellite / cartoon channels, verified 2026-12-30; Phoenix 中文台/资讯台 re-sourced and verified 2027-01-01; HBO channels verified 2027-01-01 on phone. */
final class TvLive {
    static final int CCTV = 0, SATELLITE = 1, WORLD = 2, HBO = 3;
    static final String[] NAMES = {
        "CCTV-1 综合",
        "CCTV-2 财经",
        "CCTV-3 综艺",
        "CCTV-4 中文国际",
        "CCTV-5 体育",
        "CCTV-5+ 体育赛事",
        "CCTV-6 电影",
        "CCTV-7 国防军事",
        "CCTV-8 电视剧",
        "CCTV-9 纪录",
        "CCTV-10 科教",
        "CCTV-11 戏曲",
        "CCTV-12 社会与法",
        "CCTV-13 新闻",
        "CCTV-14 少儿",
        "CCTV-15 音乐",
        "CCTV-16 奥林匹克",
        "CCTV-17 农业农村",
        "北京卫视",
        "湖南卫视",
        "浙江卫视",
        "东方卫视",
        "江苏卫视",
        "安徽卫视",
        "山东卫视",
        "湖北卫视",
        "广东卫视",
        "深圳卫视",
        "四川卫视",
        "河南卫视",
        "江西卫视",
        "天津卫视",
        "重庆卫视",
        "东南卫视",
        "黑龙江卫视",
        "辽宁卫视",
        "吉林卫视",
        "河北卫视",
        "山西卫视",
        "陕西卫视",
        "甘肃卫视",
        "贵州卫视",
        "云南卫视",
        "广西卫视",
        "海南卫视",
        "宁夏卫视",
        "青海卫视",
        "新疆卫视",
        "西藏卫视",
        "内蒙古卫视",
        "兵团卫视",
        "延边卫视",
        "金鹰卡通",
        "凤凰卫视中文台",
        "新加坡 CNA 新闻",
        "CNA 纪录频道",
        "NHK WORLD-JAPAN",
        "凤凰卫视资讯台",
        "凤凰卫视香港台",
        "HBO",
        "HBO 2",
        "卫视中文台",
    };
    /** Primary URL first, then public fallbacks. */
    static final String[][] URLS = {
        {"http://116.77.33.98:44330/tsfile/live/0001_1.m3u8?key=txiptv&playlive=0&authid=0"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-2-HQ/G_CCTV-2-HQ.m3u8"},
        {"http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-3-HQ/G_CCTV-3-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-4-HQ/G_CCTV-4-HQ.m3u8"},
        {"http://222.223.41.27:8888/hls/5/index.m3u8"},
        {"http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-5PLUS/G_CCTV-5PLUS.m3u8"},
        {"http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-6-HQ/G_CCTV-6-HQ.m3u8"},
        {"http://8.138.7.223/so/tool/live/20261201111447_00006.m3u8"},
        {"http://121.57.88.206:898/hls/8/index.m3u8"},
        {"http://218.104.239.114:9901/tsfile/live/0009_1.m3u8?key=txiptv&playlive=1&authid=0"},
        {"http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-10-HQ/G_CCTV-10-HQ.m3u8"},
        {"http://59.172.112.202:8000/hls/11/index.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-12-HQ/G_CCTV-12-HQ.m3u8"},
        {"https://event.pull.hebtv.com/jishi/cp1.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-14-HQ/G_CCTV-14-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-15-HQ/G_CCTV-15-HQ.m3u8"},
        {"http://27.129.145.110:4433/hls/16/index.m3u8", "http://116.77.33.98:44330/tsfile/live/0017_1.m3u8?key=txiptv&playlive=0&authid=0", "http://219.147.245.238:25480/newlive/live/hls/107/live.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-17-HQ/G_CCTV-17-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_BEIJING-HQ/G_BEIJING-HQ.m3u8"},
        {"http://218.77.84.102:85/tsfile/live/145/2001_1.m3u8?key=txiptv"},
        {"https://ali-xwl.cztv.com/live/channel011080Pnew.m3u8"},
        {"http://124.90.45.52:9901/tsfile/live/0107_1.m3u8?key=txiptv&playlive=1&authid=0"},
        {"http://124.228.160.201:9901/tsfile/live/0127_1.m3u8?key=txiptv&playlive=1&authid=0"},
        {"http://27.129.145.110:4433/hls/26/index.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_SHANDONG-HQ/G_SHANDONG-HQ.m3u8"},
        {"http://221.14.142.118:9003/hls/32/index.m3u8", "http://101.35.240.114:88/live.php?id=湖北卫视"},
        {"http://222.90.21.30:9901/hls/22/index.m3u8"},
        {"http://124.228.160.201:9901/tsfile/live/0126_1.m3u8?key=txiptv&playlive=1&authid=0"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_SICHUAN-HQ/G_SICHUAN-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_HENAN-HQ/G_HENAN-HQ.m3u8"},
        {"http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_JIANGXI-HQ/G_JIANGXI-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_TIANJIN-HQ/G_TIANJIN-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CHONGQING-HQ/G_CHONGQING-HQ.m3u8"},
        {"http://live.zohi.tv/video/s10001-fztv-3/index.m3u8"},
        {"http://36.136.38.87:9901/tsfile/live/0143_1.m3u8?key=txiptv&playlive=1&authid=0"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_LIAONING-HQ/G_LIAONING-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_JILIN-HQ/G_JILIN-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_HEBEI-HQ/G_HEBEI-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_SHANXI-HQ/G_SHANXI-HQ.m3u8"},
        {"http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_SHANXI-HQ/G_SHANXI-HQ.m3u8", "http://101.35.240.114:88/live.php?id=陕西卫视"},
        {"http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_GANSU-HQ/G_GANSU-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_GUIZHOU-HQ/G_GUIZHOU-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_YUNNAN-HQ/G_YUNNAN-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_GUANGXI-HQ/G_GUANGXI-HQ.m3u8"},
        {"https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_HAINAN-HQ/G_HAINAN-HQ.m3u8"},
        {"http://120.198.86.186:9901/tsfile/live/1088_1.m3u8?key=txiptv&playlive=1&authid=0"},
        {"http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_QINGHAI/G_QINGHAI.m3u8"},
        {"http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_XINJIANG/G_XINJIANG.m3u8"},
        {"http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_XIZANG/G_XIZANG.m3u8"},
        {"http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_NEIMENGGU/G_NEIMENGGU.m3u8"},
        {"http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_BINGTUAN/G_BINGTUAN.m3u8"},
        {"https://srs.iyb983.cn/video/CYS/index.m3u8"},
        {"http://124.228.160.201:9901/tsfile/live/0011_1.m3u8?key=txiptv&playlive=1&authid=0"},
        {"https://cdn5.163189.xyz/163189/fhzw?ext=.m3u8","https://cdn.qd.je/163189/fhzw?ext=.m3u8","http://218.104.239.114:9901/tsfile/live/1013_1.m3u8","http://120.238.84.45:9901/tsfile/live/1007_1.m3u8?key=txiptv&playlive=1&authid=0"},
        {"https://d2e1asnsl7br7b.cloudfront.net/7782e205e72f43aeb4a48ec97f66ebbe/index.m3u8", "https://mumt05.tangotv.in/87NeALx2CNA/index.m3u8"},
        {"https://amg01082-cna-amg01082c1-rlaxx-us-11304.playouts.now.amagi.tv/playlist.m3u8", "https://amg01082-cna-amg01082c1-vidaa-gb-7580.playouts.now.amagi.tv/playlist.m3u8"},
        {"https://masterpl.hls.nhkworld.jp/hls/w/live/smarttv.m3u8", "https://media-osa.hls.nhkworld.jp/hls/w/live/master.m3u8", "https://media-tyo.hls.nhkworld.jp/hls/w/live/master.m3u8"},
        {"https://cdn5.163189.xyz/163189/fhzx?ext=.m3u8","https://cdn.qd.je/163189/fhzx?ext=.m3u8","http://120.237.39.10:9901/tsfile/live/1036_1.m3u8?key=txiptv&playlive=1&authid=0"},
        {"http://43.152.224.209/qctv.fengshows.cn/live/0701phk72.flv","http://103.38.82.178:5006/fengshows-hongkong.flv?live=1"},
        {"http://tvsen7.aynascope.net/hbo/index.m3u8", "http://15.204.246.24:8080/HBOHD/index.m3u8"},
        {"http://tvsen7.aynascope.net/hbo2/index.m3u8", "http://15.204.246.24:8080/HBO2HD/index.m3u8"},
        {"https://cdn5.163189.xyz/163189/fhzw?ext=.m3u8","https://cdn.qd.je/163189/fhzw?ext=.m3u8","http://218.104.239.114:9901/tsfile/live/1013_1.m3u8","http://120.238.84.45:9901/tsfile/live/1007_1.m3u8?key=txiptv&playlive=1&authid=0"},
    };
    /** Channels whose CDN requires the AptvPlayer UA. */
    static final boolean[] NEEDS_UA = {
        false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, true, false, false, false, false, false, false, false, false, false, false, false, false, false, true, false, false, false, false, false, false, false, false, false, false, false, false, false,
        false,
        false,
        false,
        false,
        false,
        false,
        false,
        false,
        false,
    };
    static final int[] GROUP = {
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
        2,
        2,
        2,
        2,
        2,
        2,
        3,
        3,
        1,
    };
    static final int COUNT = NAMES.length;
    static final String UA = "AptvPlayer-UA";

    private TvLive() {}

    static int[] ofGroup(int group) {
        int n = 0;
        for (int g : GROUP) if (g == group) n++;
        int[] out = new int[n];
        int k = 0;
        for (int i = 0; i < COUNT; i++) if (GROUP[i] == group) out[k++] = i;
        return out;
    }

    private static int byNumber(int number, boolean plus) {
        for (int i = 0; i < COUNT; i++) {
            String s = NAMES[i];
            if (!s.startsWith("CCTV-")) continue;
            String rest = s.substring(5);
            if (plus) {
                if (rest.startsWith(number + "+")) return i;
            } else {
                int k = 0;
                while (k < rest.length() && Character.isDigit(rest.charAt(k))) k++;
                if (k > 0 && Integer.parseInt(rest.substring(0, k)) == number) return i;
            }
        }
        return -1;
    }

    private static int find(String name) {
        for (int i = 0; i < COUNT; i++) if (NAMES[i].equals(name)) return i;
        return -1;
    }

    /** Maps a spoken channel request to the channel index, or -1. */
    static int match(String text) {
        if (text == null) return -1;
        String t = text.toUpperCase(Locale.ROOT).replace(" ", "").replace("　", "");
        if(t.contains("HBO")){
            if(t.contains("2")||t.contains("二"))return find("HBO 2");
            return find("HBO");
        }
        if(t.contains("凤凰")||t.contains("鳳凰")){
            if(t.contains("香港"))return find("凤凰卫视香港台");
            return (t.contains("资讯")||t.contains("資訊"))?find("凤凰卫视资讯台"):find("凤凰卫视中文台");
        }
        if(t.contains("卫视中文")||t.contains("衛視中文"))return find("卫视中文台");
        if(t.contains("NHK"))return find("NHK WORLD-JAPAN");
        if(t.contains("CNA"))return find(t.contains("纪录")?"CNA 纪录频道":"新加坡 CNA 新闻");
        if (t.contains("5+") || t.contains("五加") || t.contains("体育赛事")) {
            int i = byNumber(5, true);
            if (i >= 0) return i;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("CCTV[-_]?(\\d{1,2})").matcher(t);
        if (m.find()) {
            try {
                int n = Integer.parseInt(m.group(1));
                if (n >= 1 && n <= 17) {
                    int i = byNumber(n, false);
                    if (i >= 0) return i;
                }
            } catch (NumberFormatException ignored) {}
        }
        if (t.contains("CGTN") || t.contains("中国国际电视台")) return find("CGTN 英语新闻");
        String[] names = {"北京","湖南","浙江","东方","江苏","安徽","山东","湖北","广东","深圳","四川","河南","江西","天津","重庆","东南","黑龙江","辽宁","吉林","河北","山西","陕西","甘肃","贵州","云南","广西","海南","宁夏","青海","新疆","西藏","内蒙古","兵团","延边"};
        for (String n : names) {
            if (t.contains(n + "卫视") || t.contains(n + "台")) {
                int i = find(n + "卫视");
                if (i >= 0) return i;
            }
        }
        if (t.contains("金鹰卡通") || t.contains("卡通")) return find("金鹰卡通");
        String[] cn = {"一","二","三","四","五","六","七","八","九","十","十一","十二","十三","十四","十五","十六","十七"};
        for (int i = cn.length - 1; i >= 0; i--) {
            if (t.contains(cn[i] + "套") || t.contains("中央" + cn[i] + "台") || t.contains("央视" + cn[i])) return byNumber(i + 1, false);
        }
        if (t.contains("新闻频道")) return byNumber(13, false);
        if (t.contains("财经") && t.contains("频道")) return byNumber(2, false);
        if (t.contains("中文国际")) return byNumber(4, false);
        if (t.contains("综合频道")) return byNumber(1, false);
        if (t.contains("农业农村")) return byNumber(17, false);
        if (t.contains("奥林匹克")) return byNumber(16, false);
        if (t.contains("国防军事")) return byNumber(7, false);
        if (t.contains("社会与法")) return byNumber(12, false);
        if (t.contains("戏曲")) return byNumber(11, false);
        if (t.contains("少儿")) return byNumber(14, false);
        if (t.contains("音乐频道")) return byNumber(15, false);
        if (t.contains("电影频道")) return byNumber(6, false);
        if (t.contains("纪录")) return byNumber(9, false);
        if (t.contains("科教")) return byNumber(10, false);
        if (t.contains("电视剧频道")) return byNumber(8, false);
        if (t.contains("综合") || t.contains("一套")) return byNumber(1, false);
        if (t.contains("二套")) return byNumber(2, false);
        if (t.contains("三套")) return byNumber(3, false);
        if (t.contains("四套")) return byNumber(4, false);
        if (t.contains("五套") || t.contains("体育")) return byNumber(5, false);
        if (t.contains("六套")) return byNumber(6, false);
        if (t.contains("七套")) return byNumber(7, false);
        if (t.contains("八套")) return byNumber(8, false);
        if (t.contains("九套")) return byNumber(9, false);
        if (t.contains("十套")) return byNumber(10, false);
        if (t.contains("十一套")) return byNumber(11, false);
        if (t.contains("十二套")) return byNumber(12, false);
        if (t.contains("十三套")) return byNumber(13, false);
        if (t.contains("十四套")) return byNumber(14, false);
        if (t.contains("十五套")) return byNumber(15, false);
        if (t.contains("十六套")) return byNumber(16, false);
        if (t.contains("十七套")) return byNumber(17, false);
        if (t.contains("央视") || t.contains("CCTV") || t.contains("电视")) return 0;
        return -1;
    }
}

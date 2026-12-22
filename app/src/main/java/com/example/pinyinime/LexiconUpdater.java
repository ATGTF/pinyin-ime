package com.example.pinyinime;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 词库联网更新:从开源词库(雾凇拼音 rime-ice,GitHub 公开仓库)下载 base/ext 两部,
 * 按与打包时完全相同的规则合并到内置词库之上,存成本地词库文件 dict_user.txt;
 * 输入法服务启动时优先加载它,不存在/损坏才回退到安装包内置的 dict.txt。
 * 规则:base 词频>=300 的新词(权重=min(词频*2,200 万));ext 词频是平的,
 * 2-3 字全收、4-6 字须 base 里也有(两源共识),统一权重 2 万;最后加手工热词补丁。
 */
public class LexiconUpdater {

    // 下载源按顺序试:jsdelivr CDN(大陆可达,已验文件完整) -> jsdelivr 备用节点
    // -> GitHub 原始地址(境外/代理环境兜底)。raw.githubusercontent.com 在大陆
    // 境内基本连不上,只用它更新必然失败(用户报障)
    private static final String[] BASE_URLS = {
            "https://cdn.jsdelivr.net/gh/iDvel/rime-ice@main/cn_dicts/base.dict.yaml",
            "https://fastly.jsdelivr.net/gh/iDvel/rime-ice@main/cn_dicts/base.dict.yaml",
            "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/base.dict.yaml",
    };
    private static final String[] EXT_URLS = {
            "https://cdn.jsdelivr.net/gh/iDvel/rime-ice@main/cn_dicts/ext.dict.yaml",
            "https://fastly.jsdelivr.net/gh/iDvel/rime-ice@main/cn_dicts/ext.dict.yaml",
            "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/ext.dict.yaml",
    };

    /** 手工热词补丁(上游词库暂时没有的):词 + 空格拼音 + 权重 */
    private static final String[][] PATCH = {
            {"特种兵旅游", "te zhong bing lv you", "900000"},
            {"低空经济", "di kong jing ji", "1200000"},
            {"预制菜", "yu zhi cai", "1200000"},
            {"科目三", "ke mu san", "900000"},
            {"银发经济", "yin fa jing ji", "900000"},
            {"班味", "ban wei", "600000"},
            {"绝绝子", "jue jue zi", "900000"},
            {"电子榨菜", "dian zi zha cai", "900000"},
            {"直播带货", "zhi bo dai huo", "1200000"},
            {"密室逃脱", "mi shi tao tuo", "900000"},
            {"雪糕刺客", "xue gao ci ke", "900000"},
            {"科技与狠活", "ke ji yu hen huo", "600000"},
            {"尊嘟假嘟", "zun du jia du", "600000"},
            {"人形机器人", "ren xing ji qi ren", "900000"},
            {"数字孪生", "shu zi luan sheng", "900000"},
            {"淄博烧烤", "zi bo shao kao", "900000"},
            {"哈基米", "ha ji mi", "600000"},
            {"选候", "xuan hou", "900000"},
            {"候选词", "hou xuan ci", "900000"},
    };

    /** 已有词提权(在他常打的领域里排序太靠后):词 -> 权重下限,与打包脚本一致 */
    private static final java.util.Map<String, Integer> BOOST = new java.util.HashMap<String, Integer>();
    static {
        BOOST.put("单字", 800000);
        BOOST.put("词库", 800000);
        BOOST.put("声母", 500000);
        BOOST.put("词组", 500000);
        BOOST.put("打字", 500000);
    }

    public interface Callback {
        void onProgress(String msg);
        void onDone(boolean ok, String msg);
    }

    /** 下载字节进度(给状态栏前台服务用):fileIndex 0=base 1=ext,total<0 表示未知 */
    public interface BytesListener {
        void onBytes(int fileIndex, long done, long total);
    }

    /** 同步执行更新(在调用方线程上跑,前台服务的工作线程用);进度走 cb/bl 两个回调 */
    public static void runUpdate(Context c, Callback cb, BytesListener bl) throws Exception {
        doUpdate(c, bl, cb);
    }

    public static File userDictFile(Context c) {
        return new File(c.getFilesDir(), "dict_user.txt");
    }

    public static boolean hasUserDict(Context c) {
        File f = userDictFile(c);
        return f.isFile() && f.length() > 1000000;
    }

    public static void removeUserDict(Context c) {
        File f = userDictFile(c);
        if (f.exists()) f.delete();
        c.getSharedPreferences("ime_prefs", Context.MODE_PRIVATE).edit()
                .remove("lex_count").remove("lex_time").apply();
    }

    public static void startUpdate(final Context c, final Callback cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            public void run() {
                try {
                    doUpdate(c, null, new Callback() {
                        public void onProgress(final String msg) {
                            main.post(new Runnable() {
                                public void run() { cb.onProgress(msg); }
                            });
                        }
                        public void onDone(boolean ok, String msg) { /* 内部不用 */ }
                    });
                    main.post(new Runnable() {
                        public void run() { cb.onDone(true, "词库更新完成"); }
                    });
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        public void run() {
                            cb.onDone(false, "更新失败:" + (e.getMessage() == null ? "网络异常" : e.getMessage()));
                        }
                    });
                }
            }
        }).start();
    }

    private static void doUpdate(Context c, BytesListener bl, Callback cb) throws Exception {
        // 层1:内置词库(原样保留),顺带收集已有词对与合法音节表
        cb.onProgress("正在读取内置词库…");
        List<String> ourLines = new ArrayList<String>();
        Set<String> ourPairs = new HashSet<String>();
        Set<String> syllables = new HashSet<String>();
        BufferedReader br = new BufferedReader(new InputStreamReader(
                c.getAssets().open("dict.txt"), "UTF-8"), 65536);
        String line;
        while ((line = br.readLine()) != null) {
            if (line.length() == 0) continue;
            String[] p = line.split("\t");
            if (p.length >= 4) {
                Integer boost = BOOST.get(p[0]);
                if (boost != null) {
                    int w;
                    try { w = Integer.parseInt(p[3]); } catch (Exception e) { w = 0; }
                    if (w < boost.intValue()) {
                        p[3] = String.valueOf(boost.intValue());
                        line = p[0] + "\t" + p[1] + "\t" + p[2] + "\t" + p[3];
                    }
                }
                ourPairs.add(p[0] + "\t" + p[1]);
                if (p[0].length() == 1) syllables.add(p[1]);
            }
            ourLines.add(line);
        }
        br.close();

        Map<String, String> added = new HashMap<String, String>();

        // 层2:base,词频>=300
        cb.onProgress("正在下载基础词库(约 17MB)…");
        Set<String> baseWords = new HashSet<String>();
        BufferedReader yr = downloadFirst(BASE_URLS, 0, bl);
        while ((line = yr.readLine()) != null) {
            if (line.startsWith("#") || line.indexOf('\t') < 0) continue;
            String[] p = line.split("\t");
            if (p.length < 3) continue;
            baseWords.add(p[0]);
            int w;
            try { w = Integer.parseInt(p[2].trim()); } catch (Exception e) { continue; }
            if (w >= 300) consider(added, ourPairs, syllables, p[0], p[1], Math.min(w * 2, 2000000));
        }
        yr.close();

        // 层3:ext,2-3 字全收,4-6 字须 base 也有
        cb.onProgress("正在下载扩展词库(约 12MB)…");
        yr = downloadFirst(EXT_URLS, 1, bl);
        while ((line = yr.readLine()) != null) {
            if (line.startsWith("#") || line.indexOf('\t') < 0) continue;
            String[] p = line.split("\t");
            if (p.length < 3) continue;
            int len = p[0].length();
            if (len <= 3 || (len <= 6 && baseWords.contains(p[0]))) {
                consider(added, ourPairs, syllables, p[0], p[1], 20000);
            }
        }
        yr.close();

        // 层4:手工热词补丁
        for (String[] patch : PATCH) {
            consider(added, ourPairs, syllables, patch[0], patch[1], Integer.parseInt(patch[2]));
        }

        // 写临时文件再改名,防写一半断电留下坏词库
        cb.onProgress("正在写入新词库…");
        File tmp = new File(c.getFilesDir(), "dict_user.txt.tmp");
        BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(tmp), "UTF-8"), 65536);
        for (String l : ourLines) { bw.write(l); bw.newLine(); }
        for (String l : added.values()) { bw.write(l); bw.newLine(); }
        bw.close();
        File dst = userDictFile(c);
        if (dst.exists() && !dst.delete()) throw new Exception("旧词库文件删除失败");
        if (!tmp.renameTo(dst)) throw new Exception("词库文件写入失败");

        SharedPreferences sp = c.getSharedPreferences("ime_prefs", Context.MODE_PRIVATE);
        sp.edit().putInt("lex_count", ourLines.size() + added.size())
                .putLong("lex_time", System.currentTimeMillis()).apply();
    }

    /** 按顺序试多个镜像源,第一个连通的用它;全失败抛最后一个异常 */
    private static BufferedReader downloadFirst(String[] urls, int fileIndex, BytesListener bl) throws Exception {
        Exception last = null;
        for (String u : urls) {
            try {
                return download(u, fileIndex, bl);
            } catch (Exception e) {
                last = e;
            }
        }
        throw last != null ? last : new Exception("下载失败");
    }

    private static BufferedReader download(String url, final int fileIndex, final BytesListener bl) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(60000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "PinyinIme");
        int code = conn.getResponseCode();
        if (code != 200) throw new Exception("下载失败(HTTP " + code + ")");
        InputStream in = conn.getInputStream();
        if (bl != null) {
            final long total = conn.getContentLengthLong();
            in = new java.io.FilterInputStream(in) {
                private long done = 0;
                public int read(byte[] b, int off, int len) throws java.io.IOException {
                    int n = super.read(b, off, len);
                    if (n > 0) { done += n; bl.onBytes(fileIndex, done, total); }
                    return n;
                }
                public int read() throws java.io.IOException {
                    int v = super.read();
                    if (v >= 0) { done++; bl.onBytes(fileIndex, done, total); }
                    return v;
                }
            };
        }
        return new BufferedReader(new InputStreamReader(in, "UTF-8"), 65536);
    }

    private static void consider(Map<String, String> added, Set<String> ourPairs,
                                 Set<String> syllables, String word, String spacedPinyin, int weight) {
        if (word == null || spacedPinyin == null) return;
        int n = word.length();
        if (n < 2 || n > 6) return;
        for (int i = 0; i < n; i++) {
            char ch = word.charAt(i);
            if (ch < '\u4e00' || ch > '\u9fff') return;
        }
        String[] syls = spacedPinyin.split(" ");
        if (syls.length != n) return;
        StringBuilder pyj = new StringBuilder();
        StringBuilder ini = new StringBuilder();
        for (String s : syls) {
            if (!syllables.contains(s)) return;
            pyj.append(s);
            ini.append(s.charAt(0));
        }
        String key = word + "\t" + pyj.toString();
        if (ourPairs.contains(key) || added.containsKey(key)) return;
        added.put(key, word + "\t" + pyj + "\t" + ini + "\t" + weight);
    }
}

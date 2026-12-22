package com.example.pinyinime;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 拼音引擎:全拼/简拼/模糊音(逐组开关)/T9 匹配 + 词语联想 + 连打逐词递进(前缀候选与切分)。
 * 纯逻辑,不依赖 Android,可在 JVM 上自测。
 * 词库行格式: 词 \t 全拼(无空格) \t 声母串 \t 权重
 *
 * 逐词递进:候选带 consumed 字段 = 选中时从 composing 头部切掉的字符数(按去分词符后的坐标计)。
 * 整串匹配 consumed = 输入全长;前缀词 consumed = 其拼音(T9 时为数字串)长度。
 * 排序:consumed 长者优先(整串最前),同 consumed 按 tier、权重;模糊融合(1.0.67 起):
 * 开了模糊组,模糊命中与精确同 tier 同池按权重混排,不再 2:1 交错分档,
 * 保证高频模糊词进首屏,不被精确候选埋掉。
 *
 * 分词符 ':composing 里出现时,第一段是强制分段边界。候选仍按整串生成,但会按段重排:
 * 正好覆盖第一段的、或整词且音节边界与分段点吻合的(如 xi'an 的西安)最优先;跨过分段点的部分词最后。
 * 选词切分走 cutComposing:切掉 consumed 个非分词符字符,切点处紧跟的分词符一并消除。
 */
public class PinyinEngine {

    // 模糊音分组位(逐组独立开关,设置页每组一个 key)
    public static final int FZ_ZH = 1;    // zh/z
    public static final int FZ_CH = 2;    // ch/c
    public static final int FZ_SH = 4;    // sh/s
    public static final int FZ_NL = 8;    // n/l
    public static final int FZ_IN = 16;   // in/ing
    public static final int FZ_EN = 32;   // en/eng
    public static final int FZ_AN = 64;   // an/ang
    public static final int FZ_FH = 128;  // f/h
    public static final int FZ_VU = 256;  // v/u(ü 与 u 不分:驴 lv 读成 lu 也能出)
    public static final int FZ_ALL = 0x1FF;

    public static class Cand {
        public final String word;
        public final int tier;
        public final int weight;
        /** 选中时从 composing 头部切掉的字符数(去分词符坐标;整串匹配=输入全长) */
        public final int consumed;
        /** 词的全拼(无空格);联想等无拼音场景为空串 */
        public final String full;
        Cand(String word, int tier, int weight) {
            this(word, tier, weight, 0, "");
        }
        Cand(String word, int tier, int weight, int consumed, String full) {
            this.word = word; this.tier = tier; this.weight = weight;
            this.consumed = consumed; this.full = full;
        }
    }

    // 词条存储(大厂式打包,1.0.150 改造):不再用平行 String 数组——37.9 万词条
    // 拆成 5 个 String 数组时光对象开销就近 200MB 堆,是 OOM 的根。
    // 改成一整块 byte 池 + int 偏移/长度表:词(UTF-8)、全拼、简拼、T9 串、
    // 简拼 T9 串全拼进同一 byte[],查询扫描走字节比较不实例化字符串,
    // 只有命中的候选才解码成 String。常驻内存从 ~200MB 降到 ~30MB。
    private static final int F_WORD = 0, F_FULL = 1, F_INI = 2, F_T9 = 3, F_IT9 = 4;
    private byte[] pool;
    private int[] offs; // offs[i*5+f] / lens[i*5+f]:第 i 条 f 字段在池中的位置
    private int[] lens;

    private String strAt(int f, int i) {
        int o = offs[i * 5 + f], l = lens[i * 5 + f];
        if (f == F_WORD) {
            try { return new String(pool, o, l, "UTF-8"); }
            catch (Exception e) { return ""; }
        }
        return new String(pool, o, l, java.nio.charset.StandardCharsets.ISO_8859_1);
    }
    private String wordAt(int i) { return strAt(F_WORD, i); }
    private String fullAt(int i) { return strAt(F_FULL, i); }
    private int fLen(int f, int i) { return lens[i * 5 + f]; }

    /** 池中第 i 条 f 字段与 s 逐字节相等(f 须为 ASCII 字段,s 须为 ASCII) */
    private boolean fEq(int f, int i, String s) {
        int o = offs[i * 5 + f], l = lens[i * 5 + f];
        if (l != s.length()) return false;
        for (int k = 0; k < l; k++) if (pool[o + k] != (byte) s.charAt(k)) return false;
        return true;
    }
    /** 池中第 i 条 f 字段以 s 开头 */
    private boolean fStartsWith(int f, int i, String s) {
        int o = offs[i * 5 + f], l = lens[i * 5 + f];
        if (l < s.length()) return false;
        for (int k = 0; k < s.length(); k++) if (pool[o + k] != (byte) s.charAt(k)) return false;
        return true;
    }
    /** s 以池中第 i 条 f 字段开头 */
    private boolean sStartsWithF(String s, int f, int i) {
        int o = offs[i * 5 + f], l = lens[i * 5 + f];
        if (s.length() < l) return false;
        for (int k = 0; k < l; k++) if ((byte) s.charAt(k) != pool[o + k]) return false;
        return true;
    }
    // 用户自造词(Service 层学到后灌进来):[词, 全拼, T9串];与词库同规则匹配,
    // 权重压过同档词库词——自己造的词就该在同档里最靠前
    private static final int USER_WEIGHT = 200000000;
    private volatile String[][] userWords = new String[0][];

    /** 灌入用户自造词(每项 [词, 全拼]);T9 串在这里算好 */
    public synchronized void setUserWords(java.util.List<String[]> wp) {
        String[][] arr = new String[wp.size()][];
        for (int i = 0; i < wp.size(); i++) {
            arr[i] = new String[]{wp.get(i)[0], wp.get(i)[1], toT9(wp.get(i)[1])};
        }
        userWords = arr;
    }

    /** 词的词库全拼(取第一个同名词条);不在词库返回 null */
    public synchronized String pinyinOf(String word) {
        if (word == null || size == 0) return null;
        for (int i = 0; i < size; i++) if (wordAt(i).equals(word)) return fullAt(i);
        return null;
    }

    /** 词+拼音是否已是词库词条(自造词晋升前查重用) */
    public synchronized boolean isDictWord(String word, String py) {
        if (word == null || py == null || size == 0) return false;
        for (int i = 0; i < size; i++) {
            if (wordAt(i).equals(word) && fEq(F_FULL, i, py)) return true;
        }
        return false;
    }
    private int[] weights;
    private int size = 0;
    private final Map<String, List<String>> assoc = new HashMap<String, List<String>>();
    private final Set<String> syllables = new HashSet<String>();
    private final Map<String, List<String>> t9Syllables = new HashMap<String, List<String>>();
    // 音节总权重(该音节全部单字条目权重之和),拼音候选列排序用
    private final Map<String, Integer> syllableWeights = new HashMap<String, Integer>();
    // 模糊归一化(大厂式缓存管理):只留当前 mask 的一份打包池 + 一份排序索引,
    // 不再按 mask 无限囤 String[]/HashMap(旧 canonCache/canonIndexCache 是
    // 第二个 OOM 源:查询路径里懒建 37.9 万条的 HashMap 索引)。
    // 换 mask 时整份重建、旧的直接丢;系统内存紧张(onTrimMemory)时也可丢弃重建。
    private byte[] canonPool;   // 每条 2 字段:0=归一全拼 1=归一简拼
    private int[] canonOffs;
    private int[] canonLens;
    private int canonPoolMask = -1;
    private int[] canonOrder;   // 按归一全拼字节序排好的词条下标(二分查找代替 HashMap 索引)
    private int canonOrderMask = -1;

    private String canonAt(int i) {
        int o = canonOffs[i * 2], l = canonLens[i * 2];
        return new String(canonPool, o, l, java.nio.charset.StandardCharsets.ISO_8859_1);
    }
    private boolean cEq(int i, String s) { // 归一全拼与 s 相等
        int o = canonOffs[i * 2], l = canonLens[i * 2];
        if (l != s.length()) return false;
        for (int k = 0; k < l; k++) if (canonPool[o + k] != (byte) s.charAt(k)) return false;
        return true;
    }
    private boolean cStartsWith(int i, String s) { // 归一全拼以 s 开头
        int o = canonOffs[i * 2], l = canonLens[i * 2];
        if (l < s.length()) return false;
        for (int k = 0; k < s.length(); k++) if (canonPool[o + k] != (byte) s.charAt(k)) return false;
        return true;
    }
    private boolean cInitStartsWith(int i, String s) { // 归一简拼以 s 开头
        int o = canonOffs[i * 2 + 1], l = canonLens[i * 2 + 1];
        if (l < s.length()) return false;
        for (int k = 0; k < s.length(); k++) if (canonPool[o + k] != (byte) s.charAt(k)) return false;
        return true;
    }
    private boolean sStartsWithC(String s, int i) { // s 以归一全拼开头
        int o = canonOffs[i * 2], l = canonLens[i * 2];
        if (s.length() < l) return false;
        for (int k = 0; k < l; k++) if ((byte) s.charAt(k) != canonPool[o + k]) return false;
        return true;
    }
    private int cLen(int i) { return canonLens[i * 2]; }

    private void ensureCanonPool(int mask) {
        if (canonPool != null && canonPoolMask == mask) return;
        byte[] buf = new byte[Math.max(1024, size * 14)];
        int bl = 0;
        int[] no = new int[size * 2];
        int[] nl = new int[size * 2];
        for (int i = 0; i < size; i++) {
            String cf = canon(fullAt(i), mask);
            String ci = canon(strAt(F_INI, i), mask);
            for (int f = 0; f < 2; f++) {
                String s = f == 0 ? cf : ci;
                int need = bl + s.length();
                if (need > buf.length) {
                    byte[] nb = new byte[Math.max(need, buf.length * 2)];
                    System.arraycopy(buf, 0, nb, 0, bl);
                    buf = nb;
                }
                no[i * 2 + f] = bl;
                nl[i * 2 + f] = s.length();
                for (int k = 0; k < s.length(); k++) buf[bl++] = (byte) s.charAt(k);
            }
        }
        canonPool = bl == buf.length ? buf : java.util.Arrays.copyOf(buf, bl);
        canonOffs = no;
        canonLens = nl;
        canonPoolMask = mask;
        canonOrder = null;
        canonOrderMask = -1;
    }

    private void ensureCanonOrder(int mask) {
        ensureCanonPool(mask);
        if (canonOrder != null && canonOrderMask == mask) return;
        Integer[] ord = new Integer[size];
        for (int i = 0; i < size; i++) ord[i] = Integer.valueOf(i);
        java.util.Arrays.sort(ord, new Comparator<Integer>() {
            public int compare(Integer a, Integer b) {
                int c = cmpCanon(a.intValue(), b.intValue());
                return c != 0 ? c : a.intValue() - b.intValue();
            }
        });
        int[] r = new int[size];
        for (int i = 0; i < size; i++) r[i] = ord[i].intValue();
        canonOrder = r;
        canonOrderMask = mask;
    }

    /** 两条归一全拼的字节序比较 */
    private int cmpCanon(int a, int b) {
        int oa = canonOffs[a * 2], la = canonLens[a * 2];
        int ob = canonOffs[b * 2], lb = canonLens[b * 2];
        int n = Math.min(la, lb);
        for (int k = 0; k < n; k++) {
            int d = (canonPool[oa + k] & 0xFF) - (canonPool[ob + k] & 0xFF);
            if (d != 0) return d;
        }
        return la - lb;
    }

    /** 归一全拼与查询键的字节序比较 */
    private int cmpCanonKey(int a, String key) {
        int oa = canonOffs[a * 2], la = canonLens[a * 2];
        int n = Math.min(la, key.length());
        for (int k = 0; k < n; k++) {
            int d = (canonPool[oa + k] & 0xFF) - key.charAt(k);
            if (d != 0) return d;
        }
        return la - key.length();
    }

    /** 归一索引查找:返回归一全拼 == key 的全部词条下标(升序),代替旧 HashMap 索引 */
    private List<Integer> canonLookup(String key, int mask) {
        ensureCanonOrder(mask);
        List<Integer> out = new ArrayList<Integer>();
        int lo = 0, hi = size - 1, first = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int c = cmpCanonKey(canonOrder[mid], key);
            if (c < 0) lo = mid + 1;
            else if (c > 0) hi = mid - 1;
            else { first = mid; hi = mid - 1; }
        }
        if (first < 0) return out;
        for (int p = first; p < size && cmpCanonKey(canonOrder[p], key) == 0; p++) {
            out.add(Integer.valueOf(canonOrder[p]));
        }
        Collections.sort(out);
        return out;
    }

    /** 丢弃可重建的缓存(系统内存紧张时由 Service 的 onTrimMemory 调;
     * 换词库的提交也走这里,t9PrefixBest 一并作废——它按旧词库的音节表懒建,
     * 不清的话热重载后解读会拿旧词库的前缀表(自查发现) */
    public synchronized void releaseCaches() {
        canonPool = null;
        canonOffs = null;
        canonLens = null;
        canonPoolMask = -1;
        canonOrder = null;
        canonOrderMask = -1;
        t9PrefixBest = null;
    }

    public boolean isLoaded() { return size > 0; }
    public int dictSize() { return size; }

    public void loadDict(BufferedReader r) throws IOException {
        List<String> w = new ArrayList<String>();
        List<String> f = new ArrayList<String>();
        List<String> ini = new ArrayList<String>();
        List<Integer> wt = new ArrayList<Integer>();
        // 去重保险:同一(词,拼音)只留权重最高的一条——不管词库文件来自内置、
        // App 内更新还是以后换源头,重复词都进不了引擎(用户要求)
        java.util.Map<String, Integer> pairIndex = new java.util.HashMap<String, Integer>();
        String line;
        while ((line = r.readLine()) != null) {
            if (line.length() == 0) continue;
            String[] p = line.split("\t");
            if (p.length < 4) continue;
            int weight;
            try { weight = Integer.parseInt(p[3]); } catch (NumberFormatException e) { weight = 0; }
            String key = p[0] + "\t" + p[1];
            Integer prev = pairIndex.get(key);
            if (prev != null) {
                if (weight > wt.get(prev.intValue())) {
                    ini.set(prev.intValue(), p[2]);
                    wt.set(prev.intValue(), weight);
                }
                continue;
            }
            pairIndex.put(key, Integer.valueOf(w.size()));
            w.add(p[0]); f.add(p[1]); ini.add(p[2]); wt.add(weight);
        }
        // 打包进本地结构,最后在锁内一次性提交(热重载时查询线程不会读到半截数据)
        int nSize = w.size();
        int[] nWeights = new int[nSize];
        int[] nOffs = new int[nSize * 5];
        int[] nLens = new int[nSize * 5];
        Set<String> nSy = new HashSet<String>();
        Map<String, Integer> nSw = new HashMap<String, Integer>();
        byte[] buf = new byte[Math.max(1024, nSize * 34)];
        int bl = 0;
        for (int i = 0; i < nSize; i++) {
            nWeights[i] = wt.get(i).intValue();
            String[] fields = new String[5];
            fields[F_WORD] = w.get(i);
            fields[F_FULL] = f.get(i);
            fields[F_INI] = ini.get(i);
            fields[F_T9] = toT9(fields[F_FULL]);
            fields[F_IT9] = toT9(fields[F_INI]);
            for (int fd = 0; fd < 5; fd++) {
                byte[] b;
                try { b = fields[fd].getBytes(fd == F_WORD ? "UTF-8" : "ISO-8859-1"); }
                catch (Exception e) { b = new byte[0]; }
                if (bl + b.length > buf.length) {
                    byte[] nb = new byte[Math.max(bl + b.length, buf.length * 2)];
                    System.arraycopy(buf, 0, nb, 0, bl);
                    buf = nb;
                }
                nOffs[i * 5 + fd] = bl;
                nLens[i * 5 + fd] = b.length;
                System.arraycopy(b, 0, buf, bl, b.length);
                bl += b.length;
            }
            if (fields[F_WORD].length() == 1) {
                nSy.add(fields[F_FULL]);
                Integer sw = nSw.get(fields[F_FULL]);
                nSw.put(fields[F_FULL], (sw == null ? 0 : sw) + nWeights[i]);
            }
        }
        byte[] nPool = bl == buf.length ? buf : java.util.Arrays.copyOf(buf, bl);
        synchronized (this) {
            size = nSize;
            pool = nPool;
            offs = nOffs;
            lens = nLens;
            weights = nWeights;
            syllables.clear();
            syllables.addAll(nSy);
            syllableWeights.clear();
            syllableWeights.putAll(nSw);
            t9Syllables.clear();
            for (String s : syllables) {
                String key = toT9(s);
                List<String> list = t9Syllables.get(key);
                if (list == null) { list = new ArrayList<String>(); t9Syllables.put(key, list); }
                list.add(s);
            }
            releaseCaches(); // 换词库后旧 mask 的归一池/索引全部作废
        }
    }

    // ===== 二进制快照(大厂式:词库预编译一次,之后启动直接灌入,免 11MB 文本解析) =====
    private static final int PACK_MAGIC = 0x50494D45; // "PIME"
    private static final int PACK_VERSION = 1;

    private static void writeInts(java.io.DataOutputStream d, int[] a) throws IOException {
        d.writeInt(a.length);
        for (int v : a) d.writeInt(v);
    }
    private static int[] readInts(java.io.DataInputStream d, int expect) throws IOException {
        int n = d.readInt();
        if (n != expect) throw new IOException("pack length mismatch");
        int[] a = new int[n];
        for (int i = 0; i < n; i++) a[i] = d.readInt();
        return a;
    }

    /** 把打包好的词库写成二进制快照;调用方负责在来源变化时作废它 */
    public synchronized void savePacked(java.io.OutputStream os) throws IOException {
        java.io.DataOutputStream d = new java.io.DataOutputStream(
                new java.io.BufferedOutputStream(os));
        d.writeInt(PACK_MAGIC);
        d.writeInt(PACK_VERSION);
        d.writeInt(size);
        d.writeInt(pool.length);
        d.write(pool);
        writeInts(d, offs);
        writeInts(d, lens);
        writeInts(d, weights);
        d.writeInt(syllables.size());
        for (String s : syllables) {
            d.writeUTF(s);
            Integer w = syllableWeights.get(s);
            d.writeInt(w == null ? 0 : w.intValue());
        }
        d.flush();
    }

    /** 读二进制快照:先全读进临时变量、校验通过才提交,坏快照抛异常、引擎保持原样 */
    public void loadPacked(java.io.InputStream is) throws IOException {
        java.io.DataInputStream d = new java.io.DataInputStream(
                new java.io.BufferedInputStream(is));
        if (d.readInt() != PACK_MAGIC) throw new IOException("bad pack magic");
        if (d.readInt() != PACK_VERSION) throw new IOException("bad pack version");
        int n = d.readInt();
        if (n <= 0 || n > 2000000) throw new IOException("bad pack size");
        int pl = d.readInt();
        if (pl <= 0 || pl > 200000000) throw new IOException("bad pack pool");
        byte[] p = new byte[pl];
        d.readFully(p);
        int[] o = readInts(d, n * 5);
        int[] l = readInts(d, n * 5);
        int[] w = readInts(d, n);
        int sc = d.readInt();
        if (sc < 0 || sc > 10000) throw new IOException("bad pack syllables");
        Set<String> sy = new HashSet<String>();
        Map<String, Integer> sw = new HashMap<String, Integer>();
        for (int i = 0; i < sc; i++) {
            String s = d.readUTF();
            sy.add(s);
            sw.put(s, Integer.valueOf(d.readInt()));
        }
        synchronized (this) {
            size = n;
            pool = p;
            offs = o;
            lens = l;
            weights = w;
            syllables.clear();
            syllables.addAll(sy);
            syllableWeights.clear();
            syllableWeights.putAll(sw);
            t9Syllables.clear();
            for (String s : syllables) {
                String key = toT9(s);
                List<String> list = t9Syllables.get(key);
                if (list == null) { list = new ArrayList<String>(); t9Syllables.put(key, list); }
                list.add(s);
            }
            releaseCaches();
        }
    }

    public synchronized void loadAssoc(BufferedReader r) throws IOException {
        String line;
        while ((line = r.readLine()) != null) {
            if (line.length() == 0) continue;
            String[] p = line.split("\t");
            if (p.length < 2) continue;
            List<String> list = new ArrayList<String>();
            for (String s : p[1].split(",")) {
                if (s.length() > 0) list.add(s);
            }
            if (!list.isEmpty()) assoc.put(p[0], list);
        }
    }

    /**
     * 模糊音归一化(按组生效):开着的组才归一化。
     * zh/ch/sh→z/c/s;-ang/-eng/-ing→-an/-en/-in;l→n(拼音里 l 只作声母);
     * h→f(zh/ch/sh 先处理,剩下的 h 只作声母)。输入与词条同走此函数再比,实现双向模糊。
     */
    public static String canon(String s, int mask) {
        if ((mask & FZ_ZH) != 0) s = s.replace("zh", "z");
        if ((mask & FZ_CH) != 0) s = s.replace("ch", "c");
        if ((mask & FZ_SH) != 0) s = s.replace("sh", "s");
        if ((mask & FZ_AN) != 0) s = s.replace("ang", "an");
        if ((mask & FZ_EN) != 0) s = s.replace("eng", "en");
        if ((mask & FZ_IN) != 0) s = s.replace("ing", "in");
        if ((mask & FZ_NL) != 0) s = s.replace('l', 'n');
        if ((mask & FZ_FH) != 0) s = s.replace('h', 'f');
        if ((mask & FZ_VU) != 0) s = s.replace('v', 'u');
        return s;
    }

    public static String canon(String s) { return canon(s, FZ_ALL); }

    public static String toT9(String pinyin) {
        StringBuilder sb = new StringBuilder(pinyin.length());
        for (int i = 0; i < pinyin.length(); i++) {
            char c = pinyin.charAt(i);
            char d;
            if (c >= 'a' && c <= 'c') d = '2';
            else if (c >= 'd' && c <= 'f') d = '3';
            else if (c >= 'g' && c <= 'i') d = '4';
            else if (c >= 'j' && c <= 'l') d = '5';
            else if (c >= 'm' && c <= 'o') d = '6';
            else if (c >= 'p' && c <= 's') d = '7';
            else if (c >= 't' && c <= 'v') d = '8';
            else d = '9'; // wxyz
            sb.append(d);
        }
        return sb.toString();
    }

    private static final Comparator<Cand> CMP = new Comparator<Cand>() {
        public int compare(Cand a, Cand b) {
            if (a.consumed != b.consumed) return b.consumed - a.consumed; // 覆盖长者优先,整串最前
            if (a.tier != b.tier) return a.tier - b.tier;
            return b.weight - a.weight;
        }
    };

    public List<Cand> query(String input, boolean fuzzy) {
        return query(input, fuzzy ? FZ_ALL : 0);
    }

    /** 26 键查询。input 可含分词符 '。fuzzyMask 为 0 时模糊全关。 */
    public synchronized List<Cand> query(String input, int fuzzyMask) {
        List<Cand> out = new ArrayList<Cand>();
        if (input == null || size == 0) return out;
        int apos = input.indexOf('\'');
        String stripped = apos >= 0 ? input.replace("'", "") : input;
        if (stripped.length() == 0) return out;
        String origStripped = stripped;
        List<Cand> res = queryLetters(stripped, fuzzyMask, apos >= 0 ? apos : -1);
        // 兜底:整串无候选(如乱序字母)时逐字回退到最长有候选的前缀,保证永不"无候选"死掉;
        // 回退候选的 consumed 是前缀长度,选词后剩余字母留着继续打
        while (res.isEmpty() && apos < 0 && stripped.length() > 1) {
            stripped = stripped.substring(0, stripped.length() - 1);
            res = queryLetters(stripped, fuzzyMask, -1);
        }
        // i/u/v 单独成键时拼音里没有以其开头的音节,按惯例映射到 yi/wu/yu 家族,
        // 否则按 i/u/v 开头的任何乱序串回退到最后都会死在单字母上
        if (res.isEmpty() && apos < 0 && stripped.length() == 1) {
            char c0 = stripped.charAt(0);
            String map = c0 == 'i' ? "yi" : c0 == 'u' ? "wu" : c0 == 'v' ? "yu" : null;
            if (map != null) {
                List<Cand> mapped = new ArrayList<Cand>();
                for (Cand c : queryLetters(map, fuzzyMask, -1)) {
                    mapped.add(new Cand(c.word, c.tier, c.weight, 1, c.full));
                }
                res = mapped;
            }
        }
        // 整句候选:整串没被兜底截断时,给一条全覆盖的整句(搜狗同款,空格一次成句)
        if (stripped.equals(origStripped) && stripped.length() >= 5 && !res.isEmpty()) {
            insertSentence(res, sentenceCandChain(stripped, fuzzyMask, false),
                    stripped.length());
        }
        return res;
    }

    /**
     * 全拼/简拼/模糊 + 前缀候选。tier: 0 全拼精确 1 全拼前缀(输入是词拼音前缀) 2 简拼
     * 3 模糊精确 4 模糊前缀 5 模糊简拼 6 前缀词(词拼音是输入前缀) 7 模糊前缀词
     */
    private List<Cand> queryLetters(String input, int mask, int segLen) {
        List<Cand> out = new ArrayList<Cand>();
        int L = input.length();
        boolean fuzzy = mask != 0;
        String cInput = fuzzy ? canon(input, mask) : null;
        if (fuzzy) ensureCanonPool(mask);
        boolean jianpin = L >= 2;
        Set<String> seen = new HashSet<String>();
        int[] tierCount = new int[8];
        for (int i = 0; i < size; i++) {
            int tier = -1, consumed = L;
            if (fEq(F_FULL, i, input)) tier = 0;
            else if (fStartsWith(F_FULL, i, input)) tier = 1;
            else if (sStartsWithF(input, F_FULL, i)) { tier = 6; consumed = fLen(F_FULL, i); }
            else if (jianpin && fStartsWith(F_INI, i, input)) tier = 2;
            else if (fuzzy) {
                // 模糊融合(用户定):开了哪组模糊,那组里两个读法就是同一个——
                // 模糊命中直接进精确的池子(tier 同号),跟精确词按权重混排,
                // 不再单独分一档排在后面(分开等于没开,用户原话)
                if (cEq(i, cInput)) tier = 0;
                else if (cStartsWith(i, cInput)) tier = 1;
                else if (sStartsWithC(cInput, i)) {
                    int k = fuzzyConsumed(input, canonAt(i), mask);
                    if (k > 0 && k < L) { tier = 6; consumed = k; }
                }
                if (tier < 0 && jianpin && cInitStartsWith(i, cInput)) tier = 2;
            }
            if (tier < 0) continue;
            if (tierCount[tier] >= 400) continue;
            if (!seen.add(wordAt(i) + "|" + tier)) continue;
            tierCount[tier]++;
            out.add(new Cand(wordAt(i), tier, weights[i], consumed, fullAt(i)));
        }
        // 用户自造词:同规则匹配(精确/前缀/前缀词),不走简拼与模糊
        String[][] uw = userWords;
        for (int i = 0; i < uw.length; i++) {
            String full = uw[i][1];
            int tier = -1, consumed = L;
            if (full.equals(input)) tier = 0;
            else if (full.startsWith(input)) tier = 1;
            else if (input.startsWith(full)) { tier = 6; consumed = full.length(); }
            if (tier < 0) continue;
            if (!seen.add(uw[i][0] + "|" + tier)) continue;
            out.add(new Cand(uw[i][0], tier, USER_WEIGHT, consumed, full));
        }
        return finish(out, L, segLen);
    }

    /**
     * 模糊前缀词在输入里实际占的字母数:canon 折叠后长度变短,不能用归一化长度切。
     * 取最大的 k 使 canon(输入前 k 字) == canonFull(贪心最长,符合音节边界直觉)。
     * 例:输入 zangyang 选 张(canon=zan):k=4(zang)而非 3(zan),剩余 yang 才对。
     */
    private static int fuzzyConsumed(String input, String canonFull, int mask) {
        int best = -1;
        for (int k = 1; k < input.length(); k++) {
            if (canon(input.substring(0, k), mask).equals(canonFull)) best = k;
        }
        return best;
    }

    public List<Cand> queryT9(String digits) { return queryT9(digits, 0); }

    /** 九宫格 T9 查询。digits 可含分词符 '。tier: 0 数字串全等 1 前缀 2 前缀词 3 模糊整串 7 模糊前缀词 */
    public synchronized List<Cand> queryT9(String digits, int fuzzyMask) {
        List<Cand> out = new ArrayList<Cand>();
        if (digits == null || size == 0) return out;
        int apos = digits.indexOf('\'');
        String stripped = apos >= 0 ? digits.replace("'", "") : digits;
        if (stripped.length() == 0) return out;
        String origStripped = stripped;
        List<Cand> res = queryDigits(stripped, fuzzyMask, apos >= 0 ? apos : -1);
        // 兜底同 query():整串无候选(如 999)时逐位回退到最长有候选的前缀,永不"无候选"
        while (res.isEmpty() && apos < 0 && stripped.length() > 1) {
            stripped = stripped.substring(0, stripped.length() - 1);
            res = queryDigits(stripped, fuzzyMask, -1);
        }
        // 整句候选:同 query()
        if (stripped.equals(origStripped) && stripped.length() >= 5 && !res.isEmpty()) {
            insertSentence(res, sentenceCandChain(stripped, fuzzyMask, true),
                    stripped.length());
        }
        return res;
    }

    private List<Cand> queryDigits(String digits, int mask) {
        return queryDigits(digits, mask, -1);
    }

    private List<Cand> queryDigits(String digits, int mask, int segLen) {
        int L = digits.length();
        List<Cand> out = new ArrayList<Cand>();
        Set<String> seen = new HashSet<String>();
        int[] tierCount = new int[8];
        boolean jianpin = L >= 2;
        for (int i = 0; i < size; i++) {
            int tier = -1, consumed = L;
            if (fEq(F_T9, i, digits)) tier = 0;
            else if (fStartsWith(F_T9, i, digits)) tier = 1;
            else if (sStartsWithF(digits, F_T9, i)) { tier = 2; consumed = fLen(F_T9, i); }
            // T9 简拼:全拼通道无果的数字串(如 44=gg/hh)按声母串的 T9 匹配,
            // 否则 44/47/49 这类"每键都是声母"的组合会直接无候选死掉
            else if (jianpin && fEq(F_IT9, i, digits)) tier = 2;
            else if (jianpin && fStartsWith(F_IT9, i, digits)) tier = 2;
            // 逐词纠错(长句关键):词的 T9 与已打串只差一位编辑(邻键误按/漏按一键/
            // 多按一键)时也给候选——否则长句里错一个键,后面整串词链就断了,
            // 这正是大厂解码器对长句不敏感的原因(它们按词序列打分,不逐字精确匹配)
            else if (L >= 3 && fLen(F_T9, i) >= 2) {
                int cm = correctedConsumedF(i, digits);
                // 只做"链中间"的词:整串恰好被一个纠错词盖满的情形归整串纠错管,
                // 否则 7264 会凭漏按把 上 顶出来,和关模糊时的预期冲突
                if (cm > 0 && cm < L) { tier = 6; consumed = cm; }
            }
            if (tier < 0) continue;
            if (tierCount[tier] >= 400) continue;
            if (!seen.add(wordAt(i) + "|" + tier)) continue;
            tierCount[tier]++;
            out.add(new Cand(wordAt(i), tier, weights[i], consumed, fullAt(i)));
        }
        // 用户自造词(T9 通道):数字串全等/前缀/前缀词,档位与词库 T9 通道同号
        String[][] uw = userWords;
        for (int i = 0; i < uw.length; i++) {
            String t = uw[i][2];
            int tier = -1, consumed = L;
            if (t.equals(digits)) tier = 0;
            else if (t.startsWith(digits)) tier = 1;
            else if (digits.startsWith(t)) { tier = 2; consumed = t.length(); }
            if (tier < 0) continue;
            if (!seen.add(uw[i][0] + "|" + tier)) continue;
            out.add(new Cand(uw[i][0], tier, USER_WEIGHT, consumed, uw[i][1]));
        }
        if (mask != 0) addT9Fuzzy(out, seen, tierCount, digits, mask);
        List<Cand> res = finish(out, L, segLen);
        // 按键纠错(搜狗/讯飞/百度九键的通行做法):整串没有精确整词(tier0)时,
        // 把某一位换成九宫格相邻键再找整词——手抖按错一个键也能出本来想打的词。
        // 触发条件用 tier0 而非候选数:54265 这类错键串照样有一堆"更长词的前缀"候选,
        // 但没有一个是整串本身,正是按错了的信号
        if (segLen < 0 && L >= 3) {
            boolean hasExact = false;
            for (Cand c : res) if (c.tier == 0) { hasExact = true; break; }
            if (!hasExact) res = addKeyCorrection(res, digits, L);
        }
        return res;
    }

    private static boolean isT9Neighbor(char a, char b) {
        if (a < '2' || a > '9' || b < '2' || b > '9') return false;
        return T9_NEIGHBORS[a - '2'].indexOf(b) >= 0;
    }

    /**
     * 词 T9 串 t 与已打数字串 digits 的"一位编辑"关系:命中返回该词消耗的 digit 数。
     * (a) 等长一位邻键误按 (b) 漏按一键(词比已打串长一位,删掉词里一位后相等)
     * (c) 多按一键(已打串删掉一位后与词相等)。都不命中返回 -1。
     */
    /** correctedConsumed 的池字节版:逻辑与旧 String 版逐行对应(t = 第 idx 条的 T9 串) */
    private int correctedConsumedF(int idx, String digits) {
        int toff = offs[idx * 5 + F_T9];
        int m = lens[idx * 5 + F_T9], L = digits.length();
        if (m <= L) {
            int diff = -1;
            boolean ok = true;
            for (int i = 0; i < m; i++) {
                char a = (char) (pool[toff + i] & 0xFF), b = digits.charAt(i);
                if (a != b) {
                    if (diff >= 0 || !isT9Neighbor(a, b)) { ok = false; break; }
                    diff = i;
                }
            }
            if (ok && diff >= 0) return m;
        }
        if (m >= 3 && m - 1 <= L) {
            int i = 0;
            while (i < m - 1 && (char) (pool[toff + i] & 0xFF) == digits.charAt(i)) i++;
            boolean ok = true;
            for (int j = i; j < m - 1; j++) {
                if ((char) (pool[toff + j + 1] & 0xFF) != digits.charAt(j)) { ok = false; break; }
            }
            if (ok) return m - 1;
        }
        if (m + 1 <= L) {
            int i = 0;
            while (i < m && (char) (pool[toff + i] & 0xFF) == digits.charAt(i)) i++;
            boolean ok = true;
            for (int j = i; j < m; j++) {
                if ((char) (pool[toff + j] & 0xFF) != digits.charAt(j + 1)) { ok = false; break; }
            }
            if (ok) return m + 1;
        }
        return -1;
    }

    // 九宫格相邻键(含斜角,按 3x3 键位坐标算):2 的邻居是 3/4/5/6,依此类推
    /** 九宫格每个数字键上的字母组(下标=数字);拼音列裸字母项用 */
    private static final String[] T9_LETTER_GROUPS = {
        null, null, "abc", "def", "ghi", "jkl", "mno", "pqrs", "tuv", "wxyz"
    };

    private static final String[] T9_NEIGHBORS = {
        "3456", "256", "2578", "2346789", "23589", "458", "45679", "568"};
    private List<Cand> addKeyCorrection(List<Cand> res, String digits, int L) {
        // 不再建 T9 全量索引(崩溃教训):37.9 万词条合并后引擎常驻内存已高,
        // 再懒建一份 HashMap 索引会把堆顶爆(OOM at addKeyCorrection)。
        // 改成单趟扫描现有数组:与已打串等长、恰好一位是邻键误按的词即纠错候选,
        // 语义与旧索引版一致,零额外常驻内存
        Set<String> used = new HashSet<String>();
        for (Cand c : res) used.add(c.word);
        List<Cand> corr = new ArrayList<Cand>();
        for (int i = 0; i < size; i++) {
            if (fLen(F_T9, i) != L) continue;
            int toff = offs[i * 5 + F_T9];
            int diff = 0;
            for (int p = 0; p < L; p++) {
                char a = (char) (pool[toff + p] & 0xFF), b = digits.charAt(p);
                if (a != b) {
                    if (++diff > 1 || !isT9Neighbor(a, b)) { diff = 2; break; }
                }
            }
            if (diff == 1 && used.add(wordAt(i))) {
                corr.add(new Cand(wordAt(i), 6, weights[i], L, fullAt(i)));
            }
        }
        if (corr.isEmpty()) return res;
        Collections.sort(corr, new Comparator<Cand>() {
            public int compare(Cand a, Cand b) { return b.weight - a.weight; }
        });
        if (corr.size() > 60) corr = new ArrayList<Cand>(corr.subList(0, 60));
        List<Cand> merged = new ArrayList<Cand>(res);
        merged.addAll(corr);
        return merged;
    }

    /**
     * T9 模糊:数字串本身没有字母,模糊只能经"音节解析"桥接——把数字串按音节表解析成
     * 拼音串(如 7264 -> sang/pang),再拿解析结果的归一化形去查归一化词表。
     * 7264 的解析 sang 归一化为 san,正好命中 上(shang->san),这就是九宫格下模糊的实现路径。
     */
    // ===== 整句候选(搜狗同款:长串一次成句,不用逐词点选) =====
    // 路线:贪心链+回溯——每步取"真覆盖剩余串前缀"的词(长的优先、同长精确优先、
    // 其次权重),对剩余串递归,走不通换下一个。拼出的整句与逐词点选第一名的
    // 结果一致(第一版用权重 DP 切分把 tian 切成 ti+an,已废弃)。
    // 性能红线(1.0.59 崩溃教训):步骤候选绝不能调 queryDigits/queryLetters 全表
    // 扫描——长串回溯几十上百次全扫,主线程几秒就被系统杀掉重启。改走索引:
    // 每步只枚举剩余串的前缀去查归一索引,≤20 次哈希查找,整链近乎零成本。
    /** 一步的候选:全拼(归一后)正好等于剩余串某个前缀的词,长前缀在前;
     * 同一前缀最多取 3 个(精确优先、权重降序),防同音词把分支撑爆。
     * T9 版必须先把数字前缀解析成原始音节串再查归一索引:zh/ch/sh 等模糊组
     * 归一会吞掉 h(一位数字),直接拿归一后的数字串当键永远对不上用户实际
     * 按的数字(起床 qichuang 归一成 qicuang,数字 74248264 变 7428264)——
     * 1.0.60 的 T9 整句对这类词全军覆没,就是栽在这儿 */
    private List<Cand> chainStepCands(String rest, int mask, boolean t9) {
        List<Cand> out = new ArrayList<Cand>();
        if (t9) {
            ensureCanonOrder(mask);
            int lim = Math.min(rest.length(), 16);
            for (int len = lim; len >= 1; len--) {
                String piece = rest.substring(0, len);
                java.util.HashMap<Integer, Boolean> byEntry =
                        new java.util.HashMap<Integer, Boolean>();
                for (String p : parseT9(piece)) {
                    List<Integer> hits = canonLookup(canon(p, mask), mask);
                    for (Integer eiBox : hits) {
                        boolean ex = fEq(F_FULL, eiBox.intValue(), p);
                        Boolean old = byEntry.get(eiBox);
                        if (old == null || (ex && !old.booleanValue())) byEntry.put(eiBox, ex);
                    }
                }
                if (byEntry.isEmpty()) continue;
                List<Integer> sorted = new ArrayList<Integer>(byEntry.keySet());
                final java.util.HashMap<Integer, Boolean> exMap = byEntry;
                Collections.sort(sorted, new Comparator<Integer>() {
                    public int compare(Integer a, Integer b) {
                        boolean ea = exMap.get(a).booleanValue();
                        boolean eb = exMap.get(b).booleanValue();
                        if (ea != eb) return ea ? -1 : 1;
                        return weights[b.intValue()] - weights[a.intValue()];
                    }
                });
                int take = Math.min(3, sorted.size());
                for (int k = 0; k < take; k++) {
                    int ei = sorted.get(k).intValue();
                    out.add(new Cand(wordAt(ei), exMap.get(Integer.valueOf(ei)).booleanValue()
                            ? 0 : 3, weights[ei], len, fullAt(ei)));
                }
            }
            return out;
        }
        ensureCanonOrder(mask);
        int lim = Math.min(rest.length(), 20);
        for (int len = lim; len >= 1; len--) {
            String piece = rest.substring(0, len);
            List<Integer> hits = canonLookup(canon(piece, mask), mask);
            if (hits.isEmpty()) continue;
            List<Integer> sorted = new ArrayList<Integer>(hits);
            final String p = piece;
            final boolean isT9 = t9;
            Collections.sort(sorted, new Comparator<Integer>() {
                public int compare(Integer a, Integer b) {
                    boolean ea = isT9 ? fEq(F_T9, a.intValue(), p)
                            : fEq(F_FULL, a.intValue(), p);
                    boolean eb = isT9 ? fEq(F_T9, b.intValue(), p)
                            : fEq(F_FULL, b.intValue(), p);
                    if (ea != eb) return ea ? -1 : 1;
                    return weights[b.intValue()] - weights[a.intValue()];
                }
            });
            int take = Math.min(3, sorted.size());
            for (int k = 0; k < take; k++) {
                int ei = sorted.get(k).intValue();
                boolean exact = t9 ? fEq(F_T9, ei, piece) : fEq(F_FULL, ei, piece);
                out.add(new Cand(wordAt(ei), exact ? 0 : 3, weights[ei], len, fullAt(ei)));
            }
        }
        return out;
    }

    // 整句选取走 DP 最优路径(不是贪心第一条):每条边(一个真词)得分 =
    // log(1+权重) + 精确奖励 0.5 − 21/词。词频的 log 量级约 13–18,罚 21 意味着
    // "把一个词拆成两个词"必须两个都极高频才划算——天不会被提+按拆开,
    // 是+中国(两个高频整词)能赢始终+国。贪心版栽在"我是中国人民"读成
    // "我始终国人民"(始终比是长就先抢了),DP 按总分选路,不抢跑。
    private Cand sentenceCandChain(String input, int mask, boolean t9) {
        int n = input.length();
        double[] best = new double[n + 1];
        Cand[] pick = new Cand[n + 1];
        int[] pickEnd = new int[n + 1];
        int[] pickCnt = new int[n + 1];
        for (int i = 0; i < n; i++) best[i] = -1e18;
        best[n] = 0;
        for (int i = n - 1; i >= 0; i--) {
            String rest = input.substring(i);
            for (Cand c : chainStepCands(rest, mask, t9)) {
                int j = i + c.consumed;
                if (j > n || best[j] <= -1e17) continue;
                // 精确边 +0.5、模糊边 −3:模糊单字不能顶掉精确整词
                // (实测教训:起床被"是(是 shi 模糊读 si)+床"顶掉,出了"今天是床")
                double sc = Math.log(1 + c.weight) + (c.tier == 0 ? 0.5 : -3.0) - 21.0 + best[j];
                if (sc > best[i]) {
                    best[i] = sc;
                    pick[i] = c;
                    pickEnd[i] = j;
                    pickCnt[i] = pickCnt[j] + 1;
                }
            }
        }
        if (pick[0] == null || pickCnt[0] < 2) return null;
        StringBuilder text = new StringBuilder();
        StringBuilder full = new StringBuilder();
        int wsum = 0;
        for (int i = 0; i < n; i = pickEnd[i]) {
            text.append(pick[i].word);
            full.append(pick[i].full);
            wsum += pick[i].weight;
        }
        // tier 给 1 不给 0:整句是拼出来的,不是词库里的真词——同档(tier)内
        // 用户词频可以把它顶到真·全覆盖词前面(实测:安装包被"安装+半"链顶掉),
        // 降一档后它永远排在真词之后、部分候选之前
        return new Cand(text.toString(), 1, wsum, n, full.toString());
    }

    /** 整句候选插到"整串已覆盖的单词候选"之后、部分候选之前;已有同名候选则不插 */
    private void insertSentence(List<Cand> res, Cand s, int totalLen) {
        if (s == null) return;
        for (Cand c : res) if (c.word.equals(s.word)) return;
        int pos = 0;
        while (pos < res.size() && res.get(pos).consumed >= totalLen) pos++;
        res.add(pos, s);
    }

    private void addT9Fuzzy(List<Cand> out, Set<String> seen, int[] tierCount,
                            String digits, int mask) {
        ensureCanonOrder(mask);
        // 模糊融合(同 queryLetters):整串模糊命中进 tier 0 与精确混排,前缀模糊词进 tier 2
        addT9FuzzyParse(out, seen, tierCount, digits, digits.length(), 0, mask);
        for (int pl = 2; pl < digits.length(); pl++) {
            addT9FuzzyParse(out, seen, tierCount, digits.substring(0, pl), pl, 2, mask);
        }
    }

    private void addT9FuzzyParse(List<Cand> out, Set<String> seen, int[] tierCount,
                                 String digits, int consumed, int tier, int mask) {
        for (String p : parseT9(digits)) {
            List<Integer> hits = canonLookup(canon(p, mask), mask);
            for (int i : hits) {
                if (tierCount[tier] >= 400) return;
                if (!seen.add(wordAt(i) + "|" + tier)) continue;
                tierCount[tier]++;
                out.add(new Cand(wordAt(i), tier, weights[i], consumed, fullAt(i)));
            }
        }
    }

    /** 把数字串按音节表切分出所有拼音解读(DFS,上限 300 条防爆) */
    private List<String> parseT9(String digits) {
        List<String> out = new ArrayList<String>();
        // 先反向 DP 算每个位置的后缀是否可达:DFS 只走可达分支,不钻死胡同。
        // 原先无此剪枝,长串(30+ 位)歧义组合爆炸,单次查询能跑几十秒把键盘拖死
        int n = digits.length();
        boolean[] reach = new boolean[n + 1];
        reach[n] = true;
        for (int pos = n - 1; pos >= 0; pos--) {
            for (int len = 1; len <= 6 && pos + len <= n; len++) {
                if (reach[pos + len]
                        && t9Syllables.containsKey(digits.substring(pos, pos + len))) {
                    reach[pos] = true;
                    break;
                }
            }
        }
        if (reach[0]) parseT9Rec(digits, 0, new StringBuilder(), out, reach);
        return out;
    }

    private void parseT9Rec(String d, int pos, StringBuilder cur, List<String> out,
                            boolean[] reach) {
        if (out.size() >= 300) return;
        if (pos == d.length()) { out.add(cur.toString()); return; }
        for (int len = 1; len <= 6 && pos + len <= d.length(); len++) {
            if (!reach[pos + len]) continue; // 后缀不可达的分支不进
            List<String> syls = t9Syllables.get(d.substring(pos, pos + len));
            if (syls == null) continue;
            for (String s : syls) {
                cur.append(s);
                parseT9Rec(d, pos + len, cur, out, reach);
                cur.setLength(cur.length() - s.length());
                if (out.size() >= 300) return;
            }
        }
    }

    // ---------------- T9 拼音候选列(左侧音节列) ----------------

    /** 拼音列的一项:一个合法音节解读 */
    public static class SegOption {
        public final String syllable; // 音节字母
        public final int digits;      // 该音节占的数字位数
        public final int weight;      // 音节总权重(单字条目权重之和)
        /** 预览项:音节的数字串比当前段长(段只是它的前缀),点选时先补齐缺的数字再锁定 */
        public final boolean partial;
        /** 裸字母项:不是音节,是键上的英文字母本身(拼英文用,点选进入/续选字母模式) */
        public final boolean letter;
        /** 纠错项:由段内最长音节删字母/模糊折叠得到的近似音节,排在精确项之后 */
        public final boolean corr;
        SegOption(String syllable, int digits, int weight) {
            this(syllable, digits, weight, false, false);
        }
        SegOption(String syllable, int digits, int weight, boolean partial) {
            this(syllable, digits, weight, partial, false);
        }
        SegOption(String syllable, int digits, int weight, boolean partial, boolean letter) {
            this(syllable, digits, weight, partial, letter, false);
        }
        SegOption(String syllable, int digits, int weight, boolean partial, boolean letter, boolean corr) {
            this.syllable = syllable; this.digits = digits; this.weight = weight;
            this.partial = partial;
            this.letter = letter;
            this.corr = corr;
        }
    }

    /** 某个数字键上的字母组(如 '7' -> "pqrs");非字母键返回 null */
    public static String t9LetterGroup(char digit) {
        if (digit < '0' || digit > '9') return null;
        return T9_LETTER_GROUPS[digit - '0'];
    }

    /** composing 中当前段(最后一个分词符之后)的数字串;无分词符时即整串 */
    public static String currentSegment(String composing) {
        if (composing == null) return "";
        int i = composing.lastIndexOf('\'');
        return i >= 0 ? composing.substring(i + 1) : composing;
    }

    /**
     * 拼音列内容:当前段的所有合法音节解读——音节表里 T9 映射正好是段内数字串
     * 某个前缀的全部音节。排序:能完整覆盖整段的优先,其次音节总权重降序,
     * 再次占位位数降序(更具体的解读靠前)。
     */
    public List<SegOption> t9SegOptions(String segmentDigits) {
        return t9SegOptions(segmentDigits, 0);
    }

    public synchronized List<SegOption> t9SegOptions(String segmentDigits, int fuzzyMask) {
        List<SegOption> out = new ArrayList<SegOption>();
        if (segmentDigits == null || segmentDigits.length() == 0 || size == 0) return out;
        Set<String> have = new HashSet<String>();
        for (int len = 1; len <= segmentDigits.length(); len++) {
            List<String> syls = t9Syllables.get(segmentDigits.substring(0, len));
            if (syls == null) continue;
            for (String s : syls) {
                Integer w = syllableWeights.get(s);
                out.add(new SegOption(s, len, w == null ? 0 : w));
                have.add(s);
            }
        }
        // 模糊变体:开了某组模糊时,把"按模糊读法正好是当前段、或是当前段前缀"的音节
        // 也列出来——否则按 28(cu 的键位)想选 chu,列里只有 cu,chu 永远点不到。
        // 前缀也要算(用户实证):他打装按的是 zuang 的键位 98264(没按 h),单独打时
        // 段正好等于折叠键位,zhuang 在列里;连打三个字时段后面还跟着 bao 的 226,
        // 段变成 98264226,旧规则要求折叠键位等于整段才给,zhuang 消失——锁不了装
        // 就永远选不到后面的 bao。变体项 digits=折叠键位长度:点选即按该音节锁住
        // 这几位,余下数字成新一段,候选随锁定走
        if (fuzzyMask != 0) {
            List<SegOption> vars = new ArrayList<SegOption>();
            for (String s : syllables) {
                if (have.contains(s)) continue;
                String ct = toT9(canon(s, fuzzyMask));
                if (ct.length() > segmentDigits.length()) continue;
                if (!segmentDigits.startsWith(ct)) continue;
                if (toT9(s).equals(ct)) continue; // 折叠后键位没变,不是变体
                Integer w = syllableWeights.get(s);
                vars.add(new SegOption(s, ct.length(), w == null ? 0 : w));
            }
            Collections.sort(vars, new Comparator<SegOption>() {
                public int compare(SegOption a, SegOption b) { return b.weight - a.weight; }
            });
            for (int i = 0; i < vars.size() && i < 6; i++) { out.add(vars.get(i)); have.add(vars.get(i).syllable); }
        }
        // 预览项:当前段是某些音节数字串的前缀(如只按了 4,ge/he/ga... 都以 4 开头)。
        // 没有这一组,单按一个数字时列里一项都没有、整列消失,布局会跳。按权重取前 10。
        List<SegOption> previews = new ArrayList<SegOption>();
        for (String s : syllables) {
            if (have.contains(s)) continue;
            String t = toT9(s);
            if (t.length() > segmentDigits.length() && t.startsWith(segmentDigits)) {
                Integer w = syllableWeights.get(s);
                previews.add(new SegOption(s, t.length(), w == null ? 0 : w, true));
            }
        }
        Collections.sort(previews, new Comparator<SegOption>() {
            public int compare(SegOption a, SegOption b) {
                if (a.weight != b.weight) return b.weight - a.weight;
                return a.syllable.compareTo(b.syllable);
            }
        });
        for (int i = 0; i < previews.size() && i < 10; i++) out.add(previews.get(i));
        // 裸字母项(用户定):按当前段首位数字,把那个键上的字母逐个列出来
        // (已是音节的如 a 不重复列)。中文九键里想拼英文字母串时,逐段点字母锁定,
        // 再按回车直出字母(如 2->a、7->p、7->p 拼出 app);不点就还是拼音,互不影响。
        // 关键:不能只在段长为 1 时给——用户是连着把数字按完的(277),当前段是多位,
        // 点 a 锁定后剩下 77 段,旧条件下一项字母都没有、整列还被判空撤掉,s 永远
        // 改不成 p(1.0.123 实测报障)。字母固定按首位数字给、digits=1,点选即把
        // 首位数字锁成该字母并关闭成段,余下数字成为新一段,和逐段选音节完全同构
        {
            String letters = T9_LETTER_GROUPS[segmentDigits.charAt(0) - '0'];
            if (letters != null) {
                for (int i = 0; i < letters.length(); i++) {
                    String s = letters.substring(i, i + 1);
                    if (have.contains(s)) continue;
                    out.add(new SegOption(s, 1, 0, false, true));
                    have.add(s);
                }
            }
        }
        // 纠错变体(用户报障:连着打完三个字 948264226,选完 an 后列里没有 zhang/zang):
        // 取当前段最长的精确音节前缀(如 zhuang),对它和它的模糊折叠形做单字母删除,
        // 得到的真音节也列出来——zhuang 删 u 得 zhang,zhang 再按 zh/z 折叠得 zang
        // (折叠形 zuang 删 u 同样得 zang)。讯飞同款按键纠错:近似音节要够得着。
        // 只锚定最长前缀的音节、最多 6 个,排序时压在精确项之后、预览项之前,不抢正选
        {
            // 锚点取最长长度上的全部同键位音节(94264 同时是 zhang 和 xiang,只锚一个会漏)
            List<String> anchors = new ArrayList<String>();
            for (int len = segmentDigits.length(); len >= 1 && anchors.isEmpty(); len--) {
                List<String> syls = t9Syllables.get(segmentDigits.substring(0, len));
                if (syls != null) anchors.addAll(syls);
            }
            if (!anchors.isEmpty()) {
                List<SegOption> corrs = new ArrayList<SegOption>();
                Set<String> seen = new HashSet<String>();
                List<String> bases = new ArrayList<String>();
                for (String anchor : anchors) {
                    bases.add(anchor);
                    if (fuzzyMask != 0) {
                        String ca = canon(anchor, fuzzyMask);
                        if (!ca.equals(anchor)) bases.add(ca);
                    }
                }
                for (String base : bases) {
                    for (int i = 0; i < base.length(); i++) {
                        String del = base.substring(0, i) + base.substring(i + 1);
                        if (del.length() == 0 || have.contains(del) || !seen.add(del)) continue;
                        Integer w = syllableWeights.get(del);
                        if (w == null) continue;
                        corrs.add(new SegOption(del, toT9(del).length(), w, false, false, true));
                    }
                    if (fuzzyMask != 0) {
                        for (int i = 0; i < base.length(); i++) {
                            String del = canon(base.substring(0, i) + base.substring(i + 1), fuzzyMask);
                            if (del.length() == 0 || have.contains(del) || !seen.add(del)) continue;
                            Integer w = syllableWeights.get(del);
                            if (w == null) continue;
                            corrs.add(new SegOption(del, toT9(del).length(), w, false, false, true));
                        }
                    }
                }
                Collections.sort(corrs, new Comparator<SegOption>() {
                    public int compare(SegOption a, SegOption b) { return b.weight - a.weight; }
                });
                for (int i = 0; i < corrs.size() && i < 6; i++) { out.add(corrs.get(i)); have.add(corrs.get(i).syllable); }
            }
        }
        final int total = segmentDigits.length();
        Collections.sort(out, new Comparator<SegOption>() {
            public int compare(SegOption a, SegOption b) {
                if (a.partial != b.partial) return a.partial ? 1 : -1; // 完整项在前,预览项在后
                if (a.corr != b.corr) return a.corr ? 1 : -1; // 纠错项压在精确项之后
                boolean fa = a.digits == total, fb = b.digits == total;
                if (fa != fb) return fa ? -1 : 1;          // 完整覆盖整段优先
                if (a.digits != b.digits) return b.digits - a.digits; // 吃数字多的读法在前(打得越全越收敛:948264226 先给 zhuang,不是先给 yi/zi)
                if (a.weight != b.weight) return b.weight - a.weight;
                return a.syllable.compareTo(b.syllable);
            }
        });
        // 模糊成对项(用户定):开了模糊,列表里带 h 和不带 h 的两个候选都要有——
        // zhuang 的折叠形 zuang 不是真音节,任何通道都列不出来,在这里给每个受模糊
        // 影响的音节补一个折叠形孪生项,紧贴它后面、同位数同权重。点哪个锁哪个:
        // 锁 zuang 组合区就标 zuang,锁 zhuang 就标 zhuang;候选那边 queryT9Locked
        // 本来就按模糊等价混排,选哪个都不影响带 h/不带 h 的字词一起出。
        // 折叠形已在列里(如 zang 之于 zhang,两边都是真音节)就不重复加
        if (fuzzyMask != 0) {
            Set<String> present = new HashSet<String>();
            for (SegOption o : out) present.add(o.syllable);
            List<SegOption> paired = new ArrayList<SegOption>();
            for (SegOption o : out) {
                paired.add(o);
                if (o.partial || o.letter || o.corr) continue;
                String folded = canon(o.syllable, fuzzyMask);
                if (!folded.equals(o.syllable) && !present.contains(folded)) {
                    paired.add(new SegOption(folded, o.digits, o.weight));
                    present.add(folded);
                }
            }
            out = paired;
        }
        return out;
    }

    /** 拼音列是否应显示:composing 非空且当前段至少有一个合法音节解读 */
    public boolean t9ColumnVisible(String composing) {
        if (composing == null || composing.length() == 0) return false;
        String seg = currentSegment(composing);
        return seg.length() > 0 && !t9SegOptions(seg).isEmpty();
    }

    /** full 的第一个音节正好是 s(按音节边界对齐,不是单纯字符串前缀) */
    private boolean startsWithSyllable(String full, String s) {
        if (full == null || s == null || !full.startsWith(s)) return false;
        if (full.length() == s.length()) return true;
        return !segCounts(full.substring(s.length())).isEmpty();
    }

    /** 词的首音节与锁定音节在开启的模糊组下是否等价(canon 相同),如锁定 si 而词以 shi 开头 */
    private boolean firstSyllableFuzzyEq(String full, String canonLock, int mask) {
        String syl = syllabify(full);
        int sp = syl.indexOf(' ');
        String first = sp >= 0 ? syl.substring(0, sp) : syl;
        return canon(first, mask).equals(canonLock);
    }

    /**
     * 第一段被拼音列锁定为 firstSyllable 时的 T9 查询:在普通 queryT9 结果上,
     * 丢弃与锁定段冲突的候选(消耗位数小于锁定段的),与锁定音节一致的候选
     * (词的全拼以该音节为首音节)提前,其余保持原序沉底。
     * digits 须已含锁定段后的分词符(与手动分词同一套分段状态)。
     */
    public synchronized List<Cand> queryT9Locked(String digits, int mask, String firstSyllable) {
        List<Cand> base = queryT9(digits, mask);
        if (firstSyllable == null || firstSyllable.length() == 0) return base;
        // 锁定段实际占的位数取第一段本身的长度,不能按锁定音节的标准键位算:
        // 模糊变体锁定时两者不等(按 zuang 的键位 98264 锁了 zhuang,标准键位是
        // 6 位,实际只占 5 位),按 6 位过滤会把候选全丢掉、候选栏变空
        int apos = digits.indexOf('\'');
        int segDigits = (apos >= 0 ? digits.substring(0, apos) : digits).length();
        List<Cand> keep = new ArrayList<Cand>();
        String canonLock = mask != 0 ? canon(firstSyllable, mask) : null;
        for (Cand c : base) {
            if (c.consumed < segDigits) continue; // 比锁定段还短,选了会冲掉锁定
            if (startsWithSyllable(c.full, firstSyllable)) keep.add(c);
            else if (canonLock != null && firstSyllableFuzzyEq(c.full, canonLock, mask)) {
                // 模糊融合:锁定选了 si,开着 sh/s 模糊时 shi 开头的词同样算"命中锁定"
                // (用户定:选 S 还是 SH,候选都该两边都有)
                keep.add(c);
            }
            // 其余拼音的字词不再混进来:用户在拼音候选里选了这个拼音,候选条和
            // 展开面板就只该剩这个拼音的(用户定,大厂同款)。以前是把不命中的
            // 排到后面留着,等于没过滤干净
        }
        // 万一锁的拼音在词库里组不出词(过滤后空了),回退全量,免得候选栏死空
        return keep.isEmpty() ? base : keep;
    }

    // 数字串前缀 -> 权重最高的音节(显示解读的"半个音节"通道用),懒建
    private Map<String, String> t9PrefixBest;

    private Map<String, String> t9PrefixBest() {
        if (t9PrefixBest == null) {
            t9PrefixBest = new HashMap<String, String>();
            for (Map.Entry<String, List<String>> e : t9Syllables.entrySet()) {
                String t = e.getKey();
                for (String s : e.getValue()) {
                    Integer w = syllableWeights.get(s);
                    int sw = w == null ? 0 : w;
                    for (int len = 1; len < t.length(); len++) {
                        String p = t.substring(0, len);
                        String cur = t9PrefixBest.get(p);
                        if (cur == null) { t9PrefixBest.put(p, s); continue; }
                        Integer cw = syllableWeights.get(cur);
                        if (sw > (cw == null ? 0 : cw)) t9PrefixBest.put(p, s);
                    }
                }
            }
        }
        return t9PrefixBest;
    }

    /**
     * T9 组合显示区的拼音解读:大厂九键的精髓——显示永远是字母,绝不出现原始数字。
     * 混合策略:先按候选词逐词解读(词拼音的数字串必须是剩余串的前缀,解读才成立,
     * 这样 ni'hao/wo'xiang 跟着真实词走,不会被音节权重带偏成 mi'hao);
     * 词路断掉的尾巴交给音节 DP(完整音节优先,切不出用半个音节,再不行单键映射首字母)。
     * 每个显示字母严格对应一个按键(字母数=按键数),不露数字也不凭空多字母。
     * 音节间用隔音符 ' 分开(比空格窄,用户定版)。如 64426 -> "ni'hao",
     * 54264936464 -> "jiang'ze'min'g",乱点 8544484848 也全是字母。
     */
    public synchronized String interpretT9(String digits, int mask) {
        if (digits == null) return "";
        StringBuilder out = new StringBuilder();
        for (String seg : digits.split("'", -1)) {
            String rest = seg;
            while (rest.length() > 0) {
                Cand use = null;
                int useLen = 0;
                List<Cand> cs = queryDigits(rest, mask);
                // 第一遍只认原始键位:键位本身有正解时,显示必须就是正解的拼音——
                // 按 9264 打 zang,显示 zang;不能因为候选里 zhang 权重高就显示 zhang,
                // 显示错拼音会让人一直错下去(用户报障)
                for (int i = 0; i < cs.size() && i < 10; i++) {
                    String t = toT9(cs.get(i).full);
                    if (t.length() > 0 && rest.startsWith(t)) { use = cs.get(i); useLen = t.length(); break; }
                }
                // 第二遍才走模糊折叠键位:键位没有正解时(如按 zuang 的键位 98264 打装,
                // 拼出来的不是真音节),才用模糊读法解读成 zhuang 显示——模糊是兜底纠正,
                // 不是把对的读法改错
                if (use == null && mask != 0) {
                    for (int i = 0; i < cs.size() && i < 10; i++) {
                        String ct = toT9(canon(cs.get(i).full, mask));
                        if (ct.length() > 0 && rest.startsWith(ct)) { use = cs.get(i); useLen = ct.length(); break; }
                    }
                }
                if (use == null) {
                    String tail = interpretSegDP(rest);
                    if (tail.length() > 0) {
                        if (out.length() > 0) out.append('\'');
                        out.append(tail);
                    }
                    break;
                }
                if (out.length() > 0) out.append('\'');
                out.append(syllabify(use.full).replace(' ', '\''));
                rest = rest.substring(useLen);
            }
        }
        return out.toString();
    }

    /** 音节 DP 解读一串数字:完整音节覆盖最多 > 总权重最高 > 块数最少;保证全字母输出 */
    private String interpretSegDP(String seg) {
        Map<String, String> prefixBest = t9PrefixBest();
        int n = seg.length();
        if (n == 0) return "";
        int[] cov = new int[n + 1];
        long[] wsum = new long[n + 1];
        int[] chunks = new int[n + 1];
        int[] prev = new int[n + 1];
        String[] tok = new String[n + 1];
        for (int i = 1; i <= n; i++) cov[i] = -1;
        for (int i = 0; i < n; i++) {
            if (cov[i] < 0) continue;
            for (int len = 1; len <= 6 && i + len <= n; len++) {
                String chunk = seg.substring(i, i + len);
                String token = null;
                int addCov = 0;
                long addW = 0;
                List<String> syls = t9Syllables.get(chunk);
                if (syls != null) {
                    String best = null;
                    int bestW = -1;
                    for (String s : syls) {
                        Integer w = syllableWeights.get(s);
                        int sw = w == null ? 0 : w;
                        if (sw > bestW) { bestW = sw; best = s; }
                    }
                    token = best;
                    addCov = len;
                    addW = bestW;
                } else {
                    String bs = prefixBest.get(chunk);
                    if (bs != null) {
                        token = bs.substring(0, len);
                        Integer w = syllableWeights.get(bs);
                        addW = (w == null ? 0 : w) / 1000; // 半音节只配给完整音节当 tiebreak
                    }
                }
                if (token == null) continue;
                int nc = cov[i] + addCov;
                long nw = wsum[i] + addW;
                int nk = chunks[i] + 1;
                boolean better = cov[i + len] < 0 || nc > cov[i + len]
                        || (nc == cov[i + len] && nw > wsum[i + len])
                        || (nc == cov[i + len] && nw == wsum[i + len]
                            && nk < chunks[i + len]);
                if (better) {
                    cov[i + len] = nc;
                    wsum[i + len] = nw;
                    chunks[i + len] = nk;
                    prev[i + len] = i;
                    tok[i + len] = token;
                }
            }
        }
        if (tok[n] == null) return seg; // 理论不可达(每个数字都至少是某音节的首键)
        StringBuilder sb = new StringBuilder();
        List<String> back = new ArrayList<String>();
        for (int p = n; p > 0; p = prev[p]) back.add(tok[p]);
        for (int i = back.size() - 1; i >= 0; i--) {
            if (sb.length() > 0) sb.append('\'');
            sb.append(back.get(i));
        }
        return sb.toString();
    }

    /** 是否合法拼音音节(双拼解码校验用) */
    public synchronized boolean isValidSyllable(String s) {
        return s != null && syllableWeights.containsKey(s);
    }

    /** 音节权重(双拼多解时按权重选) */
    public synchronized int syllableWeightOf(String s) {
        Integer w = syllableWeights.get(s);
        return w == null ? 0 : w;
    }

    /** 全拼按音节切分展示(长音节优先),切不出则原样返回 */
    public String syllabify(String full) {
        int n = full.length();
        String[] dp = new String[n + 1];
        dp[n] = "";
        for (int i = n - 1; i >= 0; i--) {
            for (int len = Math.min(6, n - i); len >= 1; len--) {
                if (dp[i + len] != null && syllables.contains(full.substring(i, i + len))) {
                    String tail = dp[i + len];
                    dp[i] = full.substring(i, i + len) + (tail.length() > 0 ? " " + tail : "");
                    break;
                }
            }
        }
        return dp[0] != null ? dp[0] : full;
    }

    /** s 能切成音节的所有可能音节数集合(DP) */
    private Set<Integer> segCounts(String s) {
        int n = s.length();
        List<Set<Integer>> dp = new ArrayList<Set<Integer>>();
        for (int i = 0; i <= n; i++) dp.add(new HashSet<Integer>());
        dp.get(0).add(0);
        for (int i = 0; i < n; i++) {
            if (dp.get(i).isEmpty()) continue;
            for (int len = 1; len <= 6 && i + len <= n; len++) {
                if (syllables.contains(s.substring(i, i + len))) {
                    for (int cnt : dp.get(i)) dp.get(i + len).add(cnt + 1);
                }
            }
        }
        return dp.get(n);
    }

    /**
     * 词的音节切分(音节数=字数,一字一音节)里是否存在 pos 处的边界。
     * 必须按字数验:先和西安全拼都是 xian,但先是 1 字 1 音节、没有 xi|an 边界,
     * 西安是 2 字 2 音节、有边界——只看拼音串区分不出来。
     */
    private boolean hasBoundary(Cand c, int pos) {
        String full = c.full;
        if (full == null || pos <= 0 || pos >= full.length()) return false;
        int total = c.word.length();
        Set<Integer> pre = segCounts(full.substring(0, pos));
        Set<Integer> suf = segCounts(full.substring(pos));
        for (int k : pre) {
            if (k >= 1 && total - k >= 1 && suf.contains(total - k)) return true;
        }
        return false;
    }

    private int segClass(Cand c, int segLen, int totalLen) {
        if (c.consumed == segLen) return 0;                             // 正好覆盖第一段
        if (c.consumed == totalLen && hasBoundary(c, segLen)) return 0; // 整词且分段点吻合(如西安)
        if (c.consumed < segLen) return 1;                              // 第一段内的前缀词
        if (c.consumed == totalLen) return 2;                           // 整串匹配(分段点不吻合)
        return 3;                                                       // 跨过分段点的部分词
    }

    /**
     * 选词切分:从 composing 头部切掉 consumed 个非分词符字符,
     * 切点处紧跟的分词符一并消除(该段选完,分词符自动消失,继续后段)。
     */
    public static String cutComposing(String composing, int consumed) {
        int i = 0, cut = 0;
        while (i < composing.length() && cut < consumed) {
            if (composing.charAt(i) != '\'') cut++;
            i++;
        }
        while (i < composing.length() && composing.charAt(i) == '\'') i++;
        return composing.substring(i);
    }

    /**
     * 候选收尾(去重、排序),分两条通道:
     * 无分词符:按 CMP(consumed 长优先、tier、权重)排序后,精确与模糊按 2:1 交错
     * (让高频模糊词如 sang 的上不被精确候选埋掉),前缀候选附后。
     * 有分词符(segLen>=0):先按段类别(segClass)排、类内按 CMP。
     * 2026-12-03 用户定版:不设总量上限——识别出多少候选就全部返回显示。
     */
    private List<Cand> finish(List<Cand> out, int inputLen, final int segLen) {
        // 本地词库优先(用户定):学过的词进了候选时,同拼音的词库词不再同显——
        // 本地的和下载的同时出现就是重复,本地词顶掉同拼音的词库词(如本地迅飞顶掉词库讯飞)
        boolean hasUser = false;
        for (Cand c : out) if (c.weight >= USER_WEIGHT) { hasUser = true; break; }
        if (hasUser) {
            java.util.Set<String> userFulls = new java.util.HashSet<String>();
            for (Cand c : out) if (c.weight >= USER_WEIGHT) userFulls.add(c.full);
            java.util.Iterator<Cand> it = out.iterator();
            while (it.hasNext()) {
                Cand c = it.next();
                if (c.weight < USER_WEIGHT && userFulls.contains(c.full)) it.remove();
            }
        }
        if (segLen >= 0) {
            // segClass 带 DP 验边界,先逐个算好再排序,避免比较器里反复算
            final Map<Cand, Integer> cls = new java.util.IdentityHashMap<Cand, Integer>();
            for (Cand c : out) cls.put(c, segClass(c, segLen, inputLen));
            Collections.sort(out, new Comparator<Cand>() {
                public int compare(Cand a, Cand b) {
                    int ca = cls.get(a), cb = cls.get(b);
                    if (ca != cb) return ca - cb;
                    return CMP.compare(a, b);
                }
            });
            List<Cand> dedup = new ArrayList<Cand>();
            Set<String> used = new HashSet<String>();
            for (Cand c : out) {
                if (used.add(c.word)) dedup.add(c);
            }
            return dedup;
        }
        Collections.sort(out, CMP);
        List<Cand> dedup = new ArrayList<Cand>();
        Set<String> used = new HashSet<String>();
        for (Cand c : out) if (used.add(c.word)) dedup.add(c);
        // 不设总量上限(用户定版):识别出多少候选就全给,只按精确/模糊分组交错排序
        List<Cand> exact = new ArrayList<Cand>();
        List<Cand> fuzzy = new ArrayList<Cand>();
        List<Cand> prefix = new ArrayList<Cand>();
        for (Cand c : dedup) {
            if (c.consumed < inputLen) {
                // 部分消耗的词(含 tier6 逐词纠错)同组,组内就是 CMP 序:
                // 消耗长者先、同长精确先于纠错——纠错词紧跟同长精确词,不沉底也不抢位
                prefix.add(c);
            } else if (c.tier >= 3 && c.tier <= 5) {
                fuzzy.add(c);
            } else if (c.tier >= 0 && c.tier <= 2) {
                exact.add(c);
            }
        }
        List<Cand> result = new ArrayList<Cand>();
        int ei = 0, fi = 0;
        while (ei < exact.size() || fi < fuzzy.size()) {
            for (int k = 0; k < 2 && ei < exact.size(); k++) result.add(exact.get(ei++));
            if (fi < fuzzy.size()) result.add(fuzzy.get(fi++));
        }
        result.addAll(prefix);
        return result;
    }

    /** 词语联想:先查搭配表(整词→后退取尾2字→尾1字),兜底用词库里以尾字开头的词按权重取前列 */
    public synchronized List<String> associate(String committed) {
        List<String> out = new ArrayList<String>();
        if (committed == null || committed.length() == 0) return out;
        List<String> hit = assoc.get(committed);
        if (hit == null && committed.length() > 2) hit = assoc.get(committed.substring(committed.length() - 2));
        if (hit == null && committed.length() > 1) hit = assoc.get(committed.substring(committed.length() - 1));
        if (hit != null) out.addAll(hit);
        if (out.size() < 6 && size > 0) {
            String lastChar = committed.substring(committed.length() - 1);
            byte[] lb;
            try { lb = lastChar.getBytes("UTF-8"); }
            catch (Exception e) { lb = new byte[0]; }
            for (int i = 0; i < size && out.size() < 10; i++) {
                // 先按 UTF-8 字节比前缀,命中才解码,免得整表解码
                int o = offs[i * 5 + F_WORD], l = lens[i * 5 + F_WORD];
                if (l < lb.length) continue;
                boolean pre = true;
                for (int k = 0; k < lb.length; k++) {
                    if (pool[o + k] != lb[k]) { pre = false; break; }
                }
                if (!pre) continue;
                String w = wordAt(i);
                if (w.length() >= 2 && w.startsWith(lastChar) && !out.contains(w)) out.add(w);
            }
        }
        return out;
    }
}

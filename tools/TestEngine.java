import com.example.pinyinime.PinyinEngine;
import java.io.*;
import java.util.*;

public class TestEngine {
    static int pass = 0, fail = 0;
    static void check(String name, boolean cond, String detail) {
        if (cond) { pass++; System.out.println("PASS " + name + " -> " + detail); }
        else { fail++; System.out.println("FAIL " + name + " -> " + detail); }
    }
    static List<String> words(List<PinyinEngine.Cand> cs) {
        List<String> r = new ArrayList<String>();
        for (PinyinEngine.Cand c : cs) r.add(c.word + "(t" + c.tier + ",c" + c.consumed + ")");
        return r;
    }
    static boolean contains(List<PinyinEngine.Cand> cs, String w) {
        return find(cs, w) != null;
    }
    static PinyinEngine.Cand find(List<PinyinEngine.Cand> cs, String w) {
        for (PinyinEngine.Cand c : cs) if (c.word.equals(w)) return c;
        return null;
    }
    static int indexOf(List<PinyinEngine.Cand> cs, String w) {
        for (int i = 0; i < cs.size(); i++) if (cs.get(i).word.equals(w)) return i;
        return -1;
    }
    static boolean firstIs(List<PinyinEngine.Cand> cs, String w) {
        return !cs.isEmpty() && cs.get(0).word.equals(w);
    }
    static String segStr(List<PinyinEngine.SegOption> os) {
        List<String> r = new ArrayList<String>();
        for (PinyinEngine.SegOption o : os) r.add(o.syllable + "/" + o.digits + "/w" + o.weight);
        return r.toString();
    }
    static PinyinEngine.SegOption findSeg(List<PinyinEngine.SegOption> os, String s) {
        for (PinyinEngine.SegOption o : os) if (o.syllable.equals(s)) return o;
        return null;
    }
    static String head(List<PinyinEngine.Cand> cs, int n) {
        return words(cs).subList(0, Math.min(n, cs.size())).toString();
    }

    public static void main(String[] args) throws Exception {
        PinyinEngine e = new PinyinEngine();
        BufferedReader dr = new BufferedReader(new InputStreamReader(
                new FileInputStream("app/src/main/assets/dict.txt"), "UTF-8"), 65536);
        e.loadDict(dr); dr.close();
        BufferedReader ar = new BufferedReader(new InputStreamReader(
                new FileInputStream("app/src/main/assets/assoc.txt"), "UTF-8"), 8192);
        e.loadAssoc(ar); ar.close();
        System.out.println("dict size = " + e.dictSize());
        final int ALL = PinyinEngine.FZ_ALL;

        // ===== 旧用例(1.0.0/1.0.1 回归) =====
        List<PinyinEngine.Cand> r1 = e.query("nihao", true);
        check("nihao-first", firstIs(r1, "你好"), head(r1, 5));

        List<PinyinEngine.Cand> r2 = e.query("zhongguo", true);
        check("zhongguo-first", firstIs(r2, "中国"), head(r2, 5));

        List<PinyinEngine.Cand> r3 = e.query("wm", true);
        check("jianpin-wm", contains(r3, "我们"), head(r3, 6));

        List<PinyinEngine.Cand> r4 = e.query("zan", true);
        check("fuzzy-zan-zhang", contains(r4, "张"), head(r4, 8));
        // 模糊关:用 nin 验(林与 nin 无任何精确关系,纯靠 n/l 模糊;zan 的张有 tier1 前缀关系,不再用它验关断)
        List<PinyinEngine.Cand> r4b = e.query("nin", false);
        check("fuzzy-off-no-lin", !contains(r4b, "林"), head(r4b, 5));

        List<PinyinEngine.Cand> r5 = e.query("xian", true);
        check("fuzzy-xian-xiang", contains(r5, "想"), head(r5, 8));

        List<PinyinEngine.Cand> r6 = e.query("nin", true);
        check("fuzzy-nin-lin", contains(r6, "林"), head(r6, 8));

        List<PinyinEngine.Cand> r7 = e.query("fu", true);
        check("fuzzy-fu-hu", contains(r7, "湖"), head(r7, 8));

        List<PinyinEngine.Cand> r8 = e.query("xin", true);
        check("fuzzy-xin-xing", contains(r8, "星"), head(r8, 8));

        List<PinyinEngine.Cand> r9 = e.query("zang", true);
        int idxZang = indexOf(r9, "脏"), idxZhang9 = indexOf(r9, "张");
        // 模糊融合(1.0.67 用户定):开 zh/z 后 zang/zhang 同池按权重混排,不再精确在前;
        // 张(高频)可以排到脏前面,只验两边都在主池(前 15)里
        check("fuzzy-merged-zang-zhang", idxZang >= 0 && idxZang < 15 && idxZhang9 >= 0 && idxZhang9 < 15,
                "zang idx=" + idxZang + " zhang idx=" + idxZhang9);

        List<String> a1 = e.associate("我");
        check("assoc-wo", a1.contains("们") && a1.contains("知道"), a1.subList(0, Math.min(8, a1.size())).toString());
        List<String> a2 = e.associate("谢谢");
        check("assoc-xiexie", a2.contains("你"), a2.subList(0, Math.min(6, a2.size())).toString());
        List<String> a3 = e.associate("生日");
        check("assoc-shengri", a3.contains("快乐"), a3.subList(0, Math.min(6, a3.size())).toString());

        List<PinyinEngine.Cand> r13 = e.queryT9("64426");
        check("t9-nihao", contains(r13, "你好"), head(r13, 5));

        check("canon", PinyinEngine.canon("zhang").equals("zan")
                && PinyinEngine.canon("shang").equals("san")
                && PinyinEngine.canon("lin").equals("nin")
                && PinyinEngine.canon("hu").equals("fu")
                && PinyinEngine.canon("xing").equals("xin")
                && PinyinEngine.canon("feng").equals("fen")
                && PinyinEngine.canon("lan").equals("nan"),
                "zhang->" + PinyinEngine.canon("zhang") + " lin->" + PinyinEngine.canon("lin"));

        // ===== 逐词递进(连打) =====
        List<PinyinEngine.Cand> c1 = e.query("woxiangchifan", ALL);
        PinyinEngine.Cand wx = find(c1, "我想");
        // 整句优先(搜狗同款,用户新定):首选是整句"我想吃饭";逐词链的"我想"仍在,可照旧逐词选
        check("chain-first-woxiang", firstIs(c1, "我想吃饭") && wx != null && wx.consumed == 7, head(c1, 6));
        String rem1 = PinyinEngine.cutComposing("woxiangchifan", wx == null ? 0 : wx.consumed);
        check("chain-cut1", rem1.equals("chifan"), "rem=" + rem1);
        List<PinyinEngine.Cand> c2 = e.query(rem1, ALL);
        check("chain-chifan-first", firstIs(c2, "吃饭") && !c2.isEmpty() && c2.get(0).consumed == 6, head(c2, 5));
        String rem2 = PinyinEngine.cutComposing(rem1, c2.isEmpty() ? 0 : c2.get(0).consumed);
        check("chain-cut2-empty", rem2.equals(""), "rem=" + rem2);

        // nihao 整串不被前缀词挤掉(已有 r1,再验 consumed)
        check("nihao-consumed", !r1.isEmpty() && r1.get(0).consumed == 5, head(r1, 3));

        // xian 不回退:先/想都在
        check("xian-noregress", contains(r5, "先") && contains(r5, "想"), head(r5, 8));

        // 模糊前缀词:zhangyang -> 张 consumed=5(精确前缀);zanyang -> 张 consumed=3(模糊前缀)
        List<PinyinEngine.Cand> fz1 = e.query("zhangyang", ALL);
        PinyinEngine.Cand z1 = find(fz1, "张");
        check("fuzzy-prefix-zhangyang", z1 != null && z1.consumed == 5, head(fz1, 6));
        List<PinyinEngine.Cand> fz2 = e.query("zanyang", ALL);
        PinyinEngine.Cand z2 = find(fz2, "张");
        check("fuzzy-prefix-zanyang", z2 != null && z2.consumed == 3, head(fz2, 6));
        // 模糊切分取最长:zangyang 选 张 应切 4 个字母(zang),剩 yang
        List<PinyinEngine.Cand> fz3 = e.query("zangyang", ALL);
        PinyinEngine.Cand z3 = find(fz3, "张");
        check("fuzzy-cut-longest", z3 != null && z3.consumed == 4
                && PinyinEngine.cutComposing("zangyang", z3.consumed).equals("yang"),
                head(fz3, 6) + " consumed=" + (z3 == null ? -1 : z3.consumed));

        // T9 递进:woxiangchifan 的 T9 串
        String t9chain = PinyinEngine.toT9("woxiangchifan");
        List<PinyinEngine.Cand> t1 = e.queryT9(t9chain, ALL);
        PinyinEngine.Cand twx = find(t1, "我想");
        check("t9-chain-woxiang", twx != null && twx.consumed == 7, "digits=" + t9chain + " " + head(t1, 6));
        String trem1 = PinyinEngine.cutComposing(t9chain, twx == null ? 0 : twx.consumed);
        List<PinyinEngine.Cand> t2 = e.queryT9(trem1, ALL);
        check("t9-chain-chifan", trem1.equals("244326") && firstIs(t2, "吃饭")
                && !t2.isEmpty() && t2.get(0).consumed == 6, "rem=" + trem1 + " " + head(t2, 5));

        // ===== 分词符 =====
        List<PinyinEngine.Cand> zq1 = e.query("xi'an", ALL);
        check("seg-xian-xian-city", contains(zq1, "西安"), head(zq1, 6));
        boolean hasSegCand = false;
        for (PinyinEngine.Cand c : zq1) if (c.consumed == 2) { hasSegCand = true; break; }
        check("seg-has-seg-cand", hasSegCand, head(zq1, 6));
        check("seg-cut", PinyinEngine.cutComposing("xi'an", 2).equals("an")
                && PinyinEngine.cutComposing("xi'an", 4).equals(""), "cut2->an, cut4->empty");
        check("seg-an-after", contains(e.query("an", ALL), "安"), "");
        // T9 分段:94'26 = xi'an 的 T9
        List<PinyinEngine.Cand> zq2 = e.queryT9("94'26", ALL);
        check("seg-t9-xian", contains(zq2, "西安"), head(zq2, 6));
        check("seg-t9-cut", PinyinEngine.cutComposing("94'26", 2).equals("26")
                && contains(e.queryT9("26", ALL), "安"), "");

        // ===== T9 显示解读 =====
        String itp1 = e.interpretT9("64426", ALL);
        check("interpret-nihao", itp1.equals("ni'hao"), "interpret=" + itp1);
        String itp2 = e.interpretT9("9694264", ALL);
        check("interpret-woxiang", itp2.equals("wo'xiang"), "interpret=" + itp2);
        // 显示永远是字母、绝不露原始数字(大厂九键精髓),且字母数=按键数,不凭空多字母:
        // 多按一个 4 显示成一个字母 g(4 键首字母),不能猜成两个字母的 ge
        String itp3 = e.interpretT9("54264936464", ALL);
        check("interpret-no-invent", itp3.equals("jiang'ze'min'g"), "interpret=" + itp3);
        check("interpret-single-4", e.interpretT9("4", ALL).equals("g"),
                "interpret=" + e.interpretT9("4", ALL));
        check("interpret-44", e.interpretT9("44", ALL).equals("g'g"),
                "interpret=" + e.interpretT9("44", ALL));
        // 乱点长串:显示里不许出现任何数字字符
        String itp4 = e.interpretT9("8544484848", ALL);
        check("interpret-random-nodigit", !itp4.matches(".*[0-9].*"),
                "interpret=" + itp4);

        // ===== 按键纠错:按错一个相邻键,整词仍要出得来 =====
        check("correct-nihao", contains(e.queryT9("64425", ALL), "你好"),
                head(e.queryT9("64425", ALL), 8));
        check("correct-jiang", contains(e.queryT9("54265", ALL), "江"),
                head(e.queryT9("54265", ALL), 8));

        // ===== 模糊逐组开关 =====
        check("canon-mask", PinyinEngine.canon("zhang", PinyinEngine.FZ_ZH | PinyinEngine.FZ_AN).equals("zan")
                && PinyinEngine.canon("lin", ALL & ~PinyinEngine.FZ_NL).equals("lin")
                && PinyinEngine.canon("lin", ALL).equals("nin"), "");
        int maskNoNL = ALL & ~PinyinEngine.FZ_NL;
        check("group-zan-zhang", contains(e.query("zan", maskNoNL), "张"), "");
        check("group-nin-no-lin", !contains(e.query("nin", maskNoNL), "林"), "");
        check("group-zh-an-zan", contains(e.query("zan", PinyinEngine.FZ_ZH | PinyinEngine.FZ_AN), "张"), "");

        // ===== sang -> 上 真机口径(根因2/3 修复验证) =====
        List<PinyinEngine.Cand> sg = e.query("sang", ALL);
        int idxShang = indexOf(sg, "上");
        check("sang-shang-visible", idxShang >= 0 && idxShang < 8, "idx=" + idxShang + " " + head(sg, 8));
        check("sang-nofuzzy-no-shang", !contains(e.query("sang", 0), "上"), "");
        List<PinyinEngine.Cand> sgT9 = e.queryT9("7264", ALL);
        int idxShangT9 = indexOf(sgT9, "上");
        check("t9-sang-shang-visible", idxShangT9 >= 0 && idxShangT9 < 8, "idx=" + idxShangT9 + " " + head(sgT9, 8));
        check("t9-sang-nofuzzy-no-shang", !contains(e.queryT9("7264", 0), "上"), "");

        // ===== T9 拼音候选列(1.0.3 新增) =====
        // 64426 第一段音节候选含 ni 且排序靠前
        List<PinyinEngine.SegOption> so1 = e.t9SegOptions("64426");
        int niIdx = -1;
        for (int i = 0; i < so1.size(); i++) if (so1.get(i).syllable.equals("ni")) { niIdx = i; break; }
        check("col-64426-has-ni", niIdx >= 0 && niIdx <= 2, "niIdx=" + niIdx + " opts=" + segStr(so1));

        // 锁定 ni 后:候选栏首选是「你」类词,且无 consumed 小于锁定段(2 位)的候选
        List<PinyinEngine.Cand> lk1 = e.queryT9Locked("64'426", ALL, "ni");
        boolean lkNoShort = true;
        for (PinyinEngine.Cand c : lk1) if (c.consumed < 2) lkNoShort = false;
        check("col-lock-ni-first", !lk1.isEmpty() && lk1.get(0).word.startsWith("你") && lkNoShort,
                head(lk1, 6));

        // 选「你」切分后剩余段 426 的音节候选含 hao(完整覆盖,digits=3)
        PinyinEngine.Cand niCand = find(lk1, "你");
        String remAfterNi = niCand == null ? "" : PinyinEngine.cutComposing("64'426", niCand.consumed);
        PinyinEngine.SegOption haoOpt = findSeg(e.t9SegOptions(remAfterNi), "hao");
        check("col-after-ni-hao", remAfterNi.equals("426") && haoOpt != null && haoOpt.digits == 3,
                "rem=" + remAfterNi + " opts=" + segStr(e.t9SegOptions(remAfterNi)));

        // 9694264:列候选含 wo;锁定 wo 选「我」后,剩余段 94264 的列候选含 xiang
        check("col-9694264-has-wo", findSeg(e.t9SegOptions("9694264"), "wo") != null,
                segStr(e.t9SegOptions("9694264")));
        List<PinyinEngine.Cand> lk2 = e.queryT9Locked("96'94264", ALL, "wo");
        PinyinEngine.Cand woCand = find(lk2, "我");
        String remAfterWo = woCand == null ? "" : PinyinEngine.cutComposing("96'94264", woCand.consumed);
        PinyinEngine.SegOption xiangOpt = findSeg(e.t9SegOptions(remAfterWo), "xiang");
        check("col-lock-wo-xiang", woCand != null && remAfterWo.equals("94264")
                && xiangOpt != null && xiangOpt.digits == 5,
                "rem=" + remAfterWo + " opts=" + segStr(e.t9SegOptions(remAfterWo)) + " cands=" + head(lk2, 5));

        // 可见性状态函数:composing 清空/当前段为空时列隐藏,有合法解读时显示
        check("col-visible", e.t9ColumnVisible("64426") && e.t9ColumnVisible("64'426")
                && !e.t9ColumnVisible("") && !e.t9ColumnVisible("64'"), "");

        // 单个数字:没有 1 位音节,列靠预览项撑住,不能整列消失(布局跳动)
        List<PinyinEngine.SegOption> one = e.t9SegOptions("4");
        PinyinEngine.SegOption gePrev = findSeg(one, "ge");
        check("col-single-digit", !one.isEmpty() && e.t9ColumnVisible("4")
                && gePrev != null && gePrev.partial && gePrev.digits == 2,
                segStr(one));

        // 永不无候选(穷举自测结论):死组合靠回退前缀 + i/u/v 单字母映射兜底
        check("never-empty-t9-999", !e.queryT9("999", ALL).isEmpty(),
                head(e.queryT9("999", ALL), 3));
        check("never-empty-i", !e.query("i", ALL).isEmpty(), head(e.query("i", ALL), 3));
        check("never-empty-ia", !e.query("ia", ALL).isEmpty(), head(e.query("ia", ALL), 3));
        check("never-empty-v", !e.query("v", ALL).isEmpty(), head(e.query("v", ALL), 3));
        check("never-empty-uyf", !e.query("uyf", ALL).isEmpty(), head(e.query("uyf", ALL), 3));

        // T9 简拼:44/47 这类纯声母组合全拼无解,必须走简拼通道出词,否则无候选死掉
        List<PinyinEngine.Cand> j44 = e.queryT9("44", ALL);
        check("t9-jianpin-44", contains(j44, "改革") || contains(j44, "呵呵") || contains(j44, "很好"),
                head(j44, 6));
        List<PinyinEngine.Cand> j47 = e.queryT9("47", ALL);
        check("t9-jianpin-47", contains(j47, "公司") || contains(j47, "故事"),
                head(j47, 6));

        // v/u 模糊(第 9 组):驴 lv 读成 lu 也能出;关了则不能
        check("fuzzy-vu-lu-has-lv", contains(e.query("lu", PinyinEngine.FZ_VU), "驴"), "");
        check("fuzzy-vu-off-no-lv", !contains(e.query("lu", 0), "驴"), "");
        // 拼音列模糊变体:按 28 开 ch/c 模糊时列里要有 chu(此前只有 cu,chu 点不到)
        boolean colChu = false, colCu = false;
        for (PinyinEngine.SegOption o : e.t9SegOptions("28", PinyinEngine.FZ_CH)) {
            if (o.syllable.equals("chu")) colChu = true;
            if (o.syllable.equals("cu")) colCu = true;
        }
        check("segcol-28-fuzzy-has-chu", colChu && colCu, "");
        boolean colChuOff = false;
        for (PinyinEngine.SegOption o : e.t9SegOptions("28", 0)) if (o.syllable.equals("chu")) colChuOff = true;
        check("segcol-28-nofuzzy-no-chu", !colChuOff, "");
        // 整句候选(搜狗同款):长串第一候选应是全覆盖整句,consumed=整串长
        java.util.List<PinyinEngine.Cand> zs1 = e.query("nihaoma", 0);
        check("sent-nihaoma", !zs1.isEmpty() && zs1.get(0).word.equals("你好吗")
                && zs1.get(0).consumed == 7, head(zs1, 4));
        java.util.List<PinyinEngine.Cand> zs2 = e.query("wozhidao", 0);
        check("sent-wozhidao", !zs2.isEmpty() && zs2.get(0).word.equals("我知道")
                && zs2.get(0).consumed == 8, head(zs2, 4));
        java.util.List<PinyinEngine.Cand> zs3 = e.query("jintiantianqihenhao", 0);
        check("sent-jintian", !zs3.isEmpty() && zs3.get(0).word.equals("今天天气很好")
                && zs3.get(0).consumed == 19, head(zs3, 4));
        java.util.List<PinyinEngine.Cand> zs4 = e.queryT9("6442662", 0);
        check("sent-t9-nihaoma", !zs4.isEmpty() && zs4.get(0).word.equals("你好吗")
                && zs4.get(0).consumed == 7, head(zs4, 4));
        java.util.List<PinyinEngine.Cand> zs5 = e.queryT9("96944326", 0);
        check("sent-t9-wozhidao", !zs5.isEmpty() && zs5.get(0).word.equals("我知道")
                && zs5.get(0).consumed == 8, head(zs5, 4));
        // 整串本身就是一个词时不重复出整句(你好只出现一次且在首位)
        java.util.List<PinyinEngine.Cand> zs6 = e.query("nihao", 0);
        int nihaoCount = 0;
        for (PinyinEngine.Cand c : zs6) if (c.word.equals("你好")) nihaoCount++;
        check("sent-nihao-nodup", nihaoCount == 1 && firstIs(zs6, "你好"), head(zs6, 4));
        // 短串不出整句(长度<5 直接跳过):"wode" 首选我的且没有 consumed>4 的候选
        java.util.List<PinyinEngine.Cand> zs7 = e.query("wode", 0);
        boolean noLong = true;
        for (PinyinEngine.Cand c : zs7) if (c.consumed > 4) noLong = false;
        check("sent-short-none", noLong && firstIs(zs7, "我的"), head(zs7, 4));
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}

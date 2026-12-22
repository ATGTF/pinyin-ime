import com.example.pinyinime.PinyinEngine;
import java.io.*;
import java.util.*;

/**
 * 穷举自测:所有九宫格数字组合(1..maxLen 位,2-9)与 26 键字母组合(1..2 位 + 随机长串),
 * 逐个验 query/queryT9 永不返回空候选("无候选"死局),并统计拼音列无音节选项的组合数。
 */
public class ExhaustiveTest {
    public static void main(String[] args) throws Exception {
        int maxLen = args.length > 0 ? Integer.parseInt(args[0]) : 3;
        PinyinEngine e = new PinyinEngine();
        BufferedReader dr = new BufferedReader(new InputStreamReader(
                new FileInputStream("app/src/main/assets/dict.txt"), "UTF-8"), 65536);
        e.loadDict(dr); dr.close();
        BufferedReader ar = new BufferedReader(new InputStreamReader(
                new FileInputStream("app/src/main/assets/assoc.txt"), "UTF-8"), 8192);
        e.loadAssoc(ar); ar.close();
        final int ALL = PinyinEngine.FZ_ALL;
        long t0 = System.currentTimeMillis();

        // ---- 数字组合穷举 ----
        int total = 0, emptyCand = 0, emptyCol = 0;
        List<String> badCand = new ArrayList<String>();
        List<String> badCol = new ArrayList<String>();
        char[] digs = "23456789".toCharArray();
        for (int len = 1; len <= maxLen; len++) {
            int[] idx = new int[len];
            while (true) {
                StringBuilder sb = new StringBuilder();
                for (int i : idx) sb.append(digs[i]);
                String seq = sb.toString();
                total++;
                if (e.queryT9(seq, ALL).isEmpty()) {
                    emptyCand++;
                    if (badCand.size() < 20) badCand.add(seq);
                }
                if (e.t9SegOptions(seq).isEmpty()) {
                    emptyCol++;
                    if (badCol.size() < 20) badCol.add(seq);
                }
                int p = len - 1;
                while (p >= 0 && ++idx[p] == digs.length) { idx[p] = 0; p--; }
                if (p < 0) break;
            }
        }
        System.out.println("DIGITS len<=" + maxLen + " total=" + total
                + " emptyCandidates=" + emptyCand + " " + badCand
                + " emptyColumnOptions=" + emptyCol + " " + badCol);

        // ---- 数字长串随机抽查(5..8 位) ----
        Random rnd = new Random(42);
        int rTotal = 0, rEmpty = 0;
        List<String> rBad = new ArrayList<String>();
        for (int k = 0; k < 800; k++) {
            int len = 5 + rnd.nextInt(4);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < len; i++) sb.append(digs[rnd.nextInt(digs.length)]);
            String seq = sb.toString();
            rTotal++;
            if (e.queryT9(seq, ALL).isEmpty()) {
                rEmpty++;
                if (rBad.size() < 20) rBad.add(seq);
            }
        }
        System.out.println("DIGITS random5-8 total=" + rTotal + " emptyCandidates=" + rEmpty + " " + rBad);

        // ---- 字母组合穷举(1..2 位) ----
        int lTotal = 0, lEmpty = 0;
        List<String> lBad = new ArrayList<String>();
        for (char a = 'a'; a <= 'z'; a++) {
            lTotal++;
            if (e.query(String.valueOf(a), ALL).isEmpty()) { lEmpty++; lBad.add(String.valueOf(a)); }
            for (char b = 'a'; b <= 'z'; b++) {
                String seq = "" + a + b;
                lTotal++;
                if (e.query(seq, ALL).isEmpty()) {
                    lEmpty++;
                    if (lBad.size() < 20) lBad.add(seq);
                }
            }
        }
        System.out.println("LETTERS len<=2 total=" + lTotal + " emptyCandidates=" + lEmpty + " " + lBad);

        // ---- 字母长串随机抽查(3..6 位) ----
        int qTotal = 0, qEmpty = 0;
        List<String> qBad = new ArrayList<String>();
        for (int k = 0; k < 800; k++) {
            int len = 3 + rnd.nextInt(4);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < len; i++) sb.append((char) ('a' + rnd.nextInt(26)));
            String seq = sb.toString();
            qTotal++;
            if (e.query(seq, ALL).isEmpty()) {
                qEmpty++;
                if (qBad.size() < 20) qBad.add(seq);
            }
        }
        System.out.println("LETTERS random3-6 total=" + qTotal + " emptyCandidates=" + qEmpty + " " + qBad);

        long ms = System.currentTimeMillis() - t0;
        System.out.println("EXHAUSTIVE_DONE ms=" + ms);
        if (emptyCand + rEmpty + lEmpty + qEmpty > 0) System.exit(1);
    }
}

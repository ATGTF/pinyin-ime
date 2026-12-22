import com.example.pinyinime.PinyinEngine;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Random;

/**
 * 穷举检查组合区拼音解读 interpretT9 的不变量:
 * 显示出的音节拼回数字 + 原样数字尾巴,必须与输入数字串逐字相等——
 * 即显示绝不凭空多字母、也不吞键。1~4 位全穷举 + 5~12 位随机 + 带分词符。
 */
public class InterpretTest {
    static int bad = 0, total = 0;

    static void check(PinyinEngine e, String digits) {
        total++;
        String shown = e.interpretT9(digits, PinyinEngine.FZ_ALL);
        // 按段校验:interpret 按 ' 分段输出,空格分 token;字母 token 拼回数字,数字 token 原样
        String[] inSegs = digits.split("'", -1);
        String[] toks = shown.length() == 0 ? new String[0] : shown.split("'");
        int ti = 0;
        for (String seg : inSegs) {
            StringBuilder rebuilt = new StringBuilder();
            while (rebuilt.length() < seg.length() && ti < toks.length) {
                String t = toks[ti++];
                if (t.matches("[0-9]+")) rebuilt.append(t);
                else rebuilt.append(PinyinEngine.toT9(t));
            }
            if (!rebuilt.toString().equals(seg)) {
                if (bad < 10) System.out.println("BAD digits=" + digits + " shown=" + shown
                        + " seg=" + seg + " rebuilt=" + rebuilt);
                bad++;
                return;
            }
        }
        if (ti != toks.length) {
            if (bad < 10) System.out.println("BAD-TOKENS digits=" + digits + " shown=" + shown);
            bad++;
        }
    }

    public static void main(String[] args) throws Exception {
        PinyinEngine e = new PinyinEngine();
        java.io.BufferedReader dr = new java.io.BufferedReader(new java.io.InputStreamReader(
                new FileInputStream(args[0]), "UTF-8"), 65536);
        e.loadDict(dr);
        dr.close();
        // 1~4 位全穷举(数字 2-9)
        String D = "23456789";
        for (int len = 1; len <= 4; len++) {
            int[] idx = new int[len];
            while (true) {
                StringBuilder sb = new StringBuilder();
                for (int i : idx) sb.append(D.charAt(i));
                check(e, sb.toString());
                int p = len - 1;
                while (p >= 0 && ++idx[p] == 8) { idx[p] = 0; p--; }
                if (p < 0) break;
            }
        }
        // 5~12 位随机
        Random r = new Random(42);
        for (int i = 0; i < 3000; i++) {
            int len = 5 + r.nextInt(8);
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < len; j++) sb.append(D.charAt(r.nextInt(8)));
            check(e, sb.toString());
        }
        // 带分词符
        for (int i = 0; i < 500; i++) {
            int len = 3 + r.nextInt(6);
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < len; j++) sb.append(D.charAt(r.nextInt(8)));
            sb.insert(1 + r.nextInt(len - 1), '\'');
            check(e, sb.toString());
        }
        // 字母侧:syllabify 只许加空格,不许添字母
        String[] pys = {"jiangzemin", "nihao", "woxiangchifan", "zhonghuarenmin",
                "xian", "lv", "nue", "yinxing", "a", "i", "u", "v", "ong"};
        for (String p : pys) {
            total++;
            String s = e.syllabify(p).replace(" ", "");
            if (!s.equals(p)) { System.out.println("BAD syllabify " + p + " -> " + s); bad++; }
        }
        System.out.println("INTERPRET total=" + total + " bad=" + bad);
    }
}

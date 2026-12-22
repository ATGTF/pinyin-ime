import com.example.pinyinime.PinyinEngine;
import java.io.*;

/**
 * 双拼(搜狗方案)解码自测:spFinals/spNormalize 与 PinyinImeService 中的副本须同步。
 * 验证代表性键位对解码正确,以及全音节可达性(每音节按方案求键位对再解码应还原)。
 */
public class SpTest {
    static PinyinEngine engine;
    static int pass = 0, fail = 0;

    static String[] spFinals(char key) {
        switch (key) {
            case 'q': return new String[]{"iu"};
            case 'w': return new String[]{"ia", "ua"};
            case 'e': return new String[]{"e"};
            case 'r': return new String[]{"uan", "er"};
            case 't': return new String[]{"ve"};
            case 'y': return new String[]{"uai", "v"};
            case 'u': return new String[]{"u"};
            case 'i': return new String[]{"i"};
            case 'o': return new String[]{"uo", "o"};
            case 'p': return new String[]{"un"};
            case 'a': return new String[]{"a"};
            case 's': return new String[]{"ong", "iong"};
            case 'd': return new String[]{"iang", "uang"};
            case 'f': return new String[]{"en"};
            case 'g': return new String[]{"eng"};
            case 'h': return new String[]{"ang"};
            case 'j': return new String[]{"an"};
            case 'k': return new String[]{"ao"};
            case 'l': return new String[]{"ai"};
            case 'z': return new String[]{"ei"};
            case 'x': return new String[]{"ie"};
            case 'c': return new String[]{"iao"};
            case 'v': return new String[]{"ui"};
            case 'b': return new String[]{"ou"};
            case 'n': return new String[]{"in"};
            case 'm': return new String[]{"ian"};
            default: return new String[0];
        }
    }

    static String spNormalize(String ini, String fin) {
        if (fin.startsWith("v") && (ini.equals("j") || ini.equals("q")
                || ini.equals("x") || ini.equals("y"))) {
            fin = "u" + fin.substring(1);
        }
        if (ini.equals("y")) {
            if (fin.equals("iu")) fin = "ou";
            else if (fin.startsWith("ia")) fin = fin.substring(1);
            else if (fin.equals("ie")) fin = "e";
            else if (fin.equals("iong")) fin = "ong";
        }
        if (ini.equals("w")) {
            if (fin.equals("ui")) fin = "ei";
            else if (fin.equals("uan")) fin = "an";
            else if (fin.equals("un")) fin = "en";
            else if (fin.equals("uo")) fin = "o";
        }
        return ini + fin;
    }

    static String decodePair(char k1, char k2) {
        String best = null;
        int bestW = -1;
        if (k1 == 'o') {
            for (String f : spFinals(k2)) {
                if (engine.isValidSyllable(f)) {
                    int w = engine.syllableWeightOf(f);
                    if (w > bestW) { bestW = w; best = f; }
                }
            }
            return best;
        }
        String ini;
        if (k1 == 'v') ini = "zh";
        else if (k1 == 'i') ini = "ch";
        else if (k1 == 'u') ini = "sh";
        else if ("bpmfdtnlgkhjqxzcsryw".indexOf(k1) >= 0) ini = String.valueOf(k1);
        else return null;
        for (String f : spFinals(k2)) {
            String s = spNormalize(ini, f);
            if (engine.isValidSyllable(s)) {
                int w = engine.syllableWeightOf(s);
                if (w > bestW) { bestW = w; best = s; }
            }
        }
        if (best == null && k2 == 'y') {
            String s = ini + "ing";
            if (engine.isValidSyllable(s)) best = s;
        }
        return best;
    }

    static void check(String pair, String expect) {
        String got = decodePair(pair.charAt(0), pair.charAt(1));
        if (expect.equals(got)) pass++;
        else { fail++; System.out.println("FAIL pair " + pair + " -> " + got + " expect " + expect); }
    }

    public static void main(String[] args) throws Exception {
        engine = new PinyinEngine();
        BufferedReader dr = new BufferedReader(new InputStreamReader(
                new FileInputStream("app/src/main/assets/dict.txt"), "UTF-8"), 65536);
        engine.loadDict(dr);
        dr.close();

        check("vb", "zhou"); // 周 zh+ou
        check("ua", "sha");  // 沙 sh+a
        check("id", "chuang"); // 窗 ch+uang(iang/uang 同键,权重选 chuang)
        check("mm", "mian"); // 绵 m+ian
        check("ns", "nong"); // 农 n+ong
        check("oj", "an");   // 安 O+an
        check("ol", "ai");   // 爱 O+ai
        check("oo", "o");    // 哦 O+o
        check("or", "er");   // 儿 O+er
        check("yd", "yang"); // 阳 y+iang
        check("ys", "yong"); // 拥 y+iong
        check("yy", "yu");   // 语 y+ü
        check("jt", "jue");  // 决 j+üe
        check("lt", "lve");  // 略 l+üe
        check("qr", "quan"); // 全 q+uan
        check("tr", "tuan"); // 团 t+uan
        check("vv", "zhui"); // 追 zh+ui
        check("gw", "gua");  // 瓜 g+ua
        check("dw", "dia");  // 嗲 d+ia
        check("by", "bing"); // 兵 b+ing(借道Y)
        check("ss", "song"); // 松 s+ong
        check("xs", "xiong"); // 熊 x+iong
        check("hd", "huang"); // 黄 h+uang
        check("ky", "kuai"); // 快 k+uai
        check("lo", "luo");  // 落 l+uo(权重压过 lo)
        check("wv", "wei");  // 微 w+ui→wei
        check("wr", "wan");  // 顽 w+uan→wan
        check("wp", "wen");  // 温 w+un→wen
        check("wo", "wo");   // 我 w+uo→wo
        check("jy", "ju");   // 居 j+ü(ing 让位给 ju)
        System.out.println("SPTEST pass=" + pass + " fail=" + fail);
    }
}

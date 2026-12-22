package com.example.pinyinime;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 内置文字翻译三引擎:谷歌(gtx 非官方接口)/ MyMemory(免费额度)/ 用户自己的
 * OpenAI 兼容 AI 接口。纯 Java 不依赖 Android,可在电脑上直接编译实测解析逻辑。
 * 语言代码内部统一 zh/en/ja,各引擎调用时再映射。
 */
public class TranslateEngine {

    public static final int ENGINE_AUTO = 0;
    public static final int ENGINE_GOOGLE = 1;
    public static final int ENGINE_MYMEMORY = 2;
    public static final int ENGINE_AI = 3;

    private static final String UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";

    public static class Result {
        public String text;       // 成功时的译文
        public String error;      // 失败时的中文短原因
        public String engineUsed; // 实际产出译文的引擎名(自动模式告知用户切了哪个)
        public String note;       // 自动模式回退说明,如「谷歌连不上,已切MyMemory」
    }

    static class TransException extends Exception {
        TransException(String msg) { super(msg); }
    }

    /**
     * @param engine ENGINE_* 之一;自动=谷歌→MyMemory→我的AI(已配置才试)
     * @param sl/tl  zh/en/ja
     */
    public static Result translate(int engine, String sl, String tl, String text,
                                   String aiBase, String aiModel, char[] aiKey,
                                   String aiBlockedReason) {
        Result r = new Result();
        if (text == null || text.trim().length() == 0) {
            r.error = "原文为空";
            return r;
        }
        if (engine == ENGINE_AI && aiBlockedReason != null) {
            r.error = aiBlockedReason;
            return r;
        }
        if (engine == ENGINE_GOOGLE || engine == ENGINE_MYMEMORY || engine == ENGINE_AI) {
            try {
                r.text = callOne(engine, sl, tl, text, aiBase, aiModel, aiKey);
                r.engineUsed = engineName(engine);
            } catch (TransException e) {
                r.error = e.getMessage();
            }
            return r;
        }
        // 自动:依次试,任一成功即用;全失败显示最后一个错误
        int[] order = {ENGINE_GOOGLE, ENGINE_MYMEMORY, ENGINE_AI};
        String firstFail = null;
        for (int e : order) {
            if (e == ENGINE_AI && aiBlockedReason != null) {
                // root/调试环境拒绝用 AI Key:谷歌/MyMemory 不受影响,全失败时把这条作为最后错误
                r.error = aiBlockedReason;
                continue;
            }
            if (e == ENGINE_AI && !aiConfigured(aiBase, aiModel, aiKey)) continue;
            try {
                r.text = callOne(e, sl, tl, text, aiBase, aiModel, aiKey);
                r.engineUsed = engineName(e);
                if (firstFail != null) r.note = firstFail + ",已切" + r.engineUsed;
                return r;
            } catch (TransException ex) {
                if (firstFail == null) firstFail = ex.getMessage();
                r.error = ex.getMessage();
            }
        }
        if (r.error == null) r.error = "翻译失败";
        return r;
    }

    public static boolean aiConfigured(String base, String model, char[] key) {
        return base != null && base.trim().length() > 0
                && model != null && model.trim().length() > 0
                && key != null && key.length > 0;
    }

    public static String engineName(int engine) {
        switch (engine) {
            case ENGINE_GOOGLE: return "谷歌";
            case ENGINE_MYMEMORY: return "MyMemory";
            case ENGINE_AI: return "我的AI";
            default: return "自动";
        }
    }

    private static String callOne(int engine, String sl, String tl, String text,
                                  String aiBase, String aiModel, char[] aiKey)
            throws TransException {
        switch (engine) {
            case ENGINE_GOOGLE: return google(sl, tl, text);
            case ENGINE_MYMEMORY: return myMemory(sl, tl, text);
            case ENGINE_AI: return ai(sl, tl, text, aiBase, aiModel, aiKey);
            default: throw new TransException("未知引擎");
        }
    }

    private static String googleCode(String lang) {
        return "zh".equals(lang) ? "zh-CN" : lang;
    }

    private static String langName(String lang) {
        if ("zh".equals(lang)) return "中文";
        if ("ja".equals(lang)) return "日语";
        return "英语";
    }

    // ---------------- 谷歌 ----------------

    static String google(String sl, String tl, String text) throws TransException {
        String url;
        try {
            url = "https://translate.googleapis.com/translate_a/single?client=gtx"
                    + "&sl=" + googleCode(sl) + "&tl=" + googleCode(tl)
                    + "&dt=t&q=" + URLEncoder.encode(text, "UTF-8");
        } catch (Exception e) {
            throw new TransException("谷歌请求拼装失败");
        }
        String body = httpGet(url, "谷歌连不上(国内需开代理)");
        return parseGoogle(body);
    }

    /** 返回形如 [[["译文段","原文段",...],["译文段2",...]],...],拼 [0] 里每段 [0] */
    static String parseGoogle(String body) throws TransException {
        try {
            Object root = new JsonParser(body).parse();
            List<?> outer = (List<?>) root;
            List<?> segs = (List<?>) outer.get(0);
            StringBuilder sb = new StringBuilder();
            for (Object o : segs) {
                List<?> seg = (List<?>) o;
                if (!seg.isEmpty() && seg.get(0) instanceof String) sb.append((String) seg.get(0));
            }
            if (sb.length() == 0) throw new TransException("谷歌没返回译文");
            return sb.toString();
        } catch (TransException e) {
            throw e;
        } catch (Exception e) {
            throw new TransException("谷歌返回看不懂");
        }
    }

    // ---------------- MyMemory ----------------

    static String myMemory(String sl, String tl, String text) throws TransException {
        // 免费接口单次约 500 字上限:超 450 按句切分多次请求再拼
        List<String> chunks = splitChunks(text, 450);
        StringBuilder out = new StringBuilder();
        for (String chunk : chunks) {
            String url;
            try {
                url = "https://api.mymemory.translated.net/get?q="
                        + URLEncoder.encode(chunk, "UTF-8")
                        + "&langpair=" + googleCode(sl) + "%7C" + googleCode(tl);
            } catch (Exception e) {
                throw new TransException("MyMemory请求拼装失败");
            }
            String body = httpGet(url, "MyMemory连不上");
            out.append(parseMyMemory(body));
        }
        if (out.length() == 0) throw new TransException("MyMemory没返回译文");
        return out.toString();
    }

    static String parseMyMemory(String body) throws TransException {
        try {
            Object root = new JsonParser(body).parse();
            Map<?, ?> m = (Map<?, ?>) root;
            Object status = m.get("responseStatus");
            String st = status == null ? "" : String.valueOf(status).trim();
            // 状态可能是数字 200/429,也可能是字符串 "200"
            if (st.endsWith(".0")) st = st.substring(0, st.length() - 2);
            Map<?, ?> data = (Map<?, ?>) m.get("responseData");
            String translated = data == null ? null : (String) data.get("translatedText");
            if ("429".equals(st) || (translated != null && translated.contains("MYMEMORY WARNING"))) {
                throw new TransException("MyMemory今日免费额度用完");
            }
            if (!"200".equals(st)) {
                throw new TransException("MyMemory翻译失败(" + st + ")");
            }
            if (translated == null || translated.length() == 0) {
                throw new TransException("MyMemory没返回译文");
            }
            return translated;
        } catch (TransException e) {
            throw e;
        } catch (Exception e) {
            throw new TransException("MyMemory返回看不懂");
        }
    }

    /** 按句末标点切,每块不超过 max 字;无标点的长串硬切 */
    static List<String> splitChunks(String text, int max) {
        List<String> chunks = new ArrayList<String>();
        String rest = text;
        while (rest.length() > max) {
            int cut = -1;
            for (int i = max - 1; i >= max / 2; i--) {
                char c = rest.charAt(i);
                if ("。！？.!?\n；;".indexOf(c) >= 0) { cut = i + 1; break; }
            }
            if (cut < 0) cut = max;
            chunks.add(rest.substring(0, cut));
            rest = rest.substring(cut);
        }
        if (rest.length() > 0) chunks.add(rest);
        return chunks;
    }

    // ---------------- 我的AI(OpenAI 兼容) ----------------

    /** 用户填 https://x.com / https://x.com/v1 / 完整 .../chat/completions 都归一 */
    static String normalizeAiUrl(String base) {
        String b = base.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (b.endsWith("/chat/completions")) return b;
        if (b.endsWith("/v1")) return b + "/chat/completions";
        return b + "/v1/chat/completions";
    }

    static String ai(String sl, String tl, String text,
                     String base, String model, char[] key) throws TransException {
        if (!aiConfigured(base, model, key)) {
            throw new TransException("我的AI未配置(去APP设置里填)");
        }
        String body = buildAiBody(model, base, sl, tl, text);
        String resp = httpPost(normalizeAiUrl(base), body, key);
        return parseAi(resp);
    }

    static String buildAiBody(String model, String base, String sl, String tl, String text) {
        // 省字节提示词(用户定):不发 system,只一条 user,要求地道当地人说法
        String prompt = "地道" + langName(tl) + "(当地人说法),只输出译文:\n" + text;
        StringBuilder sb = new StringBuilder();
        sb.append("{\"model\":").append(jsonQuote(model.trim()))
                .append(",\"messages\":[{\"role\":\"user\",\"content\":")
                .append(jsonQuote(prompt)).append("}]");
        // 不发 temperature:Kimi 新模型温度固定,传 0.3 会被拒;顺带省字节
        // 千问(百炼)混合思考模型默认可能开思考拖慢翻译,兼容模式可关;只对千问加,别家不加未知参数
        if (base != null && base.toLowerCase().contains("dashscope")) {
            sb.append(",\"enable_thinking\":false");
        }
        sb.append("}");
        return sb.toString();
    }

    static String parseAi(String body) throws TransException {
        try {
            Object root = new JsonParser(body).parse();
            Map<?, ?> m = (Map<?, ?>) root;
            List<?> choices = (List<?>) m.get("choices");
            if (choices == null || choices.isEmpty()) {
                // 有些服务商 HTTP 200 正文里带 error,透传其 message
                String em = errorMessageOf(m);
                throw new TransException(em != null
                        ? "我的AI请求失败: " + em : "我的AI没返回译文");
            }
            Map<?, ?> first = (Map<?, ?>) choices.get(0);
            Map<?, ?> msg = (Map<?, ?>) first.get("message");
            // content 可能是字符串,也可能是 [{type:text,text:...}] 数组(部分兼容接口)
            // 只取 content,绝不拿 reasoning_content(思考过程)当译文
            String content = msg == null ? null : contentText(msg.get("content"));
            if (content == null) throw new TransException("我的AI没返回译文");
            content = content.trim();
            // 去掉模型偶尔加的代码围栏
            if (content.startsWith("```")) {
                int nl = content.indexOf('\n');
                if (nl >= 0) content = content.substring(nl + 1);
                if (content.endsWith("```")) content = content.substring(0, content.length() - 3);
                content = content.trim();
            }
            if (content.length() == 0) throw new TransException("我的AI没返回译文");
            return content;
        } catch (TransException e) {
            throw e;
        } catch (Exception e) {
            throw new TransException("我的AI返回看不懂");
        }
    }

    /** content 字符串原样返回;数组则拼接各段 text;其它形态返回 null */
    static String contentText(Object content) {
        if (content instanceof String) return (String) content;
        if (content instanceof List) {
            StringBuilder sb = new StringBuilder();
            for (Object o : (List<?>) content) {
                if (o instanceof Map) {
                    Object t = ((Map<?, ?>) o).get("text");
                    if (t instanceof String) sb.append((String) t);
                } else if (o instanceof String) {
                    sb.append((String) o);
                }
            }
            return sb.length() > 0 ? sb.toString() : null;
        }
        return null;
    }

    /** 从已解析的响应对象里取 error.message,截断到约 60 字;没有返回 null */
    static String errorMessageOf(Map<?, ?> m) {
        if (m == null) return null;
        Object err = m.get("error");
        String msg = null;
        if (err instanceof Map) {
            Object v = ((Map<?, ?>) err).get("message");
            if (v instanceof String) msg = (String) v;
        } else if (err instanceof String) {
            msg = (String) err;
        }
        if (msg == null) {
            Object v = m.get("message");
            if (v instanceof String) msg = (String) v;
        }
        if (msg == null) return null;
        msg = msg.trim().replaceAll("\\s+", " ");
        if (msg.length() == 0) return null;
        if (msg.length() > 60) msg = msg.substring(0, 60) + "…";
        return msg;
    }

    /** 从错误响应正文(JSON)里取 error.message;解析不到返回 null */
    static String extractErrorMessage(String body) {
        if (body == null || body.trim().length() == 0) return null;
        try {
            Object root = new JsonParser(body).parse();
            if (root instanceof Map) return errorMessageOf((Map<?, ?>) root);
        } catch (Exception e) { /* 不是 JSON 就不透传 */ }
        return null;
    }

    // ---------------- HTTP ----------------

    private static String httpGet(String url, String failMsg) throws TransException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", UA);
            int code = conn.getResponseCode();
            String body = readAll(code >= 200 && code < 300
                    ? conn.getInputStream() : conn.getErrorStream());
            // MyMemory 额度用完时 HTTP 可能直接 429,正文里有警告,交给解析层判
            if (code == 429 && body != null && body.contains("MYMEMORY")) return body;
            if (code < 200 || code >= 300) throw new TransException(failMsg + "(HTTP " + code + ")");
            return body;
        } catch (TransException e) {
            throw e;
        } catch (Exception e) {
            throw new TransException(failMsg);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String httpPost(String url, String jsonBody, char[] bearerKey)
            throws TransException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(30000); // AI 生成译文比普通翻译接口慢,读超时放宽
            conn.setDoOutput(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Content-Type", "application/json");
            // 拼头这一下 String 不可避免,用完即弃,不缓存到任何字段
            conn.setRequestProperty("Authorization", "Bearer " + new String(bearerKey).trim());
            byte[] out = jsonBody.getBytes("UTF-8");
            OutputStream os = conn.getOutputStream();
            os.write(out);
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            String body = readAll(code >= 200 && code < 300
                    ? conn.getInputStream() : conn.getErrorStream());
            if (code == 401 || code == 403) {
                String em = extractErrorMessage(body);
                throw new TransException("我的AI鉴权失败(HTTP " + code + ",检查Key)"
                        + (em != null ? ": " + em : ""));
            }
            if (code < 200 || code >= 300) {
                String em = extractErrorMessage(body);
                throw new TransException("我的AI请求失败(HTTP " + code + ")"
                        + (em != null ? ": " + em : ""));
            }
            return body;
        } catch (TransException e) {
            throw e;
        } catch (Exception e) {
            throw new TransException("我的AI连不上(检查接口地址)");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] tmp = new byte[4096];
        int n;
        while ((n = in.read(tmp)) != -1) buf.write(tmp, 0, n);
        in.close();
        return buf.toString("UTF-8");
    }

    static String jsonQuote(String s) {
        StringBuilder sb = new StringBuilder();
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /** 极小 JSON 解析器:够解析三家返回(对象/数组/字符串/数字/布尔/null) */
    static class JsonParser {
        private final String s;
        private int pos;

        JsonParser(String s) { this.s = s == null ? "" : s; }

        Object parse() {
            Object v = value();
            skipWs();
            return v;
        }

        private void skipWs() {
            while (pos < s.length() && " \t\r\n".indexOf(s.charAt(pos)) >= 0) pos++;
        }

        private Object value() {
            skipWs();
            if (pos >= s.length()) throw new IllegalArgumentException("eof");
            char c = s.charAt(pos);
            if (c == '{') return object();
            if (c == '[') return array();
            if (c == '"') return string();
            if (c == 't') { expect("true"); return Boolean.TRUE; }
            if (c == 'f') { expect("false"); return Boolean.FALSE; }
            if (c == 'n') { expect("null"); return null; }
            return number();
        }

        private void expect(String lit) {
            if (!s.startsWith(lit, pos)) throw new IllegalArgumentException("bad lit");
            pos += lit.length();
        }

        private Map<String, Object> object() {
            Map<String, Object> m = new HashMap<String, Object>();
            pos++; // {
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return m; }
            while (true) {
                skipWs();
                String k = string();
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != ':') {
                    throw new IllegalArgumentException("no colon");
                }
                pos++;
                m.put(k, value());
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ',') { pos++; continue; }
                if (pos < s.length() && s.charAt(pos) == '}') { pos++; return m; }
                throw new IllegalArgumentException("bad object");
            }
        }

        private List<Object> array() {
            List<Object> list = new ArrayList<Object>();
            pos++; // [
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') { pos++; return list; }
            while (true) {
                list.add(value());
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ',') { pos++; continue; }
                if (pos < s.length() && s.charAt(pos) == ']') { pos++; return list; }
                throw new IllegalArgumentException("bad array");
            }
        }

        private String string() {
            if (pos >= s.length() || s.charAt(pos) != '"') {
                throw new IllegalArgumentException("no quote");
            }
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) break;
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u': {
                            if (pos + 4 > s.length()) throw new IllegalArgumentException("bad \\u");
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        }
                        default: throw new IllegalArgumentException("bad escape");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Object number() {
            int start = pos;
            while (pos < s.length() && "-+0123456789.eE".indexOf(s.charAt(pos)) >= 0) pos++;
            if (start == pos) throw new IllegalArgumentException("bad value");
            String num = s.substring(start, pos);
            try {
                return Double.valueOf(num);
            } catch (Exception e) {
                throw new IllegalArgumentException("bad number");
            }
        }
    }
}

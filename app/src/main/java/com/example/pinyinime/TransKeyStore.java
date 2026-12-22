package com.example.pinyinime;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Debug;
import android.util.Base64;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 翻译用 AI API Key 的最强规格存储(用户要求防 root):
 * - 主密钥由 AndroidKeyStore 生成、不可导出:AES-256-GCM、随机 IV 强制;
 * - API 28+ 优先 StrongBox,失败降级普通 KeyStore(TEE),再失败才软件,并如实标注级别;
 * - API 28+ setUnlockedDeviceRequired(true):锁屏状态不可解密;
 * - prefs 只存密文+IV(Base64),绝不明文、绝不打日志;
 * - 解密前做 root/hook 检测,命中拒绝解密(谷歌/MyMemory 不受影响);
 * - 明文以 char[] 短命传递,调用方用完清零,不缓存 String 字段。
 * 上限说明:硬件 KeyStore 防「拷走密文离线解」和「导出密钥」;root 若 hook 本进程
 * 内存,仍可能截获使用瞬间的明文——检测是纵深防御,不是绝对保证。
 */
public class TransKeyStore {

    private static final String KS_ALIAS = "pinyinime_trans_master";
    private static final String PREF_KEY = "trans_ai_key_enc";      // 密文+IV,Base64
    private static final String PREF_LEVEL = "trans_key_level";     // strongbox/tee/software
    private static final String PREF_UNLOCKED = "trans_key_unlocked"; // 是否启用锁屏保护
    private static final String PREF_SW_KEY = "trans_sw_master";    // 仅软件降级时:软件主密钥

    public static final String BLOCKED_MSG =
            "检测到 root/调试环境，已拒绝使用 AI Key（谷歌/MyMemory 不受影响）";

    public static boolean hasKey(Context ctx) {
        return prefs(ctx).contains(PREF_KEY);
    }

    // ---------------- 加密写入 ----------------

    /** plaintext 调用方负责用完清零;本方法内部的 byte[] 用完即清 */
    public static void putKey(Context ctx, char[] plaintext) throws Exception {
        byte[] plain = charsToBytes(plaintext);
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, masterKey(ctx));
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(plain);
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            prefs(ctx).edit().putString(PREF_KEY, Base64.encodeToString(out, Base64.NO_WRAP)).apply();
            Arrays.fill(out, (byte) 0);
            Arrays.fill(ct, (byte) 0);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    // ---------------- 解密读取(先过 root/hook 检测) ----------------

    public static class KeyResult {
        public char[] key;          // 成功时的明文(调用方用完 Arrays.fill 清零)
        public String blockedReason; // 检测命中时的拒绝原因
    }

    /** 没存过 Key 返回 key=null 且 blockedReason=null(按未配置处理) */
    public static KeyResult getKey(Context ctx) {
        KeyResult r = new KeyResult();
        if (!hasKey(ctx)) return r;
        if (detectThreat(ctx) != null) {
            r.blockedReason = BLOCKED_MSG;
            return r;
        }
        byte[] plain = null;
        try {
            String v = prefs(ctx).getString(PREF_KEY, null);
            if (v == null) return r;
            byte[] all = Base64.decode(v, Base64.DEFAULT);
            if (all.length <= 12) return r;
            byte[] iv = Arrays.copyOfRange(all, 0, 12);
            byte[] ct = Arrays.copyOfRange(all, 12, all.length);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, masterKey(ctx), new GCMParameterSpec(128, iv));
            plain = c.doFinal(ct);
            Arrays.fill(all, (byte) 0);
            Arrays.fill(ct, (byte) 0);
            CharBuffer cb = Charset.forName("UTF-8").decode(ByteBuffer.wrap(plain));
            r.key = new char[cb.remaining()];
            cb.get(r.key);
            if (cb.hasArray()) Arrays.fill(cb.array(), '\0');
            return r;
        } catch (Exception e) {
            // 锁屏不可解/KeyStore 异常等:按未配置处理,不打日志(防泄漏),不崩键盘
            r.key = null;
            return r;
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    private static byte[] charsToBytes(char[] chars) {
        ByteBuffer bb = Charset.forName("UTF-8").encode(CharBuffer.wrap(chars));
        byte[] out = new byte[bb.remaining()];
        bb.get(out);
        if (bb.hasArray()) Arrays.fill(bb.array(), (byte) 0);
        return out;
    }

    // ---------------- root / hook 检测(宁缺毋滥,普通未 root 机零命中) ----------------

    /** 返回命中的特征描述,未命中返回 null。含本地端口探测,须在子线程调用 */
    public static String detectThreat(Context ctx) {
        try {
            if (Debug.isDebuggerConnected() || Debug.waitingForDebugger()) return "debugger";
            // su 二进制常见路径
            String[] suPaths = {
                    "/system/bin/su", "/system/xbin/su", "/sbin/su", "/system/sbin/su",
                    "/vendor/bin/su", "/su/bin/su", "/data/local/xbin/su", "/data/local/bin/su",
                    "/system/app/Superuser.apk", "/system/app/SuperSU.apk"};
            for (String p : suPaths) if (new File(p).exists()) return "su:" + p;
            // Magisk 痕迹
            String[] magiskPaths = {"/data/adb/magisk", "/sbin/.magisk", "/data/adb/modules"};
            for (String p : magiskPaths) if (new File(p).exists()) return "magisk:" + p;
            String[] magiskPkgs = {"com.topjohnwu.magisk", "io.github.huskydg.magisk",
                    "io.github.vvb2060.magisk"};
            for (String pkg : magiskPkgs) {
                try {
                    ctx.getPackageManager().getPackageInfo(pkg, 0);
                    return "magisk-pkg:" + pkg;
                } catch (Exception ignored) { /* 没装或不可见 */ }
            }
            // ro.debuggable=1 只出现在 userdebug/eng 或被改过的系统
            try {
                Class<?> sp = Class.forName("android.os.SystemProperties");
                String v = (String) sp.getMethod("get", String.class).invoke(null, "ro.debuggable");
                if ("1".equals(v)) return "ro.debuggable";
            } catch (Exception ignored) {}
            // Frida:进程内存映射含 frida 特征
            try {
                BufferedReader br = new BufferedReader(new FileReader("/proc/self/maps"));
                String line;
                boolean hit = false;
                while ((line = br.readLine()) != null) {
                    String low = line.toLowerCase(java.util.Locale.US);
                    if (low.contains("frida") || low.contains("gum-js-loop")) { hit = true; break; }
                }
                br.close();
                if (hit) return "frida-maps";
            } catch (Exception ignored) {}
            // Frida 默认端口 27042 有监听
            try {
                Socket sock = new Socket();
                sock.connect(new InetSocketAddress("127.0.0.1", 27042), 150);
                sock.close();
                return "frida-port";
            } catch (Exception ignored) { /* 连不上=没监听,正常 */ }
        } catch (Exception ignored) { /* 检测本身异常不误伤 */ }
        return null;
    }

    // ---------------- 主密钥与级别标注 ----------------

    /** 当前加密级别小字(设置页展示);会确保主密钥已生成以便如实标注 */
    public static String levelLabel(Context ctx) {
        try {
            masterKey(ctx);
        } catch (Exception e) {
            return "Key 加密：软件级（本机 KeyStore 不可用）";
        }
        String level = prefs(ctx).getString(PREF_LEVEL, "tee");
        boolean unlocked = prefs(ctx).getBoolean(PREF_UNLOCKED, false);
        String base;
        if ("strongbox".equals(level)) base = "Key 加密：StrongBox 硬件级";
        else if ("software".equals(level)) base = "Key 加密：软件级（本机无硬件 KeyStore）";
        else base = "Key 加密：TEE 硬件级";
        if (Build.VERSION.SDK_INT >= 28 && !"software".equals(level)) {
            base += unlocked ? "，锁屏不可解密" : "，锁屏保护未启用";
        }
        return base;
    }

    private static final Object LOCK = new Object();

    private static SecretKey masterKey(Context ctx) throws Exception {
        // 设置页子线程(查级别)与点保存可能同时首生成主密钥:串行化防别名被覆盖
        synchronized (LOCK) {
            return masterKeyLocked(ctx);
        }
    }

    private static SecretKey masterKeyLocked(Context ctx) throws Exception {
        if (Build.VERSION.SDK_INT < 23) return softwareKey(ctx); // 老系统无 AES KeyStore
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KS_ALIAS)) {
            return (SecretKey) ks.getKey(KS_ALIAS, null);
        }
        if (prefs(ctx).contains(PREF_SW_KEY)) return softwareKey(ctx); // 已降级软件就保持
        // 降级链:StrongBox+锁屏保护 → TEE+锁屏保护 → TEE → 软件
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                SecretKey k = generate(true, true);
                recordLevel(ctx, "strongbox", true);
                return k;
            } catch (Exception e) { /* 无 StrongBox 或不支持组合,降级 */ }
            try {
                SecretKey k = generate(false, true);
                recordLevel(ctx, levelOf(k, "tee"), true);
                return k;
            } catch (Exception e) { /* 继续降级 */ }
        }
        try {
            SecretKey k = generate(false, false);
            recordLevel(ctx, levelOf(k, "tee"), false);
            return k;
        } catch (Exception e) {
            recordLevel(ctx, "software", false);
            return softwareKey(ctx);
        }
    }

    private static void recordLevel(Context ctx, String level, boolean unlocked) {
        prefs(ctx).edit().putString(PREF_LEVEL, level)
                .putBoolean(PREF_UNLOCKED, unlocked).apply();
    }

    /** 生成后核实真实安全级别(API 31+ 精确,以下用 isInsideSecureHardware) */
    private static String levelOf(SecretKey key, String fallback) {
        try {
            javax.crypto.SecretKeyFactory f =
                    javax.crypto.SecretKeyFactory.getInstance(key.getAlgorithm(), "AndroidKeyStore");
            android.security.keystore.KeyInfo info =
                    (android.security.keystore.KeyInfo) f.getKeySpec(key,
                            android.security.keystore.KeyInfo.class);
            if (Build.VERSION.SDK_INT >= 31) {
                int lvl = info.getSecurityLevel();
                // 2=StrongBox 1=TEE 0=软件 -1=未知但在安全硬件内
                if (lvl == 2) return "strongbox";
                if (lvl == 1 || lvl == -1) return "tee";
                if (lvl == 0) return "software";
            } else {
                return info.isInsideSecureHardware() ? fallback : "software";
            }
        } catch (Exception ignored) {}
        return fallback;
    }

    private static SecretKey generate(boolean strongBox, boolean unlockedRequired) throws Exception {
        KeyGenerator kg = KeyGenerator.getInstance(
                android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        android.security.keystore.KeyGenParameterSpec.Builder b =
                new android.security.keystore.KeyGenParameterSpec.Builder(KS_ALIAS,
                        android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
                                | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(
                                android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .setRandomizedEncryptionRequired(true);
        if (strongBox && Build.VERSION.SDK_INT >= 28) b.setIsStrongBoxBacked(true);
        if (unlockedRequired && Build.VERSION.SDK_INT >= 28) b.setUnlockedDeviceRequired(true);
        kg.init(b.build());
        return kg.generateKey();
    }

    /** 最后降级:软件主密钥(只在硬件 KeyStore 完全不可用时;级别会如实标注软件级) */
    private static SecretKey softwareKey(Context ctx) throws Exception {
        String saved = prefs(ctx).getString(PREF_SW_KEY, null);
        if (saved != null) {
            return new SecretKeySpec(Base64.decode(saved, Base64.DEFAULT), "AES");
        }
        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(256);
        SecretKey k = kg.generateKey();
        prefs(ctx).edit().putString(PREF_SW_KEY,
                Base64.encodeToString(k.getEncoded(), Base64.NO_WRAP)).apply();
        recordLevel(ctx, "software", false);
        return k;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("ime_prefs", Context.MODE_PRIVATE);
    }
}

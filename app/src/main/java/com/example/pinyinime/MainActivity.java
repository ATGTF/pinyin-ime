package com.example.pinyinime;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** 应用设置页(纯视觉与键盘深色主题同款配色;开关逻辑/键名与旧版完全一致) */
public class MainActivity extends Activity {

    private static final int C_BG = 0xFF1A1A2E;
    private static final int C_CARD = 0xFF22223A;
    private static final int C_ACCENT = 0xFF4A4A9A;
    private static final int C_PINK = 0xFFFF8FAB;
    private static final int C_TEXT = 0xFFE8E8F5;
    private static final int C_SUB = 0xFF9D9DC4;
    private static final int C_SECTION = 0xFF8ECAE6;
    private static final int C_DIVIDER = 0xFF33335C;
    private static final int C_TRACK_OFF = 0xFF3A3A5C;

    private TextView lexStatus;
    private Button lexUpdateBtn;
    private Button lexRestoreBtn;

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void refreshLexStatus() {
        if (lexStatus == null) return;
        SharedPreferences sp = getSharedPreferences("ime_prefs", MODE_PRIVATE);
        if (LexiconUpdater.hasUserDict(this)) {
            int count = sp.getInt("lex_count", 0);
            long time = sp.getLong("lex_time", 0);
            String when = "";
            if (time > 0) {
                when = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
                        .format(new java.util.Date(time)) + " 更新,";
            }
            lexStatus.setText("正在使用联网更新的词库:" + when
                    + (count > 0 ? "共 " + count + " 词。" : "")
                    + "更新后下次打开键盘自动生效。");
            lexRestoreBtn.setVisibility(View.VISIBLE);
        } else {
            lexStatus.setText("正在使用安装包内置词库。更新会从开源词库(雾凇拼音)下载约 29MB,"
                    + "合并最新词汇到内置词库之上,不用等新安装包。");
            lexRestoreBtn.setVisibility(View.GONE);
        }
    }

    private void startLexUpdate() {
        // 下载搬到前台服务:状态栏有进度,熄屏/切应用不中断;这里只负责发起
        SharedPreferences sp = getSharedPreferences("ime_prefs", MODE_PRIVATE);
        // 正在下载的标记进程被杀会残留:超过 30 分钟(唤醒锁上限)的视为残留,清掉重下
        boolean dlRunning = sp.getBoolean("lex_dl_running", false)
                && System.currentTimeMillis() - sp.getLong("lex_dl_start", 0) < 30 * 60 * 1000L;
        if (dlRunning) {
            Toast.makeText(this, "词库正在后台下载,进度看状态栏", Toast.LENGTH_LONG).show();
            return;
        }
        if (sp.getBoolean("lex_dl_running", false)) {
            sp.edit().putBoolean("lex_dl_running", false).apply();
        }
        Intent it = new Intent(this, LexiconDownloadService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(it);
        else startService(it);
        lexStatus.setText("已开始后台下载,进度看状态栏;熄屏不会中断。");
        Toast.makeText(this, "开始更新词库,进度看状态栏", Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 下载服务的结果:回来时读出来提示一次,并刷新词库状态
        SharedPreferences sp = getSharedPreferences("ime_prefs", MODE_PRIVATE);
        String r = sp.getString("lex_dl_result", null);
        if (r != null) {
            sp.edit().remove("lex_dl_result").apply();
            boolean ok = r.startsWith("1|");
            Toast.makeText(this, ok ? "词库更新完成,下次打开键盘自动生效"
                    : r.substring(2), Toast.LENGTH_LONG).show();
        }
        refreshLexStatus();
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(C_BG);
        final SharedPreferences sp = getSharedPreferences("ime_prefs", MODE_PRIVATE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setPadding(dp(20), dp(28), dp(20), dp(28));

        // 头部:图标徽章 + 标题
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView badge = new TextView(this);
        badge.setText("拼");
        badge.setTextColor(Color.WHITE);
        badge.setTextSize(22);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(round(C_ACCENT, 12));
        head.addView(badge, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout headTexts = new LinearLayout(this);
        headTexts.setOrientation(LinearLayout.VERTICAL);
        headTexts.setPadding(dp(14), 0, 0, 0);
        TextView title = new TextView(this);
        title.setText("拼音输入法");
        title.setTextColor(C_TEXT);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        headTexts.addView(title);
        TextView sub = new TextView(this);
        sub.setText("九键 · 电码 · 双拼");
        sub.setTextColor(C_SUB);
        sub.setTextSize(13);
        headTexts.addView(sub);
        head.addView(headTexts);
        root.addView(head);

        TextView desc = new TextView(this);
        desc.setText("先启用,再切换到本输入法即可使用。模糊音可逐组开关,默认全开,开箱即用。");
        desc.setTextColor(C_SUB);
        desc.setTextSize(14);
        desc.setLineSpacing(0, 1.25f);
        desc.setPadding(0, dp(16), 0, dp(20));
        root.addView(desc);

        Button enable = actionButton("① 启用输入法(去系统设置勾选)", C_ACCENT, Color.WHITE);
        enable.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
            }
        });
        root.addView(enable);

        Button pick = actionButton("② 切换到拼音输入法", C_PINK, C_BG);
        pick.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                InputMethodManager imm = (InputMethodManager)
                        getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showInputMethodPicker();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        lp.topMargin = dp(12);
        root.addView(pick, lp);

        // 模糊音总开关:单独一张卡
        root.addView(sectionLabel("模糊音"));
        LinearLayout masterCard = card();
        addToCard(masterCard, makeSwitchRow(sp, "模糊音(总开关)", "关掉则下面逐组设置全部不生效", "fuzzy"), true);
        root.addView(masterCard);

        // 模糊音分组:九组一张卡,可折叠——九行太长,点标题收起/展开,状态记住,
        // 收起后不用为了下面的设置滑过大半屏(用户要求)
        final boolean[] fzOpen = { sp.getBoolean("fz_group_open", false) }; // 默认收起(用户定)
        LinearLayout fzHead = new LinearLayout(this);
        fzHead.setOrientation(LinearLayout.HORIZONTAL);
        fzHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams fzHeadLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        fzHeadLp.topMargin = dp(22);
        fzHeadLp.bottomMargin = dp(8);
        fzHead.setLayoutParams(fzHeadLp);
        TextView fzLabel = new TextView(this);
        fzLabel.setText("模糊音分组(总开关开着时按组生效)");
        fzLabel.setTextColor(C_SECTION);
        fzLabel.setTextSize(13);
        fzLabel.setTypeface(Typeface.DEFAULT_BOLD);
        fzHead.addView(fzLabel, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final TextView fzArrow = new TextView(this);
        fzArrow.setText(fzOpen[0] ? "▾ 收起" : "▸ 展开");
        fzArrow.setTextColor(C_PINK); // 与"切换到拼音输入法"按钮同色(用户定)
        fzArrow.setTypeface(Typeface.DEFAULT_BOLD);
        fzArrow.setTextSize(13);
        fzHead.addView(fzArrow);
        root.addView(fzHead);
        final LinearLayout groupCard = card();
        String[][] groups = {
                {"zh / z", "平翘舌:张 zhang 读成 zang 也能出", "fz_zh"},
                {"ch / c", "平翘舌:吃 chi 读成 ci 也能出", "fz_ch"},
                {"sh / s", "平翘舌:上 shang 读成 sang 也能出", "fz_sh"},
                {"n / l", "边鼻音:林 lin 读成 nin 也能出", "fz_nl"},
                {"in / ing", "前后鼻音:星 xing 读成 xin 也能出", "fz_in"},
                {"en / eng", "前后鼻音:风 feng 读成 fen 也能出", "fz_en"},
                {"an / ang", "前后鼻音:张 zhang 读成 zhan 也能出", "fz_an"},
                {"f / h", "湖 hu 读成 fu 也能出", "fz_fh"},
                {"v / u", "ü 与 u 不分:驴 lv 读成 lu 也能出", "fz_vu"},
        };
        for (int i = 0; i < groups.length; i++) {
            addToCard(groupCard, makeSwitchRow(sp, groups[i][0], groups[i][1], groups[i][2]), i == 0);
        }
        groupCard.setVisibility(fzOpen[0] ? View.VISIBLE : View.GONE);
        root.addView(groupCard);
        fzHead.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                fzOpen[0] = !fzOpen[0];
                sp.edit().putBoolean("fz_group_open", fzOpen[0]).apply();
                groupCard.setVisibility(fzOpen[0] ? View.VISIBLE : View.GONE);
                fzArrow.setText(fzOpen[0] ? "▾ 收起" : "▸ 展开");
            }
        });

        // 词语联想:单独一张卡
        root.addView(sectionLabel("输入"));
        LinearLayout assocCard = card();
        addToCard(assocCard, makeSwitchRow(sp, "词语联想", "上屏一个词后,候选栏给出后续词建议", "assoc"), true);
        root.addView(assocCard);

        // 翻译:三引擎(自动/谷歌/MyMemory/我的AI)+ 自己的 AI 接口配置
        root.addView(sectionLabel("翻译"));
        LinearLayout transCard = card();
        LinearLayout transCol = new LinearLayout(this);
        transCol.setOrientation(LinearLayout.VERTICAL);
        transCol.setPadding(dp(16), dp(13), dp(16), dp(13));

        TextView transTitle = new TextView(this);
        transTitle.setText("翻译引擎(快捷栏「翻译」键开关翻译模式)");
        transTitle.setTextColor(C_TEXT);
        transTitle.setTextSize(16);
        transCol.addView(transTitle);

        // 引擎四选一:选中高亮,点按立即落盘
        final String[] engineNames = {"自动", "谷歌", "MyMemory", "我的AI"};
        final Button[] engineBtns = new Button[4];
        final int[] engineSel = {sp.getInt("trans_engine", 0)};
        if (engineSel[0] < 0 || engineSel[0] > 3) engineSel[0] = 0;
        LinearLayout engineRow = new LinearLayout(this);
        engineRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams engineRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        engineRowLp.topMargin = dp(10);
        engineRow.setLayoutParams(engineRowLp);
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(engineNames[i]);
            b.setTextSize(13);
            b.setAllCaps(false);
            b.setStateListAnimator(null);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) blp.leftMargin = dp(6);
            b.setLayoutParams(blp);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    engineSel[0] = idx;
                    sp.edit().putInt("trans_engine", idx).apply();
                    refreshEngineBtns(engineBtns, engineSel[0]);
                }
            });
            engineBtns[i] = b;
            engineRow.addView(b);
        }
        refreshEngineBtns(engineBtns, engineSel[0]);
        transCol.addView(engineRow);

        TextView transNote = new TextView(this);
        transNote.setText("自动=谷歌→MyMemory→我的AI依次试。谷歌国内需开代理;"
                + "MyMemory 每天约 5000 字免费额度;我的AI 填你自己的 OpenAI 兼容接口。"
                + "元宝 API 即腾讯混元,Key 在腾讯云 TokenHub 创建;"
                + "Kimi/千问的 Key 在各自开放平台创建。");
        transNote.setTextColor(C_SUB);
        transNote.setTextSize(12);
        transNote.setLineSpacing(0, 1.25f);
        transNote.setPadding(0, dp(8), 0, dp(4));
        transCol.addView(transNote);

        // AI 服务商预设:点选自动填接口地址+默认模型(填完仍可手改),自定义不覆盖现有输入
        TextView providerLabel = new TextView(this);
        providerLabel.setText("AI 服务商");
        providerLabel.setTextColor(C_SUB);
        providerLabel.setTextSize(12);
        providerLabel.setPadding(0, dp(10), 0, dp(4));
        transCol.addView(providerLabel);
        final String[] providerNames = {"OpenAI", "Kimi", "千问", "元宝", "自定义"};
        final String[] providerBases = {
                "https://api.openai.com/v1",
                "https://api.moonshot.cn/v1",
                "https://dashscope.aliyuncs.com/compatible-mode/v1",
                "https://api.hunyuan.cloud.tencent.com/v1",
                null};
        final String[] providerModels = {
                "gpt-4o-mini", "kimi-k3.1-pro", "qwen-plus", "hunyuan-turbos-latest", null};
        final Button[] providerBtns = new Button[5];
        final int[] providerSel = {sp.getInt("trans_ai_provider", 4)};
        if (providerSel[0] < 0 || providerSel[0] > 4) providerSel[0] = 4;
        // 输入框在预设行之后创建,监听里经 holder 引用(用户点按时早已赋值)
        final android.widget.EditText[] aiInputs = new android.widget.EditText[2];
        LinearLayout providerRow = new LinearLayout(this);
        providerRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams providerRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        providerRow.setLayoutParams(providerRowLp);
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(providerNames[i]);
            b.setTextSize(12);
            b.setAllCaps(false);
            b.setStateListAnimator(null);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) blp.leftMargin = dp(6);
            b.setLayoutParams(blp);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    providerSel[0] = idx;
                    sp.edit().putInt("trans_ai_provider", idx).apply();
                    refreshEngineBtns(providerBtns, providerSel[0]);
                    if (providerBases[idx] != null && aiInputs[0] != null) {
                        aiInputs[0].setText(providerBases[idx]);
                        aiInputs[1].setText(providerModels[idx]);
                    }
                }
            });
            providerBtns[i] = b;
            providerRow.addView(b);
        }
        refreshEngineBtns(providerBtns, providerSel[0]);
        transCol.addView(providerRow);

        final android.widget.EditText aiBaseInput = transInput(transCol, "AI 接口地址",
                "如 https://api.deepseek.com/v1", sp.getString("trans_ai_base", ""), false);
        final android.widget.EditText aiModelInput = transInput(transCol, "AI 模型",
                "如 deepseek-chat / gpt-4o-mini", sp.getString("trans_ai_model", ""), false);
        aiInputs[0] = aiBaseInput;
        aiInputs[1] = aiModelInput;
        boolean hasSavedKey = TransKeyStore.hasKey(this);
        final android.widget.EditText aiKeyInput = transInput(transCol, "AI API Key",
                hasSavedKey ? "已保存(加密存储),留空不改" : "填你的 API Key", "", true);

        // 加密级别 + root 检测提示(子线程查,含端口探测,不卡设置页)
        final TextView keyLevelLine = new TextView(this);
        keyLevelLine.setText("Key 加密:检测中…");
        keyLevelLine.setTextColor(C_SUB);
        keyLevelLine.setTextSize(12);
        keyLevelLine.setPadding(0, dp(10), 0, 0);
        keyLevelLine.setLineSpacing(0, 1.25f);
        transCol.addView(keyLevelLine);
        new Thread(new Runnable() {
            public void run() {
                final String level = TransKeyStore.levelLabel(MainActivity.this);
                final String threat = TransKeyStore.detectThreat(MainActivity.this);
                runOnUiThread(new Runnable() {
                    public void run() {
                        keyLevelLine.setText(level + (threat != null
                                ? "\n" + TransKeyStore.BLOCKED_MSG : ""));
                        if (threat != null) keyLevelLine.setTextColor(C_PINK);
                    }
                });
            }
        }).start();

        Button transSaveBtn = actionButton("保存翻译设置", C_ACCENT, Color.WHITE);
        LinearLayout.LayoutParams transSaveLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        transSaveLp.topMargin = dp(12);
        transSaveBtn.setLayoutParams(transSaveLp);
        transSaveBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                sp.edit()
                        .putString("trans_ai_base", aiBaseInput.getText().toString().trim())
                        .putString("trans_ai_model", aiModelInput.getText().toString().trim())
                        .apply();
                String keyText = aiKeyInput.getText().toString().trim();
                if (keyText.length() > 0) {
                    char[] keyChars = keyText.toCharArray();
                    try {
                        TransKeyStore.putKey(MainActivity.this, keyChars);
                        aiKeyInput.setText("");
                        aiKeyInput.setHint("已保存(加密存储),留空不改");
                        Toast.makeText(MainActivity.this,
                                "翻译设置已保存,Key 已加密存储", Toast.LENGTH_LONG).show();
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this,
                                "Key 加密保存失败,请重试", Toast.LENGTH_LONG).show();
                    } finally {
                        java.util.Arrays.fill(keyChars, '\0');
                    }
                } else {
                    Toast.makeText(MainActivity.this, "翻译设置已保存", Toast.LENGTH_SHORT).show();
                }
            }
        });
        transCol.addView(transSaveBtn);

        // 测试 AI 连接:用当前输入框的地址/模型/Key 发一次极短翻译,免得保存后去键盘里试错
        final Button transTestBtn = actionButton("测试 AI 连接", C_CARD, C_TEXT);
        LinearLayout.LayoutParams transTestLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        transTestLp.topMargin = dp(10);
        transTestBtn.setLayoutParams(transTestLp);
        transTestBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String base = aiBaseInput.getText().toString().trim();
                final String model = aiModelInput.getText().toString().trim();
                final String keyText = aiKeyInput.getText().toString().trim();
                if (base.length() == 0 || model.length() == 0) {
                    Toast.makeText(MainActivity.this,
                            "先填 AI 接口地址和模型(或点上面的服务商预设)",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                transTestBtn.setEnabled(false);
                transTestBtn.setText("测试中…");
                new Thread(new Runnable() {
                    public void run() {
                        char[] key = null;
                        String fail = null;
                        String okText = null;
                        try {
                            if (keyText.length() > 0) {
                                key = keyText.toCharArray();
                            } else {
                                // Key 框为空:用已保存的加密 Key(走解密与 root 检测)
                                TransKeyStore.KeyResult kr =
                                        TransKeyStore.getKey(MainActivity.this);
                                if (kr.blockedReason != null) {
                                    fail = kr.blockedReason;
                                } else {
                                    key = kr.key;
                                }
                            }
                            if (fail == null && (key == null || key.length == 0)) {
                                fail = "还没填 API Key";
                            }
                            if (fail == null) {
                                TranslateEngine.Result r = TranslateEngine.translate(
                                        TranslateEngine.ENGINE_AI, "zh", "en", "你好",
                                        base, model, key, null);
                                if (r.text != null) okText = r.text;
                                else fail = r.error;
                            }
                        } catch (Exception e) {
                            fail = "测试失败,请重试";
                        } finally {
                            if (key != null) java.util.Arrays.fill(key, '\0');
                        }
                        final String fFail = fail;
                        final String fOk = okText;
                        runOnUiThread(new Runnable() {
                            public void run() {
                                transTestBtn.setEnabled(true);
                                transTestBtn.setText("测试 AI 连接");
                                Toast.makeText(MainActivity.this,
                                        fOk != null ? "AI 连接成功:你好 → " + fOk
                                                : "AI 连接失败:" + fFail,
                                        Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                }).start();
            }
        });
        transCol.addView(transTestBtn);
        transCard.addView(transCol);
        root.addView(transCard);

        // 词库:状态卡 + 更新/恢复按钮(联网从开源词库合并最新词,不用等新安装包)
        root.addView(sectionLabel("词库"));
        LinearLayout lexCard = card();
        LinearLayout lexRow = new LinearLayout(this);
        lexRow.setOrientation(LinearLayout.VERTICAL);
        lexRow.setPadding(dp(16), dp(13), dp(16), dp(13));
        TextView lexTitle = new TextView(this);
        lexTitle.setText("词库来源");
        lexTitle.setTextColor(C_TEXT);
        lexTitle.setTextSize(16);
        lexRow.addView(lexTitle);
        lexStatus = new TextView(this);
        lexStatus.setTextColor(C_SUB);
        lexStatus.setTextSize(12);
        lexStatus.setPadding(0, dp(2), 0, 0);
        lexStatus.setLineSpacing(0, 1.25f);
        lexRow.addView(lexStatus);
        lexCard.addView(lexRow);
        root.addView(lexCard);

        lexUpdateBtn = actionButton("更新词库(联网合并开源词库)", C_ACCENT, Color.WHITE);
        lexUpdateBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startLexUpdate(); }
        });
        LinearLayout.LayoutParams lexLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        lexLp.topMargin = dp(12);
        root.addView(lexUpdateBtn, lexLp);

        lexRestoreBtn = actionButton("恢复内置词库", C_CARD, C_TEXT);
        lexRestoreBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                LexiconUpdater.removeUserDict(MainActivity.this);
                refreshLexStatus();
                Toast.makeText(MainActivity.this, "已恢复内置词库,切换一次输入法后生效", Toast.LENGTH_LONG).show();
            }
        });
        LinearLayout.LayoutParams lexLp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        lexLp2.topMargin = dp(12);
        root.addView(lexRestoreBtn, lexLp2);

        Button lexClearBtn = actionButton("清理本地词库(学到的词和词频)", C_CARD, C_TEXT);
        lexClearBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("清理本地词库")
                        .setMessage("会清掉本地学到的词(如你常打的自造词)和词频记录,恢复成只用主词库排序。清掉后切换一次输入法生效。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("清理", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int which) {
                                getSharedPreferences("ime_prefs", MODE_PRIVATE).edit()
                                        .remove("user_words")
                                        .remove("user_word_counts")
                                        .remove("user_freq")
                                        .apply();
                                Toast.makeText(MainActivity.this,
                                        "本地词库已清理,切换一次输入法后生效", Toast.LENGTH_LONG).show();
                            }
                        })
                        .show();
            }
        });
        LinearLayout.LayoutParams lexLp3 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        lexLp3.topMargin = dp(12);
        root.addView(lexClearBtn, lexLp3);
        refreshLexStatus();

        // 页脚:意见反馈邮箱(版本号上面一行)
        TextView mailLine = new TextView(this);
        mailLine.setText("意见反馈邮箱：yang_wang@disroot.org");
        mailLine.setTextColor(C_SUB);
        mailLine.setTextSize(12);
        mailLine.setGravity(Gravity.CENTER);
        mailLine.setPadding(0, dp(22), 0, 0);
        root.addView(mailLine);

        // 页脚版本号
        TextView footer = new TextView(this);
        String vn = "";
        try {
            vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) { /* 取不到就不显示 */ }
        footer.setText("版本 " + vn);
        footer.setTextColor(C_SUB);
        footer.setTextSize(12);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(4), 0, 0);
        root.addView(footer);

        // 设置项变多后整页可滚动,防小屏溢出
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setBackgroundColor(C_BG);
        scroll.addView(root);
        setContentView(scroll);
    }

    private void refreshEngineBtns(Button[] btns, int sel) {
        for (int i = 0; i < btns.length; i++) {
            boolean cur = i == sel;
            btns[i].setBackground(round(cur ? C_ACCENT : C_TRACK_OFF, 10));
            btns[i].setTextColor(cur ? Color.WHITE : C_SUB);
            btns[i].setTypeface(cur ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    /** 翻译设置里带小标签的输入框;password=true 时密码框显示 */
    private android.widget.EditText transInput(LinearLayout parent, String label,
                                               String hint, String value, boolean password) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(C_SUB);
        t.setTextSize(12);
        t.setPadding(0, dp(10), 0, dp(4));
        parent.addView(t);
        android.widget.EditText et = new android.widget.EditText(this);
        et.setHint(hint);
        et.setHintTextColor(C_SUB);
        et.setText(value == null ? "" : value);
        et.setTextColor(C_TEXT);
        et.setTextSize(14);
        et.setSingleLine(true);
        et.setBackground(round(C_BG, 10));
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        if (password) {
            et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        } else {
            et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        }
        parent.addView(et, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return et;
    }

    private Button actionButton(String text, int bg, int textColor) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(16);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(textColor);
        b.setAllCaps(false);
        b.setBackground(round(bg, 12));
        b.setStateListAnimator(null);
        return b;
    }

    private TextView sectionLabel(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(C_SECTION);
        t.setTextSize(13);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(22);
        lp.bottomMargin = dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(C_CARD, 14));
        return c;
    }

    private void addToCard(LinearLayout card, View row, boolean first) {
        if (!first) {
            View div = new View(this);
            div.setBackgroundColor(C_DIVIDER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 1);
            lp.leftMargin = dp(16);
            card.addView(div, lp);
        }
        card.addView(row);
    }

    private LinearLayout makeSwitchRow(final SharedPreferences sp, String label,
                                       String hint, final String key) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(13), dp(12), dp(13));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(C_TEXT);
        t.setTextSize(16);
        texts.addView(t);
        TextView h = new TextView(this);
        h.setText(hint);
        h.setTextColor(C_SUB);
        h.setTextSize(12);
        h.setPadding(0, dp(2), 0, 0);
        texts.addView(h);
        row.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        Switch sw = new Switch(this);
        sw.setChecked(sp.getBoolean(key, true));
        if (Build.VERSION.SDK_INT >= 23) {
            sw.setTrackTintList(new ColorStateList(
                    new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                    new int[]{C_ACCENT, C_TRACK_OFF}));
            sw.setThumbTintList(new ColorStateList(
                    new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                    new int[]{C_PINK, 0xFFC9C9E8}));
        }
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                sp.edit().putBoolean(key, isChecked).apply();
            }
        });
        row.addView(sw);
        return row;
    }
}

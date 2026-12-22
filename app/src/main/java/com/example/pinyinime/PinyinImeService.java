package com.example.pinyinime;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

public class PinyinImeService extends InputMethodService {

// 配色:暗色沿用计算器色板;浅色同构对应(布局/字号/位置全不变,只换颜色——用户定版规矩)。
// 非常量字段:主题切换时 applyThemeColors 整体换值,已建视图靠重建输入视图生效
private int C_BG = Color.parseColor("#1a1a2e");
private int C_PANEL = Color.parseColor("#14142b");
private int C_KEY = Color.parseColor("#2b2b55");
private int C_FUNC = Color.parseColor("#3d3d7a");
private int C_ACCENT = Color.parseColor("#4a4a9a");
private static final int C_PINK = Color.parseColor("#ff8fab"); // 粉底键(回车/收起)两主题共用
private int C_PINKTEXT = Color.parseColor("#ff8fab"); // 粉色作文字色:浅色下换深粉,不然白底看不清
private int C_TEXT = Color.parseColor("#e8e8f5");
private int themeMode = 0; // 0 自动(跟手机时间:6-18 点浅色,其余暗色) 1 手动暗色 2 手动浅色
private boolean appliedLight = false; // 当前这套视图实际用的明暗,自动切换时比对用

private boolean effectiveLight() {
if (themeMode == 1) return false;
if (themeMode == 2) return true;
int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
return h >= 6 && h < 18;
}

private void applyThemeColors() {
boolean light = effectiveLight();
if (light) {
// 浅色美化版:底色压深一档让白键浮出来,功能/选中色加深,不再灰扑扑像被禁用
C_BG = Color.parseColor("#dbdbe6");
C_PANEL = Color.parseColor("#f2f2f7");
C_KEY = Color.parseColor("#ffffff");
C_FUNC = Color.parseColor("#c6c6e0");
C_ACCENT = Color.parseColor("#9a9ad2");
C_PINKTEXT = Color.parseColor("#d6336c");
C_TEXT = Color.parseColor("#1a1a2e");
} else {
C_BG = Color.parseColor("#1a1a2e");
C_PANEL = Color.parseColor("#14142b");
C_KEY = Color.parseColor("#2b2b55");
C_FUNC = Color.parseColor("#3d3d7a");
C_ACCENT = Color.parseColor("#4a4a9a");
C_PINKTEXT = Color.parseColor("#ff8fab");
C_TEXT = Color.parseColor("#e8e8f5");
}
}

/** 主题变了(手动切换/自动到点):整套输入视图按新配色重建,状态字段都保留 */
private void recreateInputViewForTheme() {
appliedLight = effectiveLight();
setInputView(onCreateInputView());
rebuildKeyboard();
refreshCandidates();
restoreMorseCheatIfNeeded(); // 换视图会把浮窗带走,开着的话补弹
}

private static final int MODE_QWERTY = 0;
private static final int MODE_T9 = 1;
private static final int MODE_SYMBOL = 2;
private static final int MODE_NUMBER = 3;
private static final int MODE_SETTINGS = 4;
private static final int MODE_CLIPBOARD = 5;
private static final int MODE_RESIZE = 6;
private static final int MODE_EDIT = 7;
private static final int MODE_MORSE = 8;

private final PinyinEngine engine = new PinyinEngine();
private volatile boolean engineReady = false;

private LinearLayout root;
private LinearLayout candidateRow;
private TextView composingView;
private LinearLayout keyboardBox;
private LinearLayout rowTarget; // makeRow 的目标容器(null=keyboardBox;T9 时键阵行先进右侧子容器)
private ScrollView syllColumnBox; // T9 拼音候选列外框,非 T9 布局时为 null
private LinearLayout syllList;    // 拼音列条目容器
private String syllSig;           // 上次拼音列渲染的组合签名;变了才把列滚动回正(选完一项选下一项时列还停在旧位置,用户报障)
// 各段的锁定音节(与 composing 按 ' 切出的段一一对应,最后一段恒为 null=未锁定)
private final ArrayList<String> segLocks = new ArrayList<String>();
// 与 segLocks 平行:这一段的锁定是英文字母(true)还是拼音音节(false)——
// 字母锁完列里要继续摆那个键的字母供改选,音节锁完不用,靠它区分
private final ArrayList<Boolean> segLockIsLetter = new ArrayList<Boolean>();
// 当前段的字母模式(拼英文用,对齐讯飞):在拼音列点了一个裸字母就进入,之后逐个
// 数字点字母、段不关闭,字母逐个攒进这个串;长度=段数字数(无待选)或少一位(末位待选)
private boolean segLockFresh = false; // 刚在拼音列锁完一段:删除键先撤销分词(拆边界+解锁,不删数字),再按才删拼音;打字/选词后失效

private final StringBuilder composing = new StringBuilder();
private List<PinyinEngine.Cand> candidateObjs = new ArrayList<PinyinEngine.Cand>();
private boolean showingAssoc = false;
private String lastCommitted = null;
private long lastCommitAt = 0; // 最近一次上屏时刻:联想只在"刚上屏且之后没按过删除"时才出,
private long lastBackspaceAt = 0; // 免得删字删到一半(组合刚删空)联想突然冒出来打断

private int mode = MODE_T9; // 默认九键(用户定版:打开默认九宫格,不再默认 26 键)
private int modeBeforeSymbol = MODE_T9;
private int symCategory = 0; // 符号页当前分类(跨次打开保留)
private int symTabScrollX = 0; // 符号页分类条的横滑位置(切换分类重建时恢复,不跳回最前)
private int modeBeforeSettings = MODE_T9; // 进设置页之前的布局,返回用
private int settingsPage = 0; // 设置页:0 主页 1 模糊字音 2 英文 3 电码方案 4 主题 5 按键反馈
private boolean hapticOn = true; // 按键震动反馈开关(设置页可调)
private int hapticMs = 25; // 按键震动时长 ms(5~80,设置页滑杆自由调)
private boolean enCaps = true;    // 英文首字母自动大写(设置项,默认开)
private boolean enAutoSpace = false; // 英文标点后自动空格(设置项,默认关)
private boolean enPredict = false; // 英文词联想开关(26 键底行字典键切换,默认关=单字母直上屏)
private final StringBuilder enBuffer = new StringBuilder(); // 词联想开时的英文组合词
private boolean enBufSentenceStart = false; // 当前组合词是否位于句首(决定提交时首字母大写)
private List<String> enWords; // 英文常用词表(联想用,懒加载)
private LinearLayout toolbar; // 九键上方工具条(剪切板/键盘调节/编辑),仅打字布局显示
private int modeBeforePanel = MODE_T9; // 进剪切板/调节/编辑页之前的布局,返回用
private float kbScale = 1.0f; // 键盘高度调节倍率(键盘调节页改,0.8~1.2)
private List<String> clipHistory; // 剪切板历史(本键盘记录,懒加载)
private boolean clipJustCleared = false; // 刚点过清空历史:紧接着的那次重建不再把系统剪贴板收回历史
private Button toolMorseBtn; // 工具条上的电码切换键(电码模式时高亮)
// 工具条自定义(大厂同款:顺序可排、每项可关):order 存全部键的顺序,off 存被关掉的键
private static final String[] TOOL_KEYS = {"clip", "resize", "edit", "morse", "trans"};
private static final String[] TOOL_NAMES = {"剪切板", "键盘调节", "编辑", "电码", "翻译"};
// ---- 内置文字翻译(仿谷歌/搜狗):快捷栏「翻译」开关;开时打字先进原文缓冲,
// 防抖自动翻译,点译文/回车把译文上屏;关时一切走原路径,零影响 ----
private boolean transOn = false;
private final StringBuilder transSrc = new StringBuilder(); // 原文缓冲
private String transResult = null;      // 当前译文(与 transResultFor 对应才算就绪)
private String transResultFor = null;   // 译文对应的原文快照,防旧译文配新原文
private String transStatus = "";        // 翻译中/错误原因/回退说明,显示在译文行
private int transDirIdx = 0;            // 方向下标,见 TRANS_DIRS,存 prefs
private int transEngine = 0;            // 0自动 1谷歌 2MyMemory 3我的AI,存 prefs
private int transSeq = 0;               // 请求序号:旧结果不许覆盖新结果
private Runnable transDebounce = null;
private LinearLayout transBar;          // 翻译条(候选栏与工具条之间),仅翻译开时可见
private TextView transSrcView;
private TextView transDstView;
private Button transDirBtn;
private Button transEngineBtn;
private Button toolTransBtn;            // 快捷栏翻译键(开时高亮,同电码键)
private static final String[][] TRANS_DIRS = {
{"zh", "en", "中→英"}, {"en", "zh", "英→中"},
{"zh", "ja", "中→日"}, {"ja", "zh", "日→中"},
{"en", "ja", "英→日"}, {"ja", "en", "日→英"}};
private static final String[] TRANS_ENGINE_NAMES = {"自动", "谷歌", "MyMemory", "我的AI"};
private boolean hideKeyOn = true; // 收起键是特殊键(用户定):不进快捷功能列表/不占 4 个上限,自己一个开关,固定在工具条末尾
private final ArrayList<String> toolbarOrder = new ArrayList<String>();
private final java.util.HashSet<String> toolbarOff = new java.util.HashSet<String>();
private Button toolEditBtn; // 工具条编辑键:电码模式下变身"速查表"切换键
private boolean morseCheat = false; // 电码速查表浮窗是否打开(浮在键盘上方,不占键盘区,边打字边看)
private boolean cheatPreview = false; // 设置页里调透明度时浮窗是预览用:离开电码方案页自动收
private android.widget.PopupWindow morseCheatPopup = null;
private int morseScheme = 0; // 电码输入方案:0 全拼 1 双拼(搜狗方案,设置项)
private int cheatAlpha = 100; // 速查表浮窗不透明度 %(设置项,100=不透明)
private int morseVibAmp = 100; // 电码电报键震动强度 %(设置项,10~100)
private int morseDelay = 900; // 电码识别速度:停顿多少 ms 没再点就解码(设置项,默认 900)
private int morseAssocDelay = 4000; // 电码联想等待:输入稳住多少 ms 才出联想(设置项,默认 4 秒)
private boolean morseAutoCheat = false; // 进电码模式自动打开速查表(设置项,默认关,用户定)
private char spPending = 0; // 双拼已敲下的声母键(等韵母键凑成一字)
private final java.util.ArrayList<String> spSyllables =
new java.util.ArrayList<String>(); // 双拼已解码的音节(与 composing 同步,退格按音节删)
private java.util.ArrayList<Integer> spAltPos = new java.util.ArrayList<Integer>(); // 有兼读的音节下标(一句可多个,用户定)
private java.util.ArrayList<String> spAltVal = new java.util.ArrayList<String>(); // 与 spAltPos 对应的兼读
private java.util.ArrayList<String> spAltMainL = new java.util.ArrayList<String>(); // 与 spAltPos 对应的主读(校验对位)
private int spAltFocus = -1; // 当前展示哪条兼读(三表的下标):灰字串/蓝框/融合候选都用聚焦的这条
private boolean spAltPrimary = false; // 点了组合区的兼读拼音:融合候选改以兼读优先(用户定)
// 候选分批渲染(搜狗/百度/讯飞的做法:全量候选按词频排好,界面一页一页往后翻/滑加载,
// 总量不封顶但也不一次全画出来卡顿)。候选条先画 CAND_CHUNK 个,滑到尾自动续画
private View candBar; // 候选栏(拼音框)本体,速查表浮窗定位时量它的高度
private HorizontalScrollView candScroll;
private HorizontalScrollView composingScroll; // 拼音行横滚容器(长串左右滑)
private View altBox; // 聚焦兼读的蓝框(浮在拼音行上的描边 View)
private int altBoxStart = -1, altBoxEnd = -1; // 蓝框要框住的文字区间;-1 = 不显示
private int candRendered = 0;
private static final int CAND_CHUNK = 40;
private LinearLayout panelGrid; // 候选展开面板的网格(同样分批续画)
private ScrollView panelScroll; // 候选展开面板的滚动容器(选词后回正用)
private int panelRendered = 0;
private int candPri = 2; // 展开面板词/字优先:0 默认序 1 词优先 2 字优先(仿讯飞词/字切换,只调序不藏候选);默认字优先(用户定)
private java.util.List<PinyinEngine.Cand> panelObjs; // 面板实际渲染的候选(按优先序重排后的视图)
// 连打合并刷新(大厂做法):快速连打时中间状态不逐个算候选,只算最新一下,
// 按键线程不被候选计算堵住;空格选词/退格前会先把待算的刷掉,不会选错词
private boolean candRefreshPending = false;
private final Runnable candRefreshRunnable = new Runnable() {
public void run() {
candRefreshPending = false;
refreshCandidates();
}
};

private void refreshCandidatesSoon() {
if (candRefreshPending) return;
candRefreshPending = true;
handler.post(candRefreshRunnable);
}

private void flushCandRefresh() {
if (!candRefreshPending) return;
handler.removeCallbacks(candRefreshRunnable);
candRefreshPending = false;
refreshCandidates();
}
private boolean candExpanded = false; // 候选展开面板(仿搜狗:▼ 点开竖排网格上下滑选词)
private TextView candExpandBtn; // 候选栏右端的展开/收起箭头
private final StringBuilder morseBuf = new StringBuilder(); // 当前字母的电码(点/横未解码部分)
private java.util.List<String[]> morsePunctCands = null; // 标点电码解出的待选中英对{符号, 中/英标注},点选才上屏
private Runnable morseTimer; // 停顿自动解码的定时任务
private long lastMorseActivityAt = 0; // 最近一次电码活动(敲点横/解码/删点横):联想须等输入稳住
private Runnable morseAssocTimer; // 电码联想"等稳住"到期后自动补刷一次
private static final java.util.HashMap<String, Character> MORSE_MAP =
new java.util.HashMap<String, Character>();
static {
Object[][] t = {
{".-", 'a'}, {"-...", 'b'}, {"-.-.", 'c'}, {"-..", 'd'}, {".", 'e'},
{"..-.", 'f'}, {"--.", 'g'}, {"....", 'h'}, {"..", 'i'}, {".---", 'j'},
{"-.-", 'k'}, {".-..", 'l'}, {"--", 'm'}, {"-.", 'n'}, {"---", 'o'},
{".--.", 'p'}, {"--.-", 'q'}, {".-.", 'r'}, {"...", 's'}, {"-", 't'},
{"..-", 'u'}, {"...-", 'v'}, {".--", 'w'}, {"-..-", 'x'}, {"-.--", 'y'},
{"--..", 'z'}, {".----", '1'}, {"..---", '2'}, {"...--", '3'},
{"....-", '4'}, {".....", '5'}, {"-....", '6'}, {"--...", '7'},
{"---..", '8'}, {"----.", '9'}, {"-----", '0'}};
for (Object[] e : t) MORSE_MAP.put((String) e[0], (Character) e[1]);
}
// 常用标点符号的摩斯码(中文模式解码成全角标点),解出来直接上屏
private static final java.util.HashMap<String, String> MORSE_PUNCT =
new java.util.HashMap<String, String>();
static {
String[][] p = {
{".-.-.-", "."}, {"--..--", "，"}, {"..--..", "？"}, {"-.-.--", "！"},
{"---...", "："}, {"-.-.-.", "；"}, {"-.--.", "（"},
{".-..-.", "“"}, {"-....-", "—"}, {"-..-.", "/"},

{".--.-.", "@"},
// 补齐常用中文标点(用户点名:省略号不能少)。码位都避开字母/数字/已有标点
// 和三个功能码,整串精确匹配解码;省略号取六个点,正好对应它六个点的样子
{"......", "……"},
{"-.---", "¥"}, {"...-..", "～"},
{"...--.-", "$"}};
for (String[] e : p) MORSE_PUNCT.put(e[0], e[1]);
}
// 中英有别的标点:{英文式, 中文式}——解码后在候选行两摆让人选(用户定);
// 中英同形的(/ & @)不在此表,照旧直接上屏;' _ 等已并进引号/横线的候选,
// = + 已删(都在解码处的候选追加分支里)
private static final java.util.HashMap<String, String[]> MORSE_PUNCT_PAIRS =
new java.util.HashMap<String, String[]>();
static {
String[][] q = {
{".-.-.-", ".", "。"}, {"--..--", ",", "，"}, {"..--..", "?", "？"},
{"-.-.--", "!", "！"}, {"---...", ":", "："}, {"-.-.-.", ";", "；"},
{"-.--.", "(", "（"}, {".-..-.", "\"", "“"},
{"-....-", "-", "—"}};
for (String[] e : q) MORSE_PUNCT_PAIRS.put(e[0], new String[]{e[1], e[2]});
}
private HorizontalScrollView symTabScroll; // 符号页分类条(切分类只换网格,不重建整页防闪)
private TextView symBackChip; // 展开子项时的返回按钮(‹ Emoji/‹ 语言):钉在分类条左侧,不随横滑走


// 容器分类(Emoji、语言):顶级分类本身不直接摆符号,里面套一层子项,
// 点芯片上的箭头在分类条里就地展开选子项(用户定版的做法)
private final java.util.HashMap<Integer, String[]> subNames = new java.util.HashMap<Integer, String[]>();
private final java.util.HashMap<Integer, String[][]> subDatas = new java.util.HashMap<Integer, String[][]>();
private final java.util.HashMap<Integer, int[]> subCols = new java.util.HashMap<Integer, int[]>();
private final java.util.HashMap<Integer, boolean[]> subEmoji = new java.util.HashMap<Integer, boolean[]>();
private final java.util.HashMap<Integer, Integer> subSel = new java.util.HashMap<Integer, Integer>();
private boolean isSubContainer(int cat) { return subNames.containsKey(cat); }
private int curSub(int cat) { Integer s = subSel.get(cat); return s == null ? 0 : s.intValue(); }
private boolean symGroupsOpen = false; // 容器子项是否已在分类条里就地展开
private LinearLayout symTabRow;
private ScrollView symGridScroll;
private LinearLayout symGrid;
private boolean english = false;
private int shiftState = 0; // 英文 Shift 三态(用户定):0 关 / 1 单次(只大写下一个字母) / 2 双击锁定大写
private long shiftTapAt = 0; // 上次点 Shift 的时刻,判双击用

private int fuzzyMask = PinyinEngine.FZ_ALL;
private boolean assocOn = true;

private final Handler handler = new Handler(Looper.getMainLooper());

private int dp(int v) {
return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
}

/** 键盘高度类尺寸:按键盘调节倍率缩放(键高/网格高/分类条高等走这里,边距字号不缩放) */
private int kh(int v) {
return dp(Math.round(v * kbScale));
}

@Override
public void onCreate() {
super.onCreate();
// 崩溃留痕:进程真被带崩时把堆栈存下来,下次键盘打开自动复制到剪贴板+提示,
// 用户粘贴发过来就能定位真凶,不用再靠猜(拖拽排序连崩两次后的教训)
final Thread.UncaughtExceptionHandler prevHandler = Thread.getDefaultUncaughtExceptionHandler();
Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
public void uncaughtException(Thread t, Throwable e) {
try {
java.io.StringWriter sw = new java.io.StringWriter();
e.printStackTrace(new java.io.PrintWriter(sw));
getSharedPreferences("ime_prefs", MODE_PRIVATE).edit()
.putString("last_crash", sw.toString()).commit();
} catch (Throwable ignored) {}
if (prevHandler != null) prevHandler.uncaughtException(t, e);
}
});
// 剪切板历史:系统剪贴板变化时记一份(键盘打开期间最可靠),供剪切板页点选粘贴
try {
ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
if (cm != null) {
cm.addPrimaryClipChangedListener(new ClipboardManager.OnPrimaryClipChangedListener() {
public void onPrimaryClipChanged() { recordClipFromSystem(); }
});
}
} catch (Exception ignored) {}
new Thread(new Runnable() {
public void run() {
try {
boolean dictLoaded = loadDictCached();
BufferedReader ar = new BufferedReader(new InputStreamReader(
getAssets().open("assoc.txt"), "UTF-8"), 8192);
engine.loadAssoc(ar);
ar.close();
BufferedReader er = new BufferedReader(new InputStreamReader(
getAssets().open("enwords.txt"), "UTF-8"), 8192);
List<String> ws = new ArrayList<String>();
String line;
while ((line = er.readLine()) != null) {
line = line.trim();
if (line.length() > 0) ws.add(line);
}
er.close();
enWords = ws;
engineReady = true;
applyLearnedWords(); // 词库就绪后把已学的自造词灌进引擎
handler.post(new Runnable() {
public void run() { refreshCandidates();}
});
} catch (Exception e) {
// 词库加载失败时候选为空,字母键仍可直接上屏(英文模式可用)
}
}
}).start();
}

private List<String> clipHistory() {
if (clipHistory == null) {
clipHistory = new ArrayList<String>();
String saved = prefs().getString("clip_history", "");
if (saved.length() > 0) {
for (String s : saved.split("\u0001")) if (s.length() > 0) clipHistory.add(s);
}
}
return clipHistory;
}

private void recordClipText(String text) {
if (text == null) return;
text = text.trim();
if (text.length() == 0) return;
List<String> h = clipHistory();
h.remove(text);
h.add(0, text);
while (h.size() > 30) h.remove(h.size() - 1);
StringBuilder sb = new StringBuilder();
for (String s : h) {
if (sb.length() > 0) sb.append('\u0001');
sb.append(s.replace("\u0001", " "));
}
prefs().edit().putString("clip_history", sb.toString()).apply();
}

private void recordClipFromSystem() {
try {
ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
if (cm == null) return;
ClipData cd = cm.getPrimaryClip();
if (cd == null || cd.getItemCount() == 0) return;
// 崩溃堆栈是给 Muse 定位用的,不进剪贴板历史(用户报障:它赖在历史里删不掉)
android.content.ClipDescription desc = cd.getDescription();
if (desc != null && "ime-crash".equals(desc.getLabel())) return;
CharSequence t = cd.getItemAt(0).coerceToText(this);
if (t != null) recordClipText(t.toString());
} catch (Exception ignored) {}
}

/** 读设置:总开关 fuzzy 关则模糊全关;开则按 8 个分组 key 拼 mask。默认全开。 */
private void readPrefs() {
SharedPreferences sp = getSharedPreferences("ime_prefs", MODE_PRIVATE);
assocOn = sp.getBoolean("assoc", true);
enCaps = sp.getBoolean("en_caps", true);
enAutoSpace = sp.getBoolean("en_autospace", false);
enPredict = sp.getBoolean("en_predict", false);
kbScale = sp.getFloat("kb_scale", 1.0f);
themeMode = sp.getInt("theme_mode", 0);
applyThemeColors();
morseScheme = sp.getInt("morse_scheme", 0);
cheatAlpha = sp.getInt("cheat_alpha", 100);
morseVibAmp = sp.getInt("morse_vib_amp", 100);
hapticOn = sp.getBoolean("haptic_on", true);
hapticMs = sp.getInt("haptic_ms", 25);
hideKeyOn = sp.getBoolean("hide_key_on", true);
transDirIdx = sp.getInt("trans_dir", 0);
if (transDirIdx < 0 || transDirIdx >= TRANS_DIRS.length) transDirIdx = 0;
transEngine = sp.getInt("trans_engine", 0);
if (transEngine < 0 || transEngine > 3) transEngine = 0;
loadToolbarCfg(sp);
loadUserFreq(sp);
loadLearnData(sp);
applyLearnedWords();
morseDelay = sp.getInt("morse_delay", 900);
morseAssocDelay = sp.getInt("morse_assoc_delay", 4000);
morseAutoCheat = sp.getBoolean("morse_auto_cheat", false);
if (!sp.getBoolean("fuzzy", true)) {
fuzzyMask = 0;
return;
}
int m = 0;
if (sp.getBoolean("fz_zh", true)) m |= PinyinEngine.FZ_ZH;
if (sp.getBoolean("fz_ch", true)) m |= PinyinEngine.FZ_CH;
if (sp.getBoolean("fz_sh", true)) m |= PinyinEngine.FZ_SH;
if (sp.getBoolean("fz_nl", true)) m |= PinyinEngine.FZ_NL;
if (sp.getBoolean("fz_in", true)) m |= PinyinEngine.FZ_IN;
if (sp.getBoolean("fz_en", true)) m |= PinyinEngine.FZ_EN;
if (sp.getBoolean("fz_an", true)) m |= PinyinEngine.FZ_AN;
if (sp.getBoolean("fz_fh", true)) m |= PinyinEngine.FZ_FH;
if (sp.getBoolean("fz_vu", true)) m |= PinyinEngine.FZ_VU;
fuzzyMask = m;
}

private boolean sessionResetPending = false; // 本次新会话清过状态,等键盘弹起时把界面也刷干净

@Override
public void onStartInput(EditorInfo attribute, boolean restarting) {
super.onStartInput(attribute, restarting);
readPrefs();
if (composing.length() > 0 || enBuffer.length() > 0 || candExpanded) {
sessionResetPending = true; // 状态清了界面没清,候选栏会残留上个输入框的字(用户报)
}
composing.setLength(0);
enBuffer.setLength(0);
morseBuf.setLength(0);
spPending = 0;
spSyllables.clear();
clearSpAlt();
candExpanded = false;
resetSegLocks();
lastCommitted = null;
}

/** 收起键盘/切换应用时,设置页和工具面板页不留守:退回进页前的打字布局,
 * 下次打开直接打字(用户报:收起后再打开还停在设置页) */
private void exitTransientPages() {
if (mode == MODE_SETTINGS) {
mode = modeBeforeSettings;
settingsPage = 0;
cheatPreview = false;
rebuildKeyboard();
} else if (mode == MODE_CLIPBOARD || mode == MODE_RESIZE || mode == MODE_EDIT) {
mode = modeBeforePanel;
rebuildKeyboard();
} else if (mode == MODE_NUMBER) {
// 数字页同理不留守(用户报):收起键盘/切换应用后退回进页前的打字布局,
// 下次打开直接打字,不再停在数字页
mode = modeBeforeSymbol;
rebuildKeyboard();
}
}

private volatile String loadedDictKey = null;
private volatile boolean dictReloading = false;

/** 当前词库来源指纹:用户词库=大小+修改时间,内置词库=版本号 */
private String currentDictKey() {
File uf = LexiconUpdater.userDictFile(this);
if (uf.isFile() && uf.length() > 1000000) {
return "u" + uf.length() + "_" + uf.lastModified();
}
int vc = 0;
try { vc = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; }
catch (Exception ignored) {}
return "a" + vc;
}

/** 键盘抬起时检查:词库来源变了(后台更新完成/恢复内置)就后台热重载,
 * 重载完刷新候选;引擎换库是锁内原子提交,打字中途也不会读到半截数据 */
private void maybeReloadDict() {
if (!engineReady || dictReloading || loadedDictKey == null) return;
if (currentDictKey().equals(loadedDictKey)) return;
dictReloading = true;
new Thread(new Runnable() {
public void run() {
try {
loadDictCached();
applyLearnedWords();
handler.post(new Runnable() {
public void run() { refreshCandidates(); }
});
} catch (Exception ignored) {
} finally {
dictReloading = false;
}
}
}).start();
}

/** 词库加载(带二进制快照缓存):快照按词库来源指纹(用户词库=大小+修改时间,
 * 内置词库=版本号)存一份 dict_pack.bin,指纹对上就直接灌快照(免 11MB 文本
 * 解析,键盘首开快得多);对不上/快照坏→走文本解析,解析完顺手重写快照。
 * 来源优先级不变:dict_user.txt 优先,读失败回退内置(loadDict 先读临时表
 * 最后才提交,失败时引擎保持空白,可安全回退) */
private boolean loadDictCached() throws Exception {
File uf = LexiconUpdater.userDictFile(this);
boolean useUser = uf.isFile() && uf.length() > 1000000;
String srcKey = currentDictKey();
File pack = new File(getFilesDir(), "dict_pack.bin");
File keyF = new File(getFilesDir(), "dict_pack.key");
try {
if (pack.isFile() && keyF.isFile()) {
BufferedReader kr = new BufferedReader(new InputStreamReader(new FileInputStream(keyF), "UTF-8"));
String saved = kr.readLine();
kr.close();
if (srcKey.equals(saved)) {
FileInputStream fis = new FileInputStream(pack);
engine.loadPacked(fis);
fis.close();
loadedDictKey = srcKey;
return true;
}
}
} catch (Exception e) { /* 快照不可用,落下去走文本解析 */ }
boolean ok = false;
if (useUser) {
try {
BufferedReader ur = new BufferedReader(new InputStreamReader(new FileInputStream(uf), "UTF-8"), 65536);
engine.loadDict(ur);
ur.close();
ok = true;
} catch (Exception e) {
ok = false;
}
}
if (!ok) {
BufferedReader dr = new BufferedReader(new InputStreamReader(
getAssets().open("dict.txt"), "UTF-8"), 65536);
engine.loadDict(dr);
dr.close();
}
try {
File tmp = new File(getFilesDir(), "dict_pack.tmp");
FileOutputStream fos = new FileOutputStream(tmp);
engine.savePacked(fos);
fos.close();
if (!tmp.renameTo(pack)) { tmp.delete(); throw new Exception("rename failed"); }
FileOutputStream kos = new FileOutputStream(keyF);
kos.write(srcKey.getBytes("UTF-8"));
kos.close();
} catch (Exception ignored) { /* 快照写失败不影响这次使用,下次再试 */ }
loadedDictKey = srcKey;
return true;
}

/** 系统内存紧张时主动卸缓存(大厂式管理):引擎的归一池/索引都是可重建缓存,
 * 先丢掉保命,下次查询自动重建;词库本体是打包 byte 池,不受影响 */
@Override
public void onTrimMemory(int level) {
super.onTrimMemory(level);
if (level >= TRIM_MEMORY_MODERATE && engine != null) engine.releaseCaches();
}

@Override
public void onFinishInput() {
exitTransientPages();
// 输入会话结束(换应用/换输入框):把没打完的拼音从旧输入框里也抹掉,
// 不留一串带下划线的字母在人家框里(搜狗同款);单纯收键盘不走这里,同框重开不受影响
try {
InputConnection ic = getCurrentInputConnection();
if (ic != null && (composing.length() > 0 || enBuffer.length() > 0)) {
ic.setComposingText("", 1);
ic.finishComposingText();
}
} catch (Exception e) { /* 连接已断就算了 */ }
super.onFinishInput();
}

@Override
public void onFinishInputView(boolean finishingInput) {
super.onFinishInputView(finishingInput);
exitTransientPages(); // 键盘一收,设置/面板页就退回打字布局,不留守到下次打开
// 只收浮窗本体,"开着"的旗(morseCheat)保留:切后台再回来要按旗补弹。
// 上一版在这里连旗一起清了,补弹逻辑拿不到旗,按钮的高亮又是旧的没重绘,
// 就成了"按钮显示开着、浮窗没了"——这才是用户反复报的真源头
dismissMorseCheatPopupOnly();
}

@Override
public void onStartInputView(EditorInfo info, boolean restarting) {
super.onStartInputView(info, restarting);
maybeReloadDict(); // 词库在后台更新完的话,这次抬起键盘就换上,不用切换输入法
// 上次崩溃留了堆栈:复制到剪贴板并提示,只报一次
try {
String crash = prefs().getString("last_crash", "");
if (crash != null && crash.length() > 0) {
prefs().edit().remove("last_crash").apply();
ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
if (cm != null) {
cm.setPrimaryClip(android.content.ClipData.newPlainText("ime-crash", crash));
}
android.widget.Toast.makeText(this,
"上次键盘崩溃的原因已复制到剪贴板，粘贴发给 Muse 就能定位",
android.widget.Toast.LENGTH_LONG).show();
}
} catch (Exception ignored) {}
// 每次键盘弹起都重读设置:在设置页改完开关切回来立即生效,不用重启键盘
readPrefs();
updateTransBar();
// 停在功能页(符号/剪贴板/编辑/调节/设置/数字)时收起键盘或切去别的 App,
// 再回来要回到输入界面(用户报:切应用/收起后不回输入界面,一直停在功能页)。
// 回到哪种输入界面按进功能页前记住的来源,来源不可用时按中/英回九键/26 键
{
int back = -1;
if (mode == MODE_SYMBOL) back = modeBeforeSymbol;
else if (mode == MODE_CLIPBOARD || mode == MODE_EDIT || mode == MODE_RESIZE) back = modeBeforePanel;
else if (mode == MODE_SETTINGS) back = modeBeforeSettings;
else if (mode == MODE_NUMBER) back = MODE_T9;
if (back >= 0) {
if (back != MODE_T9 && back != MODE_QWERTY && back != MODE_MORSE) {
back = english ? MODE_QWERTY : MODE_T9;
}
mode = back;
composing.setLength(0);
resetSegLocks();
candExpanded = false;
if (keyboardBox != null) rebuildKeyboard();
}
}
// 自动主题:弹起时发现到点变色了(白天/黑夜交界),整套视图换配色重建
if (keyboardBox != null && effectiveLight() != appliedLight) recreateInputViewForTheme();
// 新会话清过状态时界面同步刷干净:候选栏/拼音行不许残留上个输入框的东西
if (sessionResetPending) {
sessionResetPending = false;
rebuildKeyboard();
}
refreshCandidates();
restoreMorseCheatIfNeeded();
// 默认九键:每次键盘打开时若停在 26 键,切回九宫格(英文模式除外,英文需要字母键)
if (!english && mode == MODE_QWERTY) {
mode = MODE_T9;
composing.setLength(0);
resetSegLocks();
if (keyboardBox != null) rebuildKeyboard();
}
}

private boolean isToolKey(String k) {
for (String t : TOOL_KEYS) if (t.equals(k)) return true;
return false;
}

private void loadToolbarCfg(android.content.SharedPreferences sp) {
toolbarOrder.clear();
String ord = sp.getString("toolbar_order", "");
if (ord != null && ord.length() > 0) {
for (String k : ord.split(",")) {
if (isToolKey(k) && !toolbarOrder.contains(k)) toolbarOrder.add(k);
}
}
for (String k : TOOL_KEYS) if (!toolbarOrder.contains(k)) toolbarOrder.add(k);
toolbarOff.clear();
String off = sp.getString("toolbar_off", "");
if (off != null && off.length() > 0) {
for (String k : off.split(",")) if (isToolKey(k)) toolbarOff.add(k);
}
// 上限 5 个(1.0.196 加翻译键时由 4 改 5,保证老用户升级后翻译键默认可见):
// 已开超过 5 个时,按顺序把第 6 个起自动关掉并落盘
int enabled = 0;
boolean trimmed = false;
for (String k : toolbarOrder) {
if (toolbarOff.contains(k)) continue;
enabled++;
if (enabled > 5) {
toolbarOff.add(k);
trimmed = true;
}
}
if (trimmed) saveToolbarCfg();
}

private void saveToolbarCfg() {
StringBuilder o = new StringBuilder();
for (String k : toolbarOrder) {
if (o.length() > 0) o.append(',');
o.append(k);
}
StringBuilder f = new StringBuilder();
for (String k : toolbarOff) {
if (f.length() > 0) f.append(',');
f.append(k);
}
prefs().edit().putString("toolbar_order", o.toString())
.putString("toolbar_off", f.toString()).apply();
}

/** 长按工具条任意键:直达工具栏编辑/排序页(大厂同款入口) */
private final View.OnLongClickListener toolbarLongClick = new View.OnLongClickListener() {
public boolean onLongClick(View v) {
switchMode(MODE_SETTINGS); // switchMode 会把 settingsPage 重置为 0,之后再拨到工具栏页
settingsPage = 6;
rebuildKeyboard();
return true;
}
};

private int toolbarEnabledCount() {
int n = 0;
for (String k : toolbarOrder) if (!toolbarOff.contains(k)) n++;
return n;
}

/** 按自定义配置装配工具条(顺序/开关都在设置页「工具栏」里改,改完调本方法当场生效) */
private void buildToolbar() {
if (toolbar == null) return;
toolbar.removeAllViews();
toolEditBtn = null;
toolMorseBtn = null;
toolTransBtn = null;
if (toolbarOrder.isEmpty()) {
for (String k : TOOL_KEYS) toolbarOrder.add(k);
}
for (String key : toolbarOrder) {
if (toolbarOff.contains(key)) continue;
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(17), 1);
lp.leftMargin = dp(2);
lp.rightMargin = dp(2);
if (key.equals("clip") || key.equals("resize")) {
final int m = key.equals("clip") ? MODE_CLIPBOARD : MODE_RESIZE;
Button b = makeKey(key.equals("clip") ? "剪切板" : "键盘调节", C_PANEL, 11.5f);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { switchMode(m); }
});
b.setOnLongClickListener(toolbarLongClick);
b.setLayoutParams(lp);
toolbar.addView(b);
} else if (key.equals("edit")) {
// 编辑键:普通模式开编辑页;电码模式下变身"速查表",点开/点收电码速查表
toolEditBtn = makeKey("编辑", C_PANEL, 11.5f);
toolEditBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
if (mode == MODE_MORSE) {
toggleMorseCheat();
} else {
switchMode(MODE_EDIT);
}
}
});
toolEditBtn.setOnLongClickListener(toolbarLongClick);
toolEditBtn.setLayoutParams(lp);
toolbar.addView(toolEditBtn);
} else if (key.equals("morse")) {
// 电码模式切换键:点一下进中文电码模式,再点一下回九键
toolMorseBtn = makeKey("电码", C_PANEL, 11.5f);
toolMorseBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
switchMode(mode == MODE_MORSE ? MODE_T9 : MODE_MORSE);
}
});
toolMorseBtn.setOnLongClickListener(toolbarLongClick);
toolMorseBtn.setLayoutParams(lp);
toolbar.addView(toolMorseBtn);
} else if (key.equals("trans")) {
// 翻译模式开关:点一下开/关翻译条,开时高亮(同电码键);长按仍直达工具栏编辑页
toolTransBtn = makeKey("翻译", transOn ? C_ACCENT : C_PANEL, 11.5f);
toolTransBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { toggleTranslate(); }
});
toolTransBtn.setOnLongClickListener(toolbarLongClick);
toolTransBtn.setLayoutParams(lp);
toolbar.addView(toolTransBtn);
}
}
// 收起键(特殊键):不参与排序/上限,开关单独控制,永远固定在工具条末尾
if (hideKeyOn) {
Button hideBtn = makeKey("▼", C_PINK, 11.5f);
hideBtn.setTextColor(Color.parseColor("#14142b"));
hideBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { requestHideSelf(0); }
});
LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(34), dp(17));
hlp.leftMargin = dp(2);
hlp.rightMargin = dp(2);
hideBtn.setOnLongClickListener(toolbarLongClick);
hideBtn.setLayoutParams(hlp);
toolbar.addView(hideBtn);
}
// 工具条内容变了,顺手把当前模式下的键面状态(速查表/编辑、电码高亮)刷对
if (toolEditBtn != null) {
toolEditBtn.setText(mode == MODE_MORSE ? "速查表" : "编辑");
}
if (toolMorseBtn != null) {
toolMorseBtn.setBackground(keyBg(mode == MODE_MORSE ? C_ACCENT : C_PANEL));
}
if (toolTransBtn != null) {
toolTransBtn.setBackground(keyBg(transOn ? C_ACCENT : C_PANEL));
}
}

@Override
public View onCreateInputView() {
applyThemeColors();
appliedLight = effectiveLight();
root = new LinearLayout(this);
root.setOrientation(LinearLayout.VERTICAL);
root.setBackgroundColor(C_BG);
// 底部留白 6->3dp(底行下移的一部分,见 buildBottomRow)
root.setPadding(dp(4), dp(4), dp(4), dp(3));

// 候选栏:两行——拼音(组合)显示独占上面一行小字,不再和候选词挤同一行互相耽搁;
// 下面一行才是候选词 + 展开箭头。拼音行为空时 GONE,候选行自动顶上去
LinearLayout bar = new LinearLayout(this);
candBar = bar;
bar.setOrientation(LinearLayout.VERTICAL);
bar.setBackground(panelBg());
bar.setPadding(dp(6), dp(2), dp(6), dp(2));
root.addView(bar, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

composingView = new TextView(this);
composingView.setMovementMethod(
android.text.method.LinkMovementMethod.getInstance()); // 双拼兼读蓝/灰字可点
composingView.setTextColor(C_PINKTEXT);
composingView.setTextSize(13.5f);
composingView.setSingleLine(true);
composingView.setGravity(android.view.Gravity.CENTER_VERTICAL);
composingView.setPadding(dp(4), 0, dp(4), 0);
composingView.setVisibility(View.INVISIBLE); // 常驻占位:高度恒定,打字时不弹跳
// 拼音行可左右滑动(仅双拼实际用得上,用户定):长拼音串像候选条一样滑着看,
// 外层横滚容器高度固定 19dp,占位规则不变
composingScroll = new HorizontalScrollView(this);
composingScroll.setHorizontalScrollBarEnabled(false);
composingScroll.addView(composingView, new android.view.ViewGroup.LayoutParams(
android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
android.view.ViewGroup.LayoutParams.MATCH_PARENT));
composingScroll.getViewTreeObserver().addOnScrollChangedListener(
new android.view.ViewTreeObserver.OnScrollChangedListener() {
public void onScrollChanged() { positionAltBox(); } // 滑拼音行时蓝框跟着走
});
FrameLayout composingFrame = new FrameLayout(this);
composingFrame.addView(composingScroll, new FrameLayout.LayoutParams(
FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
altBox = new View(this);
GradientDrawable boxBg = new GradientDrawable();
boxBg.setShape(GradientDrawable.RECTANGLE);
boxBg.setStroke(dp(1), Color.parseColor("#5b9dff"));
boxBg.setColor(Color.TRANSPARENT);
boxBg.setCornerRadius(dp(2));
altBox.setBackground(boxBg);
altBox.setVisibility(View.GONE);
composingFrame.addView(altBox, new FrameLayout.LayoutParams(dp(10), dp(15)));
bar.addView(composingFrame, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, dp(19)));

LinearLayout candLine = new LinearLayout(this);
candLine.setOrientation(LinearLayout.HORIZONTAL);
candLine.setGravity(Gravity.CENTER_VERTICAL);
bar.addView(candLine, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, dp(40)));

candScroll = new HorizontalScrollView(this);
HorizontalScrollView scroll = candScroll;
scroll.setHorizontalScrollBarEnabled(false);
candidateRow = new LinearLayout(this);
candidateRow.setOrientation(LinearLayout.HORIZONTAL);
candidateRow.setGravity(Gravity.CENTER_VERTICAL);
scroll.addView(candidateRow);
scroll.getViewTreeObserver().addOnScrollChangedListener(
new android.view.ViewTreeObserver.OnScrollChangedListener() {
public void onScrollChanged() {
if (candScroll == null || candidateRow == null) return;
int range = candidateRow.getWidth() - candScroll.getWidth();
if (range > 0 && candScroll.getScrollX() >= range - dp(240)) appendCandChunk();
}
});
candLine.addView(scroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));

// 候选展开箭头(仿搜狗):点开候选变竖排网格上下滑选词,再点收起
candExpandBtn = new TextView(this);
candExpandBtn.setText("▼");
candExpandBtn.setTextColor(C_TEXT);
candExpandBtn.setTextSize(16);
candExpandBtn.setGravity(Gravity.CENTER);
candExpandBtn.setVisibility(View.GONE);
candExpandBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
if (candidateObjs.isEmpty()) return;
candExpanded = !candExpanded;
if (candExpanded) candPri = 2; // 每次打开面板默认字优先(用户定)
candExpandBtn.setText(candExpanded ? "▲" : "▼");
rebuildKeyboard();
}
});
candLine.addView(candExpandBtn, new LinearLayout.LayoutParams(dp(36),
LinearLayout.LayoutParams.MATCH_PARENT));

// 翻译条:候选栏与工具条之间,仅翻译模式可见(GONE 时不占高,关时键盘高度与原来一致)
buildTransBar();
root.addView(transBar); // 布局参数在 buildTransBar 里已设(含上边距)

// 工具条:九键上方一排扁按钮,高度只有正常九键按钮(52)的 1/3;内容由 buildToolbar 按自定义配置装配
toolbar = new LinearLayout(this);
toolbar.setOrientation(LinearLayout.HORIZONTAL);
toolbar.setGravity(Gravity.CENTER_VERTICAL);
buildToolbar();
root.addView(toolbar, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, dp(21)));

keyboardBox = new LinearLayout(this);
keyboardBox.setOrientation(LinearLayout.VERTICAL);
root.addView(keyboardBox, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

rebuildKeyboard();
refreshCandidates();
return root;
}

// ---------------- 键盘构建 ----------------

/** 面板容器圆角底(候选栏/拼音列):暗色时方角圆角看不出差别,浅色下方块贴深底硬邦邦,
 * 统一给 8dp 圆角,两主题一致 */
private GradientDrawable panelBg() {
GradientDrawable d = new GradientDrawable();
d.setColor(C_PANEL);
d.setCornerRadius(dp(8));
return d;
}

private GradientDrawable keyBg(int color) {
GradientDrawable d = new GradientDrawable();
d.setColor(color);
d.setCornerRadius(dp(7));
// 按键描边 1dp(用户最终定):深浅两边都加,颜色各按主题取近底色的浅一号,不抢眼只分界
d.setStroke(dp(1), effectiveLight() ? Color.parseColor("#b7b7cf") : Color.parseColor("#46467c"));
return d;
}

/** 按键震动反馈:时长 hapticMs,开关在设置页「按键反馈」里,滑杆自由调 */
private android.os.Vibrator vibrator;

private void haptic() {
if (!hapticOn) return;
hapticMsRun(hapticMs);
}

/** 连震两下:中间隔 110ms,两下分得清;总开关关时静默 */
private void hapticDouble() {
if (!hapticOn) return;
haptic();
handler.postDelayed(new Runnable() {
public void run() { haptic(); }
}, 110);
}

/** 震动强度 % 换算成马达幅度(1~255);设置页滑杆和电报键震动共用 */
private int vibAmplitude() {
int a = morseVibAmp * 255 / 100;
return a < 1 ? 1 : (a > 255 ? 255 : a);
}

/** 按当前强度试震 ms 毫秒(设置页滑杆松手时的反馈试震) */
private void hapticAmpSample(int ms) {
if (!hapticOn) return;
try {
if (vibrator == null) {
vibrator = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
}
if (vibrator == null || !vibrator.hasVibrator()) return;
if (android.os.Build.VERSION.SDK_INT >= 26) {
vibrator.vibrate(android.os.VibrationEffect.createOneShot(
ms, vibAmplitude()));
} else {
vibrator.vibrate(ms); // 老系统没有幅度控制,只能整强
}
} catch (Exception e) { /* 静默 */ }
}

/** 电报键式震动(电码模式特有,用户定):按下开始震、松手停——震多久全看按多久,
 * 快点是短促一抖,按住就是长震,如同真电键的滴答声,只震不响;强度由设置页滑杆定 */
private void hapticHoldStart() {
if (!hapticOn) return;
try {
if (vibrator == null) {
vibrator = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
}
if (vibrator == null || !vibrator.hasVibrator()) return;
if (android.os.Build.VERSION.SDK_INT >= 26) {
vibrator.vibrate(android.os.VibrationEffect.createOneShot(
60000, vibAmplitude()));
} else {
vibrator.vibrate(60000); // 60 秒只是防忘关的上限,松手必 cancel
}
} catch (Exception e) { /* 静默 */ }
}

private void hapticHoldStop() {
try {
if (vibrator != null) vibrator.cancel();
} catch (Exception e) { /* 静默 */ }
}

private void hapticMsRun(int ms) {
try {
if (vibrator == null) {
vibrator = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
}
if (vibrator == null || !vibrator.hasVibrator()) return;
if (android.os.Build.VERSION.SDK_INT >= 26) {
vibrator.vibrate(android.os.VibrationEffect.createOneShot(
ms, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
} else {
vibrator.vibrate(ms);
}
} catch (Exception e) { /* 无马达/异常时静默,不影响打字 */ }
}

private Button makeKey(String label, int bg, float textSize) {
Button b = new Button(this);
b.setElevation(0); // 去掉系统 Button 默认的抬起阴影(用户定:按键不要阴影,纯平)
b.setStateListAnimator(null);
// 按下即震(不消费事件,点击/长按照常);自带触摸监听的键(删除连删/电码连发)会覆盖这条,它们在自己的按下分支里单独调 haptic()
b.setOnTouchListener(new View.OnTouchListener() {
public boolean onTouch(View v, android.view.MotionEvent e) {
if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) haptic();
return false;
}
});
b.setText(label);
b.setTextColor(C_TEXT);
b.setTextSize(textSize);
b.setAllCaps(false);
b.setPadding(0, 0, 0, 0);
b.setBackground(keyBg(bg));
b.setMinWidth(0);
b.setMinHeight(0);
return b;
}

private LinearLayout makeRow(int heightDp) {
return makeRow(heightDp, 5);
}

private LinearLayout makeRow(int heightDp, int topMarginDp) {
LinearLayout row = new LinearLayout(this);
row.setOrientation(LinearLayout.HORIZONTAL);
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(heightDp));
lp.topMargin = dp(topMarginDp);
row.setLayoutParams(lp);
(rowTarget != null ? rowTarget : keyboardBox).addView(row);
return row;
}

private void addKey(LinearLayout row, Button b, float weight) {
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, weight);
lp.leftMargin = dp(2);
lp.rightMargin = dp(2);
b.setLayoutParams(lp);
row.addView(b);
}

/** 空白预留位:无字、无功能、不画按键样式(与键盘底色一致),宽度与被腾出的键相同 */
private void addBlank(LinearLayout row, float weight) {
View v = new View(this);
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, weight);
lp.leftMargin = dp(2);
lp.rightMargin = dp(2);
v.setLayoutParams(lp);
row.addView(v);
}

private void rebuildKeyboard() {
if (keyboardBox == null) return;
// 速查表预览只在电码方案页活:一离开这页(切页/回键盘)就收掉
if (cheatPreview && !(mode == MODE_SETTINGS && settingsPage == 3)) dismissMorseCheat();
// 中文 26 键已删除:任何路径落到"26 键 + 中文"都强制回九宫格,26 键只许英文用
if (mode == MODE_QWERTY && !english) mode = MODE_T9;
keyboardBox.removeAllViews();
rowTarget = null;
syllColumnBox = null;
syllList = null;
if (candBar != null) {
// 符号页里候选栏没用(无组合、无候选):整栏撤掉,网格上移吃掉这 63dp(用户定);
// 其他页面常驻——打字页拼音行占位防弹跳的规矩不变
candBar.setVisibility((mode == MODE_SYMBOL && !candExpanded) || mode == MODE_SETTINGS
? View.GONE : View.VISIBLE); // 设置页不打字,候选栏撤掉不留空条(用户报)
}
if (toolbar != null) {
// 工具条只在打字布局(九键/英文 26 键/电码)上方显示;功能页里改 INVISIBLE 占位——
// 高度以九键为基准全模式对齐(用户定):符号/数字/各面板若把工具条整行撤掉,
// 整个键盘就矮一截,切页时高度跳动。占位后各页总高恒等,改九键高度(kb_scale)全体跟随
toolbar.setVisibility(!candExpanded && (mode == MODE_T9 || mode == MODE_QWERTY
|| mode == MODE_MORSE || mode == MODE_NUMBER) ? View.VISIBLE : View.INVISIBLE);
// 数字页也显示快捷功能行(用户问起才补上:之前只有占位、按钮不露面)
if (toolMorseBtn != null) {
toolMorseBtn.setBackground(keyBg(mode == MODE_MORSE ? C_ACCENT : C_PANEL));
}
if (toolEditBtn != null) {
toolEditBtn.setText(mode == MODE_MORSE ? "速查表" : "编辑");
toolEditBtn.setBackground(keyBg(mode == MODE_MORSE && morseCheat
? C_ACCENT : C_PANEL));
}
if (toolTransBtn != null) {
toolTransBtn.setBackground(keyBg(transOn ? C_ACCENT : C_PANEL));
}
}
if (transBar != null) {
// 翻译条:翻译开且不在设置页就显示(符号/剪切板页也要在,选的符号/粘贴进原文缓冲)
transBar.setVisibility(transOn && mode != MODE_SETTINGS ? View.VISIBLE : View.GONE);
}
if (candExpandBtn != null && candExpanded) {
// 展开状态下强制隐藏候选条的箭头:展开/面板内选词走的是 rebuildKeyboard 这条路,
// 不经过 refreshCandidates,只在那边设可见性会被漏掉(1.0.137 实测没删掉的原因)
candExpandBtn.setVisibility(View.GONE);
}
if (candExpanded) buildCandidatePanel();
else if (mode == MODE_SYMBOL) buildSymbols();
else if (mode == MODE_SETTINGS) buildSettings();
else if (mode == MODE_CLIPBOARD) buildClipboard();
else if (mode == MODE_RESIZE) buildResize();
else if (mode == MODE_EDIT) buildEdit();
else if (mode == MODE_MORSE) buildMorse();
else if (mode == MODE_NUMBER) buildNumbers();
else if (mode == MODE_T9 && !english) buildT9();
else buildQwerty();
}

private View.OnClickListener letterClick(final String ch) {
return new View.OnClickListener() {
public void onClick(View v) { onLetter(ch);}
};
}

private void buildQwerty() {
String[] rows = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
for (int r = 0; r < rows.length; r++) {
LinearLayout row = makeRow(52); // 行高与九键对齐(原 58 使 26 键整体比九键高一截)
if (r == 1) {
View sp = new View(this);
row.addView(sp, new LinearLayout.LayoutParams(0, 1, 0.5f));
}
if (r == 2) {
Button shift = makeKey(shiftState == 2 ? "⇪" : "⇧",
shiftState > 0 ? C_ACCENT : C_FUNC, 27);
// 三态要一眼可辨:关=普通底色;单次=高亮底+⇧;锁定=高亮底+⇪+粉字
if (shiftState == 2) shift.setTextColor(C_PINKTEXT);
shift.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
long now = android.os.SystemClock.uptimeMillis();
if (shiftState == 2) {
shiftState = 0; // 锁定中再点:关
} else if (shiftState == 1) {
// 单次状态下快速再点 = 双击锁定;隔久了再点 = 取消单次
shiftState = (now - shiftTapAt < 500) ? 2 : 0;
} else {
shiftState = 1; // 单点:只大写下一个字母
shiftTapAt = now;
}
rebuildKeyboard();
}
});
addKey(row, shift, 1.4f);
}
String letters = rows[r];
for (int i = 0; i < letters.length(); i++) {
String ch = String.valueOf(letters.charAt(i));
Button b = makeKey(english && shiftState > 0 ? ch.toUpperCase() : ch, C_KEY, 21);
b.setOnClickListener(letterClick(ch));
addKey(row, b, 1f);
}
if (r == 1) {
View sp = new View(this);
row.addView(sp, new LinearLayout.LayoutParams(0, 1, 0.5f));
}
if (r == 2) addKey(row, makeBackspaceKey(), 1.4f); // 英文界面回车/删除再对调(用户定):第三行末尾放删除
}
buildBottomRow();
}

private void buildT9() {
String[][] grid = {
{"2", "ABC"}, {"3", "DEF"},
{"4", "GHI"}, {"5", "JKL"}, {"6", "MNO"},
{"7", "PQRS"}, {"8", "TUV"}, {"9", "WXYZ"},
};
// 横排容器:左=拼音候选列,中=键阵+底行,右=功能列(清除/删除/回车竖排,宽=一个键)。
// 权重 拼音列 1.4 : 键阵 7.5 : 功能列 2.5,功能列恒等于一个键宽。
// 总高:3 行数字*(48+5) + 底行 (58+2) = 219dp;功能列与拼音列同为 219dp。
LinearLayout hbox = new LinearLayout(this);
hbox.setOrientation(LinearLayout.HORIZONTAL);
keyboardBox.addView(hbox, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
syllColumnBox = new ScrollView(this);
syllColumnBox.setBackground(panelBg());
syllColumnBox.setVerticalScrollBarEnabled(false);
// 九宫格里左列是固定列位:从构建起就占位,永不 GONE——列消失会让键阵横向移位
syllColumnBox.setVisibility(View.VISIBLE);
syllList = new LinearLayout(this);
syllList.setOrientation(LinearLayout.VERTICAL);
syllColumnBox.addView(syllList, new FrameLayout.LayoutParams(
FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
hbox.addView(syllColumnBox, new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, 1.4f)); // 高度跟随键阵:改 kb_scale 时同涨同缩
LinearLayout gridBox = new LinearLayout(this);
gridBox.setOrientation(LinearLayout.VERTICAL);
hbox.addView(gridBox, new LinearLayout.LayoutParams(
0, LinearLayout.LayoutParams.WRAP_CONTENT, 7.5f));
// 右侧功能列:删除(1格) -> 清除(1格) -> 回车(2格高),从上到下
LinearLayout funcCol = new LinearLayout(this);
funcCol.setOrientation(LinearLayout.VERTICAL);
hbox.addView(funcCol, new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, 2.5f)); // 同上:原固定 231 在缩放时和键阵脱节会裁掉回车键
Button fcClear = makeKey("清除", C_FUNC, 16);
fcClear.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { clearComposing();}
});
// 长按清除不切换布局(用户定版:九宫格里没有切回 26 键的功能)
fcClear.setOnLongClickListener(new View.OnLongClickListener() {
public boolean onLongClick(View v) {
clearComposing();
return true;
}
});
LinearLayout.LayoutParams fcLp1 = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(52));
fcLp1.topMargin = dp(5);
fcLp1.leftMargin = dp(2);
fcLp1.rightMargin = dp(2);
fcClear.setLayoutParams(fcLp1);
Button fcDel = makeBackspaceKey();
LinearLayout.LayoutParams fcLp2 = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(52));
fcLp2.topMargin = dp(5);
fcLp2.leftMargin = dp(2);
fcLp2.rightMargin = dp(2);
fcDel.setLayoutParams(fcLp2);
// 用户定版顺序:删除在清除上面,回车在最下(2 格高)
funcCol.addView(fcDel);
funcCol.addView(fcClear);
Button fcEnter = makeEnterKey();
LinearLayout.LayoutParams fcLp3 = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(112));
fcLp3.topMargin = dp(5);
fcLp3.leftMargin = dp(2);
fcLp3.rightMargin = dp(2);
fcEnter.setLayoutParams(fcLp3);
funcCol.addView(fcEnter);
rowTarget = gridBox;
// 第一行第一格:分词键。点按插入分词符;长按输出 1(它占的就是 1 的键位,
// 与其他数字键"长按出数字"一致;用户定:长按不许再跳符号页)
// (用户定版:不要"切回 26 键"这个功能,九宫格里没有任何切到 26 键的入口)
LinearLayout row0 = makeRow(52);
Button seg = makeKey("分词", C_KEY, 16);
seg.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { insertApostrophe();}
});
seg.setOnLongClickListener(new View.OnLongClickListener() {
public boolean onLongClick(View v) {
commitSymbol("1");
return true;
}
});
addKey(row0, seg, 1f);
for (int c = 1; c < 3; c++) {
final String[] cell = grid[c - 1];
Button b = makeKey(cell[0] + " " + cell[1], C_KEY, 16);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { onDigit(cell[0]);}
});
// 长按数字键:直接输出这个数字本身(点按是打拼音,出不了数字)
b.setOnLongClickListener(new View.OnLongClickListener() {
public boolean onLongClick(View v) {
commitSymbol(cell[0]);
return true;
}
});
addKey(row0, b, 1f);
}
for (int r = 1; r < 3; r++) {
LinearLayout row = makeRow(52);
for (int c = 0; c < 3; c++) {
final String[] cell = grid[r * 3 + c - 1];
Button b = makeKey(cell[0] + " " + cell[1], C_KEY, 16);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { onDigit(cell[0]);}
});
b.setOnLongClickListener(new View.OnLongClickListener() {
public boolean onLongClick(View v) {
commitSymbol(cell[0]);
return true;
}
});
addKey(row, b, 1f);
}
}
// 原第四行(清除/回车)已撤:清除/删除/回车都搬到右侧功能列;键阵只剩 3 行数字行。
// 底行建在中间列里(不再全宽),与功能列并排。
buildBottomRow();
rowTarget = null;
}

// ---------------- 符号页(分类版) ----------------

private static final String[] SYM_CATS = {
"常用", "Emoji", "中文", "英文", "网址", "邮箱", "数学", "特殊", "角标", "序号",
"注音", "部首", "音标", "希俄", "日文", "拉丁", "制表", "全角英文", "小字母"};

private static final String[][] SYM_DATA = {
{ // 常用
"，", "。", "？", "！", "；", "：", "、", "（", "）", "《", "》", "“",
"”", "‘", "’", "…", "—", "·", "～", "￥", "%", "&", "@", "#",
"*", "+", "-", "=", "/", "\\", "|", "^", "_", "<", ">", "$", "€",
"£", "{", "}", "[", "]", "~", "`", "•", "°", "©", "®", "™", "§",
"¶", "†", "‡", "«", "»", "‹", "›", "„", "‚", "º", "ª", "№"},
{ // Emoji
"😀", "😁", "😂", "🤣", "😊", "😍", "😘", "😎", "😜", "😝", "😏", "😌",
"😴", "😷", "🤔", "🤗", "🤫", "🤭", "🧐", "😐", "😑", "🙄", "😯", "😲",
"🥺", "😢", "😭", "😱", "😳", "🤯", "🥳", "😈", "💀", "👻", "👽", "🤖",
"💩", "👍", "👎", "👏", "🙏", "💪", "✌️", "🤞", "👌", "👋", "🖐️", "✋",
"👀", "🧠", "❤️", "💔", "💖", "💢", "💥", "💦", "💤", "🔥", "⭐", "🌙",
"☀️", "☁️", "⚡", "❄️", "🌹", "🍀", "🎉", "🎁", "🏆", "⚽", "🚗", "✈️",
"⏰", "📱", "💻", "💰", "🔒", "🔑", "💡", "📌", "✅", "❌", "❓", "❗"},
{ // 中文(全角标点;原来只有"常用"里混着,用户问起才单列一栏)
"，", "。", "？", "！", "；", "：", "、", "（", "）", "【", "】", "《",
"》", "〈", "〉", "「", "」", "『", "』", "“", "”", "‘", "’", "…",
"—", "～", "·", "￥", "｛", "｝", "［", "］", "〔", "〕"},
{ // 英文
"a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k", "l",
"m", "n", "o", "p", "q", "r", "s", "t", "u", "v", "w", "x",
"y", "z", "A", "B", "C", "D", "E", "F", "G", "H", "I", "J",
"K", "L", "M", "N", "O", "P", "Q", "R", "S", "T", "U", "V",
"W", "X", "Y", "Z", ",", ".", "?", "!", ";", ":", "'", "\"",
"(", ")", "-", "_", "@", "#", "$", "%", "&", "*", "+", "="},
{ // 网址(整串上屏)
"https://", "http://", "www.", ".com", ".cn", ".com.cn", ".net", ".org", ".io",
".co", ".top", ".xyz", ".site", ".vip", ".shop", ".app", ".dev", ".gov.cn",
".edu.cn", ".cc", ".tv", ".me", ".info", "m.", "wap.", "/", ":", "?",
"=", "&", "#", ".", "-", "_", "~", "%"},
{ // 邮箱(整串上屏)
"@qq.com", "@163.com", "@126.com", "@gmail.com", "@outlook.com", "@foxmail.com",
"@sina.com", "@sohu.com", "@139.com", "@189.cn", "@aliyun.com", "@icloud.com",
"@hotmail.com", "@yahoo.com", "@proton.me", "@vip.qq.com", "@163.net", "@yeah.net",
"@", ".com", ".cn", ".", "_", "-"},
{ // 数学
"+", "−", "×", "÷", "=", "≠", "<", ">", "≤", "≥", "±", "∓",
"∞", "√", "∛", "∜", "π", "∑", "∏", "∫", "∮", "∂", "∇", "%",
"‰", "°", "′", "″", "∠", "∟", "△", "▽", "∈", "∉", "∋", "∩",
"∪", "⊂", "⊃", "⊆", "⊇", "⊕", "⊗", "⊙", "⊥", "∥", "∝", "∴",
"∵", "⌒", "≈", "≌", "≡", "∀", "∃", "∧", "∨", "¬", "⇒", "⇔",
"→", "←", "↑", "↓", "↔", "↕", "↖", "↗", "↘", "↙", "➔", "➜"},
{ // 特殊
"★", "☆", "♠", "♣", "♥", "♦", "♤", "♧", "♡", "♢", "☀", "☁",
"☂", "☃", "☎", "☏", "✈", "✉", "☑", "☒", "✓", "✔", "✕", "✖",
"♪", "♫", "♬", "♩", "⚑", "⚐", "⚠", "☠", "☢", "☣", "♻", "⚜",
"⚖", "⚙", "⚔", "⚓", "⌛", "⏳", "♞", "♟", "♜", "♝", "♚", "♛",
"♔", "♕", "♖", "♗", "♘", "♙", "♈", "♉", "♊", "♋", "♌", "♍",
"♎", "♏", "♐", "♑", "♒", "♓", "⛎", "☯", "☮", "✡", "☸", "✝"},
{ // 角标
"⁰", "¹", "²", "³", "⁴", "⁵", "⁶", "⁷", "⁸", "⁹", "⁺", "⁻",
"⁼", "⁽", "⁾", "ⁿ", "ⁱ", "ˣ", "ʸ", "ᵃ", "ᵇ", "ᶜ", "ᵈ", "ᵉ",
"₀", "₁", "₂", "₃", "₄", "₅", "₆", "₇", "₈", "₉", "₊", "₋",
"₌", "₍", "₎", "ₐ", "ₑ", "ₒ", "ₓ", "ₔ", "ₕ", "ₖ", "ₗ", "ₘ",
"ₙ", "ₚ", "ₛ", "ₜ"},
{ // 序号
"①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨", "⑩", "⑪", "⑫",
"⑬", "⑭", "⑮", "⑯", "⑰", "⑱", "⑲", "⑳", "⑴", "⑵", "⑶", "⑷",
"⑸", "⑹", "⑺", "⑻", "⑼", "⑽", "Ⅰ", "Ⅱ", "Ⅲ", "Ⅳ", "Ⅴ", "Ⅵ",
"Ⅶ", "Ⅷ", "Ⅸ", "Ⅹ", "Ⅺ", "Ⅻ", "ⅰ", "ⅱ", "ⅲ", "ⅳ", "ⅴ", "ⅵ",
"ⅶ", "ⅷ", "ⅸ", "ⅹ", "㈠", "㈡", "㈢", "㈣", "㈤", "㈥", "㈦", "㈧",
"㈨", "㈩", "№"},
{ // 注音
"ㄅ", "ㄆ", "ㄇ", "ㄈ", "ㄉ", "ㄊ", "ㄋ", "ㄌ", "ㄍ", "ㄎ", "ㄏ", "ㄐ",
"ㄑ", "ㄒ", "ㄓ", "ㄔ", "ㄕ", "ㄖ", "ㄗ", "ㄘ", "ㄙ", "ㄧ", "ㄨ", "ㄩ",
"ㄚ", "ㄛ", "ㄜ", "ㄝ", "ㄞ", "ㄟ", "ㄠ", "ㄡ", "ㄢ", "ㄣ", "ㄤ", "ㄥ",
"ㄦ", "ˊ", "ˇ", "ˋ", "˙", "ㄪ", "ㄫ", "ㄬ"},
{ // 部首
"丨", "亅", "丿", "乛", "一", "乙", "二", "十", "丁", "厂", "七", "卜",
"八", "人", "入", "儿", "匕", "几", "九", "刁", "了", "刀", "力", "乃",
"又", "三", "干", "于", "亏", "士", "土", "工", "才", "下", "寸", "大",
"丈", "与", "万", "上", "小", "口", "山", "巾", "千", "乞", "川", "亿",
"个", "夕", "么", "久", "凡", "及", "勺", "丸", "广", "门", "义", "之",
"尸", "己", "已", "巳", "弓", "子", "卫", "也", "女", "飞", "刃", "习",
"叉", "马", "乡", "幺", "巛", "弋", "尢", "夂", "夊", "宀", "冖", "讠",
"凵", "卝", "匚", "刂", "阝"},
{ // 音标
"ɑ", "æ", "ɒ", "ə", "ɜ", "ɪ", "ʊ", "ʌ", "ɔ", "e", "i", "u",
"ː", "ˈ", "ˌ", "ʃ", "ʒ", "ŋ", "θ", "ð", "tʃ", "dʒ", "tr", "dr",
"ts", "dz", "p", "b", "t", "d", "k", "ɡ", "f", "v", "s", "z",
"m", "n", "l", "r", "w", "j", "h", "aɪ", "aʊ", "ɔɪ", "eɪ", "əʊ",
"ɪə", "eə", "ʊə", "ɑː", "ɔː", "ɜː", "iː", "uː"},
{ // 希俄(希腊 + 俄语)
"α", "β", "γ", "δ", "ε", "ζ", "η", "θ", "ι", "κ", "λ", "μ",
"ν", "ξ", "ο", "π", "ρ", "σ", "τ", "υ", "φ", "χ", "ψ", "ω",
"Α", "Β", "Γ", "Δ", "Ε", "Ζ", "Η", "Θ", "Ι", "Κ", "Λ", "Μ",
"Ν", "Ξ", "Ο", "Π", "Ρ", "Σ", "Τ", "Υ", "Φ", "Χ", "Ψ", "Ω",
"а", "б", "в", "г", "д", "е", "ё", "ж", "з", "и", "й", "к",
"л", "м", "н", "о", "п", "р", "с", "т", "у", "ф", "х", "ц",
"ч", "ш", "щ", "ъ", "ы", "ь", "э", "ю", "я", "А", "Б", "В", "Г",
"Д", "Е", "Ё", "Ж", "З", "И", "Й", "К", "Л", "М", "Н", "О",
"П", "Р", "С", "Т", "У", "Ф", "Х", "Ц", "Ч", "Ш", "Щ", "Ъ",
"Ы", "Ь", "Э", "Ю", "Я"},
{ // 日文
"あ", "い", "う", "え", "お", "か", "き", "く", "け", "こ", "さ", "し",
"す", "せ", "そ", "た", "ち", "つ", "て", "と", "な", "に", "ぬ", "ね",
"の", "は", "ひ", "ふ", "へ", "ほ", "ま", "み", "む", "め", "も", "や",
"ゆ", "よ", "ら", "り", "る", "れ", "ろ", "わ", "を", "ん", "ぁ", "ぃ",
"ぅ", "ぇ", "ぉ", "っ", "ゃ", "ゅ", "ょ", "ー", "ア", "イ", "ウ", "エ",
"オ", "カ", "キ", "ク", "ケ", "コ", "サ", "シ", "ス", "セ", "ソ", "タ",
"チ", "ツ", "テ", "ト", "ナ", "ニ", "ヌ", "ネ", "ノ", "ハ", "ヒ", "フ",
"ヘ", "ホ", "マ", "ミ", "ム", "メ", "モ", "ヤ", "ユ", "ヨ", "ラ", "リ",
"ル", "レ", "ロ", "ワ", "ヲ", "ン", "ァ", "ィ", "ゥ", "ェ", "ォ", "ッ",
"ャ", "ュ", "ョ", "・", "゛", "゜"},
{ // 拉丁
"ā", "á", "ǎ", "à", "ē", "é", "ě", "è", "ī", "í", "ǐ", "ì",
"ō", "ó", "ǒ", "ò", "ū", "ú", "ǔ", "ù", "ǖ", "ǘ", "ǚ", "ǜ",
"ü", "ê", "ɑ", "ŋ", "ɡ", "à", "â", "ä", "å", "æ", "ç", "è",
"é", "ê", "ë", "î", "ï", "ô", "ö", "ø", "ù", "û", "ÿ", "ñ",
"ß", "œ", "š", "č", "ž", "ð", "þ", "ł", "ő", "ű", "ĕ", "ğ",
"ı", "ş", "ţ", "ǎ", "ǐ", "ǒ", "ǔ", "Ǎ", "Ǐ", "Ǒ", "Ǔ", "Ā",
"Á", "À", "Ē", "É", "È", "Ī", "Í", "Ì", "Ō", "Ó", "Ò", "Ū",
"Ú", "Ù", "Ü", "Ê"},
{ // 制表
"─", "│", "┌", "┐", "└", "┘", "├", "┤", "┬", "┴", "┼", "━",
"┃", "┏", "┓", "┗", "┛", "┣", "┫", "┳", "┻", "╋", "═", "║",
"╔", "╗", "╚", "╝", "╞", "╟", "╠", "╡", "╢", "╣", "╤", "╥",
"╦", "╧", "╨", "╩", "╪", "╫", "╬", "┄", "┅", "┆", "┇", "┈",
"┉", "┊", "┋", "╌", "╍", "╎", "╏", "╭", "╮", "╯", "╰", "╴",
"╵", "╶", "╷"},
{ // 全角英文
"Ａ", "Ｂ", "Ｃ", "Ｄ", "Ｅ", "Ｆ", "Ｇ", "Ｈ", "Ｉ", "Ｊ", "Ｋ", "Ｌ",
"Ｍ", "Ｎ", "Ｏ", "Ｐ", "Ｑ", "Ｒ", "Ｓ", "Ｔ", "Ｕ", "Ｖ", "Ｗ", "Ｘ",
"Ｙ", "Ｚ", "ａ", "ｂ", "ｃ", "ｄ", "ｅ", "ｆ", "ｇ", "ｈ", "ｉ", "ｊ",
"ｋ", "ｌ", "ｍ", "ｎ", "ｏ", "ｐ", "ｑ", "ｒ", "ｓ", "ｔ", "ｕ", "ｖ",
"ｗ", "ｘ", "ｙ", "ｚ", "０", "１", "２", "３", "４", "５", "６", "７",
"８", "９", "！", "？", "．", "，", "：", "；", "（", "）", "＠", "＃"},
{ // 小字母(上标小字母 + 小型大写)
"ᵃ", "ᵇ", "ᶜ", "ᵈ", "ᵉ", "ᶠ", "ᵍ", "ʰ", "ⁱ", "ʲ", "ᵏ", "ˡ",
"ᵐ", "ⁿ", "ᵒ", "ᵖ", "ʳ", "ˢ", "ᵗ", "ᵘ", "ᵛ", "ʷ", "ˣ", "ʸ",
"ᶻ", "ᴬ", "ᴮ", "ᴰ", "ᴱ", "ᴳ", "ᴴ", "ᴵ", "ᴶ", "ᴷ", "ᴸ", "ᴹ",
"ᴺ", "ᴼ", "ᴾ", "ᴿ", "ᵀ", "ᵁ", "ⱽ", "ᵂ", "ᴀ", "ʙ", "ᴄ", "ᴅ",
"ᴇ", "ꜰ", "ɢ", "ʜ", "ɪ", "ᴊ", "ᴋ", "ʟ", "ᴍ", "ɴ", "ᴏ", "ᴘ",
"ʀ", "ꜱ", "ᴛ", "ᴜ", "ᴠ", "ᴡ", "ʏ", "ᴢ"},
};

// 每类每行个数:网址/邮箱是整串,要宽键
private static final int[] SYM_COLS = {
8, 8, 8, 8, 4, 3, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8};

// 运行时分类表:在静态表第 2 位(原 Emoji)处插入 assets/emoji.txt 的全量 Emoji 分类
// (Unicode 16 官方全集 1906 个,按 表情/人物/动物/美食/旅行/活动/物品/符号/旗帜 分组,
// 人物组去肤色变体只留基础款——旧版手写 84 个实在太少,用户报障)
private String[] symCatsRun;
private String[][] symDataRun;
private int[] symColsRun;
private boolean[] symEmojiRun;

// 常用动态规则(用户定):在别的分类点过的符号自动进常用(最新在前),
// 每个只留 7 天,过期自动清掉,常用回到默认列表。存 ime_prefs 的 sym_recent:
// 条目以 \u0001 分隔,每条 = 时间戳 \u0002 符号
private java.util.List<String> loadSymRecent() {
java.util.List<String> out = new java.util.ArrayList<String>();
String raw = prefs().getString("sym_recent", "");
long now = System.currentTimeMillis();
boolean dirty = false;
StringBuilder keptRaw = new StringBuilder();
if (raw.length() > 0) {
for (String e : raw.split("\u0001")) {
int i = e.indexOf('\u0002');
if (i <= 0) { dirty = true; continue; }
try {
long ts = Long.parseLong(e.substring(0, i));
if (now - ts > 7L * 24 * 3600 * 1000) { dirty = true; continue; }
out.add(e.substring(i + 1));
// 回写时保留原时间戳:统一盖新时间会让旧条目无限续命,7 天就永远清不掉
if (keptRaw.length() > 0) keptRaw.append('\u0001');
keptRaw.append(e);
} catch (Exception ex) { dirty = true; }
}
}
if (dirty) prefs().edit().putString("sym_recent", keptRaw.toString()).apply();
return out;
}

/** 在别的分类点了一个符号:记进常用(置顶,重复点刷新时间),过期条目顺手清掉 */
private void recordSymUse(String s) {
String raw = prefs().getString("sym_recent", "");
long now = System.currentTimeMillis();
java.util.List<String> kept = new java.util.ArrayList<String>();
if (raw.length() > 0) {
for (String e : raw.split("\u0001")) {
int i = e.indexOf('\u0002');
if (i <= 0) continue;
try {
long ts = Long.parseLong(e.substring(0, i));
String sym = e.substring(i + 1);
if (now - ts > 7L * 24 * 3600 * 1000) continue;
if (sym.equals(s)) continue; // 旧的那条丢掉,下面以新时间置顶
kept.add(ts + "\u0002" + sym);
} catch (Exception ex) { /* 坏条目丢弃 */ }
}
}
StringBuilder sb = new StringBuilder();
sb.append(now).append('\u0002').append(s);
for (String k : kept) sb.append('\u0001').append(k);
prefs().edit().putString("sym_recent", sb.toString()).apply();
}

/** 常用当前内容:动态添加的(最新在前) + 默认列表(去掉已动态添加的重复项) */
private String[] commonSymData() {
java.util.List<String> recent = loadSymRecent();
java.util.List<String> out = new java.util.ArrayList<String>(recent);
for (String d : SYM_DATA[0]) if (!out.contains(d)) out.add(d);
return out.toArray(new String[0]);
}

/** 并入"语言"容器的分类(用户点名:中文/日文/英文/拉丁/注音/希俄/全角英文/小字母) */
private static boolean isLangCat(String nm) {
return nm.equals("中文") || nm.equals("日文") || nm.equals("英文")
|| nm.equals("拉丁") || nm.equals("注音") || nm.equals("希俄")
|| nm.equals("全角英文") || nm.equals("小字母");
}

private static int staticCatIndex(String nm) {
for (int i = 0; i < SYM_CATS.length; i++) if (SYM_CATS[i].equals(nm)) return i;
return -1;
}

private void ensureSymRuntime() {
if (symCatsRun != null) return;
java.util.List<String> cats = new java.util.ArrayList<String>();
java.util.List<String[]> datas = new java.util.ArrayList<String[]>();
java.util.List<Integer> cols = new java.util.ArrayList<Integer>();
java.util.List<Boolean> emojis = new java.util.ArrayList<Boolean>();
cats.add(SYM_CATS[0]); datas.add(SYM_DATA[0]); cols.add(SYM_COLS[0]); emojis.add(false);
boolean loaded = false;
try {
java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(
getAssets().open("emoji.txt"), "UTF-8"));
String line, name = null;
java.util.List<String> cur = null;
java.util.List<String> names = new java.util.ArrayList<String>();
java.util.List<String[]> groups = new java.util.ArrayList<String[]>();
while ((line = br.readLine()) != null) {
if (line.startsWith("@")) {
if (name != null) { names.add(name); groups.add(cur.toArray(new String[0])); }
name = line.substring(1);
cur = new java.util.ArrayList<String>();
} else if (line.length() > 0 && cur != null) {
cur.add(line);
}
}
if (name != null) { names.add(name); groups.add(cur.toArray(new String[0])); }
br.close();
// Emoji 分组不再各占一个顶级分类(用户定):合并成一个 "Emoji" 容器分类,
// 人物/动物/美食等分组收进容器里,点 Emoji 芯片上的箭头才展开选
if (names.size() > 0) {
cats.add(SYM_CATS[1]); datas.add(groups.get(0)); cols.add(8); emojis.add(true);
int ci = cats.size() - 1;
int n = names.size();
int[] gc = new int[n];
boolean[] ge = new boolean[n];
for (int i = 0; i < n; i++) { gc[i] = 8; ge[i] = true; }
subNames.put(ci, names.toArray(new String[0]));
subDatas.put(ci, groups.toArray(new String[0][]));
subCols.put(ci, gc);
subEmoji.put(ci, ge);
}
loaded = names.size() > 0;
} catch (Exception e) { /* 读不到就退回内置的 84 个,不让符号页开天窗 */ }
if (!loaded) { cats.add(SYM_CATS[1]); datas.add(SYM_DATA[1]); cols.add(SYM_COLS[1]); emojis.add(true); }
boolean langAdded = false;
for (int i = 2; i < SYM_CATS.length; i++) {
if (isLangCat(SYM_CATS[i])) {
if (!langAdded) {
langAdded = true;
// "语言"容器(用户定,同 Emoji 的做法):中文/日文/英文/拉丁/注音合并成一类,
// 子项顺序按用户点名的顺序;五个原分类不再单独占顶级位置
String[] order = {"中文", "日文", "英文", "拉丁", "注音", "希俄", "全角英文", "小字母"};
String[][] ld = new String[order.length][];
int[] lc = new int[order.length];
boolean[] le = new boolean[order.length];
for (int k = 0; k < order.length; k++) {
int si = staticCatIndex(order[k]);
ld[k] = SYM_DATA[si];
lc[k] = SYM_COLS[si];
le[k] = false;
}
cats.add("语言"); datas.add(ld[0]); cols.add(8); emojis.add(false);
int ci = cats.size() - 1;
subNames.put(ci, order);
subDatas.put(ci, ld);
subCols.put(ci, lc);
subEmoji.put(ci, le);
}
continue;
}
cats.add(SYM_CATS[i]); datas.add(SYM_DATA[i]); cols.add(SYM_COLS[i]); emojis.add(false);
}
symCatsRun = cats.toArray(new String[0]);
symDataRun = datas.toArray(new String[0][]);
symColsRun = new int[cols.size()];
for (int i = 0; i < cols.size(); i++) symColsRun[i] = cols.get(i);
symEmojiRun = new boolean[emojis.size()];
for (int i = 0; i < emojis.size(); i++) symEmojiRun[i] = emojis.get(i);
if (symCategory >= symCatsRun.length) symCategory = 0;
}

private void buildSymbols() {
// 顶部:可横滑的分类条。切分类只换下方网格+芯片高亮,整页不重建——
// 旧版重建整页后靠 post 恢复滚动位置,中间会闪一帧到最前面,看着像卡顿
symTabScroll = new HorizontalScrollView(this);
symTabScroll.setHorizontalScrollBarEnabled(false);
symTabRow = new LinearLayout(this);
symTabRow.setOrientation(LinearLayout.HORIZONTAL);
symTabRow.setGravity(Gravity.CENTER_VERTICAL);
ensureSymRuntime();
symGroupsOpen = false; // 每次进符号页都是分类条,分组要重新点开
fillSymTabRow();
symTabScroll.addView(symTabRow);
// 分类条外层:左边钉住返回按钮(只在展开子项时出现),右边才是可横滑的芯片行
LinearLayout tabWrap = new LinearLayout(this);
tabWrap.setOrientation(LinearLayout.HORIZONTAL);
tabWrap.setGravity(Gravity.CENTER_VERTICAL);
symBackChip = makeSymTabChip("", -1);
symBackChip.setTextColor(Color.parseColor("#14142b")); // 回车键配色:粉底深字
symBackChip.setBackground(keyBg(C_PINK));
symBackChip.setVisibility(View.GONE);
symBackChip.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { closeSymGroups(); }
});
tabWrap.addView(symBackChip);
tabWrap.addView(symTabScroll, new LinearLayout.LayoutParams(
0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
keyboardBox.addView(tabWrap, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(38)));
// 整页重建(进页/切布局回来)时恢复分类条上次的横滑位置
symTabScroll.post(new Runnable() {
public void run() { symTabScroll.scrollTo(symTabScrollX, 0);}
});

// 中部:当前分类的符号网格,竖向可滚;总高与九宫格对齐 231 = 分类条 38 + 网格 150 + 控制行 43
symGridScroll = new SymGridScrollView(this);
symGridScroll.setVerticalScrollBarEnabled(false);
symGrid = new LinearLayout(this);
symGrid.setOrientation(LinearLayout.VERTICAL);
symGridScroll.addView(symGrid, new FrameLayout.LayoutParams(
FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
keyboardBox.addView(symGridScroll, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(150) + dp(63))); // +候选栏让出的 63dp:符号页候选栏已撤,网格上移补满
fillSymGrid();

// 底部控制行(与旧版一致)
LinearLayout row = makeRow(41, 2);
Button back = makeKey("返回", C_ACCENT, 17);
back.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { switchMode(modeBeforeSymbol);}
});
addKey(row, back, 1.4f);
// 符号页不放中/英切换键(用户定:没必要,删了);空出的宽度并给空格
addKey(row, makeSpaceKey(), 4.2f);
addKey(row, makeBackspaceKey(), 1.4f);
addKey(row, makeEnterKey(), 1.4f);
}

/** 只刷新分类芯片的高亮(切分类时调用,不重建分类条,滚动位置天然不动) */
/** 符号网格左右滑切分类(用户定:不能光靠点分类条,网格那么大一片也要能滑) */
private void switchSymCategory(int dir) {
ensureSymRuntime();
if (isSubContainer(symCategory)) {
// 容器分类(Emoji/语言)里横滑切的是子项(用户定:两个子目里同样要能
// 左右滑切换),滑到头就停,和顶级分类的规矩一致
int n = curSub(symCategory) + dir;
if (n < 0 || n >= subNames.get(symCategory).length) return;
subSel.put(symCategory, n);
if (symGroupsOpen) fillSymTabRow(); // 子项条正开着时高亮跟上
fillSymGrid();
return;
}
int n = symCategory + dir;
if (n < 0 || n >= symCatsRun.length) return;
symCategory = n;
updateSymTabColors();
fillSymGrid();
if (symTabRow != null && symTabScroll != null) {
View found = null;
for (int i = 0; i < symTabRow.getChildCount(); i++) {
Object tag = symTabRow.getChildAt(i).getTag();
if (tag instanceof Integer && ((Integer) tag).intValue() == symCategory) {
found = symTabRow.getChildAt(i);
break;
}
}
final View chip = found;
if (chip != null) symTabScroll.post(new Runnable() {
public void run() { symTabScroll.smoothScrollTo(Math.max(0, chip.getLeft() - dp(16)), 0); }
});
}
}

/** 符号网格容器:竖滚照常;手势明显横向(>50dp 且横纵比>1.5)时拦截,抬手按方向切分类,子键收到取消不会误上屏 */
private class SymGridScrollView extends ScrollView {
private float downX, downY;
SymGridScrollView(android.content.Context c) { super(c); }
@Override public boolean onInterceptTouchEvent(android.view.MotionEvent e) {
switch (e.getAction()) {
case android.view.MotionEvent.ACTION_DOWN:
downX = e.getX(); downY = e.getY();
break;
case android.view.MotionEvent.ACTION_MOVE:
float dx = e.getX() - downX, dy = e.getY() - downY;
if (isSymHSwipe(dx, dy)) return true;
break;
}
return super.onInterceptTouchEvent(e);
}
@Override public boolean onTouchEvent(android.view.MotionEvent e) {
if (e.getAction() == android.view.MotionEvent.ACTION_UP) {
float dx = e.getX() - downX, dy = e.getY() - downY;
// 抬手时按全程位移再验一次角度:中途拦下后手指拐弯变斜的,同样不切换
if (isSymHSwipe(dx, dy)) { switchSymCategory(dx < 0 ? 1 : -1); return true; }
}
return super.onTouchEvent(e);
}
/** 横滑切分类的判定(用户定:只能左右滑才切换):横移 >50dp 还不够,必须几乎
 * 贴平——偏角约 12° 以内(纵移 ≤ 横移×0.22),且全程纵移不超过 12dp;
 * 带一点上下分量的斜滑一律只滚屏、不切换。旧判定横纵比 1.5(约 34°)太松,
 * 抬手处更是只看横移不看角度,斜滑误触就是这么来的 */
private boolean isSymHSwipe(float dx, float dy) {
float adx = Math.abs(dx), ady = Math.abs(dy);
return adx > dp(50) && ady <= adx * 0.22f && ady <= dp(12);
}
}

private void updateSymTabColors() {
if (symTabRow == null) return;
for (int i = 0; i < symTabRow.getChildCount(); i++) {
TextView chip = (TextView) symTabRow.getChildAt(i);
Object tag = chip.getTag();
if (!(tag instanceof Integer)) continue;
if (((Integer) tag).intValue() < 0) continue; // 返回芯片(‹ Emoji/‹ 语言)固定回车键配色,不参与高亮
boolean sel = ((Integer) tag).intValue() == (symGroupsOpen ? curSub(symCategory) : symCategory);
chip.setTextColor(sel ? Color.WHITE : C_TEXT);
chip.setBackground(keyBg(sel ? C_ACCENT : C_PANEL));
}
}

/** 只重填符号网格(切分类时调用),网格滚回顶部 */
private void fillSymGrid() {
if (symGrid == null) return;
symGrid.removeAllViews();
ensureSymRuntime();
if (symCategory == 0) symDataRun[0] = commonSymData(); // 常用每次打开都按最新记录+过期清理重算
// 容器分类(Emoji/语言):网格数据取当前子项;切到非容器分类时子项条自动收起
boolean inCont = isSubContainer(symCategory);
if (!inCont) closeSymGroups();
String[] syms;
int perRow;
boolean emojiFont;
if (inCont) {
int sel = curSub(symCategory);
syms = subDatas.get(symCategory)[sel];
perRow = subCols.get(symCategory)[sel];
emojiFont = subEmoji.get(symCategory)[sel];
} else {
syms = symDataRun[symCategory];
perRow = symColsRun[symCategory];
emojiFont = symEmojiRun[symCategory];
}
float fontSize = emojiFont ? 19 : (perRow <= 4 ? 14.5f : 16.5f);
for (int start = 0; start < syms.length; start += perRow) {
LinearLayout row = new LinearLayout(this);
row.setOrientation(LinearLayout.HORIZONTAL);
LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(42));
rlp.topMargin = dp(4);
row.setLayoutParams(rlp);
symGrid.addView(row);
for (int i = start; i < Math.min(start + perRow, syms.length); i++) {
final String s = syms[i];
Button b = makeKey(s, C_KEY, fontSize);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
if (symCategory != 0) recordSymUse(s); // 在别的分类点过的符号进常用(7 天有效)
commitSymbol(s);
}
});
addKey(row, b, 1f);
}
// 末行不满时补空位,保持键宽一致
for (int i = syms.length; i < start + perRow; i++) addBlank(row, 1f);
}
if (symGridScroll != null) symGridScroll.scrollTo(0, 0);
}

/** 分类条内容(用户定版):平时是分类芯片;停在容器分类上再点一次该芯片,
 * 整条就地换成子项芯片——按键向右拉长、子项在按键行里显示,不在下面另
 * 弄一条。点子目只切网格、条子停留不收;只有点左边的 ‹ 才回分类条 */
private void fillSymTabRow() {
if (symTabRow == null) return;
symTabRow.removeAllViews();
// 返回按钮钉在分类条左侧(不进横滑行):展开子项时亮出来,收起时藏掉
if (symBackChip != null) {
if (symGroupsOpen && isSubContainer(symCategory)) {
symBackChip.setText("‹ " + symCatsRun[symCategory]);
symBackChip.setVisibility(View.VISIBLE);
} else {
symBackChip.setVisibility(View.GONE);
}
}
if (symGroupsOpen && isSubContainer(symCategory)) {
String[] names = subNames.get(symCategory);
for (int i = 0; i < names.length; i++) {
final int gi = i;
TextView chip = makeSymTabChip(names[i], gi);
chip.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
subSel.put(symCategory, gi);
// 点子目只切网格,子项条停留不收(用户定):接着点就能换下一个子目,
// 只有点钉在左边的 ‹ Emoji/‹ 语言才回分类条
updateSymTabColors();
fillSymGrid();
}
});
symTabRow.addView(chip);
}
} else {
for (int i = 0; i < symCatsRun.length; i++) {
final int idx = i;
// 容器分类(Emoji/语言)的芯片自带右箭头(箭头就长在芯片上,不要单独带框的小键)
TextView chip = makeSymTabChip(
isSubContainer(idx) ? symCatsRun[i] + " ›" : symCatsRun[i], idx);
chip.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
if (symCategory != idx) {
symCategory = idx;
updateSymTabColors();
fillSymGrid();
} else if (isSubContainer(idx)) {
openSymGroups();
}
}
});
symTabRow.addView(chip);
}
}
updateSymTabColors();
}

private TextView makeSymTabChip(String text, int tag) {
TextView chip = new TextView(this);
chip.setText(text);
chip.setTag(Integer.valueOf(tag)); // 高亮/滚动定位按 tag 找,不按子视图序号
chip.setTextSize(15);
chip.setSingleLine(true);
chip.setGravity(Gravity.CENTER);
chip.setPadding(dp(13), dp(5), dp(13), dp(5));
LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.WRAP_CONTENT, kh(32));
clp.leftMargin = dp(3);
clp.rightMargin = dp(3);
chip.setLayoutParams(clp);
return chip;
}

private void openSymGroups() {
if (!isSubContainer(symCategory) || symGroupsOpen) return;
symGroupsOpen = true;
fillSymTabRow();
if (symTabScroll != null) symTabScroll.post(new Runnable() {
public void run() { if (symTabScroll != null) symTabScroll.scrollTo(0, 0); }
});
}

private void closeSymGroups() {
if (!symGroupsOpen) return;
symGroupsOpen = false;
fillSymTabRow();
// 收起后把容器分类的芯片滚回视野里
if (symTabRow != null && symTabScroll != null) {
for (int i = 0; i < symTabRow.getChildCount(); i++) {
Object tag = symTabRow.getChildAt(i).getTag();
if (tag instanceof Integer && ((Integer) tag).intValue() == symCategory) {
final View chip = symTabRow.getChildAt(i);
symTabScroll.post(new Runnable() {
public void run() { symTabScroll.smoothScrollTo(Math.max(0, chip.getLeft() - dp(16)), 0); }
});
break;
}
}
}
}

// ---------------- 设置页(长按中/英进入,总高 231 与九宫格一致) ----------------

private SharedPreferences prefs() {
return getSharedPreferences("ime_prefs", MODE_PRIVATE);
}

/** 设置页底部控制行:返回(子页回主页,主页回原布局) + 空格 + 删除 + 回车 */
private void buildSettingsControlRow() {
LinearLayout row = makeRow(41, 2);
Button back = makeKey("返回", C_ACCENT, 17);
back.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
if (settingsPage != 0) {
settingsPage = 0;
rebuildKeyboard();
} else {
switchMode(modeBeforeSettings);
}
}
});
addKey(row, back, 1.4f);
addKey(row, makeSpaceKey(), 3f);
addKey(row, makeBackspaceKey(), 1.4f);
addKey(row, makeEnterKey(), 1.4f);
}

private void buildSettings() {
if (settingsPage == 1) { buildFuzzySettings(); return; }
if (settingsPage == 2) { buildEnglishSettings(); return; }
if (settingsPage == 3) { buildMorseSchemeSettings(); return; }
if (settingsPage == 4) { buildThemeSettings(); return; }
if (settingsPage == 5) { buildHapticSettings(); return; }
if (settingsPage == 6) { buildToolbarSettings(); return; }
// 主页(用户定):一排两列,别再一排一个长按钮;6 项三行。
// 高度纪律(用户定:设置页与所有二级菜单要和九键整个一样高):设置页候选栏是撤掉的,
// 所以内容区要把候选栏的 63 也吃进来——总高 = 九键的 231 + 63 = 294:
// kh 合计 277 + 间距 17。本页三行 79/79/78 + 控制行(41,间距 2)
String[] labels = {"模糊字音", "英文", "电码输入方案", "主题颜色", "按键反馈", "工具栏"};
int[] homeRowHs = {79, 79, 78};
for (int start = 0; start < labels.length; start += 2) {
LinearLayout row = makeRow(homeRowHs[start / 2]);
for (int i = start; i < Math.min(start + 2, labels.length); i++) {
final int page = i + 1;
Button b = makeKey(labels[i], C_FUNC, 18);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
settingsPage = page;
rebuildKeyboard();
}
});
addKey(row, b, 1f);
}
for (int i = labels.length; i < start + 2; i++) addBlank(row, 1f);
}
buildSettingsControlRow();
}

/** 工具栏页(大厂同款自定义):每项一行——长按行首拖动排序 + 显示开关;
 * 改完当场重排工具条,回打字页就是新样子 */
private void buildToolbarSettings() {
// 高度对齐九键整高 294(kh 277 + 间距 17):条目放进 kh(236) 的滚动区(上下间距 5/10),
// 行数再多也只是区内滚动,页面总高恒定;控制行固定底部
ScrollView contentSv = new ScrollView(this);
contentSv.setVerticalScrollBarEnabled(false);
LinearLayout col = new LinearLayout(this);
col.setOrientation(LinearLayout.VERTICAL);
contentSv.addView(col, new FrameLayout.LayoutParams(
FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
LinearLayout.LayoutParams tsvLp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(236));
tsvLp.topMargin = dp(5);
tsvLp.bottomMargin = dp(10);
keyboardBox.addView(contentSv, tsvLp);
rowTarget = col;
for (int i = 0; i < toolbarOrder.size(); i++) {
final String key = toolbarOrder.get(i);
final int idx = i;
String name = key;
for (int j = 0; j < TOOL_KEYS.length; j++) {
if (TOOL_KEYS[j].equals(key)) name = TOOL_NAMES[j];
}
final LinearLayout row = makeRow(37);
TextView label = new TextView(this);
label.setText("≡ " + name);
label.setTextColor(C_TEXT);
label.setTextSize(15);
label.setGravity(Gravity.CENTER_VERTICAL);
// 长按拖拽排序:按住行首 0.3 秒"拿起"整行,上下拖,松手按落点换位(大厂同款)
label.setOnTouchListener(new View.OnTouchListener() {
private float startRawY;
private long downAt;
private boolean dragging = false;
public boolean onTouch(View v, android.view.MotionEvent e) {
// 整段包死:拖拽里任何一步抛异常都就地收尾,绝不许把输入法进程带崩(键盘直接消失)
try {
return onTouchInner(e);
} catch (Throwable t) {
dragging = false;
try {
row.setTranslationY(0);
row.setElevation(0);
} catch (Throwable ignored) {}
return true;
}
}
private boolean onTouchInner(android.view.MotionEvent e) {
switch (e.getAction()) {
case android.view.MotionEvent.ACTION_DOWN:
startRawY = e.getRawY();
downAt = android.os.SystemClock.uptimeMillis();
dragging = false;
return true;
case android.view.MotionEvent.ACTION_MOVE:
float dy = e.getRawY() - startRawY;
if (!dragging && android.os.SystemClock.uptimeMillis() - downAt > 300
&& Math.abs(dy) > dp(6)) {
dragging = true;
// 本页现在在滚动区里:拖行时禁止外层滚动抢手势,不然行拖一半会被滚走
android.view.ViewParent vp = row.getParent();
if (vp != null && vp.getParent() != null) {
vp.getParent().requestDisallowInterceptTouchEvent(true);
}
// 不能 bringToFront:LinearLayout 按子视图顺序布局,bringToFront 会把整行
// 物理挪到最后一行(用户实测:拖剪切板,行自己跑到最底下和控制行重叠)。
// 压盖靠 elevation 就够(高 elevation 的同级视图后绘制)
row.setElevation(dp(8));
row.setBackground(keyBg(C_ACCENT));
haptic();
}
if (dragging) row.setTranslationY(dy);
return true;
case android.view.MotionEvent.ACTION_UP:
case android.view.MotionEvent.ACTION_CANCEL:
if (dragging) {
dragging = false;
int rowH = row.getHeight() > 0 ? row.getHeight() : dp(37);
int shift = Math.round(row.getTranslationY() / rowH);
int target = idx + shift;
if (target < 0) target = 0;
if (target > toolbarOrder.size() - 1) target = toolbarOrder.size() - 1;
row.setTranslationY(0);
row.setElevation(0);
final int dropTarget = target;
// 关键防崩:不能在触摸事件分发途中重建页面——正被手指按着的那一行会在
// rebuildKeyboard 里被移出视图树,手势还没派发完,系统(尤其定制 ROM)
// 会在后续派发里踩空崩溃。等手势彻底结束(下一帧)再提交顺序+重建
handler.post(new Runnable() {
public void run() {
try {
if (idx < 0 || idx >= toolbarOrder.size()) return;
if (!key.equals(toolbarOrder.get(idx))) return;
if (dropTarget != idx) {
toolbarOrder.remove(idx);
toolbarOrder.add(dropTarget, key);
saveToolbarCfg();
buildToolbar();
}
rebuildKeyboard();
} catch (Throwable t) { /* 提交排序失败也不能崩键盘 */ }
}
});
}
return true;
}
return false;
}
});
row.addView(label, new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, 1));
Button tg = toggleChip("显示", !toolbarOff.contains(key));
tg.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
if (toolbarOff.contains(key)) {
if (toolbarEnabledCount() >= 5) {
// 上限 5 个:想开新的,先关掉一个旧的
android.widget.Toast.makeText(PinyinImeService.this,
"快捷功能最多显示 5 个，先关掉一个再开", android.widget.Toast.LENGTH_SHORT).show();
return;
}
toolbarOff.remove(key);
} else {
toolbarOff.add(key);
}
saveToolbarCfg();
buildToolbar();
rebuildKeyboard();
}
});
addKey(row, tg, 1.1f);
}
// 收起键是特殊键(用户定):单独一行放列表下方,不参与排序、不占 4 个上限
LinearLayout hrow = makeRow(37);
TextView hlabel = new TextView(this);
hlabel.setText("收起键（特殊）");
hlabel.setTextColor(C_TEXT);
hlabel.setTextSize(15);
hlabel.setGravity(Gravity.CENTER_VERTICAL);
hrow.addView(hlabel, new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, 1));
Button htg = toggleChip("显示", hideKeyOn);
htg.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
prefs().edit().putBoolean("hide_key_on", !hideKeyOn).apply();
readPrefs();
buildToolbar();
rebuildKeyboard();
}
});
addKey(hrow, htg, 1.1f);
rowTarget = null; // 控制行回到键盘盒本体,不进滚动区
buildSettingsControlRow();
}

/** 按键反馈页:震动开关 + 时长滑杆(5~80ms 自由调,拖动当场震一下预览) */
private void buildHapticSettings() {
final SharedPreferences sp = prefs();
LinearLayout trow = makeRow(83); // 行高含候选栏让出的高度,全页对齐九键整高 294
Button tb = toggleChip("震动反馈", hapticOn);
tb.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
sp.edit().putBoolean("haptic_on", !hapticOn).apply();
readPrefs();
rebuildKeyboard();
}
});
addKey(trow, tb, 1f);
Button rb = makeKey("恢复默认", C_FUNC, 16);
rb.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
// 默认:震动开、时长 25 毫秒(出厂值)
sp.edit().putBoolean("haptic_on", true).putInt("haptic_ms", 25).apply();
readPrefs();
rebuildKeyboard();
haptic(); // 按默认值震一下,确认已恢复
}
});
addKey(trow, rb, 1f);
// 时长滑杆:关着时置灰不可拖
LinearLayout srow = makeRow(95);
TextView sLabel = new TextView(this);
sLabel.setText("震动时长");
sLabel.setTextColor(C_PINKTEXT);
sLabel.setTextSize(13);
sLabel.setGravity(Gravity.CENTER);
srow.addView(sLabel, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
final TextView sVal = new TextView(this);
sVal.setText(hapticMs + "毫秒");
sVal.setTextColor(C_TEXT);
sVal.setTextSize(13);
sVal.setGravity(Gravity.CENTER);
SeekBar seek = new SeekBar(this);
seek.setMax(75);
seek.setProgress(hapticMs - 5);
seek.setEnabled(hapticOn);
seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
int ms = progress + 5;
sVal.setText(ms + "毫秒");
if (fromUser) {
sp.edit().putInt("haptic_ms", ms).apply();
hapticMs = ms;
hapticMsRun(ms); // 当场按新时长震一下,这就是预览
}
}
public void onStartTrackingTouch(SeekBar sb) {}
public void onStopTrackingTouch(SeekBar sb) {}
});
srow.addView(seek, new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, 1));
srow.addView(sVal, new LinearLayout.LayoutParams(dp(52),
LinearLayout.LayoutParams.MATCH_PARENT));
TextView hint = new TextView(this);
hint.setText("每次按键震一下的时长；拖滑杆会当场震一下试手感。关掉开关就完全不震。");
hint.setTextColor(C_TEXT);
hint.setTextSize(12);
hint.setGravity(Gravity.CENTER);
hint.setPadding(dp(10), dp(2), dp(10), dp(2));
// 说明行也走 kh 计高:83+95+58+41=277,间距 5+5+5+2=17,全页 = 九键整高 294
LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(58));
hintLp.topMargin = dp(5);
keyboardBox.addView(hint, hintLp);
buildSettingsControlRow();
}

/** 主题页:自动(跟手机时间)/手动暗色/手动浅色,同样一排两列 */
private void buildThemeSettings() {
final SharedPreferences sp = prefs();
String[] labels = {"自动（跟随时间）", "暗色", "浅色"};
// 高度对齐九键整高 294(kh 277 + 间距 17):两行 118(间距 10)/118(间距 5) + 控制行
int[] themeRowHs = {118, 118};
for (int start = 0; start < labels.length; start += 2) {
LinearLayout row = start == 0 ? makeRow(themeRowHs[0], 10) : makeRow(themeRowHs[1]);
for (int i = start; i < Math.min(start + 2, labels.length); i++) {
final int m = i; // 0 自动 1 暗色 2 浅色,与 themeMode 编号一致
boolean cur = themeMode == m;
Button b = makeKey(labels[i] + (cur ? "（当前）" : ""), cur ? C_ACCENT : C_KEY, 17);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
sp.edit().putInt("theme_mode", m).apply();
readPrefs();
recreateInputViewForTheme();
}
});
addKey(row, b, 1f);
}
for (int i = labels.length; i < start + 2; i++) addBlank(row, 1f);
}
buildSettingsControlRow();
}

/** 开关芯片:开=高亮底,关=普通键底;点按即写 prefs 并重绘本页 */
private Button toggleChip(String label, boolean on) {
Button b = makeKey(label + (on ? "：开" : "：关"), on ? C_ACCENT : C_KEY, 16);
return b;
}

private void buildFuzzySettings() {
// 高度对齐九键整高 294(kh 277 + 间距 17):总开关行顶格(间距 0)、3 行组开关 59/59/58
final SharedPreferences sp = prefs();
boolean master = sp.getBoolean("fuzzy", true);
LinearLayout mrow = makeRow(60, 0);
Button mb = toggleChip("模糊总开关", master);
mb.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
sp.edit().putBoolean("fuzzy", !sp.getBoolean("fuzzy", true)).apply();
readPrefs();
rebuildKeyboard();
}
});
addKey(mrow, mb, 1f);
String[][] groups = {
{"zh / z", "fz_zh"}, {"ch / c", "fz_ch"}, {"sh / s", "fz_sh"},
{"n / l", "fz_nl"}, {"in / ing", "fz_in"}, {"en / eng", "fz_en"},
{"an / ang", "fz_an"}, {"f / h", "fz_fh"}, {"v / u", "fz_vu"}};
int[] fuzzyRowHs = {59, 59, 58};
for (int start = 0; start < groups.length; start += 3) {
LinearLayout row = makeRow(fuzzyRowHs[start / 3]);
for (int i = start; i < Math.min(start + 3, groups.length); i++) {
final String key = groups[i][1];
boolean on = sp.getBoolean(key, true);
Button b = toggleChip(groups[i][0], on);
if (!master) b.setTextColor(Color.GRAY); // 总开关关时组开关置灰(开了也不生效)
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
sp.edit().putBoolean(key, !sp.getBoolean(key, true)).apply();
readPrefs();
rebuildKeyboard();
}
});
addKey(row, b, 1f);
}
for (int i = groups.length; i < start + 3; i++) addBlank(row, 1f);
}
buildSettingsControlRow();
}

private void buildMorseSchemeSettings() {
// 内容整体可滚(方案/速查表透明度/识别速度/双拼规则),控制行固定底部
final SharedPreferences sp = prefs();
ScrollView contentSv = new ScrollView(this);
contentSv.setVerticalScrollBarEnabled(false);
LinearLayout col = new LinearLayout(this);
col.setOrientation(LinearLayout.VERTICAL);
contentSv.addView(col, new FrameLayout.LayoutParams(
FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
// 高度对齐九键整高 294(kh 277 + 间距 17):滚动区 kh(236)、上下间距 5/10 + 控制行
LinearLayout.LayoutParams msvLp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(236));
msvLp.topMargin = dp(5);
msvLp.bottomMargin = dp(10);
keyboardBox.addView(contentSv, msvLp);
rowTarget = col;
String[][] items = {{"全拼", "0"}, {"双拼（搜狗方案）", "1"}};
for (int i = 0; i < items.length; i++) {
final int scheme = Integer.parseInt(items[i][1]);
LinearLayout row = makeRow(41);
boolean cur = morseScheme == scheme;
Button b = makeKey(items[i][0] + (cur ? "（当前）" : ""), cur ? C_ACCENT : C_KEY, 16);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
sp.edit().putInt("morse_scheme", scheme).apply();
readPrefs();
// 换方案时把双拼半成品清掉,避免两种方案的组合串混在一起;
// 兼读状态也一并清:这套 Y=ing 兼读规则只在电码双拼内生灭,不许残留到别处
spPending = 0;
spSyllables.clear();
clearSpAlt();
rebuildKeyboard();
}
});
addKey(row, b, 1f);
}
// 自动速查表开关(用户定):开着时一进电码模式就自动把速查表弹出来
LinearLayout autoCheatRow = makeRow(41);
Button acb = toggleChip("进电码自动开速查表", morseAutoCheat);
acb.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
sp.edit().putBoolean("morse_auto_cheat", !morseAutoCheat).apply();
readPrefs();
rebuildKeyboard();
}
});
addKey(autoCheatRow, acb, 1f);
// 速查表透明度:滑杆自由调(10%~100%),拖动时浮窗开着当场生效,不重建页面
LinearLayout alphaRow = makeRow(40);
TextView alphaLabel = new TextView(this);
alphaLabel.setText("速查表透明度");
alphaLabel.setTextColor(C_PINKTEXT);
alphaLabel.setTextSize(13);
alphaLabel.setGravity(Gravity.CENTER);
alphaRow.addView(alphaLabel, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
final TextView alphaVal = new TextView(this);
alphaVal.setText(cheatAlpha + "%");
alphaVal.setTextColor(C_TEXT);
alphaVal.setTextSize(13);
alphaVal.setGravity(Gravity.CENTER);
SeekBar alphaSeek = new SeekBar(this);
alphaSeek.setMax(90);
alphaSeek.setProgress(cheatAlpha - 10);
alphaSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
int av = progress + 10;
alphaVal.setText(av + "%");
if (fromUser) {
sp.edit().putInt("cheat_alpha", av).apply();
cheatAlpha = av;
if (morseCheatPopup != null && morseCheatPopup.isShowing()) {
applyCheatAlpha((ScrollView) morseCheatPopup.getContentView());
}
}
}
public void onStartTrackingTouch(SeekBar sb) {}
public void onStopTrackingTouch(SeekBar sb) {}
});
alphaRow.addView(alphaSeek, new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, 1));
alphaRow.addView(alphaVal, new LinearLayout.LayoutParams(dp(44),
LinearLayout.LayoutParams.MATCH_PARENT));
// 震动强度:电报键震动的幅度滑杆(10%~100%),松手时按所选强度试震一下当场感受
LinearLayout vibRow = makeRow(40);
TextView vibLabel = new TextView(this);
vibLabel.setText("震动强度");
vibLabel.setTextColor(C_PINKTEXT);
vibLabel.setTextSize(13);
vibLabel.setGravity(Gravity.CENTER);
vibRow.addView(vibLabel, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
final TextView vibVal = new TextView(this);
vibVal.setText(morseVibAmp + "%");
vibVal.setTextColor(C_TEXT);
vibVal.setTextSize(13);
vibVal.setGravity(Gravity.CENTER);
SeekBar vibSeek = new SeekBar(this);
vibSeek.setMax(90);
vibSeek.setProgress(morseVibAmp - 10);
vibSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
int av = progress + 10;
vibVal.setText(av + "%");
if (fromUser) {
sp.edit().putInt("morse_vib_amp", av).apply();
morseVibAmp = av;
}
}
public void onStartTrackingTouch(SeekBar sb) {}
public void onStopTrackingTouch(SeekBar sb) {
// 松手按新强度试震 200ms,这就是"反馈":不用回键盘试,拖完就知道多强
hapticAmpSample(200);
}
});
vibRow.addView(vibSeek, new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, 1));
vibRow.addView(vibVal, new LinearLayout.LayoutParams(dp(44),
LinearLayout.LayoutParams.MATCH_PARENT));
// 电码识别速度:停顿多久没再点就把点横解码成字母(默认 900ms,比原来 650 放慢)
LinearLayout delayRow = makeRow(40);
TextView delayLabel = new TextView(this);
delayLabel.setText("识别速度");
delayLabel.setTextColor(C_PINKTEXT);
delayLabel.setTextSize(13);
delayLabel.setGravity(Gravity.CENTER);
delayRow.addView(delayLabel, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
int[] delayOpts = {500, 900, 1300, 1700};
String[] delayNames = {"快", "默认", "慢", "很慢"};
for (int i = 0; i < delayOpts.length; i++) {
final int dv = delayOpts[i];
Button db = makeKey(delayNames[i], morseDelay == dv ? C_ACCENT : C_KEY, 14);
db.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
sp.edit().putInt("morse_delay", dv).apply();
readPrefs();
rebuildKeyboard();
}
});
addKey(delayRow, db, 1f);
}
// 电码联想等待:敲/删之后等多久输入算稳住、才开始联想(默认 4 秒)
LinearLayout assocRow = makeRow(40);
TextView assocLabel = new TextView(this);
assocLabel.setText("联想等待");
assocLabel.setTextColor(C_PINKTEXT);
assocLabel.setTextSize(13);
assocLabel.setGravity(Gravity.CENTER);
assocRow.addView(assocLabel, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
int[] assocOpts = {2000, 3000, 4000, 6000};
String[] assocNames = {"2秒", "3秒", "4秒", "6秒"};
for (int i = 0; i < assocOpts.length; i++) {
final int av = assocOpts[i];
Button ab = makeKey(assocNames[i], morseAssocDelay == av ? C_ACCENT : C_KEY, 14);
ab.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
sp.edit().putInt("morse_assoc_delay", av).apply();
readPrefs();
rebuildKeyboard();
}
});
addKey(assocRow, ab, 1f);
}
// 双拼规则说明:选方案的地方就把规则讲明
TextView rules = new TextView(this);
rules.setText("双拼规则（搜狗方案）\n"
+ "每字只敲两键：声母键＋韵母键。\n"
+ "声母：zh 在 V、ch 在 I、sh 在 U，其余就是字母本身。\n"
+ "韵母：iu=Q，ia/ua=W，e=E，er/uan=R，üe=T，uai/ü=Y，u=U，i=I，uo=O，"
+ "un=P，a=A，ong/iong=S，iang/uang=D，en=F，eng=G，ang=H，an=J，ao=K，"
+ "ai=L，ei=Z，ie=X，iao=C，ui=V，ou=B，in=N，ian=M。\n"
+ "零声母（安、爱、哦这类）用 O 领头：安=OJ、爱=OL、哦=OO、儿=OR。\n"
+ "ing 本来在分号键上，摩斯打不出：b/p/m/d/t/n/l＋Y 借道（如兵=BY）；"
+ "j/q/x/y＋Y 先读 ju/qu/xu/yu，ing 的词跟在候选后面（如京=JY，往后翻）。\n"
+ "例：周=VB、展=VJ、江=JD、泽=ZE、民=MN。");
rules.setTextColor(C_TEXT);
rules.setTextSize(12.5f);
rules.setLineSpacing(dp(2), 1.0f);
rules.setPadding(dp(8), dp(6), dp(8), dp(6));
col.addView(rules);
rowTarget = null;
buildSettingsControlRow();
// 透明度预览(用户定):进这页就把速查表浮窗弹出来,拖滑杆当场看效果;离开本页自动收
keyboardBox.post(new Runnable() {
public void run() {
if (mode == MODE_SETTINGS && settingsPage == 3
&& (morseCheatPopup == null || !morseCheatPopup.isShowing())) {
cheatPreview = true;
showMorseCheatPopup();
}
}
});
}

private void buildEnglishSettings() {
// 两行开关(各 89 高,与主页按钮同规格) + 控制行 43 = 231
final SharedPreferences sp = prefs();
String[][] items = {
{"英文首字母大写", "en_caps"}, {"自动空格", "en_autospace"}};
boolean[] defs = {true, false};
// 高度对齐九键整高 294(kh 277 + 间距 17):两行 118(间距 10)/118(间距 5) + 控制行
int[] enRowHs = {118, 118};
for (int i = 0; i < items.length; i++) {
final String key = items[i][1];
final boolean def = defs[i];
LinearLayout row = i == 0 ? makeRow(enRowHs[0], 10) : makeRow(enRowHs[1]);
Button b = toggleChip(items[i][0], sp.getBoolean(key, def));
b.setTextSize(19);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
sp.edit().putBoolean(key, !sp.getBoolean(key, def)).apply();
readPrefs();
rebuildKeyboard();
}
});
addKey(row, b, 1f);
}
buildSettingsControlRow();
}


// ---------------- 工具条三页(剪切板/键盘调节/编辑,总高对齐 231) ----------------

private void buildPanelControlRow() {
LinearLayout row = makeRow(41, 2);
Button back = makeKey("返回", C_ACCENT, 17);
back.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { switchMode(modeBeforePanel); }
});
addKey(row, back, 1.4f);
addKey(row, makeSpaceKey(), 3f);
addKey(row, makeBackspaceKey(), 1.4f);
addKey(row, makeEnterKey(), 1.4f);
}

private void buildClipboard() {
// 刚点过清空历史的那次重建不许把系统剪贴板又收回来(用户报障:清完立刻复活,
// 看着像没办法清除);正常打开页面时照旧先收
if (clipJustCleared) clipJustCleared = false;
else recordClipFromSystem();
List<String> h = clipHistory();
LinearLayout head = makeRow(41);
Button clear = makeKey("清空历史", C_FUNC, 15);
clear.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
clipHistory().clear();
prefs().edit().remove("clip_history").apply();
clipJustCleared = true;
rebuildKeyboard();
}
});
addKey(head, clear, 1f);
ScrollView sv = new ScrollView(this);
sv.setVerticalScrollBarEnabled(false);
LinearLayout list = new LinearLayout(this);
list.setOrientation(LinearLayout.VERTICAL);
if (h.isEmpty()) {
TextView tv = new TextView(this);
tv.setText("暂无记录:复制过的文字会自动记到这里,点一条即可粘贴");
tv.setTextColor(C_TEXT);
tv.setTextSize(14);
tv.setPadding(dp(10), dp(12), dp(10), dp(12));
list.addView(tv);
}
for (final String item : h) {
TextView tv = new TextView(this);
tv.setText(item);
tv.setTextColor(C_TEXT);
tv.setTextSize(16);
tv.setSingleLine(true);
tv.setEllipsize(TextUtils.TruncateAt.END);
tv.setGravity(Gravity.CENTER_VERTICAL);
tv.setPadding(dp(10), 0, dp(10), 0);
tv.setBackground(keyBg(C_KEY));
LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
ilp.topMargin = dp(4);
ilp.leftMargin = dp(2);
ilp.rightMargin = dp(2);
tv.setLayoutParams(ilp);
tv.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
InputConnection ic = ic();
if (ic != null) {
if (english && enPredict) flushEnBuffer(false);
commitOut(item);
}
switchMode(modeBeforePanel);
}
});
list.addView(tv);
}
sv.addView(list, new FrameLayout.LayoutParams(
FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
keyboardBox.addView(sv, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(142)));
buildPanelControlRow();
}

private void applyScale(float v) {
v = Math.max(0.8f, Math.min(1.2f, Math.round(v * 20) / 20f));
kbScale = v;
prefs().edit().putFloat("kb_scale", v).apply();
rebuildKeyboard();
}

private void buildResize() {
LinearLayout row = makeRow(89);
Button down = makeKey("变矮", C_FUNC, 19);
down.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { applyScale(kbScale - 0.05f); }
});
addKey(row, down, 1f);
Button pct = makeKey(Math.round(kbScale * 100) + "%", C_KEY, 19);
pct.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { applyScale(1.0f); }
});
addKey(row, pct, 1f);
Button up = makeKey("变高", C_FUNC, 19);
up.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { applyScale(kbScale + 0.05f); }
});
addKey(row, up, 1f);
LinearLayout row2 = makeRow(89);
Button reset = makeKey("恢复默认高度", C_FUNC, 19);
reset.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { applyScale(1.0f); }
});
addKey(row2, reset, 1f);
buildPanelControlRow();
}

private Button editActionButton(String label, final int actionId) {
Button b = makeKey(label, C_FUNC, 18);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
InputConnection ic = ic();
if (ic != null) ic.performContextMenuAction(actionId);
}
});
return b;
}

private Button editArrowButton(String label, final int keyCode) {
Button b = makeKey(label, C_KEY, 20);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { sendDownUpKeyEvents(keyCode); }
});
return b;
}

private boolean editSelectMode = false; // 编辑页"选择"开关:开着时方向/开头/末尾键带 Shift 走,移动即选中

/** 编辑页导航键:选择模式下带 Shift 发键(移动即扩选);
 * 普通模式不发方向键事件、直接 setSelection 挪光标——光标顶到头(比如空输入框按 →)
 * 时方向键不被输入框消费,会漏给应用去切换焦点,焦点一离输入框键盘就被收起(用户报) */
private void sendNavKey(int keyCode) {
InputConnection ic = ic();
if (ic == null) return;
if (editSelectMode) {
ic.sendKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, keyCode, 0,
KeyEvent.META_SHIFT_ON));
ic.sendKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_UP, keyCode, 0,
KeyEvent.META_SHIFT_ON));
return;
}
CharSequence before = ic.getTextBeforeCursor(100000, 0);
CharSequence after = ic.getTextAfterCursor(100000, 0);
CharSequence sel = ic.getSelectedText(0);
if (before == null || after == null) {
sendDownUpKeyEvents(keyCode); // 取不到上下文时退回老办法
return;
}
int selStart = before.length();
int selEnd = selStart + (sel == null ? 0 : sel.length());
String full = before.toString() + (sel == null ? "" : sel.toString())
+ after.toString();
int len = full.length();
int target;
switch (keyCode) {
case KeyEvent.KEYCODE_DPAD_LEFT:
target = selEnd > selStart ? selStart : Math.max(0, selStart - 1);
break;
case KeyEvent.KEYCODE_DPAD_RIGHT:
target = selEnd > selStart ? selEnd : Math.min(len, selEnd + 1);
break;
case KeyEvent.KEYCODE_MOVE_HOME: {
int ls = selStart == 0 ? 0 : full.lastIndexOf('\n', selStart - 1) + 1;
target = ls;
break;
}
case KeyEvent.KEYCODE_MOVE_END: {
int le = full.indexOf('\n', selEnd);
target = le < 0 ? len : le;
break;
}
case KeyEvent.KEYCODE_DPAD_UP: {
int ls = selStart == 0 ? 0 : full.lastIndexOf('\n', selStart - 1) + 1;
if (ls == 0) {
target = 0;
} else {
int col = selStart - ls;
int prevEnd = ls - 1; // 上一行行尾(不含换行符)
int prevStart = prevEnd == 0 ? 0 : full.lastIndexOf('\n', prevEnd - 1) + 1;
target = Math.min(prevStart + col, prevEnd);
}
break;
}
case KeyEvent.KEYCODE_DPAD_DOWN: {
int ls = selStart == 0 ? 0 : full.lastIndexOf('\n', selStart - 1) + 1;
int col = selStart - ls;
int le = full.indexOf('\n', selStart);
if (le < 0) {
target = len;
} else {
int nextStart = le + 1;
int nextEnd = full.indexOf('\n', nextStart);
if (nextEnd < 0) nextEnd = len;
target = Math.min(nextStart + col, nextEnd);
}
break;
}
default:
sendDownUpKeyEvents(keyCode);
return;
}
ic.setSelection(target, target);
}

private Button editNavButton(String label, final int keyCode) {
Button b = makeKey(label, C_KEY, 17);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { sendNavKey(keyCode); }
});
return b;
}

/** 编辑页布局(用户给的参考图定版):3 行 × 5 列网格,不再另加控制行——
 * 返回就在网格右下角,收起在右上角
 * Tab  复制  ↑   粘贴  收起
 * 开头 ←   选择  →   Del
 * 末尾 全选  ↓   剪切  返回 */
private void buildEdit() {
LinearLayout r1 = makeRow(72);
Button tab = makeKey("Tab", C_FUNC, 15);
tab.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { sendDownUpKeyEvents(KeyEvent.KEYCODE_TAB); }
});
addKey(r1, tab, 1f);
addKey(r1, editActionButton("复制", android.R.id.copy), 1f);
addKey(r1, editNavButton("↑", KeyEvent.KEYCODE_DPAD_UP), 1f);
addKey(r1, editActionButton("粘贴", android.R.id.paste), 1f);
Button hide = makeKey("收起", C_FUNC, 15);
hide.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { requestHideSelf(0); }
});
addKey(r1, hide, 1f);
LinearLayout r2 = makeRow(72);
addKey(r2, editNavButton("开头", KeyEvent.KEYCODE_MOVE_HOME), 1f);
addKey(r2, editNavButton("←", KeyEvent.KEYCODE_DPAD_LEFT), 1f);
Button sel = makeKey("选择", editSelectMode ? C_ACCENT : C_FUNC, 17);
sel.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
editSelectMode = !editSelectMode;
rebuildKeyboard();
}
});
addKey(r2, sel, 1f);
addKey(r2, editNavButton("→", KeyEvent.KEYCODE_DPAD_RIGHT), 1f);
Button del = makeKey("Del", C_FUNC, 15);
del.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { sendDownUpKeyEvents(KeyEvent.KEYCODE_FORWARD_DEL); }
});
addKey(r2, del, 1f);
LinearLayout r3 = makeRow(72);
addKey(r3, editNavButton("末尾", KeyEvent.KEYCODE_MOVE_END), 1f);
addKey(r3, editActionButton("全选", android.R.id.selectAll), 1f);
addKey(r3, editNavButton("↓", KeyEvent.KEYCODE_DPAD_DOWN), 1f);
addKey(r3, editActionButton("剪切", android.R.id.cut), 1f);
Button back = makeKey("返回", C_ACCENT, 17);
back.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { switchMode(modeBeforePanel); }
});
addKey(r3, back, 1f);
}


// ---------------- 中文电码模式(工具条"电码"切换,仿谷歌摩斯电码键盘) ----------------
// 只有点、横两个大键:点横组合解码成英文字母,字母逐个拼成拼音,走正常候选/联想

/** 一体成型的 L 形横键:按 L 轮廓自绘(右上缺口让给分词键)。
 * 外角 7dp 圆角,凹角(缺口左下角)同样 7dp 圆弧过渡,描边/底色与普通键一致;
 * ━ 标在 L 的面积重心上,整块都是横键的触摸区(连发逻辑由 bindMorseRepeat 绑) */
private class LDashView extends View {
LDashView() { super(PinyinImeService.this); }

@Override
protected void onDraw(android.graphics.Canvas canvas) {
super.onDraw(canvas);
float W = getWidth(), H = getHeight();
if (W <= 0 || H <= 0) return;
float notchW = dp(66) + dp(4); // 分词键宽 + 与横键之间的缝
float notchH = kh(41) + dp(2);
float r = dp(7); // 外角半径
float iw = dp(7); // 凹角半径
float x0 = W - notchW, y0 = notchH;
android.graphics.Path path = new android.graphics.Path();
path.moveTo(r, 0);
path.lineTo(x0 - r, 0);
path.quadTo(x0, 0, x0, r); // 缺口左上角(凸角)
path.lineTo(x0, y0 - iw);
path.arcTo(new android.graphics.RectF(x0, y0 - 2 * iw, x0 + 2 * iw, y0),
180, -90); // 凹角:圆弧在缺口一侧过渡,不留尖角
path.lineTo(W - r, y0);
path.quadTo(W, y0, W, y0 + r); // 右侧中段凸角
path.lineTo(W, H - r);
path.quadTo(W, H, W - r, H);
path.lineTo(r, H);
path.quadTo(0, H, 0, H - r);
path.lineTo(0, r);
path.quadTo(0, 0, r, 0);
path.close();
android.graphics.Paint fill = new android.graphics.Paint(
android.graphics.Paint.ANTI_ALIAS_FLAG);
fill.setStyle(android.graphics.Paint.Style.FILL);
fill.setColor(C_KEY);
canvas.drawPath(path, fill);
android.graphics.Paint stroke = new android.graphics.Paint(
android.graphics.Paint.ANTI_ALIAS_FLAG);
stroke.setStyle(android.graphics.Paint.Style.STROKE);
stroke.setStrokeWidth(dp(1));
stroke.setColor(effectiveLight()
? Color.parseColor("#b7b7cf") : Color.parseColor("#46467c"));
canvas.drawPath(path, stroke);
// ━ 画在 L 的面积重心上(上条 + 下块两块矩形的加权重心)
double a1 = W * (H - y0), cx1 = W / 2.0, cy1 = (y0 + H) / 2.0;
double a2 = x0 * y0, cx2 = x0 / 2.0, cy2 = y0 / 2.0;
float cx = (float) ((a1 * cx1 + a2 * cx2) / (a1 + a2));
float cy = (float) ((a1 * cy1 + a2 * cy2) / (a1 + a2));
android.graphics.Paint tp = new android.graphics.Paint(
android.graphics.Paint.ANTI_ALIAS_FLAG);
tp.setColor(C_TEXT);
tp.setTextSize(dp(38));
tp.setTextAlign(android.graphics.Paint.Align.CENTER);
android.graphics.Paint.FontMetrics fm = tp.getFontMetrics();
canvas.drawText("━", cx, cy - (fm.ascent + fm.descent) / 2, tp);
}
}

private void buildMorse() {
// 点/横两键不要中文标注,只留符号(用户定版);也没有完成字母/清除电码行——
// 解码靠停顿自动触发或空格,删错靠退格逐个删点横
LinearLayout row = makeRow(183);
Button dot = makeKey("●", C_KEY, 40);
bindMorseRepeat(dot, '.');
addKey(row, dot, 1f);
// 横键右上加"分词"键(用户定):长宽高与底行回车键一致(宽约 66dp、高 41)。
// 横键是一块一体成型的 L 形键(LDashView 按 L 轮廓自绘:外角圆角、凹角也圆角过渡,
// 一个 ━ 标在 L 的重心上),不是两块拼的;分词键叠在 L 的缺口处
FrameLayout dashCol = new FrameLayout(this);
LinearLayout.LayoutParams dclp = new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, 1f);
dclp.leftMargin = dp(2);
dclp.rightMargin = dp(2);
dashCol.setLayoutParams(dclp);
row.addView(dashCol);
LDashView dash = new LDashView();
dash.setLayoutParams(new FrameLayout.LayoutParams(
FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
bindMorseRepeat(dash, '-');
dashCol.addView(dash);
Button seg = makeKey("分词", C_FUNC, 15);
// 谷歌电码键盘的样式(用户定):键面文字下方印这个键的电码 ··−−,
// 敲出这串点横等于点这个键(解码处有对应分支)。符号行缩到 0.8 号
android.text.SpannableString segLabel = new android.text.SpannableString("分词\n··−−");
segLabel.setSpan(new android.text.style.RelativeSizeSpan(0.8f), 3, 7,
android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
seg.setText(segLabel);
seg.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
// 先把没解码的点横解掉再分词(同空格的处理);双拼模式下 composing 由音节表
// 维护,插分词符会错位,那边只解码不分词
if (morseBuf.length() > 0) decodeMorseLetter();
if (morseScheme != 1) insertApostrophe();
}
});
seg.setLayoutParams(new FrameLayout.LayoutParams(dp(66), kh(41),
Gravity.TOP | Gravity.END));
dashCol.addView(seg);
LinearLayout row3 = makeRow(41, 2);
Button sym = makeKey("符", C_FUNC, 16);
sym.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { switchMode(MODE_SYMBOL); }
});
addKey(row3, sym, 1f);
Button num = makeKey("数字", C_FUNC, 15);
num.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { switchMode(MODE_NUMBER); }
});
addKey(row3, num, 1f);
Button space = makeSpaceKey();
// 同上(用户定):空格键文字下方印它的电码 −−−·,敲出这串等于按空格
android.text.SpannableString spaceLabel = new android.text.SpannableString("空格\n−−−·");
spaceLabel.setSpan(new android.text.style.RelativeSizeSpan(0.8f), 3, 7,
android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
space.setText(spaceLabel);
addKey(row3, space, 3f);
addKey(row3, makeBackspaceKey(), 1.4f);
Button enter = makeEnterKey();
// 同分词键的谷歌样式(用户定):回车键文字下方印它的电码 ·−·−,
// 敲出这串等于按回车(解码处有对应分支)。只改电码页这个回车键
android.text.SpannableString enterLabel = new android.text.SpannableString("回车\n·−·−");
enterLabel.setSpan(new android.text.style.RelativeSizeSpan(0.8f), 3, 7,
android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
enter.setText(enterLabel);
addKey(row3, enter, 1.4f);
}


/** 电码速查表内容:字母/数字/标点的摩斯码一览(浮窗里竖滑查看) */
private ScrollView buildMorseCheatContent() {
ScrollView sv = new ScrollView(this);
sv.setVerticalScrollBarEnabled(false);
LinearLayout col = new LinearLayout(this);
col.setOrientation(LinearLayout.VERTICAL);
String[][] sections = {
{"字母", "A ·−", "B −···", "C −·−·", "D −··", "E ·", "F ··−·", "G −−·",
"H ····", "I ··", "J ·−−−", "K −·−", "L ·−··", "M −−", "N −·", "O −−−",
"P ·−−·", "Q −−·−", "R ·−·", "S ···", "T −", "U ··−", "V ···−", "W ·−−",
"X −··−", "Y −·−−", "Z −−··"},
{"数字", "1 ·−−−−", "2 ··−−−", "3 ···−−", "4 ····−", "5 ·····",
"6 −····", "7 −−···", "8 −−−··", "9 −−−−·", "0 −−−−−"},
{"标点", "。 ·−·−·−", "， −−··−−", "？ ··−−··", "！ −·−·−−", "： −−−···",
"； −·−·−·", "（） −·−−·", "“” ·−··−·", "— −····−",
"…… ······",
"¥ −·−−−", "～ ···−··", "$ ···−−·−", "/ −··−·",
"@ ·−−·−·"},
};
for (String[] sec : sections) {
TextView head = new TextView(this);
head.setText(sec[0]);
head.setTag("cheatHead");
styleCheatText(head, true);
head.setTextSize(14);
head.setPadding(dp(6), dp(8), dp(6), dp(2));
col.addView(head);
for (int start = 1; start < sec.length; start += 4) {
LinearLayout row = new LinearLayout(this);
row.setOrientation(LinearLayout.HORIZONTAL);
LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(38));
rlp.topMargin = dp(3);
row.setLayoutParams(rlp);
col.addView(row);
for (int i = start; i < Math.min(start + 4, sec.length); i++) {
TextView tv = new TextView(this);
tv.setText(sec[i]);
tv.setTag("cheatCell");
styleCheatText(tv, false);
tv.setTextSize(15);
tv.setSingleLine(true);
tv.setGravity(Gravity.CENTER);
tv.setBackground(cheatCellBg());
LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, 1);
tlp.leftMargin = dp(2);
tlp.rightMargin = dp(2);
tv.setLayoutParams(tlp);
row.addView(tv);
}
for (int i = sec.length; i < start + 4; i++) {
View blank = new View(this);
LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, 1);
blp.leftMargin = dp(2);
blp.rightMargin = dp(2);
blank.setLayoutParams(blp);
row.addView(blank);
}
}
}
sv.addView(col, new FrameLayout.LayoutParams(
FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
return sv;
}

/** 速查表浮窗:像谷歌那样浮在键盘上方,不占键盘区,开着也能照常打字;只由速查表键收起 */
private void toggleMorseCheat() {
if (morseCheat) {
dismissMorseCheat();
rebuildKeyboard();
return;
}
morseCheat = true;
rebuildKeyboard();
showMorseCheatPopup();
}

/** 速查表状态对账:切后台/换主题时系统会把浮窗收走但 morseCheat 旗还立着,
 * 按钮显示开着、屏幕上却没有。键盘回来时按旗把浮窗补弹,显示与实际一致 */
private void restoreMorseCheatIfNeeded() {
if (!morseCheat || mode != MODE_MORSE || keyboardBox == null) return;
if (morseCheatPopup != null && morseCheatPopup.isShowing()) return;
keyboardBox.post(new Runnable() {
public void run() {
if (morseCheat && mode == MODE_MORSE
&& (morseCheatPopup == null || !morseCheatPopup.isShowing())) {
showMorseCheatPopup();
}
}
});
}

/** 颜色按速查表透明度(cheatAlpha %)换算 alpha 通道:只给背景用,文字不走这里 */
private int withCheatAlpha(int color) {
int a = Math.max(0, Math.min(255, Math.round(cheatAlpha * 255f / 100f)));
return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
}

/** 速查表格子底:与 keyBg 同形制(圆角 7、描边 1dp),但底色和描边都带透明度 */
private android.graphics.drawable.GradientDrawable cheatCellBg() {
android.graphics.drawable.GradientDrawable d =
new android.graphics.drawable.GradientDrawable();
d.setColor(withCheatAlpha(C_KEY));
d.setCornerRadius(dp(7));
d.setStroke(dp(1), withCheatAlpha(effectiveLight()
? Color.parseColor("#b7b7cf") : Color.parseColor("#46467c")));
return d;
}

/** 滑杆拖动时把新透明度刷到已弹出的浮窗上:只重刷背景,文字不动 */
private void applyCheatAlpha(ScrollView content) {
android.graphics.drawable.Drawable bg = content.getBackground();
if (bg instanceof android.graphics.drawable.GradientDrawable) {
android.graphics.drawable.GradientDrawable g =
(android.graphics.drawable.GradientDrawable) bg;
g.setColor(withCheatAlpha(C_PANEL));
g.setStroke(dp(1), withCheatAlpha(0xFF3d3d7a));
}
applyCheatAlphaToCells(content);
}

private void applyCheatAlphaToCells(View v) {
if (v instanceof android.view.ViewGroup) {
android.view.ViewGroup vg = (android.view.ViewGroup) v;
for (int i = 0; i < vg.getChildCount(); i++) {
applyCheatAlphaToCells(vg.getChildAt(i));
}
return;
}
if (v instanceof TextView) {
Object tag = v.getTag();
if ("cheatCell".equals(tag)) styleCheatText((TextView) v, false);
else if ("cheatHead".equals(tag)) styleCheatText((TextView) v, true);
}
if (v.getBackground()
instanceof android.graphics.drawable.GradientDrawable) {
v.setBackground(cheatCellBg());
}
}

/** 背景变透后文字对比度补偿(用户定,不加阴影):对比度与背景透明度成正比——
 * 背景越透(cheatAlpha 越低),文字颜色越往最强对比推(深色→纯白/浅色→纯黑,
 * 标题粉同步加深加亮),按 (100-alpha)/90 线性插值;过 1/3 后再叠加粗。
 * alpha=100 时 t=0,文字就是常态 */
private void styleCheatText(TextView tv, boolean head) {
float t = cheatAlpha >= 100 ? 0f : (100 - cheatAlpha) / 90f;
if (t < 0) t = 0;
if (t > 1) t = 1;
int base = head ? C_PINKTEXT : C_TEXT;
int strong;
if (effectiveLight()) {
strong = head ? Color.parseColor("#a4133c") : Color.parseColor("#000000");
} else {
strong = head ? Color.parseColor("#ffb3c6") : Color.parseColor("#ffffff");
}
tv.setTextColor(lerpColor(base, strong, t));
tv.setTypeface(t >= 0.34f ? android.graphics.Typeface.DEFAULT_BOLD
: android.graphics.Typeface.DEFAULT);
}

private static int lerpColor(int from, int to, float t) {
int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * t);
int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * t);
int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t);
return Color.rgb(r, g, b);
}

/** 速查表浮窗的弹出本体(电码模式开关和设置页透明度预览共用) */
private void showMorseCheatPopup() {
View root = keyboardBox.getRootView();
int w = root.getWidth() - dp(16);
if (w <= 0) w = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
int h = kh(300); // 速查表加高(原来 178 太扁),向上延伸多露几排
ScrollView cheatContent = buildMorseCheatContent();
// 透明度只作用于背景(面板底/格子底/描边),文字始终不透明(用户定):
// 不再对整个内容 setAlpha(那会连文字一起变淡)
// 圆角靠内容自身背景+clipToOutline 裁剪:只给窗口设圆角背景时内容会画出方角
android.graphics.drawable.GradientDrawable bg =
new android.graphics.drawable.GradientDrawable();
bg.setColor(withCheatAlpha(C_PANEL));
bg.setCornerRadius(dp(10));
bg.setStroke(dp(1), withCheatAlpha(0xFF3d3d7a));
cheatContent.setBackground(bg);
cheatContent.setClipToOutline(true);
cheatContent.setPadding(dp(6), dp(4), dp(6), dp(4));
morseCheatPopup = new android.widget.PopupWindow(cheatContent, w, h, false);
morseCheatPopup.setBackgroundDrawable(
new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
morseCheatPopup.setElevation(dp(8));
morseCheatPopup.setTouchable(true);
morseCheatPopup.setOutsideTouchable(false);
// 浮窗与键盘的间距 = 拼音框(候选栏)高度 + 两个按键的距离:输入框打字超过一行
// 向上长高时,浮窗不至于把输入内容遮住(用户定版口径)
int gap = (candBar != null && candBar.getHeight() > 0 ? candBar.getHeight() : dp(63))
+ 2 * (kh(52) + dp(5));
morseCheatPopup.showAsDropDown(root, dp(8), -(root.getHeight() + h + gap));
}

/** 只收浮窗本体,不动 morseCheat 旗(键盘收起/切后台用,回来按旗补弹) */
private void dismissMorseCheatPopupOnly() {
if (morseCheatPopup != null) {
morseCheatPopup.dismiss();
morseCheatPopup = null;
}
cheatPreview = false;
}

private void dismissMorseCheat() {
dismissMorseCheatPopupOnly();
morseCheat = false;
}

private Runnable morseRepeat; // 点/横长按连发(谷歌电码键盘同款:按住不放连续出点/横)
private Runnable morsePulse; // 连发时待发的单格震动(停 50ms 再震,让每格可数)

/** 点/横键:点按出一个,长按住连续出(先等 380ms,之后每 180ms 一个),松手停 */
private void bindMorseRepeat(View b, final char c) {
b.setOnTouchListener(new View.OnTouchListener() {
public boolean onTouch(View v, android.view.MotionEvent e) {
int a = e.getAction();
if (a == android.view.MotionEvent.ACTION_DOWN) {
// 电报键式震动:按下即开始震,松手停(见 hapticHoldStart)
hapticHoldStart();
v.setPressed(true);
if (morseRepeat != null) handler.removeCallbacks(morseRepeat);
onMorseKey(c);
morseRepeat = new Runnable() {
public void run() {
onMorseKey(c);
// 连发震动切成一格一格(用户报:整段长震数不清打了几个码):
// 每发先停震、隔 40ms 再震——点震 60ms 的短格、横震 140ms 的长格
// (用户报:点横震动时长一样分不清),一格 = 一个码,长短 + 计数都能摸出来
hapticHoldStop();
if (morsePulse != null) handler.removeCallbacks(morsePulse);
final int pulseMs = (c == '.') ? 60 : 140;
morsePulse = new Runnable() {
public void run() { hapticAmpSample(pulseMs); }
};
handler.postDelayed(morsePulse, 40);
handler.postDelayed(this, 180);
}
};
handler.postDelayed(morseRepeat, 380);
return true;
}
if (a == android.view.MotionEvent.ACTION_UP
|| a == android.view.MotionEvent.ACTION_CANCEL) {
hapticHoldStop(); // 松手/滑出即停震
if (morsePulse != null) {
handler.removeCallbacks(morsePulse);
morsePulse = null;
}
v.setPressed(false);
if (morseRepeat != null) {
handler.removeCallbacks(morseRepeat);
morseRepeat = null;
}
return true;
}
return false;
}
});
}

private void onMorseKey(char c) {
lastMorseActivityAt = android.os.SystemClock.uptimeMillis();
morsePunctCands = null; // 新电码进来,句号候选作废
// (震动走 bindMorseRepeat 的电报键式按压震动:按多久震多久,不在这里发)
if (morseBuf.length() >= 8) decodeMorseLetter();
morseBuf.append(c);
// 停顿 morseDelay(默认 900ms)没再点,就自动把当前电码解码成字母
if (morseTimer != null) handler.removeCallbacks(morseTimer);
morseTimer = new Runnable() {
public void run() { decodeMorseLetter(); }
};
handler.postDelayed(morseTimer, morseDelay);
refreshCandidates();
}

/** 当前电码解码:字母进拼音组合区继续拼,数字和标点直接上屏,无对应码就丢弃 */
private void decodeMorseLetter() {
if (morseTimer != null) handler.removeCallbacks(morseTimer);
if (morseBuf.length() == 0) return;
lastMorseActivityAt = android.os.SystemClock.uptimeMillis();
String code = morseBuf.toString();
morseBuf.setLength(0);
if (code.equals("..--")) {
// 分词键的电码 ··−−(谷歌样式,印在分词键文字下方):敲出这串等于点分词键;
// 双拼模式下分词键本身也只解码不分词,这里保持一致
if (morseScheme != 1) insertApostrophe();
refreshCandidates();
return;
}
if (code.equals(".-.-")) {
// 回车键的电码 ·−·−(同样印在回车键文字下方):敲出这串等于按回车,
// 走的就是回车键本人的 onEnter(电码下先上屏已敲字母原样等规则都在里面)
onEnter();
return;
}
if (code.equals("---.")) {
// 空格键的电码 −−−·(同样印在空格键文字下方):敲出这串等于按空格,
// 走空格键本人的 onSpace(电码下空格先解码、组合区有字时选首选,都在里面)
onSpace();
return;
}
Character ch = MORSE_MAP.get(code);
if (ch != null) {
if (ch >= 'a' && ch <= 'z') {
if (mode == MODE_MORSE && morseScheme == 1) feedShuangpin(ch.charValue());
else composing.append(ch.charValue());
} else {
commitOut(String.valueOf(ch));
}
} else {
// 中英有别的标点(用户定):不直接上屏,候选行摆英文式+中文式(带标注),点哪个上哪个。
// 双选表独立查,不许再挂在直上屏表下面(旧写法害得只在双选表里的码打不出来)
String[] pair = MORSE_PUNCT_PAIRS.get(code);
if (pair != null) {
morsePunctCands = new java.util.ArrayList<String[]>();
morsePunctCands.add(new String[]{pair[0], "英文"});
morsePunctCands.add(new String[]{pair[1], "中文"});
// 顿号并进逗号的候选(用户定):逗号码解码后候选行三个可选(英文逗号/
// 中文逗号/顿号),顿号不再单独占一个码
if (code.equals("--..--")) morsePunctCands.add(new String[]{"、", "顿号"});
// 引号回归标准(用户定):开合引号共用标准码 ·−··−· 一个码,闭引号 ”
// 作为这个码的候选(与 “ 同标"中文",不用"闭引号"标注,同括号的改法);
// 原先自编的闭引号码 −··−·· 已撤
if (code.equals(".-..-.")) morsePunctCands.add(new String[]{"”", "中文"});
// 单引号并进双引号的候选(用户定):同一个码里 ‘ ’ 都能选到,不单独占码
if (code.equals(".-..-.")) morsePunctCands.add(new String[]{"‘", "单引号"});
if (code.equals(".-..-.")) morsePunctCands.add(new String[]{"’", "单引号"});
// 撇号 ' 同样并进引号码的候选(用户定)
if (code.equals(".-..-.")) {
morsePunctCands.add(new String[]{"'", "撇号"});
}
// 间隔号并进句号的候选(用户定):句号码解码后多一个 · 可选,不单独占码
if (code.equals(".-.-.-")) morsePunctCands.add(new String[]{"·", "间隔号"});
// 括号全家并到左括号码(用户定,同引号开合共用一码):右括号、书名号、
// 方括号都进左括号码 −·−−· 的候选,右括号码 −·−−·− 撤销。候选按对排:
// 英文左右挨着、中文左右挨着,中文右括号就标"中文",不用"闭括号"这种
// 标注(用户报:英文左右没挨着、闭括号看不懂、中文括号缺另一半)
if (code.equals("-.--.")) {
morsePunctCands.clear();
morsePunctCands.add(new String[]{"(", "英文"});
morsePunctCands.add(new String[]{")", "英文"});
morsePunctCands.add(new String[]{"（", "中文"});
morsePunctCands.add(new String[]{"）", "中文"});
morsePunctCands.add(new String[]{"《", "书名号"});
morsePunctCands.add(new String[]{"》", "书名号"});
morsePunctCands.add(new String[]{"【", "方括号"});
morsePunctCands.add(new String[]{"】", "方括号"});
}
// —— 也进横号码的候选(用户定,排在 — 后面);下划线同样并进这个码
if (code.equals("-....-")) morsePunctCands.add(new String[]{"——", "破折号"});
if (code.equals("-....-")) morsePunctCands.add(new String[]{"_", "下划线"});
} else {
String punct = MORSE_PUNCT.get(code);
if (punct != null) {
commitOut(punct);
}
}
}
refreshCandidates();
}


// ---------------- 电码双拼(搜狗方案):两键一字,声母键+韵母键 ----------------
// 键位(据搜狗双拼官方键位图):zh=V ch=I sh=U;韵母 iu=Q ia/ua=W e=E er/uan=R
// üe=T uai/ü=Y u=U i=I uo=O un=P a=A ong/iong=S iang/uang=D en=F eng=G ang=H
// an=J ao=K ai=L ei=Z ie=X iao=C ui=V ou=B in=N ian=M;ing 在分号键(摩斯打不出,
// 借道 Y 键兜底:b/p/m/d/t/n/l+y 出 ing);零声母以 O 领头(O+韵母键)

private static String[] spFinals(char key) {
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

/** 拼写规范化:ü 系韵母在 j/q/x/y 后写作 u 系;y 声母后 ia/ie/iu/iong 系脱 i */
private static String spNormalize(String ini, String fin) {
if (fin.startsWith("v") && (ini.equals("j") || ini.equals("q")
|| ini.equals("x") || ini.equals("y"))) {
fin = "u" + fin.substring(1);
}
if (ini.equals("y")) {
if (fin.equals("iu")) fin = "ou"; // you
else if (fin.startsWith("ia")) fin = fin.substring(1); // ya/yao/yan/yang
else if (fin.equals("ie")) fin = "e"; // ye
else if (fin.equals("iong")) fin = "ong"; // yong
}
if (ini.equals("w")) {
// w 声母的全拼拼写收缩:wei/wan/wen/wo(韵母 ui/uan/un/uo 在 w 后脱 u)
if (fin.equals("ui")) fin = "ei";
else if (fin.equals("uan")) fin = "an";
else if (fin.equals("un")) fin = "en";
else if (fin.equals("uo")) fin = "o";
}
return ini + fin;
}

/** 双拼两键解码成全拼音节:多解时用引擎合法性过滤 + 音节权重选优,无解返回 null */
private String decodeShuangpinPair(char k1, char k2) {
String best = null;
int bestW = -1;
if (k1 == 'o') {
// 零声母:O + 韵母键,音节就是韵母本身(外加 OO=o)
String[] fs = spFinals(k2);
for (String f : fs) {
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
String[] fs = spFinals(k2);
for (String f : fs) {
String s = spNormalize(ini, f);
if (engine.isValidSyllable(s)) {
int w = engine.syllableWeightOf(s);
if (w > bestW) { bestW = w; best = s; }
}
}
if (best == null && k2 == 'y') {
// ing 借道 Y 键(搜狗原位是分号键,摩斯只有字母):原韵母全不合法时才试 ing
String s = ini + "ing";
if (engine.isValidSyllable(s)) best = s;
}
return best;
}

private void feedShuangpin(char c) {
if (spPending == 0) {
spPending = c;
refreshCandidates();
return;
}
char k1 = spPending;
String syl = decodeShuangpinPair(k1, c);
spPending = 0;
if (syl != null) {
spSyllables.add(syl);
StringBuilder sb = new StringBuilder();
for (String s : spSyllables) sb.append(s);
composing.setLength(0);
composing.append(sb);
// 撞键兼读:j/q/x/y + Y 键主读 ü(ju/qu/xu/yu),兼读 ing(jing/qing/xing/ying)。
// 兼读不因继续打字消失(用户定:不选就接着打,灰字保留着后面选):
// 新音节没有自己的兼读时,旧兼读原位保留;新音节自带兼读时,兼读挪到新音节
if (c == 'y' && (k1 == 'j' || k1 == 'q' || k1 == 'x' || k1 == 'y')) {
String alt = k1 + "ing";
if (!alt.equals(syl) && engine.isValidSyllable(alt)) {
spAltPos.add(spSyllables.size() - 1);
spAltVal.add(alt);
spAltMainL.add(syl);
spAltFocus = spAltPos.size() - 1; // 新兼读自动成为聚焦的那条
spAltPrimary = false; // 新兼读从主读优先开始
}
}
}
refreshCandidates();
}

/** 选词切走一段后,按剩余 composing 重建双拼音节表(保持退格按音节删的账对齐)。
 * 兼读不在这里清:由 commitCandidate 按切走的音节数平移/失效(兼读要跨选词保留) */
private void syncSpSyllables() {
spSyllables.clear();
if (composing.length() > 0) {
String sy = engine.syllabify(composing.toString());
for (String p : sy.split(" ")) if (p.length() > 0) spSyllables.add(p);
}
}

/** 清掉双拼兼读状态 */
private void clearSpAlt() {
spAltPos.clear();
spAltVal.clear();
spAltMainL.clear();
spAltFocus = -1;
spAltPrimary = false;
}

/** 聚焦兼读对应的音节下标;无聚焦/已不对位返回 -1 */
private int altFocusPos() {
if (spAltFocus < 0 || spAltFocus >= spAltPos.size()) return -1;
int p = spAltPos.get(spAltFocus);
if (p < 0 || p >= spSyllables.size()) return -1;
if (!spSyllables.get(p).equals(spAltMainL.get(spAltFocus))) return -1;
return p;
}

/** 兼读版的完整拼音串:把聚焦音节换成它的兼读;无则返回 null */
private String altComposing() {
int p = altFocusPos();
if (p < 0) return null;
StringBuilder sb = new StringBuilder();
for (int i = 0; i < spSyllables.size(); i++) {
sb.append(i == p ? spAltVal.get(spAltFocus) : spSyllables.get(i));
}
return sb.toString();
}

/** 分隔显示串(如 wo'yao'qu)里第 idx 个音节的字符区间 [start,end);找不到返回 null */
private static int[] sylRange(String shown, int idx) {
int start = 0;
for (int i = 0; i < idx; i++) {
int q = shown.indexOf('\'', start);
if (q < 0) return null;
start = q + 1;
}
int end = shown.indexOf('\'', start);
if (end < 0) end = shown.length();
return new int[]{start, end};
}

/** 无下划线的可点文字段,点击跑给定的动作 */
private android.text.style.ClickableSpan clickSpan(final Runnable r) {
return new android.text.style.ClickableSpan() {
public void onClick(View w) { r.run(); }
public void updateDrawState(android.text.TextPaint ds) {
ds.setUnderlineText(false);
}
};
}

/** 聚焦兼读的蓝框:不用 span 在文字里画(19dp 的行里字体度量对不齐,框老被切,
 * 用户两次报不完整)——改成一个真实的描边 View 浮在拼音行上,位置按文字布局
 * 量出来贴过去,框就是 View 自己的边界,不存在画不全的问题 */
private void positionAltBox() {
if (altBox == null || composingView == null || composingScroll == null) return;
android.text.Layout lay = composingView.getLayout();
if (altBoxStart < 0 || lay == null || altBoxEnd > lay.getText().length()) {
altBox.setVisibility(View.GONE);
return;
}
float x0 = composingView.getPaddingLeft() + lay.getPrimaryHorizontal(altBoxStart)
- composingScroll.getScrollX();
float x1 = composingView.getPaddingLeft() + lay.getPrimaryHorizontal(altBoxEnd)
- composingScroll.getScrollX();
FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) altBox.getLayoutParams();
lp.leftMargin = Math.round(x0) - dp(3);
lp.width = Math.max(dp(10), Math.round(x1 - x0) + dp(6));
lp.topMargin = dp(2);
lp.height = dp(15);
altBox.setLayoutParams(lp);
altBox.setVisibility(View.VISIBLE);
}

/** 组合区显示用的电码串:. 显示为 ·,- 显示为 − */
private String morseDisplay() {
StringBuilder sb = new StringBuilder();
for (int i = 0; i < morseBuf.length(); i++) {
sb.append(morseBuf.charAt(i) == '.' ? '·' : '−');
}
return sb.toString();
}


/** 候选展开面板(仿搜狗):候选词竖排网格,上下滑选词;点词上屏后自动收起 */
/** 候选条续画下一批(滑到尾自动调用);候选总量不封顶,画多少算多少 */
private void appendCandChunk() {
if (candidateRow == null) return;
int end = Math.min(candRendered + CAND_CHUNK, candidateObjs.size());
for (int i = candRendered; i < end; i++) {
final PinyinEngine.Cand c = candidateObjs.get(i);
TextView tv = new TextView(this);
tv.setText(c.word);
tv.setTextColor(C_TEXT);
tv.setTextSize(21);
tv.setSingleLine(true);
tv.setGravity(Gravity.CENTER);
tv.setPadding(dp(13), dp(4), dp(13), dp(4));
tv.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { commitCandidate(c);}
});
candidateRow.addView(tv);
}
candRendered = end;
}

/** 面板数据(不藏任何候选,只重排):
 * 字模式:当前解读(yi'ban)里各段的字按段排在最前(一段一段选字,这才是
 * "字模式"该干的事),其他字随后,词全部沉底;词模式反过来:整串词在前、
 * 部分词次之、字沉底。以前字模式把所有字一股脑提前,只占前半截的
 * xian/zhao 字压过 yi'ban 本身的字和词,看着像别的拼音(用户两次报)。
 * 非九键模式没有解读序列,退回按覆盖分层+优先重排 */
private void computePanelObjs() {
if (candPri == 0) {
panelObjs = candidateObjs;
return;
}
java.util.List<String> segs = null;
if (mode == MODE_T9 && !english && composing.length() > 0) {
String disp = buildT9Display();
if (disp != null && disp.length() > 0) {
segs = new java.util.ArrayList<String>();
for (String s : disp.split("'")) if (s.length() > 0) segs.add(s);
if (segs.isEmpty()) segs = null;
}
}
int maxConsumed = 0;
for (PinyinEngine.Cand c : candidateObjs) {
if (c.consumed > maxConsumed) maxConsumed = c.consumed;
}
java.util.List<PinyinEngine.Cand> wordsFull = new java.util.ArrayList<PinyinEngine.Cand>();
java.util.List<PinyinEngine.Cand> wordsPart = new java.util.ArrayList<PinyinEngine.Cand>();
java.util.List<PinyinEngine.Cand> otherChars = new java.util.ArrayList<PinyinEngine.Cand>();
java.util.List<java.util.List<PinyinEngine.Cand>> bySeg =
new java.util.ArrayList<java.util.List<PinyinEngine.Cand>>();
if (segs != null) {
for (int i = 0; i < segs.size(); i++) {
bySeg.add(new java.util.ArrayList<PinyinEngine.Cand>());
}
}
java.util.List<PinyinEngine.Cand> charsFull = new java.util.ArrayList<PinyinEngine.Cand>();
java.util.List<PinyinEngine.Cand> charsPart = new java.util.ArrayList<PinyinEngine.Cand>();
for (PinyinEngine.Cand c : candidateObjs) {
boolean fullCov = c.consumed >= maxConsumed;
if (c.word.length() >= 2) {
(fullCov ? wordsFull : wordsPart).add(c);
} else {
int si = segs == null ? -1 : segIndexOf(c, segs);
if (si >= 0) bySeg.get(si).add(c);
else if (segs != null) otherChars.add(c);
else (fullCov ? charsFull : charsPart).add(c);
}
}
java.util.List<PinyinEngine.Cand> out = new java.util.ArrayList<PinyinEngine.Cand>();
if (candPri == 2) { // 字优先:解读各段的字 -> 其他字 -> 词
for (java.util.List<PinyinEngine.Cand> b : bySeg) out.addAll(b);
out.addAll(otherChars);
out.addAll(charsFull);
out.addAll(charsPart);
out.addAll(wordsFull);
out.addAll(wordsPart);
} else { // 词优先:整串词 -> 部分词 -> 字
out.addAll(wordsFull);
out.addAll(wordsPart);
for (java.util.List<PinyinEngine.Cand> b : bySeg) out.addAll(b);
out.addAll(otherChars);
out.addAll(charsFull);
out.addAll(charsPart);
}
panelObjs = out;
}

/** 单字候选的拼音在当前解读里排第几段(模糊等价也算);不在解读里返回 -1 */
private int segIndexOf(PinyinEngine.Cand c, java.util.List<String> segs) {
if (c.full == null) return -1;
String cf = fuzzyMask != 0 ? PinyinEngine.canon(c.full, fuzzyMask) : c.full;
for (int i = 0; i < segs.size(); i++) {
String sg = segs.get(i);
if (c.full.equals(sg) || cf.equals(fuzzyMask != 0
? PinyinEngine.canon(sg, fuzzyMask) : sg)) return i;
}
return -1;
}

/** 展开中刷新面板网格:候选变了(继续打字/退格/锁定)只重画网格,不重建整个键盘。
 * 以前 refreshCandidates 只刷候选条,面板停在打开那一刻的候选上——拼音打到
 * yi'ban,面板还停在前一段的 x/z 候选,就是这里漏的(用户报) */
private void refreshPanelGrid() {
if (panelGrid == null) return;
computePanelObjs();
panelGrid.removeAllViews();
panelRendered = 0;
appendPanelChunk();
if (panelScroll != null) panelScroll.scrollTo(0, 0);
}

private void buildCandidatePanel() {
computePanelObjs();
// 横向容器:左边候选网格(4 列),右边竖排按键条(仿讯飞大列表右侧:词/字、上下翻页、返回)
LinearLayout wrap = new LinearLayout(this);
wrap.setOrientation(LinearLayout.HORIZONTAL);
ScrollView sv = new ScrollView(this);
panelScroll = sv; // 留引用:选词后要把面板滚回顶部(回正)
sv.setVerticalScrollBarEnabled(false);
panelGrid = new LinearLayout(this);
panelGrid.setOrientation(LinearLayout.VERTICAL);
panelRendered = 0;
appendPanelChunk();
sv.getViewTreeObserver().addOnScrollChangedListener(
new android.view.ViewTreeObserver.OnScrollChangedListener() {
public void onScrollChanged() {
if (panelGrid == null) return;
int range = panelGrid.getHeight() - sv.getHeight();
if (range > 0 && sv.getScrollY() >= range - kh(120)) appendPanelChunk();
}
});
sv.addView(panelGrid, new FrameLayout.LayoutParams(
FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
wrap.addView(sv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
LinearLayout strip = new LinearLayout(this);
strip.setOrientation(LinearLayout.VERTICAL);
strip.setPadding(dp(4), 0, 0, 0);
Button priBtn = makeKey(candPri == 1 ? "词" : candPri == 2 ? "字" : "词/字",
candPri == 0 ? C_KEY : C_ACCENT, 15);
priBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
candPri = candPri == 2 ? 1 : candPri == 1 ? 0 : 2; // 字优先 -> 词优先 -> 默认序 -> 字优先
rebuildKeyboard();
}
});
strip.addView(priBtn, stripBtnLp(false));
Button upBtn = makeKey("∧", C_KEY, 18);
upBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { if (panelScroll != null) panelScroll.pageScroll(View.FOCUS_UP); }
});
strip.addView(upBtn, stripBtnLp(true));
Button downBtn = makeKey("∨", C_KEY, 18);
downBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { if (panelScroll != null) panelScroll.pageScroll(View.FOCUS_DOWN); }
});
strip.addView(downBtn, stripBtnLp(true));
Button backBtn = makeKey("返回", C_KEY, 15);
backBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
candExpanded = false;
if (candExpandBtn != null) {
candExpandBtn.setText("▼");
candExpandBtn.setVisibility(candidateObjs.isEmpty() ? View.GONE : View.VISIBLE);
}
rebuildKeyboard();
}
});
strip.addView(backBtn, stripBtnLp(true));
wrap.addView(strip, new LinearLayout.LayoutParams(dp(54), LinearLayout.LayoutParams.MATCH_PARENT));
keyboardBox.addView(wrap, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(231)));
}

/** 竖排按键条里每个按钮的布局:等高平分,按钮间留 4dp 间隔 */
private LinearLayout.LayoutParams stripBtnLp(boolean marginTop) {
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
if (marginTop) lp.topMargin = dp(4);
return lp;
}

/** 展开面板续画下一批(一行 4 个,右侧让给竖排按键条,一批 60 个);滑到底自动续,总量不封顶 */
private void appendPanelChunk() {
if (panelGrid == null) return;
java.util.List<PinyinEngine.Cand> src = panelObjs != null ? panelObjs : candidateObjs;
int perRow = 4;
int end = Math.min(panelRendered + 60, src.size());
for (int start = panelRendered; start < end; start += perRow) {
LinearLayout row = new LinearLayout(this);
row.setOrientation(LinearLayout.HORIZONTAL);
LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(46));
rlp.topMargin = dp(4);
row.setLayoutParams(rlp);
panelGrid.addView(row);
for (int i = start; i < Math.min(start + perRow, end); i++) {
final PinyinEngine.Cand c = src.get(i);
Button b = makeKey(c.word, C_KEY, 20);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
commitCandidate(c);
// 连打还没打完且还有候选:留在面板里继续选(候选已刷新);打完自动收起
if (composing.length() > 0 && !candidateObjs.isEmpty()) {
candExpanded = true;
if (candExpandBtn != null) candExpandBtn.setText("▲");
} else {
candExpanded = false;
if (candExpandBtn != null) candExpandBtn.setText("▼");
}
rebuildKeyboard();
// 面板里选完词回正:滚回顶部,新候选从头看(用户报:面板选词后不回正)
if (panelScroll != null) {
final ScrollView ps = panelScroll;
ps.post(new Runnable() {
public void run() { ps.scrollTo(0, 0); }
});
}
resetCandScroll();
}
});
addKey(row, b, 1f);
}
for (int i = Math.min(start + perRow, end); i < start + perRow; i++) addBlank(row, 1f);
}
panelRendered = end;
}

/**
 * 数字键盘页(用户定版布局):
 * 1 2 3 删除 / 4 5 6 / 7 8 9 / 返回 0 空格
 * 总高对齐九宫格 231dp:3 行*(52+5) + 末行 (58+2)。
 */
private void buildNumbers() {
// 与九键同骨架(用户定):左列是窄列符号列表——照九键闲时标点列的样子,
// 纯文字条目、点按上屏、可上下滑;中间 3×3 纯数字 + 底行(符|返回|0);
// 右列功能列:删除 / 英文句号 / @ / 回车。总高与九键一致(231)
LinearLayout hbox = new LinearLayout(this);
hbox.setOrientation(LinearLayout.HORIZONTAL);
keyboardBox.addView(hbox, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
// 左列:数学符号列表(与九键标点列同款:面板底色、19sp、每条 52+5)
ScrollView symCol = new ScrollView(this);
symCol.setBackground(panelBg());
symCol.setVerticalScrollBarEnabled(false);
LinearLayout symList = new LinearLayout(this);
symList.setOrientation(LinearLayout.VERTICAL);
symCol.addView(symList, new FrameLayout.LayoutParams(
FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
hbox.addView(symCol, new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, 1.4f));
String[] maths = {"%", "+", "-", "*", "/", "="}; // 乘号用星号 *(用户定)
for (int i = 0; i < maths.length; i++) {
final String m = maths[i];
TextView pv = new TextView(this);
pv.setText(m);
pv.setTextColor(C_TEXT);
pv.setTextSize(19);
pv.setGravity(Gravity.CENTER);
pv.setSingleLine(true);
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(52));
lp.topMargin = dp(5);
pv.setLayoutParams(lp);
pv.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { commitSymbol(m); }
});
symList.addView(pv);
}
// 中间:3×3 纯数字 + 底行
LinearLayout gridBox = new LinearLayout(this);
gridBox.setOrientation(LinearLayout.VERTICAL);
hbox.addView(gridBox, new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.WRAP_CONTENT, 7.5f));
rowTarget = gridBox;
String[][] rows = {
{"1", "2", "3"},
{"4", "5", "6"},
{"7", "8", "9"},
};
for (int r = 0; r < rows.length; r++) {
LinearLayout row = makeRow(52);
for (int i = 0; i < rows[r].length; i++) {
final String s = rows[r][i];
Button b = makeKey(s, C_KEY, 22);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { commitSymbol(s); }
});
addKey(row, b, 1f);
}
}
LinearLayout brow = makeRow(58, 2);
// 底行与九键底行逐格同比例(权重 1/1/3.2/1.3,用户定):符 | 返回 | 空格 | 0
// (九键"数字"格→返回,"中/英"格→0;0 与空格已按用户要求互换位置)
Button sym = makeKey("符", C_FUNC, 16);
sym.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { switchMode(MODE_SYMBOL); }
});
addKey(brow, sym, 1f);
Button back = makeKey("返回", C_ACCENT, 17);
back.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { switchMode(modeBeforeSymbol); }
});
addKey(brow, back, 1f);
addKey(brow, makeSpaceKey(), 3.2f);
Button zero = makeKey("0", C_KEY, 22);
zero.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { commitSymbol("0"); }
});
addKey(brow, zero, 1.3f);
rowTarget = null;
// 右列功能列:删除 / . / @ / 回车(与九键功能列同节奏:52+5 三格 + 回车 55+5)
LinearLayout funcCol = new LinearLayout(this);
funcCol.setOrientation(LinearLayout.VERTICAL);
hbox.addView(funcCol, new LinearLayout.LayoutParams(0,
LinearLayout.LayoutParams.MATCH_PARENT, 2.5f));
Button fcDel = makeBackspaceKey();
LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(52));
dlp.topMargin = dp(5);
dlp.leftMargin = dp(2);
dlp.rightMargin = dp(2);
fcDel.setLayoutParams(dlp);
funcCol.addView(fcDel);
String[] rops = {".", "@"}; // 删除下面:英文句号,再下面邮箱 @(用户定)
for (int i = 0; i < rops.length; i++) {
final String op = rops[i];
Button b = makeKey(op, C_FUNC, 18);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { commitSymbol(op); }
});
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(52));
lp.topMargin = dp(5);
lp.leftMargin = dp(2);
lp.rightMargin = dp(2);
b.setLayoutParams(lp);
funcCol.addView(b);
}
Button fcEnter = makeEnterKey();
LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(55));
elp.topMargin = dp(5);
elp.leftMargin = dp(2);
elp.rightMargin = dp(2);
fcEnter.setLayoutParams(elp);
funcCol.addView(fcEnter);
}

/**
 * 共用底行(九宫格/26 键一致):符 | 数字 | 空格 | 中/英 | 删除
 * 符在原 ，/。合并键的位置(合并键已删,标点改到空闲时候选栏里点);
 * 数字紧挨符的右侧(原底行空白预留位)。26 键时最左多一个九格切换键。
 * 底行整体下移约 6dp:与上方键阵间距 5->2dp,配合根布局底部留白 6->3dp。
 */
private void buildBottomRow() {
LinearLayout row = makeRow(58, 2);
if (mode == MODE_QWERTY) {
// 英文界面没有九宫格可回(九格键已删,用户定版):原九格键位改字典键——
// 点一下开英文词联想(候选条出整词),再点一下关,回单字母直上屏;开时高亮
Button dict = makeKey("📖", enPredict ? C_ACCENT : C_FUNC, 16);
dict.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
enPredict = !enPredict;
prefs().edit().putBoolean("en_predict", enPredict).apply();
if (!enPredict) flushEnBuffer(false);
rebuildKeyboard();
refreshCandidates();
}
});
addKey(row, dict, 1.3f);
}
Button sym = makeKey("符", C_FUNC, 16);
sym.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { switchMode(MODE_SYMBOL);}
});
addKey(row, sym, 1f);
Button num = makeKey("数字", C_FUNC, 15);
num.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { switchMode(MODE_NUMBER);}
});
addKey(row, num, 1f);
addKey(row, makeSpaceKey(), 3.2f);
addKey(row, makeLangKey(), 1.3f);
if (mode == MODE_T9) {
// 九宫格的删除已搬到右侧功能列;底行不再留空位,各键按权重自适应填满整行
} else {
// 英文界面:回车换到底行最右(与第三行末尾的删除对调,用户定)
addKey(row, makeEnterKey(), 1.5f);
}
}

private Button makeLangKey() {
Button b = makeKey(english ? "英" : "中", C_ACCENT, 17);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
flushEnBuffer(false);
candExpanded = false;
if (candExpandBtn != null) candExpandBtn.setText("▼");
english = !english;
composing.setLength(0);
resetSegLocks();
showingAssoc = false;
// 中文 26 键已删除(用户定版):中文只有九宫格,26 键只给英文用。
// 切到英 -> 26 键英文;切回中 -> 回九宫格(符号/数字页里点中英则留在本页,仅切语言)
if (english && mode == MODE_T9) mode = MODE_QWERTY;
else if (!english && mode == MODE_QWERTY) mode = MODE_T9;
rebuildKeyboard();
refreshCandidates();
}
});
// 长按中/英:打开键盘内设置页(总高与九宫格一致)
b.setOnLongClickListener(new View.OnLongClickListener() {
public boolean onLongClick(View v) {
switchMode(MODE_SETTINGS);
return true;
}
});
return b;
}

private Button makeSpaceKey() {
Button b = makeKey("空格", C_KEY, 16);
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { onSpace();}
});
// 长按空格:弹出系统输入法选择器,切换到其他输入法(所有布局共用此键,都生效)
b.setOnLongClickListener(new View.OnLongClickListener() {
public boolean onLongClick(View v) {
android.view.inputmethod.InputMethodManager imm =
(android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
if (imm != null) imm.showInputMethodPicker();
return true;
}
});
return b;
}

private Button makeEnterKey() {
Button b = makeKey("回车", C_PINK, 16); // 与收起键同色:粉底深字,一眼认出(用户定)
b.setTextColor(Color.parseColor("#14142b"));
b.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { onEnter();}
});
b.setOnLongClickListener(new View.OnLongClickListener() {
public boolean onLongClick(View v) { onEnterNewline(); return true; }
});
return b;
}

private Button makeBackspaceKey() {
Button b = makeKey("⌫", C_FUNC, 19);
b.setOnTouchListener(new View.OnTouchListener() {
private Runnable repeater;
private float downRawX;
private boolean swiped;
public boolean onTouch(View v, MotionEvent event) {
switch (event.getAction()) {
case MotionEvent.ACTION_DOWN:
downRawX = event.getRawX();
swiped = false;
haptic(); // 同电码键:自带触摸监听,补按下震动(连删不逐个震)
doBackspace();
repeater = new Runnable() {
public void run() {
doBackspace();
handler.postDelayed(this, 55);
}
};
handler.postDelayed(repeater, 420);
return true;
case MotionEvent.ACTION_MOVE:
// 搜狗式:在删除键上向左滑一小段(20dp,用屏幕绝对坐标量,免受
// 视图相对坐标干扰)就清空整个输入框——不只是组合区,已上屏的
// 文字也一并删掉(1.0.147 只清组合区、阈值又太大,实测不管用)
if (!swiped && downRawX - event.getRawX() > dp(20)) {
swiped = true;
if (repeater != null) {
handler.removeCallbacks(repeater);
repeater = null;
}
swipeClearAll();
}
return true;
case MotionEvent.ACTION_UP:
case MotionEvent.ACTION_CANCEL:
if (repeater != null) handler.removeCallbacks(repeater);
v.performClick();
return true;
}
return false;
}
});
return b;
}

/** 删除键左滑的清空动作:组合区(拼音/电码残码/英文缓冲)+ 光标前的已上屏文字全清 */
private void swipeClearAll() {
hapticDouble(); // 清空是大动作,震两下确认(用户定),和普通按键的单下区分开
resetLearnChain();
if (mode == MODE_MORSE) {
if (morseTimer != null) handler.removeCallbacks(morseTimer);
morseBuf.setLength(0);
}
boolean hadComposing = composing.length() > 0;
if (hadComposing) clearComposing();
if (enBuffer.length() > 0) enBuffer.setLength(0);
if (transOn) { clearTransBuffer(); if (!hadComposing) refreshCandidates(); return; }
InputConnection ic = ic();
if (ic != null) {
CharSequence before = ic.getTextBeforeCursor(100000, 0);
if (before != null && before.length() > 0) {
ic.deleteSurroundingText(before.length(), 0);
}
}
if (!hadComposing) refreshCandidates();
}

// ---------------- 内置文字翻译 ----------------

/** 全部上屏内容的中央出口:翻译关=原 commitText 原样;翻译开=进原文缓冲不进App。
 * 15 处上屏站点(候选/符号/标点/英文/剪贴板/电码/空格/回车字母/换行)全走这里 */
private void commitOut(String s) {
if (s == null || s.length() == 0) return;
if (transOn) {
transSrc.append(s);
onTransSrcChanged();
return;
}
InputConnection ic = ic();
if (ic != null) ic.commitText(s, 1);
}

private Button transSmallBtn(String label, int widthDp) {
Button b = makeKey(label, C_FUNC, 12f);
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(widthDp), dp(32));
lp.leftMargin = dp(2);
lp.rightMargin = dp(2);
b.setLayoutParams(lp);
return b;
}

private TextView transTextView(int textColor, float size) {
TextView tv = new TextView(this);
tv.setTextColor(textColor);
tv.setTextSize(size);
tv.setMaxLines(2);
tv.setEllipsize(TextUtils.TruncateAt.END);
tv.setGravity(Gravity.CENTER_VERTICAL);
tv.setPadding(dp(8), dp(2), dp(8), dp(2));
tv.setBackground(keyBg(C_KEY));
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
lp.leftMargin = dp(2);
lp.rightMargin = dp(2);
tv.setLayoutParams(lp);
return tv;
}

/** 翻译条:第一行 方向键+原文(点=上屏原文)+清空+退出;第二行 引擎键+译文(点=上屏译文) */
private void buildTransBar() {
transBar = new LinearLayout(this);
transBar.setOrientation(LinearLayout.VERTICAL);
transBar.setBackground(panelBg());
transBar.setPadding(dp(4), dp(4), dp(4), dp(4));
LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
barLp.topMargin = dp(4);
transBar.setLayoutParams(barLp);

LinearLayout row1 = new LinearLayout(this);
row1.setOrientation(LinearLayout.HORIZONTAL);
row1.setGravity(Gravity.CENTER_VERTICAL);
transDirBtn = transSmallBtn(TRANS_DIRS[transDirIdx][2], 58);
transDirBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
transDirIdx = (transDirIdx + 1) % TRANS_DIRS.length;
prefs().edit().putInt("trans_dir", transDirIdx).apply();
transResult = null;
transResultFor = null;
updateTransBar();
scheduleTranslate();
}
});
row1.addView(transDirBtn);
transSrcView = transTextView(C_TEXT, 15f);
transSrcView.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
// 点原文=上屏原文,清空缓冲,保持翻译模式
if (transSrc.length() == 0) return;
InputConnection ic = ic();
if (ic != null) ic.commitText(transSrc.toString(), 1);
clearTransBuffer();
}
});
row1.addView(transSrcView);
Button clearBtn = transSmallBtn("清空", 44);
clearBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { clearTransBuffer(); }
});
row1.addView(clearBtn);
Button exitBtn = transSmallBtn("退出", 44);
exitBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { toggleTranslate(); }
});
row1.addView(exitBtn);
transBar.addView(row1, new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, dp(36)));

LinearLayout row2 = new LinearLayout(this);
row2.setOrientation(LinearLayout.HORIZONTAL);
row2.setGravity(Gravity.CENTER_VERTICAL);
LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
row2Lp.topMargin = dp(4);
transEngineBtn = transSmallBtn(TRANS_ENGINE_NAMES[transEngine], 58);
transEngineBtn.setTextSize(11f);
transEngineBtn.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
transEngine = (transEngine + 1) % TRANS_ENGINE_NAMES.length;
prefs().edit().putInt("trans_engine", transEngine).apply();
transResult = null;
transResultFor = null;
updateTransBar();
scheduleTranslate();
}
});
row2.addView(transEngineBtn);
transDstView = transTextView(C_PINKTEXT, 15f);
transDstView.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
// 点译文=上屏译文;译文还没好/失败时点它=立即(重试)翻译
if (transResult != null && transSrc.toString().equals(transResultFor)) {
InputConnection ic = ic();
if (ic != null) ic.commitText(transResult, 1);
clearTransBuffer();
} else if (transSrc.length() > 0) {
requestTranslateNow();
}
}
});
row2.addView(transDstView);
transBar.addView(row2, row2Lp);
transBar.setVisibility(transOn ? View.VISIBLE : View.GONE);
updateTransBar();
}

private void updateTransBar() {
if (transBar == null) return;
if (transDirBtn != null) transDirBtn.setText(TRANS_DIRS[transDirIdx][2]);
if (transEngineBtn != null) transEngineBtn.setText(TRANS_ENGINE_NAMES[transEngine]);
if (transSrcView != null) {
transSrcView.setText(transSrc.length() > 0 ? transSrc.toString()
: "翻译模式:打字进这里,自动翻译");
}
if (transDstView != null) {
if (transResult != null && transSrc.toString().equals(transResultFor)) {
transDstView.setText(transStatus.length() > 0
? transStatus + ":" + transResult : transResult);
} else if (transStatus.length() > 0) {
transDstView.setText(transStatus);
} else {
transDstView.setText("译文显示在这里,点译文上屏");
}
}
if (toolTransBtn != null) {
toolTransBtn.setBackground(keyBg(transOn ? C_ACCENT : C_PANEL));
}
}

private void toggleTranslate() {
transOn = !transOn;
if (transOn) {
// 目标App有选中文本就拿来当原文初值(拿不到就空着,不硬来)
try {
InputConnection ic = ic();
if (ic != null && transSrc.length() == 0) {
CharSequence sel = ic.getSelectedText(0);
if (sel != null && sel.length() > 0) {
transSrc.append(sel.toString());
onTransSrcChanged();
}
}
} catch (Exception ignored) {}
} else {
if (transDebounce != null) handler.removeCallbacks(transDebounce);
transSeq++; // 在途请求结果作废
}
if (transBar != null) {
transBar.setVisibility(transOn && mode != MODE_SETTINGS ? View.VISIBLE : View.GONE);
}
updateTransBar();
}

private void clearTransBuffer() {
transSrc.setLength(0);
transResult = null;
transResultFor = null;
transStatus = "";
transSeq++;
if (transDebounce != null) handler.removeCallbacks(transDebounce);
updateTransBar();
}

/** 原文变了:旧译文作废,防抖 600ms 后自动翻译 */
private void onTransSrcChanged() {
transResult = null;
transResultFor = null;
transStatus = transSrc.length() > 0 ? "翻译中…" : "";
updateTransBar();
scheduleTranslate();
}

private void scheduleTranslate() {
if (transDebounce != null) handler.removeCallbacks(transDebounce);
if (!transOn || transSrc.length() == 0) return;
transDebounce = new Runnable() {
public void run() { requestTranslateNow(); }
};
handler.postDelayed(transDebounce, 600);
}

private void requestTranslateNow() {
if (!transOn || transSrc.length() == 0) return;
if (transDebounce != null) handler.removeCallbacks(transDebounce);
final int seq = ++transSeq;
final String src = transSrc.toString();
final String sl = TRANS_DIRS[transDirIdx][0];
final String tl = TRANS_DIRS[transDirIdx][1];
final int engine = transEngine;
transStatus = "翻译中…";
updateTransBar();
new Thread(new Runnable() {
public void run() {
char[] aiKey = null;
String blocked = null;
try {
SharedPreferences sp = prefs();
String aiBase = sp.getString("trans_ai_base", "");
String aiModel = sp.getString("trans_ai_model", "");
// 只有真要用 AI 时才解密 Key(自动模式也算:它是回退链一环);解密前过 root 检测
boolean mayUseAi = engine == TranslateEngine.ENGINE_AI
|| (engine == TranslateEngine.ENGINE_AUTO
&& aiBase != null && aiBase.trim().length() > 0
&& aiModel != null && aiModel.trim().length() > 0
&& TransKeyStore.hasKey(PinyinImeService.this));
if (mayUseAi) {
TransKeyStore.KeyResult kr = TransKeyStore.getKey(PinyinImeService.this);
aiKey = kr.key;
blocked = kr.blockedReason;
}
final TranslateEngine.Result r = TranslateEngine.translate(
engine, sl, tl, src, aiBase, aiModel, aiKey, blocked);
handler.post(new Runnable() {
public void run() {
if (seq != transSeq || !transOn) return; // 旧结果不覆盖新原文
if (r.text != null) {
transResult = r.text;
transResultFor = src;
transStatus = r.note != null ? r.note : "";
} else {
transResult = null;
transResultFor = null;
transStatus = (r.error != null ? r.error : "翻译失败") + "(点译文行重试)";
}
updateTransBar();
}
});
} catch (Exception e) {
handler.post(new Runnable() {
public void run() {
if (seq != transSeq || !transOn) return;
transStatus = "翻译失败(点译文行重试)";
updateTransBar();
}
});
} finally {
if (aiKey != null) java.util.Arrays.fill(aiKey, '\0'); // 明文用完即清
}
}
}).start();
}

// ---------------- 输入逻辑 ----------------

private InputConnection ic() { return getCurrentInputConnection();}

private void switchMode(int m) {
resetLearnChain(); // 换布局断自造词组词链
if (m != MODE_EDIT) editSelectMode = false; // 离开编辑页,"选择"模式自动关
candExpanded = false; // 切布局时收起候选展开面板
if (candExpandBtn != null) candExpandBtn.setText("▼");
if (english && enPredict && m != MODE_QWERTY) flushEnBuffer(false);
// 离开电码模式:清掉未解码的点横和定时器,速查表收起
if (mode == MODE_MORSE && m != MODE_MORSE) {
morseBuf.setLength(0);
dismissMorseCheat();
if (morseTimer != null) handler.removeCallbacks(morseTimer);
}
// 离开符号页时记下分类条位置(整页重建后恢复用;页内切分类不重建,不会闪)
if (mode == MODE_SYMBOL && m != MODE_SYMBOL && symTabScroll != null) {
symTabScrollX = symTabScroll.getScrollX();
}
// 进剪切板/调节/编辑页时记住来源布局,返回原路回去
if ((m == MODE_CLIPBOARD || m == MODE_RESIZE || m == MODE_EDIT)
&& (mode == MODE_T9 || mode == MODE_QWERTY || mode == MODE_MORSE
|| mode == MODE_SYMBOL || mode == MODE_NUMBER)) {
modeBeforePanel = mode;
}
// 进符号/数字页时记住来源布局;符号<->数字互跳不覆盖来源,返回仍回原布局
if ((m == MODE_SYMBOL || m == MODE_NUMBER)
&& (mode == MODE_T9 || mode == MODE_QWERTY || mode == MODE_MORSE)) modeBeforeSymbol = mode;
// 进设置页时记住来源(可能是符号/数字页),返回原路回去
if (m == MODE_SETTINGS && mode != MODE_SETTINGS) {
modeBeforeSettings = mode;
settingsPage = 0;
}
mode = m;
composing.setLength(0);
resetSegLocks();
showingAssoc = false;
rebuildKeyboard();
refreshCandidates();
// 自动速查表(用户定,电码设置页的开关):开着时一进电码模式就把速查表弹出来
if (m == MODE_MORSE && morseAutoCheat && !morseCheat) {
morseCheat = true;
rebuildKeyboard(); // 工具条上速查表键的高亮跟着亮
showMorseCheatPopup();
}
}

/** 清除键:清空当前组合输入,候选栏回到无组合状态 */
private void clearComposing() {
resetLearnChain();
segLockFresh = false;
composing.setLength(0);
resetSegLocks();
spPending = 0;
spSyllables.clear();
clearSpAlt();
showingAssoc = false;
if (mode == MODE_MORSE) lastMorseActivityAt = android.os.SystemClock.uptimeMillis();
refreshCandidates();
}

/** 分词键:往 composing 里插分词符 ';无组合或末尾已是分词符时不做事 */
private void insertApostrophe() {
if (composing.length() == 0) return;
if (composing.charAt(composing.length() - 1) == '\'') return;
composing.append('\'');
refreshCandidates();
}

// ---------------- T9 拼音候选列与分段锁定 ----------------

/** composing 按分词符切出的段数 */
private int segmentCount() {
int n = 1;
for (int i = 0; i < composing.length(); i++) if (composing.charAt(i) == '\'') n++;
return n;
}

/** 让 segLocks 与段数对齐(尾部补 null / 截断多余);composing 为空时重置 */
private void syncSegLocks() {
if (composing.length() == 0) {
segLocks.clear();
segLocks.add(null);
segLockIsLetter.clear();
segLockIsLetter.add(false);
return;
}
int n = segmentCount();
while (segLocks.size() < n) segLocks.add(null);
while (segLocks.size() > n) segLocks.remove(segLocks.size() - 1);
while (segLockIsLetter.size() < n) segLockIsLetter.add(false);
while (segLockIsLetter.size() > n) segLockIsLetter.remove(segLockIsLetter.size() - 1);
}

private void resetSegLocks() {
segLocks.clear();
segLocks.add(null);
segLockIsLetter.clear();
segLockIsLetter.add(false);
}

/** 第一段的锁定音节(第一段未被关闭时为 null) */
private String firstSegLock() {
syncSegLocks();
return segLocks.size() >= 2 ? segLocks.get(0) : null;
}

/**
 * 左列刷新(九宫格专用):
 * 打字时(composing 非空)显示拼音候选,当前段无合法解读时隐藏;
 * 不打字时(composing 为空)同一位置改显示标点符号,点按直接上屏。
 */
private void refreshSyllableColumn() {
if (syllColumnBox == null || syllList == null) return;
if (mode != MODE_T9 || english) {
syllColumnBox.setVisibility(View.GONE);
return;
}
// 组合/锁定变了(按了新数字、点选项锁定、选词上屏)就把列滚回顶部:否则新一段的
// 选项还停在上一个拼音候选的滚动位置,顶上的选项被卷出画面(用户报障)。
// 签名没变的重复刷新不碰滚动,不妨碍在同一段里滑动找选项
String sig = composing.toString() + "|" + segLocks.toString();
if (!sig.equals(syllSig)) {
syllSig = sig;
syllColumnBox.post(new Runnable() {
public void run() { if (syllColumnBox != null) syllColumnBox.scrollTo(0, 0); }
});
}
if (composing.length() == 0) {
syllColumnBox.setVisibility(View.VISIBLE);
syllList.removeAllViews();
String[] puncts = {"，", "。", "？", "！", "、", "；", "：", "“", "”",
"‘", "’", "（", "）", "《", "》", "…", "—", "·", "￥", "%", "@", "#"};
for (final String p : puncts) {
TextView pv = new TextView(this);
pv.setText(p);
pv.setTextColor(C_TEXT);
pv.setTextSize(19);
pv.setGravity(Gravity.CENTER);
pv.setSingleLine(true);
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(52));
lp.topMargin = dp(5);
pv.setLayoutParams(lp);
pv.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
if (ic() == null && !transOn) return;
commitOut(p);
lastCommitted = p;
lastCommitAt = android.os.SystemClock.uptimeMillis();
showingAssoc = false;
refreshCandidates();
}
});
syllList.addView(pv);
}
return;
}
// 打字中左列恒显示:某段凑不出音节时(如 44/99)列里可以为空,但列位不撤——
// 列一撤键阵就横向跳动,这正是用户反复报的"有的时候布局会变"问题
syllColumnBox.setVisibility(View.VISIBLE);
syllList.removeAllViews();
String seg = PinyinEngine.currentSegment(composing.toString());
if (seg.length() == 0) {
// 刚锁完一段:若锁的是英文字母(点 p 把 7 锁成 p),列里继续摆这个键的全部
// 字母,还能改主意(讯飞同款:点完字母列不撤)——点别的字母就把锁换掉;
// 锁的是拼音音节则不摆(中文老规矩,列空着等下一个数字)
syncSegLocks();
String[] parts = composing.toString().split("'", -1);
int li = parts.length - 2; // 末尾空段的前一段=刚锁的那段
if (li >= 0 && li < segLocks.size() && li < segLockIsLetter.size()
&& segLockIsLetter.get(li)) {
String lk = segLocks.get(li);
if (lk != null && lk.length() == 1 && parts[li].length() == 1) {
String letters = PinyinEngine.t9LetterGroup(parts[li].charAt(0));
if (letters != null) {
for (int i2 = 0; i2 < letters.length(); i2++) {
final char ch = letters.charAt(i2);
final int lockIdx = li;
TextView tv = new TextView(this);
tv.setText(String.valueOf(ch));
tv.setTextColor(ch == lk.charAt(0) ? C_PINKTEXT : C_TEXT);
tv.setTextSize(15);
tv.setGravity(Gravity.CENTER);
tv.setSingleLine(true);
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(52));
lp.topMargin = dp(5);
tv.setLayoutParams(lp);
tv.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
segLocks.set(lockIdx, String.valueOf(ch)); // 换锁:这一段改读这个字母
segLockFresh = true;
refreshCandidates();
}
});
syllList.addView(tv);
}
return;
}
}
}
}
if (!engineReady || !engine.t9ColumnVisible(composing.toString())) return;
for (final PinyinEngine.SegOption o : engine.t9SegOptions(seg, fuzzyMask)) {
TextView tv = new TextView(this);
tv.setText(o.syllable);
tv.setTextColor(C_TEXT);
tv.setTextSize(15); // 列收窄后 5 字母音节(zhang/shang)也放得下
tv.setGravity(Gravity.CENTER);
tv.setSingleLine(true);
// 条目高 48dp + 上距 5dp,与旁边按键行(48dp 行高、行距 5dp)逐行对齐
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
LinearLayout.LayoutParams.MATCH_PARENT, kh(52));
lp.topMargin = dp(5);
tv.setLayoutParams(lp);
tv.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) { onSyllableLock(o);}
});
syllList.addView(tv);
}
}

/** 点拼音列中的裸字母:进入/续选当前段的字母模式(段不关闭,字母逐个攒) */
/**
 * 点拼音列中的音节:把当前段在该音节后关闭(插入分词符,与手动分词同一套分段状态),
 * 并记下锁定音节——候选栏随即按锁定拼音给词,组合显示区该段按锁定音节显示。
 */
private void onSyllableLock(PinyinEngine.SegOption o) {
// 裸字母项与音节项走同一套锁定:点 p 就把这一段锁成 p 并关闭,和点音节一样。
// 英文与中文的区别只在最后一步:中文点候选上屏,英文不点候选、按回车直出字母
// 预览项:音节比当前段长,先把缺的数字补进 composing(等于替用户按完这个音节),再走锁定
String segNow = PinyinEngine.currentSegment(composing.toString());
if (o.digits > segNow.length()) {
String t9 = PinyinEngine.toT9(o.syllable);
composing.append(t9.substring(segNow.length()));
}
String comp = composing.toString();
int segStart = comp.lastIndexOf('\'') + 1;
int insertAt = segStart + o.digits;
if (insertAt > comp.length()) return;
syncSegLocks();
segLocks.set(segLocks.size() - 1, o.syllable); // 当前(最后)段被锁定关闭
segLockIsLetter.set(segLockIsLetter.size() - 1, o.letter); // 字母锁/音节锁分开记
composing.insert(insertAt, '\'');
segLocks.add(null); // 新的当前段,未锁定
segLockIsLetter.add(false);
segLockFresh = true; // 刚锁完段:下一次删除先撤销这次分词,不删数字(用户定模式)
refreshCandidates();
}

/** T9 组合显示:已关闭段中有锁定音节的按锁定音节显示,其余段走引擎贪心解读 */
private String buildT9Display() {
String[] segs = composing.toString().split("'", -1);
StringBuilder sb = new StringBuilder();
for (int i = 0; i < segs.length; i++) {
if (segs[i].length() == 0) continue;
String lock = (i < segs.length - 1 && i < segLocks.size()) ? segLocks.get(i) : null;
String part;
if (lock != null) part = lock;
else part = engine.interpretT9(segs[i], fuzzyMask);
if (part == null || part.length() == 0) continue;
if (sb.length() > 0) sb.append('\'');
sb.append(part);
}
return sb.toString();
}

/** 光标处是否句首:前面为空,或(跳过空格后)以句末标点/换行结尾 */
private boolean isSentenceStart() {
if (transOn) {
int i = transSrc.length() - 1;
while (i >= 0 && transSrc.charAt(i) == ' ') i--;
if (i < 0) return true;
char c = transSrc.charAt(i);
return c == '.' || c == '!' || c == '?' || c == '\n'
|| c == '。' || c == '！' || c == '？';
}
InputConnection ic = ic();
if (ic == null) return false;
CharSequence t = ic.getTextBeforeCursor(16, 0);
if (t == null) return true;
int i = t.length() - 1;
while (i >= 0 && t.charAt(i) == ' ') i--;
if (i < 0) return true;
char c = t.charAt(i);
return c == '.' || c == '!' || c == '?' || c == '\n'
|| c == '。' || c == '！' || c == '？';
}

/** 英文词联想:当前已打字母的整词补全(词表按常用度排序,前缀匹配,最多 24 个) */
private List<String> enCompletions() {
List<String> out = new ArrayList<String>();
if (enWords == null || enBuffer.length() == 0) return out;
String p = enBuffer.toString();
for (String w : enWords) {
if (w.startsWith(p)) {
out.add(w);
if (out.size() >= 24) break;
}
}
return out;
}

/** 提交英文词:句首或大写锁定时首字母大写;trailingSpace 时尾随一个空格 */
private void commitEnWord(String w, boolean trailingSpace) {
enBuffer.setLength(0);
if (ic() == null && !transOn) return;
String out = w;
if (out.length() > 0 && (shiftState > 0 || (enCaps && enBufSentenceStart))) {
out = out.substring(0, 1).toUpperCase() + out.substring(1);
}
commitOut(out + (trailingSpace ? " " : ""));
if (shiftState == 1) {
// 单次大写被这个词用掉了,恢复小写(锁定不撤)
shiftState = 0;
rebuildKeyboard();
}
}

private void flushEnBuffer(boolean space) {
if (enBuffer.length() > 0) commitEnWord(enBuffer.toString(), space);
}

private void onLetter(String ch) {
if (english) {
if (enPredict) {
// 词联想开:字母先进组合区,候选条出整词;句首状态在词开始时定格
if (enBuffer.length() == 0) enBufSentenceStart = isSentenceStart();
enBuffer.append(ch.toLowerCase());
InputConnection ic = ic();
if (ic != null && !transOn) ic.setComposingText(enBuffer.toString(), 1);
refreshCandidates();
return;
}
if (ic() != null || transOn) {
boolean up = shiftState > 0 || (enCaps && isSentenceStart());
commitOut(up ? ch.toUpperCase() : ch);
if (shiftState == 1) {
// 单次大写只管这一个字母,打完立即恢复小写(用户定)
shiftState = 0;
rebuildKeyboard();
}
}
return;
}
if (mode == MODE_SYMBOL) switchMode(modeBeforeSymbol);
composing.append(ch);
refreshCandidates();
}

private void onDigit(String d) {
segLockFresh = false; // 继续打字后,删除恢复普通删拼音(撤销分词只认刚锁完的那一下)
composing.append(d);
refreshCandidatesSoon();
}

private void onSpace() {
flushCandRefresh(); // 先把连打待算的候选刷出来,空格选首词才不会选到旧状态的词
if (mode == MODE_MORSE && morseBuf.length() > 0) {
// 电码模式空格:先把手头的点横解码成字母,不急着上屏候选
decodeMorseLetter();
return;
}
if (mode == MODE_MORSE && morsePunctCands != null && !morsePunctCands.isEmpty()) {
// 标点待选时空格 = 选第一个(英文式)
String first = morsePunctCands.get(0)[0];
morsePunctCands = null;
commitOut(first);
refreshCandidates();
return;
}
if (!english && composing.length() > 0 && !candidateObjs.isEmpty()) {
commitCandidate(candidateObjs.get(0));
return;
}
if (english && enPredict && enBuffer.length() > 0) {
// 英文词联想:空格 = 按已打字母原样成词 + 空格
flushEnBuffer(true);
refreshCandidates();
return;
}
commitOut(" ");
showingAssoc = false;
refreshCandidates();
}

private void onEnter() {
resetLearnChain(); // 回车=一句说完,自造词组词链断开
InputConnection ic = ic();
if (ic == null) return;
if (transOn && composing.length() == 0 && enBuffer.length() == 0
&& morseBuf.length() == 0 && transSrc.length() > 0) {
// 翻译模式回车:译文就绪就上屏译文并清空(保持翻译模式);还没好就立即翻,不把回车发给App
if (transResult != null && transSrc.toString().equals(transResultFor)) {
ic.commitText(transResult, 1);
clearTransBuffer();
} else {
requestTranslateNow();
}
refreshCandidates();
return;
}
if (mode == MODE_MORSE) decodeMorseLetter();
// 九键回车直出拼音字母(用户定):打了数字串或选好了音节、但不选字词时按回车,
// 把当前解读的拼音字母原样上屏(如 94264 -> zhang),不再上屏首选汉字。
// 电码同理(用户报障):敲出的字母(如 ok)按回车直接输出英文原样,
// 不能被首选汉字顶掉——电码里回车不是选词键,选词用空格/点候选
if ((mode == MODE_T9 || mode == MODE_MORSE) && !english && composing.length() > 0) {
String letters = mode == MODE_T9
? buildT9Display().replace("'", "")
: composing.toString();
if (letters.length() > 0) {
commitOut(letters);
composing.setLength(0);
resetSegLocks();
if (mode == MODE_MORSE) {
// 电码的双拼/兼读状态跟着清干净,和会话重置同一套,防残留音节串扰下一轮
spSyllables.clear();
clearSpAlt();
spPending = 0;
}
showingAssoc = false;
refreshCandidates();
return;
}
}
if (!english && composing.length() > 0 && !candidateObjs.isEmpty()) {
commitCandidate(candidateObjs.get(0));
return;
}
if (english && enPredict) flushEnBuffer(false);
composing.setLength(0);
resetSegLocks();
if (transOn && transSrc.length() > 0) { refreshCandidates(); return; }
EditorInfo ei = getCurrentInputEditorInfo();
int act = ei == null ? EditorInfo.IME_ACTION_NONE : ei.imeOptions & EditorInfo.IME_MASK_ACTION;
boolean noEnterAction = ei != null
&& (ei.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0;
if (act == EditorInfo.IME_ACTION_NONE || noEnterAction || !ic.performEditorAction(act)) {
// 没有编辑动作(或动作执行不了)时改发回车键事件:很多聊天框(自绘/WebView 输入框)
// 只认键事件来触发发送,单行框里 commitText("\n") 会被直接吞掉,看着就是"回车发不出去"
long t = android.os.SystemClock.uptimeMillis();
ic.sendKeyEvent(new android.view.KeyEvent(t, t,
android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER, 0));
ic.sendKeyEvent(new android.view.KeyEvent(t, t,
android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER, 0));
}
refreshCandidates();
}

/** 长按回车=换行(用户定):先把手头的组合内容落屏,再直接插入换行,不走发送动作 */
private void onEnterNewline() {
InputConnection ic = ic();
if (ic == null) return;
if (mode == MODE_MORSE) decodeMorseLetter();
if (!english && composing.length() > 0 && !candidateObjs.isEmpty()) {
commitCandidate(candidateObjs.get(0));
} else {
if (english && enPredict) flushEnBuffer(false);
composing.setLength(0);
resetSegLocks();
}
commitOut("\n");
resetLearnChain(); // 换行断链(先落屏的那一词已记进链,断在它之后正好)
refreshCandidates();
}

private void doBackspace() {
flushCandRefresh();
lastBackspaceAt = android.os.SystemClock.uptimeMillis(); // 删除动作一发生,联想立即收起
if (mode == MODE_MORSE) lastMorseActivityAt = lastBackspaceAt; // 电码里删点横也算"输入未稳住"
InputConnection ic = ic();
if (ic == null) return;
if (mode == MODE_MORSE && morsePunctCands != null) {
// 句号待选摆着时退格:先撤掉待选,不删正文
morsePunctCands = null;
refreshCandidates();
return;
}
if (mode == MODE_MORSE && morseBuf.length() > 0) {
// 电码模式退格:先删未解码的点横,删完再删拼音字母
morseBuf.deleteCharAt(morseBuf.length() - 1);
if (morseTimer != null) handler.removeCallbacks(morseTimer);
if (morseBuf.length() > 0) {
// 删除也是"输入未稳住":解码定时器必须顺延——旧逻辑只在删空时取消,
// 没删干净时定时器照旧在敲键后 900ms 触发,把残码提前解码成字母出候选,
// 这正是"没删干净就联想(出拼音)"的真源头。删一下,解码就往后推一个识别间隔
morseTimer = new Runnable() {
public void run() { decodeMorseLetter(); }
};
handler.postDelayed(morseTimer, morseDelay);
}
refreshCandidates();
return;
}
if (mode == MODE_MORSE && morseScheme == 1) {
// 双拼退格:先删待配对的声母键,再按整个音节删
if (spPending != 0) {
spPending = 0;
refreshCandidates();
return;
}
if (!spSyllables.isEmpty()) {
// 退格删末音节:删的正好是某个兼读音节才摘掉那一条,删后面的音节兼读保留(用户定)
int popped = spSyllables.size() - 1;
for (int i = spAltPos.size() - 1; i >= 0; i--) {
if (spAltPos.get(i).intValue() == popped) {
spAltPos.remove(i);
spAltVal.remove(i);
spAltMainL.remove(i);
if (spAltFocus == i) {
spAltFocus = spAltPos.size() - 1;
spAltPrimary = false;
} else if (spAltFocus > i) spAltFocus--;
}
}
spSyllables.remove(popped);
StringBuilder sb = new StringBuilder();
for (String s : spSyllables) sb.append(s);
composing.setLength(0);
composing.append(sb);
refreshCandidates();
return;
}
}
if (english && enPredict && enBuffer.length() > 0) {
// 英文词联想:退格先删组合词里的字母,删空了再落到正文
enBuffer.deleteCharAt(enBuffer.length() - 1);
if (!transOn) {
if (enBuffer.length() == 0) ic.finishComposingText();
else ic.setComposingText(enBuffer.toString(), 1);
}
refreshCandidates();
return;
}
if (composing.length() > 0) {
if (segLockFresh) {
// 撤销分词优先(用户定模式):刚锁完段按删除,先把最近锁定的那段拆开——
// 删掉它的分词符、清掉锁定,数字一个不动;再按删除才开始删拼音。
// 删到下一段边界时同理(尾巴是分词符的那一按也只拆边界),如此交替
segLockFresh = false;
syncSegLocks();
int k = -1;
for (int i = 0; i < segLocks.size(); i++) if (segLocks.get(i) != null) k = i;
if (k >= 0) {
String comp = composing.toString();
int seen = 0, apos = -1;
for (int i = 0; i < comp.length(); i++) {
if (comp.charAt(i) == '\'') {
if (seen == k) { apos = i; break; }
seen++;
}
}
if (apos >= 0) composing.deleteCharAt(apos);
segLocks.set(k, null);
if (k < segLockIsLetter.size()) segLockIsLetter.set(k, false);
syncSegLocks();
refreshCandidates();
return;
}
}
if (composing.charAt(composing.length() - 1) == '\'') {
// 删掉分词符 = 两段合并:被合并掉的那段的锁定随之作废
int idx = segmentCount() - 2;
if (idx >= 0 && idx < segLocks.size()) segLocks.remove(idx);
if (idx >= 0 && idx < segLockIsLetter.size()) segLockIsLetter.remove(idx);
}
composing.deleteCharAt(composing.length() - 1);
refreshCandidates();
} else if (transOn) {
// 翻译模式无组合:删原文最后一个字(按码点删,emoji 不删半个),不碰App里的字
if (transSrc.length() > 0) {
int del = Character.charCount(Character.codePointBefore(transSrc, transSrc.length()));
transSrc.delete(transSrc.length() - del, transSrc.length());
onTransSrcChanged();
}
showingAssoc = false;
refreshCandidates();
} else {
ic.deleteSurroundingText(1, 0);
showingAssoc = false;
refreshCandidates();
}
}

private void commitSymbol(String s) {
haptic(); // 符号格是 TextView,同候选一样在这里震
if (english && enPredict) flushEnBuffer(false); // 先把组合中的英文词落屏,再上符号
if (ic() == null && !transOn) return;
if (!english && composing.length() > 0 && !candidateObjs.isEmpty()) {
commitCandidate(candidateObjs.get(0));
}
commitOut(s);
resetLearnChain(); // 符号/标点上屏断链(先落屏的那一词已记进链)
// 英文自动空格:英文模式下逗号/句号等标点上屏后自动补一个空格
if (english && enAutoSpace && s.length() == 1
&& ",.? !;:".indexOf(s.charAt(0)) >= 0 && s.charAt(0) != ' ') {
commitOut(" ");
}
lastCommitted = s;
lastCommitAt = android.os.SystemClock.uptimeMillis();
showingAssoc = false;
refreshCandidates();
}

/**
 * 上屏一个候选:只切掉它消耗的那段 composing(逐词递进),
 * 剩余拼音留着继续选;切点处紧跟的分词符由 cutComposing 一并消除。
 */
// ===== 用户词频学习(搜狗/讯飞同款:同一个读音下,你常打的字词往前排) =====
// 键 = 全拼+词(同音词各记各的);联想词没有拼音,键就是词本身。存 ime_prefs,重启不丢
private final java.util.HashMap<String, Integer> userFreq =
new java.util.HashMap<String, Integer>();

private String freqKey(PinyinEngine.Cand c) {
return (c.full == null || c.full.length() == 0)
? c.word : c.full + "\u0002" + c.word;
}

private int freqOf(PinyinEngine.Cand c) {
Integer n = userFreq.get(freqKey(c));
return n == null ? 0 : n.intValue();
}

private void learnUserFreq(PinyinEngine.Cand c) {
if (c.word == null || c.word.length() == 0) return;
String k = freqKey(c);
Integer n = userFreq.get(k);
userFreq.put(k, n == null ? 1 : n.intValue() + 1);
saveUserFreq();
}

private void saveUserFreq() {
if (userFreq.size() > 800) { // 只留最常用的 800 条,防无限膨胀
java.util.ArrayList<java.util.Map.Entry<String, Integer>> all =
new java.util.ArrayList<java.util.Map.Entry<String, Integer>>(userFreq.entrySet());
java.util.Collections.sort(all,
new java.util.Comparator<java.util.Map.Entry<String, Integer>>() {
public int compare(java.util.Map.Entry<String, Integer> a,
java.util.Map.Entry<String, Integer> b) {
return b.getValue().intValue() - a.getValue().intValue();
}
});
userFreq.clear();
for (int i = 0; i < 800 && i < all.size(); i++) {
userFreq.put(all.get(i).getKey(), all.get(i).getValue());
}
}
StringBuilder sb = new StringBuilder();
for (java.util.Map.Entry<String, Integer> e : userFreq.entrySet()) {
if (sb.length() > 0) sb.append('\u0001');
sb.append(e.getKey()).append('\u0003').append(e.getValue().intValue());
}
getSharedPreferences("ime_prefs", MODE_PRIVATE).edit()
.putString("user_freq", sb.toString()).apply();
}

private void loadUserFreq(android.content.SharedPreferences sp) {
String s = sp.getString("user_freq", "");
if (s == null || s.length() == 0) return;
for (String e : s.split("\u0001")) {
int i = e.lastIndexOf('\u0003');
if (i > 0) {
try {
userFreq.put(e.substring(0, i), Integer.parseInt(e.substring(i + 1)));
} catch (Exception ex) { /* 坏条目跳过 */ }
}
}
}

// ---------------- 用户自造词(精准路线图第一步) ----------------
// 连续上屏的汉字词攒成一条链,跨段组合(如逐字打的人名)在链里出现满 2 次,
// 就晋升为自造词存下来,下次整词直出;词库里已有的不重复学
private final java.util.ArrayList<String> chainWords = new java.util.ArrayList<String>();
private final java.util.ArrayList<String> chainPys = new java.util.ArrayList<String>();
private long lastChainAt = 0;
private final java.util.ArrayList<String[]> learnedWords = new java.util.ArrayList<String[]>();
private final java.util.HashMap<String, Integer> learnCounts =
new java.util.HashMap<String, Integer>();

private void resetLearnChain() {
chainWords.clear();
chainPys.clear();
}

private static boolean isAllCjk(String s) {
if (s == null || s.length() == 0) return false;
for (int i = 0; i < s.length(); i++) {
char ch = s.charAt(i);
if (ch < 0x4E00 || ch > 0x9FFF) return false;
}
return true;
}

/** 每次选词上屏后喂链:非汉字词/断档超时都断链;链只留最近 8 字 */
private void learnChainAppend(PinyinEngine.Cand c) {
String w = c.word;
String py = (c.full != null && c.full.length() > 0) ? c.full
: (engineReady ? engine.pinyinOf(w) : null);
if (w == null || py == null || !isAllCjk(w)) {
resetLearnChain();
return;
}
long now = android.os.SystemClock.uptimeMillis();
if (now - lastChainAt > 60000) resetLearnChain();
lastChainAt = now;
chainWords.add(w);
chainPys.add(py);
int total = 0;
for (String s : chainWords) total += s.length();
while (total > 8 && chainWords.size() > 1) {
total -= chainWords.get(0).length();
chainWords.remove(0);
chainPys.remove(0);
}
// 跨段后缀(至少 2 段、2~6 字)逐个计次
for (int start = 0; start + 1 < chainWords.size(); start++) {
StringBuilder tw = new StringBuilder(), tp = new StringBuilder();
for (int i = start; i < chainWords.size(); i++) {
tw.append(chainWords.get(i));
tp.append(chainPys.get(i));
}
if (tw.length() >= 2 && tw.length() <= 6) {
bumpLearnCount(tw.toString(), tp.toString());
}
}
}

private void bumpLearnCount(String w, String py) {
String key = w + "\u0003" + py;
Integer n = learnCounts.get(key);
int cnt = n == null ? 1 : n.intValue() + 1;
learnCounts.put(key, cnt);
if (learnCounts.size() > 2000) {
// 防膨胀:优先扔掉只出现过 1 次的候选组合
java.util.Iterator<java.util.Map.Entry<String, Integer>> it =
learnCounts.entrySet().iterator();
while (it.hasNext() && learnCounts.size() > 1500) {
if (it.next().getValue().intValue() <= 1) it.remove();
}
}
if (cnt >= 2) promoteLearnedWord(w, py);
saveLearnData();
}

private void promoteLearnedWord(String w, String py) {
if (engineReady && engine.isDictWord(w, py)) return; // 词库已有,不重复学
for (String[] e : learnedWords) {
if (e[0].equals(w) && e[1].equals(py)) return;
}
learnedWords.add(new String[]{w, py});
if (learnedWords.size() > 500) learnedWords.remove(0); // 上限 500,先学先出
applyLearnedWords();
}

private void applyLearnedWords() {
if (engineReady) engine.setUserWords(learnedWords);
}

private void saveLearnData() {
StringBuilder sb = new StringBuilder();
for (String[] e : learnedWords) {
if (sb.length() > 0) sb.append('\u0001');
sb.append(e[0]).append('\u0003').append(e[1]);
}
StringBuilder sb2 = new StringBuilder();
for (java.util.Map.Entry<String, Integer> e : learnCounts.entrySet()) {
if (sb2.length() > 0) sb2.append('\u0001');
sb2.append(e.getKey()).append('\u0004').append(e.getValue().intValue());
}
getSharedPreferences("ime_prefs", MODE_PRIVATE).edit()
.putString("user_words", sb.toString())
.putString("user_word_counts", sb2.toString()).apply();
}

private void loadLearnData(android.content.SharedPreferences sp) {
learnedWords.clear();
learnCounts.clear();
String s = sp.getString("user_words", "");
if (s != null && s.length() > 0) {
for (String e : s.split("\u0001")) {
int i = e.indexOf('\u0003');
if (i > 0) learnedWords.add(new String[]{e.substring(0, i), e.substring(i + 1)});
}
}
String s2 = sp.getString("user_word_counts", "");
if (s2 != null && s2.length() > 0) {
for (String e : s2.split("\u0001")) {
int i = e.lastIndexOf('\u0004');
if (i > 0) {
try {
learnCounts.put(e.substring(0, i), Integer.parseInt(e.substring(i + 1)));
} catch (Exception ex) { /* 坏条目跳过 */ }
}
}
}
}

/** 把有使用记录的候选往前提:只能越过"用得没它多"的候选,且不许越过匹配等级
 * 更好的(精确匹配永远在模糊前面,这条规矩不因词频破) */
private void applyUserFreqBoost() {
if (userFreq.isEmpty() || candidateObjs.size() < 2) return;
for (int i = 1; i < candidateObjs.size(); i++) {
PinyinEngine.Cand c = candidateObjs.get(i);
int cnt = freqOf(c);
if (cnt <= 0) continue;
int j = i;
while (j > 0) {
PinyinEngine.Cand p = candidateObjs.get(j - 1);
if (p.tier < c.tier) break;
if (freqOf(p) >= cnt) break;
j--;
}
if (j < i) {
candidateObjs.remove(i);
candidateObjs.add(j, c);
}
}
}

private void commitCandidate(PinyinEngine.Cand c) {
segLockFresh = false;
flushCandRefresh();
if (ic() == null && !transOn) return;
haptic(); // 候选是 TextView 没有按键触摸监听,选词时在这里震
commitOut(c.word);
learnUserFreq(c); // 词频学习:选过的字词计数+1,下次同读音下自动靠前
learnChainAppend(c); // 自造词组词链跟着记一笔
lastCommitted = c.word;
lastCommitAt = android.os.SystemClock.uptimeMillis();
String rest = PinyinEngine.cutComposing(composing.toString(), c.consumed);
// 剩余段的读法先保住再切(见 preserveRestReadings):保不住才走旧路重解读
boolean kept = mode == MODE_T9 && preserveRestReadings(c.consumed);
if (!kept) {
composing.setLength(0);
composing.append(rest);
resetSegLocks(); // 旧锁定不再对位;剩余段重新解读
}
syncSegLocks();
if (mode == MODE_MORSE && morseScheme == 1) {
// 兼读跨选词保留:切走前面的音节后各兼读下标跟着平移,兼读音节被选走的摘掉;
// 聚焦的那条若被摘,聚焦退到最后一条还在的
int oldSize = spSyllables.size();
int oldFocus = spAltFocus;
syncSpSyllables();
int cut = oldSize - spSyllables.size();
java.util.ArrayList<Integer> nPos = new java.util.ArrayList<Integer>();
java.util.ArrayList<String> nVal = new java.util.ArrayList<String>();
java.util.ArrayList<String> nMain = new java.util.ArrayList<String>();
int newFocus = -1;
for (int i = 0; i < spAltPos.size(); i++) {
int p2 = spAltPos.get(i) - cut;
if (p2 < 0 || p2 >= spSyllables.size()) continue;
if (!spSyllables.get(p2).equals(spAltMainL.get(i))) continue;
if (i == oldFocus) newFocus = nPos.size();
nPos.add(p2);
nVal.add(spAltVal.get(i));
nMain.add(spAltMainL.get(i));
}
spAltPos = nPos;
spAltVal = nVal;
spAltMainL = nMain;
if (newFocus < 0) {
spAltFocus = spAltPos.size() - 1;
spAltPrimary = false;
} else {
spAltFocus = newFocus;
}
}
refreshCandidates();
resetCandScroll(); // 选完词候选条回正(用户报:滑到后面选了词,新候选还停在原地)
}

/** 部分选词后保住剩余段的读法(用户报:打 wuchu 点了"误",剩下的 cu 被重解读
 * 成 bu——解读靠候选权重,切掉前段后上下文变了,同一串数字就会翻读法)。
 * 同根的问题一并治:用户手动锁好的剩余段读法,旧逻辑 resetSegLocks 也一并扔了。
 * 做法:切之前把整串逐段的解读音节、各自占的数字位、原锁定(含字母锁)都记下来;
 * 切口正好落在音节边界且后面还有音节时,把剩余音节逐个关成锁定段(与在左列
 * 手动锁读音同一套机制),读法和候选过滤都与切之前一致,退格仍可逐段解开;
 * 切口不对界、或解读对不上数字位,就返回 false 维持旧行为,不硬保 */
private boolean preserveRestReadings(int consumed) {
try {
String[] chunks = composing.toString().split("'", -1);
java.util.ArrayList<String> syls = new java.util.ArrayList<String>();
java.util.ArrayList<Integer> spans = new java.util.ArrayList<Integer>();
java.util.ArrayList<Boolean> letters = new java.util.ArrayList<Boolean>();
StringBuilder digitsAll = new StringBuilder();
for (int ci = 0; ci < chunks.length; ci++) {
String chunk = chunks[ci];
digitsAll.append(chunk);
if (chunk.length() == 0) continue;
String lock = (ci < chunks.length - 1 && ci < segLocks.size()) ? segLocks.get(ci) : null;
if (lock != null) {
syls.add(lock);
spans.add(chunk.length());
letters.add(ci < segLockIsLetter.size() && segLockIsLetter.get(ci));
continue;
}
String interp = engine.interpretT9(chunk, fuzzyMask);
if (interp == null || interp.length() == 0) return false;
int cur = 0;
for (String s : interp.split("'", -1)) {
if (s.length() == 0) return false;
String t = PinyinEngine.toT9(s);
int span;
if (t.length() > 0 && chunk.startsWith(t, cur)) {
span = t.length();
} else {
String ct = PinyinEngine.toT9(PinyinEngine.canon(s, fuzzyMask));
if (ct.length() > 0 && chunk.startsWith(ct, cur)) span = ct.length();
else return false;
}
syls.add(s);
spans.add(span);
letters.add(false);
cur += span;
}
if (cur != chunk.length()) return false;
}
int acc = 0, m = 0;
while (m < syls.size() && acc < consumed) { acc += spans.get(m); m++; }
if (acc != consumed || m >= syls.size()) return false;
String digits = digitsAll.toString();
StringBuilder nc = new StringBuilder();
int pos = consumed;
for (int i = m; i < syls.size(); i++) {
if (nc.length() > 0) nc.append('\'');
nc.append(digits, pos, pos + spans.get(i));
pos += spans.get(i);
}
nc.append('\''); // 剩余段全部关成锁定段,末尾留一个空段接着打
composing.setLength(0);
composing.append(nc);
segLocks.clear();
segLockIsLetter.clear();
for (int i = m; i < syls.size(); i++) {
segLocks.add(syls.get(i));
segLockIsLetter.add(letters.get(i));
}
segLocks.add(null);
segLockIsLetter.add(false);
return true;
} catch (Exception e) {
return false;
}
}

/** 候选条横滚回正:选词后新候选从头显示(post 等新内容布局完再归零,免得被布局顶回去) */
private void resetCandScroll() {
if (candScroll == null) return;
candScroll.post(new Runnable() {
public void run() { if (candScroll != null) candScroll.scrollTo(0, 0); }
});
}

private void refreshCandidates() {
if (candidateRow == null) return;
candidateObjs = new ArrayList<PinyinEngine.Cand>();
showingAssoc = false;
if (composingView != null) {
String show = "";
altBoxStart = -1; // 蓝框默认不显示,双拼兼读分支里命中聚焦灰字才赋值
altBoxEnd = -1;
CharSequence showSeq = null; // 双拼兼读提示时用带灰字的 Spannable 替换纯文本
if (english && enPredict) {
show = enBuffer.toString();
} else if (mode == MODE_MORSE) {
// 电码模式:已拼拼音 + 待配对的双拼声母键 + 正在敲的点横
if (morseScheme == 1 && !spSyllables.isEmpty()) {
show = engine.syllabify(composing.toString()).replace(' ', '\'');
} else {
// 全拼电码也要自动分词显示(用户报:zesabi 糊成一团不分词):按音节切开、
// 隔音符连接,与九宫格显示口径一致;已有手动分词符的段各自切,切不动的原样显示
String[] parts = composing.toString().split("'", -1);
StringBuilder sb2 = new StringBuilder();
for (int i = 0; i < parts.length; i++) {
if (i > 0) sb2.append('\'');
if (parts[i].length() > 0) {
sb2.append(engine.syllabify(parts[i]).replace(' ', '\''));
}
}
show = sb2.toString();
}
if (morseScheme == 1 && spPending != 0) show += spPending;
if (morseScheme == 1 && spPending == 0 && altComposing() != null) {
// 兼读显示(用户定):主串里有兼读的音节单独变蓝(可点聚焦),不许整行变灰;
// 后面把每个兼读音节单独摆成灰字,用空格拉开间距——不用分词符连成整串
// (一句里有多个可选时一串 ' 连着分不清谁是谁)。聚焦的那条带蓝框;
// 点蓝字/灰字=聚焦到那条,点已聚焦的灰字=融合候选切换成那条兼读优先
StringBuilder fb = new StringBuilder(show);
java.util.ArrayList<int[]> toks = new java.util.ArrayList<int[]>();
for (int i = 0; i < spAltPos.size(); i++) {
fb.append("   ");
int t0 = fb.length();
fb.append(spAltVal.get(i));
toks.add(new int[]{t0, fb.length(), i});
}
android.text.SpannableString ss = new android.text.SpannableString(fb.toString());
final int BLUE = Color.parseColor("#5b9dff");
for (int i = 0; i < spAltPos.size(); i++) {
int[] r = sylRange(show, spAltPos.get(i));
if (r == null) continue;
ss.setSpan(new android.text.style.ForegroundColorSpan(BLUE),
r[0], r[1], android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
final int fi = i;
ss.setSpan(clickSpan(new Runnable() {
public void run() {
spAltFocus = fi;
spAltPrimary = false;
refreshCandidates();
}
}), r[0], r[1], android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
}
for (int[] tk : toks) {
final int fi = tk[2];
boolean active = fi == spAltFocus && spAltPrimary;
if (!active) {
ss.setSpan(new android.text.style.ForegroundColorSpan(
Color.parseColor("#9a9ac0")), tk[0], tk[1],
android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
}
if (fi == spAltFocus) {
altBoxStart = tk[0]; // 蓝框改由浮层 View 画(见 positionAltBox)
altBoxEnd = tk[1];
}
ss.setSpan(clickSpan(new Runnable() {
public void run() {
if (spAltFocus == fi) {
spAltPrimary = !spAltPrimary;
} else {
spAltFocus = fi;
spAltPrimary = false;
}
refreshCandidates();
}
}), tk[0], tk[1], android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
}
showSeq = ss;
}
// 正在敲的点横不在这行小字显示了:候选行会把它放大显示(见 refreshCandidates
// 里的电码大字分支),解码成字母后字母回到这行、恢复正常大小
} else if (composing.length() > 0) {
// T9 显示拼音解读(如 ni hao,锁定段按锁定音节),不显示原始数字串;26 键显示原始拼音
show = (mode == MODE_T9 && !english)
? buildT9Display()
: composing.toString();
}
composingView.setText(showSeq != null ? showSeq : show);
// 拼音行常驻占位(空时 INVISIBLE 不撤高度),键盘总高恒定不弹跳
composingView.setVisibility(show.length() > 0 ? View.VISIBLE : View.INVISIBLE);
composingView.post(new Runnable() {
public void run() { positionAltBox(); } // 等文字布局完再贴蓝框
});
if (composingScroll != null && mode == MODE_MORSE && morseScheme == 1
&& show.length() > 0) {
// 双拼打字时拼音行自动跟到最右,最新音节和灰字串不用手滑就能看见
composingScroll.post(new Runnable() {
public void run() { composingScroll.fullScroll(View.FOCUS_RIGHT); }
});
}
}
if (!english && engineReady) {
if (composing.length() > 0) {
if (mode == MODE_T9) {
String lock0 = firstSegLock();
if (lock0 != null && segLockIsLetter.size() > 0
&& Boolean.TRUE.equals(segLockIsLetter.get(0))) {
lock0 = null; // 第一段锁的是字母(拼英文用),不按拼音过滤候选
}
candidateObjs = lock0 != null
? engine.queryT9Locked(composing.toString(), fuzzyMask, lock0)
: engine.queryT9(composing.toString(), fuzzyMask);
}
else candidateObjs = engine.query(composing.toString(), fuzzyMask);
if (mode == MODE_MORSE && morseScheme == 1 && altComposing() != null) {
// 融合候选(去重,不设总量上限):默认主读在前、兼读附后;
// 点过组合区的兼读拼音(spAltPrimary)则兼读在前、主读附后。
// 兼读候选的 consumed 是按兼读串量的,选词要切的是主读串:
// 覆盖到兼读音节的候选先把 consumed 换算回主读串长度,免得切过头
String altStr = altComposing();
int fp = altFocusPos();
int altPrefix = 0;
for (int i = 0; i < fp; i++) altPrefix += spSyllables.get(i).length();
int altDelta = spAltVal.get(spAltFocus).length()
- spAltMainL.get(spAltFocus).length();
java.util.List<PinyinEngine.Cand> altObjs = new java.util.ArrayList<PinyinEngine.Cand>();
for (PinyinEngine.Cand c0 : engine.query(altStr, fuzzyMask)) {
int cons = c0.consumed > altPrefix ? c0.consumed - altDelta : c0.consumed;
altObjs.add(cons == c0.consumed ? c0
: new PinyinEngine.Cand(c0.word, c0.tier, c0.weight, cons, c0.full));
}
java.util.HashSet<String> seen = new java.util.HashSet<String>();
if (spAltPrimary) {
java.util.List<PinyinEngine.Cand> mainObjs = candidateObjs;
candidateObjs = altObjs;
for (PinyinEngine.Cand c0 : candidateObjs) seen.add(c0.word);
for (PinyinEngine.Cand c0 : mainObjs) {
if (seen.add(c0.word)) candidateObjs.add(c0);
}
} else {
for (PinyinEngine.Cand c0 : candidateObjs) seen.add(c0.word);
for (PinyinEngine.Cand c0 : altObjs) {
if (seen.add(c0.word)) candidateObjs.add(c0);
}
}
}
} else if (assocOn && lastCommitted != null && lastCommitAt > lastBackspaceAt) {
// 电码模式(用户定):联想须等输入稳住——点横没敲完、刚删完点横时都不出,
// 距最后一次电码活动满 morseAssocDelay(默认 4 秒,每次敲/删都重新计时)才出;
// 到期自动补刷,不用再敲键唤它
long sinceAct = android.os.SystemClock.uptimeMillis() - lastMorseActivityAt;
boolean morseSettled = mode != MODE_MORSE || (morseBuf.length() == 0
&& sinceAct >= morseAssocDelay);
if (!morseSettled) {
if (morseAssocTimer != null) handler.removeCallbacks(morseAssocTimer);
morseAssocTimer = new Runnable() {
public void run() { refreshCandidates(); }
};
// 按剩余时间唤醒(不是整段重延),免得临界点附近的刷新把等待拖成两倍
handler.postDelayed(morseAssocTimer, Math.max(50, morseAssocDelay - sinceAct));
} else {
for (String w : engine.associate(lastCommitted)) {
candidateObjs.add(new PinyinEngine.Cand(w, 0, 0));
}
showingAssoc = !candidateObjs.isEmpty();
}
}
}
if (candExpandBtn != null) {
// 展开箭头只在有候选时出现;候选没了面板自动收起
if (candExpanded && candidateObjs.isEmpty()) {
candExpanded = false;
candExpandBtn.setText("▼");
rebuildKeyboard();
}
candExpandBtn.setVisibility(candidateObjs.isEmpty() || candExpanded ? View.GONE : View.VISIBLE); // 展开后收起有面板里的"返回"键,这个箭头与它重复,展开时隐藏(用户定)
}
applyUserFreqBoost(); // 渲染前按用户词频把常用字词往前提(不跨匹配等级)
if (candExpanded) refreshPanelGrid(); // 面板展开中:网格跟着新候选走,别停在旧拼音上
candidateRow.removeAllViews();
if (english && enPredict && enBuffer.length() > 0) {
// 英文词联想候选:点词上屏整词并带一个空格
for (final String w : enCompletions()) {
TextView tv = new TextView(this);
tv.setText(w);
tv.setTextColor(C_TEXT);
tv.setTextSize(20);
tv.setSingleLine(true);
tv.setGravity(Gravity.CENTER);
tv.setPadding(dp(13), dp(4), dp(13), dp(4));
tv.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
commitEnWord(w, true);
refreshCandidates();
resetCandScroll(); // 英文选词同样回正
}
});
candidateRow.addView(tv);
}
refreshSyllableColumn();
return;
}
if (mode == MODE_MORSE && morseBuf.length() > 0) {
// 电码输入中:候选行没别的可显示,整行让给大号点横(用户定)——
// 敲的时候电码做大看得清,停顿解码成字母后自动变回正常候选行
TextView big = new TextView(this);
big.setText(morseDisplay());
big.setTextColor(C_PINKTEXT);
big.setTextSize(27);
big.setSingleLine(true);
big.setGravity(Gravity.CENTER_VERTICAL);
big.setPadding(dp(12), 0, dp(12), 0);
candidateRow.addView(big);
if (candExpandBtn != null) candExpandBtn.setVisibility(View.GONE);
refreshSyllableColumn();
return;
}
if (mode == MODE_MORSE && morsePunctCands != null && !morsePunctCands.isEmpty()) {
// 句号电码待选:候选行摆 . 和 。两个句号,点哪个上哪个;空格选第一个
for (final String[] entry : morsePunctCands) {
final String pc = entry[0];
TextView tv = new TextView(this);
// 括号标注中英(用户定):.（英文）/ 。（中文）,标注小一号灰字,上屏只上符号本身
String anno = "（" + entry[1] + "）";
android.text.SpannableString ss = new android.text.SpannableString(pc + anno);
ss.setSpan(new android.text.style.RelativeSizeSpan(0.65f), pc.length(),
pc.length() + anno.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
ss.setSpan(new android.text.style.ForegroundColorSpan(
Color.parseColor("#9a9ac0")), pc.length(),
pc.length() + anno.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
tv.setText(ss);
tv.setTextColor(C_TEXT);
tv.setTextSize(21);
tv.setSingleLine(true);
tv.setGravity(Gravity.CENTER);
tv.setPadding(dp(18), dp(4), dp(18), dp(4));
tv.setOnClickListener(new View.OnClickListener() {
public void onClick(View v) {
morsePunctCands = null;
commitOut(pc);
refreshCandidates();
}
});
candidateRow.addView(tv);
}
if (candExpandBtn != null) candExpandBtn.setVisibility(View.GONE);
refreshSyllableColumn();
return;
}
candRendered = 0;
appendCandChunk();
if (candidateObjs.isEmpty() && composing.length() > 0 && !english) {
TextView tv = new TextView(this);
tv.setText("无候选");
tv.setTextColor(C_PINKTEXT);
tv.setTextSize(16);
tv.setPadding(dp(10), dp(4), dp(10), dp(4));
candidateRow.addView(tv);
}
refreshSyllableColumn();
}
}

package com.example.pinyinime;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * 词库下载前台服务:状态栏带进度条的通知 + 部分唤醒锁,熄屏/切应用都不会
 * 中断下载与合并(用户要求)。结果写 ime_prefs(lex_dl_result),设置页
 * onResume 时读出来提示;lex_dl_running 标记防重复启动。
 */
public class LexiconDownloadService extends Service {
private static final String CH_ID = "lex_download";
private static final int NOTI_ID = 41;
private static volatile boolean running = false;
private PowerManager.WakeLock wakeLock;
private long lastNotiMs = 0;
private String stageText = "准备下载词库…";

public IBinder onBind(Intent intent) { return null; }

public static boolean isRunning() { return running; }

private NotificationManager nm() {
return (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
}

private void createChannel() {
if (Build.VERSION.SDK_INT >= 26) {
NotificationChannel ch = new NotificationChannel(CH_ID, "词库更新",
NotificationManager.IMPORTANCE_LOW);
ch.setDescription("词库下载进度");
nm().createNotificationChannel(ch);
}
}

private Notification buildNoti(String text, int pct) {
Intent open = new Intent(this, MainActivity.class);
open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
int pflags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
PendingIntent pi = PendingIntent.getActivity(this, 0, open, pflags);
Notification.Builder b = Build.VERSION.SDK_INT >= 26
? new Notification.Builder(this, CH_ID)
: new Notification.Builder(this);
b.setSmallIcon(android.R.drawable.stat_sys_download)
.setContentTitle("拼音输入法 · 词库更新")
.setContentText(text)
.setContentIntent(pi)
.setOngoing(pct >= 0)
.setOnlyAlertOnce(true);
if (pct >= 0) b.setProgress(100, pct, false);
else b.setProgress(0, 0, true);
return b.build();
}

private void updateNoti(String text, int pct, boolean force) {
long now = System.currentTimeMillis();
if (!force && now - lastNotiMs < 500) return; // 通知刷新节流,免得刷太勤被系统限流
lastNotiMs = now;
try { nm().notify(NOTI_ID, buildNoti(text, pct)); } catch (Exception ignored) {}
}

private static String mb(long bytes) {
return String.format(java.util.Locale.CHINA, "%.1f", bytes / 1048576.0);
}

public int onStartCommand(Intent intent, int flags, int startId) {
if (running) return START_NOT_STICKY;
running = true;
createChannel();
final SharedPreferences sp = getSharedPreferences("ime_prefs", MODE_PRIVATE);
sp.edit().putBoolean("lex_dl_running", true)
.putLong("lex_dl_start", System.currentTimeMillis())
.remove("lex_dl_result").apply();
startForeground(NOTI_ID, buildNoti(stageText, -1));
try {
PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pinyinime:lexdl");
wakeLock.setReferenceCounted(false);
wakeLock.acquire(30 * 60 * 1000L); // 最长半小时兜底,正常结束手动释放
} catch (Exception ignored) {}
new Thread(new Runnable() {
public void run() {
boolean ok = false;
String result;
try {
LexiconUpdater.runUpdate(LexiconDownloadService.this,
new LexiconUpdater.Callback() {
public void onProgress(String msg) {
stageText = msg;
updateNoti(msg, -1, true);
}
public void onDone(boolean o, String m) { /* 同步版不用 */ }
},
new LexiconUpdater.BytesListener() {
public void onBytes(int fileIndex, long done, long total) {
String name = fileIndex == 0 ? "基础词库" : "扩展词库";
if (total > 0) {
int pct = (int) (done * 100 / total);
updateNoti(name + " " + mb(done) + "/" + mb(total) + " MB", pct, false);
} else {
updateNoti(name + " 已下载 " + mb(done) + " MB", -1, false);
}
}
});
ok = true;
result = "词库更新完成,下次打开键盘自动生效";
} catch (Exception e) {
result = "更新失败:" + (e.getMessage() == null ? "网络异常" : e.getMessage());
}
sp.edit().putBoolean("lex_dl_running", false)
.putString("lex_dl_result", (ok ? "1|" : "0|") + result)
.putLong("lex_dl_result_time", System.currentTimeMillis()).apply();
try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); }
catch (Exception ignored) {}
wakeLock = null;
running = false;
stopForeground(true);
Notification done = buildDoneNoti(ok, result);
try { nm().notify(NOTI_ID, done); } catch (Exception ignored) {}
stopSelf();
}
}).start();
return START_NOT_STICKY;
}

private Notification buildDoneNoti(boolean ok, String text) {
Intent open = new Intent(this, MainActivity.class);
open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
int pflags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
PendingIntent pi = PendingIntent.getActivity(this, 0, open, pflags);
Notification.Builder b = Build.VERSION.SDK_INT >= 26
? new Notification.Builder(this, CH_ID)
: new Notification.Builder(this);
b.setSmallIcon(ok ? android.R.drawable.stat_sys_download_done
: android.R.drawable.stat_notify_error)
.setContentTitle("拼音输入法 · 词库更新")
.setContentText(text)
.setContentIntent(pi)
.setAutoCancel(true)
.setOngoing(false);
return b.build();
}

public void onDestroy() {
try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); }
catch (Exception ignored) {}
wakeLock = null;
running = false;
super.onDestroy();
}
}

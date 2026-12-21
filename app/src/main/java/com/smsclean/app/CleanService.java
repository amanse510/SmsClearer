package com.smsclean.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Telephony;

import java.util.List;

/**
 * 검색 → 전체 선택 → CSV 백업 → 삭제를 백그라운드에서 한 번에 진행하고,
 * 진행 상황은 상태창(알림)에만 표시합니다.
 */
public class CleanService extends Service {

    /** 화면이 열려 있으면 진행 상황을 함께 보여 주기 위한 연결 고리 */
    public interface Listener {
        void onStatus(String message);
        void onFinished(String resultMessage, int deleted);
    }

    static final String CHANNEL = "cleaning";
    static final String EXTRA_RESTORE = "restore";
    private static final int NOTI_RUNNING = 1001;
    private static final int NOTI_DONE = 1002;

    private static final String X_CUTOFF = "cutoff", X_AD = "ad", X_OTP = "otp", X_DELIVERY = "delivery",
            X_PAYMENT = "payment", X_WEB = "web", X_UNKNOWN = "unknown", X_EX_CONTACTS = "exContacts",
            X_EX_REPLIED = "exReplied", X_ALL = "all";

    private static volatile boolean running;
    private static volatile String lastStatus = "";
    private static volatile Listener listener;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private NotificationManager nm;

    public static boolean isRunning() { return running; }
    public static String lastStatus() { return lastStatus; }
    public static void setListener(Listener l) { listener = l; }

    public static void start(Context context, Rules.Options o) {
        Intent i = new Intent(context, CleanService.class)
                .putExtra(X_CUTOFF, o.cutoffMs)
                .putExtra(X_AD, o.ad).putExtra(X_OTP, o.otp).putExtra(X_DELIVERY, o.delivery)
                .putExtra(X_PAYMENT, o.payment).putExtra(X_WEB, o.web).putExtra(X_UNKNOWN, o.unknown)
                .putExtra(X_EX_CONTACTS, o.excludeContacts).putExtra(X_EX_REPLIED, o.excludeReplied)
                .putExtra(X_ALL, o.all);
        context.startForegroundService(i);
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "문자 정리 진행 상황",
                NotificationManager.IMPORTANCE_LOW));
        startForeground(NOTI_RUNNING, progressNotification("문자 정리 시작…"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);

        if (running || intent == null) return START_NOT_STICKY; // 이미 진행 중이면 무시
        running = true;
        nm.cancel(NOTI_DONE);

        Rules.Options o = new Rules.Options();
        o.cutoffMs = intent.getLongExtra(X_CUTOFF, 0);
        o.ad = intent.getBooleanExtra(X_AD, false);
        o.otp = intent.getBooleanExtra(X_OTP, false);
        o.delivery = intent.getBooleanExtra(X_DELIVERY, false);
        o.payment = intent.getBooleanExtra(X_PAYMENT, false);
        o.web = intent.getBooleanExtra(X_WEB, false);
        o.unknown = intent.getBooleanExtra(X_UNKNOWN, false);
        o.excludeContacts = intent.getBooleanExtra(X_EX_CONTACTS, false);
        o.excludeReplied = intent.getBooleanExtra(X_EX_REPLIED, false);
        o.all = intent.getBooleanExtra(X_ALL, false);

        new Thread(() -> work(o), "clean").start();
        return START_NOT_STICKY;
    }

    private void work(Rules.Options o) {
        String result;
        int deleted = 0;
        try {
            if (!isDefaultSmsApp()) {
                result = "기본 문자 앱이 아니라서 삭제하지 못했어요. 앱을 열어 기본 문자 앱으로 바꾼 뒤 다시 시도해 주세요.";
            } else {
                boolean contacts = checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                        == PackageManager.PERMISSION_GRANTED;
                List<MessageItem> found = new Scanner(this, contacts).scan(o, this::status);
                if (found.isEmpty()) {
                    result = "조건에 맞는 오래된 문자가 없어요.";
                } else {
                    status(found.size() + "개 찾음 · 백업 저장 중…");
                    Cleaner cleaner = new Cleaner(this);
                    String backupPath = null;
                    try {
                        backupPath = cleaner.backup(found);
                    } catch (Exception e) {
                        result = "백업에 실패해서 아무것도 삭제하지 않았어요: " + e.getMessage();
                        finish(result, 0);
                        return;
                    }
                    deleted = cleaner.delete(found, this::status);
                    result = deleted + "개 삭제 완료 · 백업: " + backupPath
                            + (deleted < found.size() ? " (" + (found.size() - deleted) + "개는 지우지 못함)" : "");
                }
            }
        } catch (Exception e) {
            result = "정리 중 오류: " + e.getMessage();
        }
        finish(result, deleted);
    }

    private void status(String s) {
        lastStatus = s;
        nm.notify(NOTI_RUNNING, progressNotification(s));
        ui.post(() -> {
            Listener l = listener;
            if (l != null) l.onStatus(s);
        });
    }

    private void finish(String result, int deleted) {
        lastStatus = result;
        running = false;
        boolean stillDefault = isDefaultSmsApp();
        // 끝났다는 알림은 남겨 두고, 누르면 원래 문자 앱으로 되돌리는 안내가 열리게
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_RESTORE, stillDefault);
        PendingIntent pi = PendingIntent.getActivity(this, 1, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String text = result + (stillDefault ? "\n\n눌러서 원래 문자 앱으로 되돌려 주세요." : "");
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("문자 정리 끝")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true);
        if (stillDefault) {
            b.addAction(new Notification.Action.Builder(null, "원래 문자 앱으로 되돌리기", pi).build());
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        try {
            nm.notify(NOTI_DONE, b.build());
        } catch (SecurityException ignored) {
        }
        final int d = deleted;
        ui.post(() -> {
            Listener l = listener;
            if (l != null) l.onFinished(result, d);
        });
        stopSelf();
    }

    private Notification progressNotification(String text) {
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("문자 정리 중")
                .setContentText(text)
                .setProgress(0, 0, true)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .build();
    }

    private boolean isDefaultSmsApp() {
        RoleManager rm = getSystemService(RoleManager.class);
        if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS)) return rm.isRoleHeld(RoleManager.ROLE_SMS);
        return getPackageName().equals(Telephony.Sms.getDefaultSmsPackage(this));
    }
}

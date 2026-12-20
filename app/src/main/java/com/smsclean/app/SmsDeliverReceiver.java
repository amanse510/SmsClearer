package com.smsclean.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.provider.Telephony;
import android.telephony.SmsMessage;

/**
 * 이 앱이 잠시 기본 문자 앱인 동안 들어오는 일반 문자(SMS)를 문자함에 그대로 저장해서,
 * 원래 문자 앱으로 되돌렸을 때 그 문자가 정상적으로 보이게 합니다.
 */
public class SmsDeliverReceiver extends BroadcastReceiver {

    static final String CHANNEL = "incoming";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Telephony.Sms.Intents.SMS_DELIVER_ACTION.equals(intent.getAction())) return;
        SmsMessage[] parts = Telephony.Sms.Intents.getMessagesFromIntent(intent);
        if (parts == null || parts.length == 0 || parts[0] == null) return;

        StringBuilder body = new StringBuilder();
        for (SmsMessage m : parts) {
            if (m != null && m.getMessageBody() != null) body.append(m.getMessageBody());
        }
        SmsMessage first = parts[0];
        String address = first.getDisplayOriginatingAddress();

        ContentValues v = new ContentValues();
        v.put(Telephony.Sms.ADDRESS, address);
        v.put(Telephony.Sms.BODY, body.toString());
        v.put(Telephony.Sms.DATE, System.currentTimeMillis());
        v.put(Telephony.Sms.DATE_SENT, first.getTimestampMillis());
        v.put(Telephony.Sms.READ, 0);
        v.put(Telephony.Sms.SEEN, 0);
        v.put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX);
        int subId = intent.getIntExtra("subscription", -1);
        if (subId >= 0) v.put(Telephony.Sms.SUBSCRIPTION_ID, subId);
        try {
            context.getContentResolver().insert(Telephony.Sms.Inbox.CONTENT_URI, v);
        } catch (RuntimeException ignored) {
        }

        notify(context, "새 문자: " + address, body.toString());
    }

    static void notify(Context context, String title, String text) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "새 문자 알림",
                NotificationManager.IMPORTANCE_HIGH));
        PendingIntent pi = PendingIntent.getActivity(context, 0,
                new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        try {
            nm.notify((int) (System.currentTimeMillis() & 0x7fffffff), n);
        } catch (SecurityException ignored) {
        }
    }
}

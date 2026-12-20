package com.smsclean.app;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** 기본 문자 앱 요건용 서비스('전화 거절 후 문자 보내기'). 이 앱은 사용하지 않습니다. */
public class RespondService extends Service {
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        stopSelf(startId);
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

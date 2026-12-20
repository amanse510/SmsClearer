package com.smsclean.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 기본 문자 앱 요건을 채우기 위한 수신기입니다.
 * 이 앱은 장문·사진 문자(MMS)를 내려받지 못하므로, 도착했다는 사실만 알려 원래 앱으로 되돌리도록 안내합니다.
 */
public class MmsWapPushReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        SmsDeliverReceiver.notify(context,
                "장문·사진 문자(MMS)가 도착했어요",
                "'문자 정리' 앱은 MMS를 받을 수 없어요. 지금 원래 문자 앱으로 되돌려 주세요. "
                        + "이 문자는 표시되지 않을 수 있으니 필요하면 보낸 사람에게 다시 요청해 주세요.");
    }
}

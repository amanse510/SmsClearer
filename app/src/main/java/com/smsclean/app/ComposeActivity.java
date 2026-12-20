package com.smsclean.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/** 기본 문자 앱 요건용 화면. 이 앱은 문자를 보내지 않으므로 안내 후 메인 화면으로 보냅니다. */
public class ComposeActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Toast.makeText(this, "'문자 정리'는 문자를 보낼 수 없어요. 원래 문자 앱으로 되돌린 뒤 보내 주세요.",
                Toast.LENGTH_LONG).show();
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }
}

package com.smsclean.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.provider.Telephony;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements CleanService.Listener {

    private static final int REQ_PERMS = 1;
    private static final int REQ_ROLE = 2;
    private static final String PREFS = "prefs";
    private static final String KEY_PREV_SMS_APP = "prev_sms_app";

    private static final String[] PERIOD_LABELS = {
            "3개월 넘게 지난 문자", "6개월 넘게 지난 문자", "1년 넘게 지난 문자", "2년 넘게 지난 문자"};
    private static final int[] PERIOD_MONTHS = {3, 6, 12, 24};

    /** 기본 문자 앱 전환 창이 닫힌 뒤 이어서 할 일 */
    private static final int AFTER_ROLE_NONE = 0, AFTER_ROLE_DELETE = 1, AFTER_ROLE_AUTO = 2;
    private int afterRole = AFTER_ROLE_NONE;
    /** 백그라운드 자동 정리를 이 화면에서 시작해 결과를 기다리는 중인지 */
    private boolean waitingAuto;

    /** 화면이 다시 만들어져도 검색 결과를 유지하기 위해 static으로 보관 */
    private static final List<MessageItem> items = new ArrayList<>();

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private View banner;
    private TextView bannerText, summary, status;
    private Button scanButton, selectAllButton, deleteButton;
    private ProgressBar progress;
    private Spinner periodSpinner;
    private CheckBox cbAll, cbAd, cbOtp, cbDelivery, cbPayment, cbWeb, cbUnknown, cbExcludeContacts, cbExcludeReplied, cbAuto;
    private ListView list;
    private ItemAdapter adapter;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        banner = findViewById(R.id.banner);
        bannerText = findViewById(R.id.bannerText);
        summary = findViewById(R.id.summary);
        selectAllButton = findViewById(R.id.selectAllButton);
        deleteButton = findViewById(R.id.deleteButton);
        list = findViewById(R.id.list);

        View header = LayoutInflater.from(this).inflate(R.layout.header_settings, list, false);
        list.addHeaderView(header, null, false);
        periodSpinner = header.findViewById(R.id.periodSpinner);
        cbAll = header.findViewById(R.id.cbAll);
        cbAd = header.findViewById(R.id.cbAd);
        cbOtp = header.findViewById(R.id.cbOtp);
        cbDelivery = header.findViewById(R.id.cbDelivery);
        cbPayment = header.findViewById(R.id.cbPayment);
        cbWeb = header.findViewById(R.id.cbWeb);
        cbUnknown = header.findViewById(R.id.cbUnknown);
        cbExcludeContacts = header.findViewById(R.id.cbExcludeContacts);
        cbExcludeReplied = header.findViewById(R.id.cbExcludeReplied);
        cbAuto = header.findViewById(R.id.cbAuto);
        scanButton = header.findViewById(R.id.scanButton);
        progress = header.findViewById(R.id.progress);
        status = header.findViewById(R.id.status);

        ArrayAdapter<String> pa = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, PERIOD_LABELS);
        pa.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        periodSpinner.setAdapter(pa);
        periodSpinner.setSelection(1); // 기본 6개월

        cbAll.setOnCheckedChangeListener((b, checked) -> {
            for (CheckBox x : new CheckBox[]{cbAd, cbOtp, cbDelivery, cbPayment, cbWeb, cbUnknown,
                    cbExcludeContacts, cbExcludeReplied}) {
                x.setEnabled(!checked);
            }
        });

        adapter = new ItemAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((AdapterView<?> parent, View view, int position, long id) -> {
            Object o = parent.getItemAtPosition(position);
            if (o instanceof MessageItem && !busy) {
                MessageItem m = (MessageItem) o;
                m.selected = !m.selected;
                adapter.notifyDataSetChanged();
                updateSummary();
            }
        });

        scanButton.setOnClickListener(v -> onScanClicked());
        selectAllButton.setOnClickListener(v -> toggleAll());
        deleteButton.setOnClickListener(v -> onDeleteClicked());
        findViewById(R.id.restoreButton).setOnClickListener(v -> restoreDefaultSmsApp());

        updateSummary();

        if (getIntent().getBooleanExtra(CleanService.EXTRA_RESTORE, false)) {
            restoreDefaultSmsApp();
        } else if (savedInstanceState == null && !isDefaultSmsApp()) {
            // 앱을 열면 바로 기본 문자 앱으로 바꾸기 창을 띄웁니다
            afterRole = AFTER_ROLE_NONE;
            requestDefaultSmsRole();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra(CleanService.EXTRA_RESTORE, false)) restoreDefaultSmsApp();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateBanner();
        CleanService.setListener(this);
        if (CleanService.isRunning()) {
            waitingAuto = true;
            setBusy(true, CleanService.lastStatus());
        } else if (waitingAuto) {
            // 화면 밖에 있는 동안 백그라운드 정리가 끝났으면 결과만 보여 줌
            onFinished(CleanService.lastStatus(), 0);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        CleanService.setListener(null);
    }

    // ---------------------------------------------------------------- 백그라운드 자동 정리

    @Override
    public void onStatus(String message) {
        setBusy(true, message);
    }

    @Override
    public void onFinished(String resultMessage, int deleted) {
        waitingAuto = false;
        items.clear();
        adapter.notifyDataSetChanged();
        setBusy(false, resultMessage);
        updateBanner();
        if (isDefaultSmsApp()) askRestore(resultMessage);
    }

    private void startAuto(Rules.Options o) {
        if (o.all) {
            new AlertDialog.Builder(this)
                    .setTitle("기간 지난 문자 전부 삭제")
                    .setMessage("⚠ 가족·지인과 주고받은 대화, 내가 보낸 문자까지 기간이 지난 문자는 모두 지워져요. "
                            + "(잠금한 문자만 남아요)\n\n바로 검색해서 삭제할까요?")
                    .setPositiveButton("삭제 시작", (d, w) -> startAutoConfirmed())
                    .setNegativeButton("취소", null)
                    .show();
        } else {
            startAutoConfirmed();
        }
    }

    private void startAutoConfirmed() {
        if (!isDefaultSmsApp()) {
            afterRole = AFTER_ROLE_AUTO;
            requestDefaultSmsRole();
            return;
        }
        if (CleanService.isRunning()) {
            toast("이미 정리 중이에요. 상태창에서 진행 상황을 확인하세요.");
            return;
        }
        CleanService.start(getApplicationContext(), readOptions());
        waitingAuto = true;
        setBusy(true, "백그라운드에서 정리 중… 상태창에서 진행 상황을 볼 수 있어요.");
        toast("백그라운드에서 정리를 시작했어요. 상태창을 확인하세요.");
        moveTaskToBack(true);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        worker.shutdown();
    }

    // ---------------------------------------------------------------- 검색

    private void onScanClicked() {
        if (busy) return;
        Rules.Options o = readOptions();
        if (!o.anyCategory()) {
            toast("삭제할 문자 종류를 하나 이상 골라 주세요");
            return;
        }
        List<String> need = new ArrayList<>();
        if (!has(Manifest.permission.READ_SMS)) need.add(Manifest.permission.READ_SMS);
        if (o.needsContacts() && !has(Manifest.permission.READ_CONTACTS)) need.add(Manifest.permission.READ_CONTACTS);
        if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) {
            need.add(Manifest.permission.POST_NOTIFICATIONS); // 기본 앱으로 있는 동안 새 문자 알림용
        }
        if (need.isEmpty()) {
            startScanOrAuto(o);
        } else {
            requestPermissions(need.toArray(new String[0]), REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMS) return;
        Rules.Options o = readOptions();
        if (!has(Manifest.permission.READ_SMS)) {
            showPermissionHelp("문자를 읽을 권한이 필요해요.");
            return;
        }
        if (o.needsContacts() && !has(Manifest.permission.READ_CONTACTS)) {
            showPermissionHelp("'연락처에 저장된 사람 제외'나 '연락처에 없는 번호' 옵션을 쓰려면 연락처 권한이 필요해요. "
                    + "권한 없이 쓰려면 두 옵션의 체크를 빼 주세요.");
            return;
        }
        startScanOrAuto(o);
    }

    private void startScanOrAuto(Rules.Options o) {
        if (cbAuto.isChecked()) startAuto(o);
        else startScan(o);
    }

    private void startScan(Rules.Options o) {
        setBusy(true, "검색 준비 중…");
        boolean contacts = has(Manifest.permission.READ_CONTACTS);
        Context app = getApplicationContext();
        worker.execute(() -> {
            try {
                List<MessageItem> found = new Scanner(app, contacts).scan(o, this::postStatus);
                ui.post(() -> {
                    items.clear();
                    items.addAll(found);
                    adapter.notifyDataSetChanged();
                    setBusy(false, found.isEmpty()
                            ? "조건에 맞는 오래된 문자가 없어요 🎉"
                            : found.size() + "개를 찾았어요. 아래 목록에서 남길 문자는 체크를 빼 주세요.");
                    updateSummary();
                    if (!found.isEmpty()) list.smoothScrollToPositionFromTop(1, 0);
                });
            } catch (Exception e) {
                ui.post(() -> setBusy(false, "검색 실패: " + e.getMessage()));
            }
        });
    }

    private Rules.Options readOptions() {
        Rules.Options o = new Rules.Options();
        Calendar cal = Calendar.getInstance();
        int idx = periodSpinner.getSelectedItemPosition();
        if (idx < 0 || idx >= PERIOD_MONTHS.length) idx = 1;
        cal.add(Calendar.MONTH, -PERIOD_MONTHS[idx]);
        o.cutoffMs = cal.getTimeInMillis();
        o.ad = cbAd.isChecked();
        o.otp = cbOtp.isChecked();
        o.delivery = cbDelivery.isChecked();
        o.payment = cbPayment.isChecked();
        o.web = cbWeb.isChecked();
        o.unknown = cbUnknown.isChecked();
        o.excludeContacts = cbExcludeContacts.isChecked();
        o.excludeReplied = cbExcludeReplied.isChecked();
        o.all = cbAll.isChecked();
        return o;
    }

    // ---------------------------------------------------------------- 삭제

    private void onDeleteClicked() {
        if (busy) return;
        int n = selectedItems().size();
        if (n == 0) {
            toast("선택된 문자가 없어요");
            return;
        }
        String msg = "선택한 문자 " + n + "개를 삭제합니다.\n\n"
                + "• 삭제 전에 '다운로드/" + Cleaner.BACKUP_FOLDER + "' 폴더에 CSV 백업을 저장해요.\n"
                + "• 삭제한 문자는 폰에서 되돌릴 수 없어요.";
        if (cbAll.isChecked()) {
            msg = "⚠ 기간 지난 문자 전부 삭제 모드예요.\n가족·지인과 주고받은 대화, 내가 보낸 문자도 모두 지워져요. "
                    + "(잠금한 문자만 남아요)\n\n" + msg;
        }
        if (!isDefaultSmsApp()) {
            msg += "\n• Android에서는 '기본 문자 앱'만 문자를 지울 수 있어서, 다음 화면에서 이 앱을 잠시 기본 문자 앱으로 바꿔 주세요. "
                    + "정리가 끝나면 원래 앱으로 되돌리는 버튼을 바로 보여 드릴게요.";
        }
        new AlertDialog.Builder(this)
                .setTitle("문자 삭제")
                .setMessage(msg)
                .setPositiveButton("삭제", (d, w) -> {
                    if (isDefaultSmsApp()) runDelete();
                    else {
                        afterRole = AFTER_ROLE_DELETE;
                        requestDefaultSmsRole();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void requestDefaultSmsRole() {
        String current = Telephony.Sms.getDefaultSmsPackage(this);
        if (current != null && !current.equals(getPackageName())) {
            prefs().edit().putString(KEY_PREV_SMS_APP, current).apply();
        }
        RoleManager rm = getSystemService(RoleManager.class);
        if (rm == null || !rm.isRoleAvailable(RoleManager.ROLE_SMS)) {
            toast("이 기기에서는 기본 문자 앱을 바꿀 수 없어요");
            return;
        }
        startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_SMS), REQ_ROLE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_ROLE) return;
        updateBanner();
        int next = afterRole;
        afterRole = AFTER_ROLE_NONE;
        if (isDefaultSmsApp()) {
            if (next == AFTER_ROLE_DELETE) runDelete();
            else if (next == AFTER_ROLE_AUTO) startAutoConfirmed();
        } else if (next == AFTER_ROLE_NONE) {
            toast("기본 문자 앱으로 바꾸지 않으면 검색만 되고 삭제는 안 돼요");
        } else {
            new AlertDialog.Builder(this)
                    .setTitle("기본 문자 앱으로 바뀌지 않았어요")
                    .setMessage("기본 문자 앱이 아니면 문자를 지울 수 없어요.\n\n"
                            + "선택 화면이 아예 안 뜬다면: 설정 > 애플리케이션 > 문자 정리 > 오른쪽 위 ⋮ > "
                            + "'제한된 설정 허용'을 누른 뒤 다시 시도해 주세요. (직접 설치한 앱에 Android가 거는 보호 장치예요)")
                    .setPositiveButton("앱 정보 열기", (d, w) -> openAppInfo())
                    .setNegativeButton("닫기", null)
                    .show();
        }
    }

    private void runDelete() {
        List<MessageItem> targets = selectedItems();
        if (targets.isEmpty()) return;
        setBusy(true, "백업 저장 중…");
        Context app = getApplicationContext();
        worker.execute(() -> {
            Cleaner cleaner = new Cleaner(app);
            String path;
            try {
                path = cleaner.backup(targets);
            } catch (Exception e) {
                ui.post(() -> {
                    setBusy(false, "백업에 실패해서 삭제하지 않았어요: " + e.getMessage());
                    askRestore("백업에 실패해서 아무것도 삭제하지 않았어요.");
                });
                return;
            }
            final String backupPath = path;
            final int deleted = cleaner.delete(targets, this::postStatus);
            ui.post(() -> {
                items.removeAll(new HashSet<>(targets));
                adapter.notifyDataSetChanged();
                updateSummary();
                setBusy(false, deleted + "개 삭제 완료");
                askRestore(deleted + "개를 삭제했어요.\n백업: " + backupPath
                        + (deleted < targets.size() ? "\n(" + (targets.size() - deleted) + "개는 지우지 못했어요)" : ""));
            });
        });
    }

    private void askRestore(String message) {
        if (!isDefaultSmsApp()) {
            new AlertDialog.Builder(this).setMessage(message).setPositiveButton("확인", null).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("정리 완료")
                .setMessage(message + "\n\n이제 원래 문자 앱(" + prevAppLabel() + ")을 다시 기본 문자 앱으로 설정해 주세요. "
                        + "그래야 새 문자를 놓치지 않아요.")
                .setCancelable(false)
                .setPositiveButton("되돌리기", (d, w) -> restoreDefaultSmsApp())
                .show();
    }

    // ---------------------------------------------------------------- 기본 문자 앱 되돌리기

    private void restoreDefaultSmsApp() {
        String prev = prefs().getString(KEY_PREV_SMS_APP, null);
        Intent launch = prev == null ? null : getPackageManager().getLaunchIntentForPackage(prev);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("원래 문자 앱으로 되돌리기")
                .setMessage("방법 1) '" + prevAppLabel() + " 열기'를 누르면 그 앱이 기본 앱으로 설정할지 물어봐요.\n\n"
                        + "방법 2) '기본 앱 설정'에서 'SMS 앱' 또는 '문자 앱'을 눌러 " + prevAppLabel() + "을(를) 고르세요.")
                .setNegativeButton("기본 앱 설정", (d, w) -> openDefaultAppsSettings());
        if (launch != null) {
            b.setPositiveButton(prevAppLabel() + " 열기", (d, w) -> {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(launch);
            });
        }
        b.show();
    }

    private void openDefaultAppsSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private void openAppInfo() {
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null)));
    }

    private String prevAppLabel() {
        String prev = prefs().getString(KEY_PREV_SMS_APP, null);
        if (prev == null) return "원래 쓰던 문자 앱";
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(prev, 0);
            return getPackageManager().getApplicationLabel(ai).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return "원래 쓰던 문자 앱";
        }
    }

    private void updateBanner() {
        if (isDefaultSmsApp()) {
            banner.setVisibility(View.VISIBLE);
            bannerText.setText("⚠ 지금 '문자 정리'가 기본 문자 앱이에요. 이 상태에선 장문·사진 문자(MMS)를 받을 수 없으니, "
                    + "정리가 끝나면 꼭 " + prevAppLabel() + "(으)로 되돌려 주세요.");
        } else {
            banner.setVisibility(View.GONE);
        }
    }

    // ---------------------------------------------------------------- 공통

    private boolean isDefaultSmsApp() {
        RoleManager rm = getSystemService(RoleManager.class);
        if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS)) return rm.isRoleHeld(RoleManager.ROLE_SMS);
        return getPackageName().equals(Telephony.Sms.getDefaultSmsPackage(this));
    }

    private List<MessageItem> selectedItems() {
        List<MessageItem> out = new ArrayList<>();
        for (MessageItem m : items) if (m.selected) out.add(m);
        return out;
    }

    private void toggleAll() {
        boolean allSelected = selectedItems().size() == items.size();
        for (MessageItem m : items) m.selected = !allSelected;
        adapter.notifyDataSetChanged();
        updateSummary();
    }

    private void updateSummary() {
        int sel = selectedItems().size();
        summary.setText(items.isEmpty() ? "검색 결과 없음" : sel + " / " + items.size() + "개 선택");
        selectAllButton.setEnabled(!items.isEmpty() && !busy);
        selectAllButton.setText(!items.isEmpty() && sel == items.size() ? "전체 해제" : "전체 선택");
        deleteButton.setEnabled(sel > 0 && !busy);
    }

    private void setBusy(boolean b, String message) {
        busy = b;
        progress.setVisibility(b ? View.VISIBLE : View.GONE);
        scanButton.setEnabled(!b);
        cbAuto.setEnabled(!b);
        status.setText(message);
        updateSummary();
    }

    private void postStatus(String s) {
        ui.post(() -> status.setText(s));
    }

    private void showPermissionHelp(String why) {
        new AlertDialog.Builder(this)
                .setTitle("권한 필요")
                .setMessage(why + "\n\n권한 창이 다시 안 뜨면 앱 정보 > 권한에서 직접 허용해 주세요. "
                        + "'제한된 설정' 안내가 뜨면 앱 정보 오른쪽 위 ⋮ > '제한된 설정 허용'을 먼저 눌러 주세요.")
                .setPositiveButton("앱 정보 열기", (d, w) -> openAppInfo())
                .setNegativeButton("닫기", null)
                .show();
    }

    private boolean has(String perm) {
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    // ---------------------------------------------------------------- 목록

    private class ItemAdapter extends BaseAdapter {
        private final SimpleDateFormat fmt = new SimpleDateFormat("yyyy.MM.dd", Locale.KOREA);

        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView != null ? convertView
                    : LayoutInflater.from(parent.getContext()).inflate(R.layout.item_message, parent, false);
            MessageItem m = items.get(position);
            ((CheckBox) v.findViewById(R.id.check)).setChecked(m.selected);
            String sender = (m.sent ? "보냄→ " : "") + (m.address.isEmpty() ? "(번호 없음)" : m.address);
            ((TextView) v.findViewById(R.id.meta)).setText(
                    "[" + m.category + "] " + sender + " · " + fmt.format(new Date(m.dateMs)) + (m.isMms ? " · MMS" : ""));
            ((TextView) v.findViewById(R.id.body)).setText(m.body.replace('\n', ' ').trim());
            v.setAlpha(m.selected ? 1f : 0.5f);
            return v;
        }
    }
}

package com.smsclean.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Telephony;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 백업(CSV)과 삭제. (백그라운드 스레드에서 호출) */
public class Cleaner {

    public static final String BACKUP_FOLDER = "문자정리백업";
    private static final int CHUNK = 200;

    private final ContentResolver cr;

    public Cleaner(Context context) {
        this.cr = context.getContentResolver();
    }

    /** 다운로드/문자정리백업 폴더에 CSV로 저장하고 파일 이름을 돌려줍니다. 실패 시 예외. */
    public String backup(List<MessageItem> items) throws Exception {
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.KOREA).format(new Date());
        String name = "문자백업_" + stamp + ".csv";

        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "text/csv");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + BACKUP_FOLDER);
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IllegalStateException("백업 파일을 만들 수 없어요");

        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA);
        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF'); // 엑셀에서 한글이 깨지지 않도록 BOM
        sb.append("종류,분류,보낸번호,날짜,내용\n");
        for (MessageItem m : items) {
            sb.append(m.isMms ? "MMS" : "SMS").append(',')
                    .append(csv(m.category)).append(',')
                    .append(csv(m.address)).append(',')
                    .append(fmt.format(new Date(m.dateMs))).append(',')
                    .append(csv(m.body)).append('\n');
        }
        try (OutputStream os = cr.openOutputStream(uri)) {
            if (os == null) throw new IllegalStateException("백업 파일에 쓸 수 없어요");
            os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        return Environment.DIRECTORY_DOWNLOADS + "/" + BACKUP_FOLDER + "/" + name;
    }

    private static String csv(String s) {
        if (s == null) return "";
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    /** 삭제된 개수를 돌려줍니다. 이 앱이 기본 문자 앱일 때만 실제로 지워집니다. */
    public int delete(List<MessageItem> items, Scanner.Progress p) {
        List<Long> sms = new ArrayList<>();
        List<Long> mms = new ArrayList<>();
        for (MessageItem m : items) (m.isMms ? mms : sms).add(m.id);
        int deleted = 0;
        deleted += deleteIds(Telephony.Sms.CONTENT_URI, sms, p, 0, items.size());
        deleted += deleteIds(Uri.parse("content://mms"), mms, p, sms.size(), items.size());
        return deleted;
    }

    private int deleteIds(Uri base, List<Long> ids, Scanner.Progress p, int offset, int total) {
        int deleted = 0;
        for (int i = 0; i < ids.size(); i += CHUNK) {
            List<Long> part = ids.subList(i, Math.min(ids.size(), i + CHUNK));
            StringBuilder where = new StringBuilder("_id IN (");
            for (int j = 0; j < part.size(); j++) {
                if (j > 0) where.append(',');
                where.append(part.get(j));
            }
            where.append(')');
            try {
                deleted += cr.delete(base, where.toString(), null);
            } catch (RuntimeException e) {
                // 일괄 삭제를 지원하지 않는 기기면 한 건씩
                for (Long id : part) {
                    try {
                        deleted += cr.delete(Uri.withAppendedPath(base, String.valueOf(id)), null, null);
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            p.onProgress("삭제 중… " + Math.min(offset + i + part.size(), total) + "/" + total);
        }
        return deleted;
    }
}

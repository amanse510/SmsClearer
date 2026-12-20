package com.smsclean.app;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;
import android.provider.Telephony;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 문자함을 읽어 조건에 맞는 문자를 찾습니다. (백그라운드 스레드에서 호출) */
public class Scanner {

    public interface Progress {
        void onProgress(String message);
    }

    private static final Uri MMS_URI = Uri.parse("content://mms");
    private static final Uri MMS_PART_URI = Uri.parse("content://mms/part");
    private static final int PDU_FROM = 137;
    private static final int PDU_TO = 151;
    private static final int CHARSET_EUC_KR = 38;

    private final Context context;
    private final ContentResolver cr;
    private final boolean canReadContacts;
    private final Map<String, Boolean> contactCache = new HashMap<>();
    private final Set<Long> repliedThreads = new HashSet<>();

    public Scanner(Context context, boolean canReadContacts) {
        this.context = context;
        this.cr = context.getContentResolver();
        this.canReadContacts = canReadContacts;
    }

    public List<MessageItem> scan(Rules.Options o, Progress p) {
        List<MessageItem> out = new ArrayList<>();
        if (o.excludeReplied && !o.all) {
            p.onProgress("내가 답장한 대화 확인 중…");
            loadRepliedThreads();
        }
        p.onProgress("일반 문자(SMS) 확인 중…");
        scanSms(o, out, p);
        p.onProgress("장문·사진 문자(MMS) 확인 중…");
        try {
            scanMms(o, out, p);
        } catch (RuntimeException e) {
            // 일부 기기에서 MMS 저장소 구조가 달라 실패할 수 있음 — SMS 결과는 유지
            p.onProgress("MMS는 이 기기에서 읽지 못했어요 (SMS만 표시)");
        }
        out.sort((a, b) -> Long.compare(b.dateMs, a.dateMs));
        return out;
    }

    // ---------------- SMS ----------------

    private void scanSms(Rules.Options o, List<MessageItem> out, Progress p) {
        String sel = Telephony.Sms.DATE + " < ?"
                + (o.all ? "" : " AND " + Telephony.Sms.TYPE + " = " + Telephony.Sms.MESSAGE_TYPE_INBOX);
        try (Cursor c = cr.query(Telephony.Sms.CONTENT_URI, null, sel,
                new String[]{String.valueOf(o.cutoffMs)}, Telephony.Sms.DATE + " DESC")) {
            if (c == null) return;
            int iId = c.getColumnIndex(Telephony.Sms._ID);
            int iAddr = c.getColumnIndex(Telephony.Sms.ADDRESS);
            int iDate = c.getColumnIndex(Telephony.Sms.DATE);
            int iBody = c.getColumnIndex(Telephony.Sms.BODY);
            int iLocked = c.getColumnIndex(Telephony.Sms.LOCKED);
            int iThread = c.getColumnIndex(Telephony.Sms.THREAD_ID);
            int iType = c.getColumnIndex(Telephony.Sms.TYPE);
            int n = 0;
            while (c.moveToNext()) {
                n++;
                if (n % 500 == 0) p.onProgress("SMS " + n + "개 확인함…");
                if (iLocked >= 0 && c.getInt(iLocked) != 0) continue;
                String addr = iAddr >= 0 ? c.getString(iAddr) : null;
                String body = iBody >= 0 ? c.getString(iBody) : null;
                long thread = iThread >= 0 ? c.getLong(iThread) : -1;
                boolean sent = iType >= 0 && c.getInt(iType) != Telephony.Sms.MESSAGE_TYPE_INBOX;
                add(out, o, c.getLong(iId), false, addr, c.getLong(iDate), body, thread, sent);
            }
        }
    }

    // ---------------- MMS (한국의 장문 LMS·광고 문자 상당수가 여기에 저장됨) ----------------

    private void scanMms(Rules.Options o, List<MessageItem> out, Progress p) {
        // MMS 날짜는 '초' 단위
        String sel = Telephony.Mms.DATE + " < ?"
                + (o.all ? "" : " AND " + Telephony.Mms.MESSAGE_BOX + " = " + Telephony.Mms.MESSAGE_BOX_INBOX);
        List<long[]> rows = new ArrayList<>(); // [id, dateMs, threadId, box]
        Map<Long, String> subjects = new HashMap<>();
        try (Cursor c = cr.query(MMS_URI, null, sel,
                new String[]{String.valueOf(o.cutoffMs / 1000L)}, Telephony.Mms.DATE + " DESC")) {
            if (c == null) return;
            int iId = c.getColumnIndex(Telephony.Mms._ID);
            int iDate = c.getColumnIndex(Telephony.Mms.DATE);
            int iLocked = c.getColumnIndex(Telephony.Mms.LOCKED);
            int iSub = c.getColumnIndex(Telephony.Mms.SUBJECT);
            int iThread = c.getColumnIndex(Telephony.Mms.THREAD_ID);
            int iBox = c.getColumnIndex(Telephony.Mms.MESSAGE_BOX);
            while (c.moveToNext()) {
                if (iLocked >= 0 && c.getInt(iLocked) != 0) continue;
                long id = c.getLong(iId);
                rows.add(new long[]{id, c.getLong(iDate) * 1000L, iThread >= 0 ? c.getLong(iThread) : -1,
                        iBox >= 0 ? c.getInt(iBox) : Telephony.Mms.MESSAGE_BOX_INBOX});
                if (iSub >= 0) {
                    String s = c.getString(iSub);
                    if (s != null) subjects.put(id, fixMojibake(s));
                }
            }
        }
        if (rows.isEmpty()) return;

        Set<Long> wanted = new HashSet<>();
        for (long[] r : rows) wanted.add(r[0]);
        Map<Long, String> texts = loadAllMmsTexts(wanted);

        int n = 0;
        for (long[] r : rows) {
            n++;
            if (n % 200 == 0) p.onProgress("MMS " + n + "/" + rows.size() + "개 확인함…");
            long id = r[0];
            if (!o.all && o.excludeReplied && repliedThreads.contains(r[2])) continue;
            String text = texts.get(id);
            if (text == null && texts.isEmpty()) text = loadMmsTextFor(id); // 일괄 조회가 막힌 기기용
            text = fixMojibake(text);
            String sub = subjects.get(id);
            // 제목이 본문 첫 부분과 같으면 한 번만 표시
            if (sub != null && text != null && text.trim().startsWith(sub.trim())) sub = null;
            String body = (sub != null && !sub.isEmpty() ? sub + "\n" : "") + (text == null ? "" : text);
            boolean sent = r[3] != Telephony.Mms.MESSAGE_BOX_INBOX;
            add(out, o, id, true, loadMmsAddress(id, sent), r[1], body, r[2], sent);
        }
    }

    private Map<Long, String> loadAllMmsTexts(Set<Long> wanted) {
        Map<Long, String> map = new HashMap<>();
        try (Cursor c = cr.query(MMS_PART_URI, null, "ct = 'text/plain'", null, null)) {
            if (c == null) return map;
            while (c.moveToNext()) {
                long mid = c.getLong(c.getColumnIndexOrThrow("mid"));
                if (!wanted.contains(mid)) continue;
                String t = readPartText(c);
                if (t == null) continue;
                String prev = map.get(mid);
                map.put(mid, prev == null ? t : prev + "\n" + t);
            }
        } catch (RuntimeException e) {
            map.clear();
        }
        return map;
    }

    private String loadMmsTextFor(long mmsId) {
        StringBuilder sb = new StringBuilder();
        try (Cursor c = cr.query(Uri.parse("content://mms/" + mmsId + "/part"), null,
                "ct = 'text/plain'", null, null)) {
            if (c == null) return null;
            while (c.moveToNext()) {
                String t = readPartText(c);
                if (t != null) sb.append(t).append('\n');
            }
        } catch (RuntimeException ignored) {
        }
        return sb.toString();
    }

    private String readPartText(Cursor c) {
        int iText = c.getColumnIndex("text");
        String t = iText >= 0 ? c.getString(iText) : null;
        if (t != null) return t;
        int iData = c.getColumnIndex("_data");
        if (iData < 0 || c.getString(iData) == null) return null;
        long partId = c.getLong(c.getColumnIndexOrThrow("_id"));
        int iCs = c.getColumnIndex("chset");
        Charset cs = (iCs >= 0 && c.getInt(iCs) == CHARSET_EUC_KR)
                ? Charset.forName("EUC-KR") : StandardCharsets.UTF_8;
        try (InputStream in = cr.openInputStream(Uri.parse("content://mms/part/" + partId))) {
            if (in == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int r;
            while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
            return new String(bos.toByteArray(), cs);
        } catch (Exception e) {
            return null;
        }
    }

    /** 받은 MMS는 보낸 사람(FROM), 보낸 MMS는 받는 사람(TO) 번호 */
    private String loadMmsAddress(long mmsId, boolean sent) {
        try (Cursor c = cr.query(Uri.parse("content://mms/" + mmsId + "/addr"),
                new String[]{"address"}, "type = " + (sent ? PDU_TO : PDU_FROM), null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (RuntimeException ignored) {
        }
        return "";
    }

    // ---------------- 공통 ----------------

    private void add(List<MessageItem> out, Rules.Options o, long id, boolean isMms,
                     String addr, long dateMs, String body, long threadId, boolean sent) {
        if (o.all) {
            MessageItem m = new MessageItem(id, isMms, addr, dateMs, body, Rules.ALL);
            m.sent = sent;
            out.add(m);
            return;
        }
        if (o.excludeReplied && threadId >= 0 && repliedThreads.contains(threadId)) return;
        boolean contact = o.needsContacts() && isContact(addr);
        if (o.excludeContacts && contact) return;
        String cat = Rules.classify(body, contact, Rules.isPersonalMobile(addr), o);
        if (cat != null) out.add(new MessageItem(id, isMms, addr, dateMs, body, cat));
    }

    /** 내가 한 번이라도 보낸 문자가 있는 대화방 = 실제로 주고받은 대화 */
    private void loadRepliedThreads() {
        collectThreads(Telephony.Sms.CONTENT_URI, Telephony.Sms.TYPE + " = " + Telephony.Sms.MESSAGE_TYPE_SENT);
        collectThreads(MMS_URI, Telephony.Mms.MESSAGE_BOX + " = " + Telephony.Mms.MESSAGE_BOX_SENT);
    }

    private void collectThreads(Uri uri, String selection) {
        try (Cursor c = cr.query(uri, new String[]{"thread_id"}, selection, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) repliedThreads.add(c.getLong(0));
        } catch (RuntimeException ignored) {
        }
    }

    // Windows-1252로 잘못 풀린 UTF-8 글자(예: "íŒ" 같은 깨진 글자)를 되살립니다.
    private static final char[] CP1252_80_9F = {
            '\u20AC', 0, '\u201A', '\u0192', '\u201E', '\u2026', '\u2020', '\u2021',
            '\u02C6', '\u2030', '\u0160', '\u2039', '\u0152', 0, '\u017D', 0,
            0, '\u2018', '\u2019', '\u201C', '\u201D', '\u2022', '\u2013', '\u2014',
            '\u02DC', '\u2122', '\u0161', '\u203A', '\u0153', 0, '\u017E', '\u0178'};

    static String fixMojibake(String s) {
        if (s == null || s.isEmpty()) return s;
        byte[] b = new byte[s.length()];
        boolean high = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            int v = -1;
            if (ch <= 0xFF) {
                v = ch;
            } else {
                for (int k = 0; k < CP1252_80_9F.length; k++) {
                    if (CP1252_80_9F[k] == ch) { v = 0x80 + k; break; }
                }
            }
            if (v < 0) return s; // 한글 등 정상 글자가 섞여 있으면 손대지 않음
            if (v >= 0x80) high = true;
            b[i] = (byte) v;
        }
        if (!high) return s;
        String u = new String(b, StandardCharsets.UTF_8);
        if (u.indexOf('\uFFFD') < 0) return u;
        try {
            String k = new String(b, Charset.forName("EUC-KR"));
            if (k.indexOf('\uFFFD') < 0) return k;
        } catch (RuntimeException ignored) {
        }
        return s;
    }

    private boolean isContact(String address) {
        if (!canReadContacts || address == null || address.trim().isEmpty()) return false;
        Boolean cached = contactCache.get(address);
        if (cached != null) return cached;
        boolean found = false;
        try (Cursor c = cr.query(
                Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address)),
                new String[]{ContactsContract.PhoneLookup._ID}, null, null, null)) {
            found = c != null && c.getCount() > 0;
        } catch (RuntimeException ignored) {
        }
        contactCache.put(address, found);
        return found;
    }
}

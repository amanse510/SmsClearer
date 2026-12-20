package com.smsclean.app;

import java.util.regex.Pattern;

/**
 * 어떤 문자가 '불필요한 문자'인지 판단하는 규칙.
 * 한국 정보통신망법상 광고 문자는 '(광고)'로 시작하고 무료 수신거부 방법을 적어야 하므로 이를 기준으로 삼습니다.
 */
public final class Rules {
    private Rules() {}

    public static final String AD = "광고";
    public static final String OTP = "인증번호";
    public static final String DELIVERY = "배송";
    public static final String PAYMENT = "결제";
    public static final String WEB = "Web발신";
    public static final String UNKNOWN = "모르는 번호";
    public static final String ALL = "기간 지남";

    private static final int F = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    static final Pattern P_AD = Pattern.compile(
            "[(\\[]\\s*광\\s*고\\s*[)\\]]"
                    + "|무료\\s*(수신)?\\s*거부"
                    + "|수신\\s*거부"
                    + "|080[-.\\s]?\\d{3,4}[-.\\s]?\\d{4}", F);

    static final Pattern P_OTP = Pattern.compile(
            "인증\\s*(번호|코드|문자)"
                    + "|확인\\s*(번호|코드)"
                    + "|보안\\s*(번호|코드)"
                    + "|본인\\s*확인"
                    + "|일회용\\s*비밀번호"
                    + "|verification|passcode|one[- ]?time|\\bOTP\\b|\\bcode\\b", F);

    static final Pattern P_DELIVERY = Pattern.compile(
            "배송|택배|운송장|송장\\s*번호|배달\\s*(완료|예정|출발)|도착\\s*예정|집하|출고", F);

    static final Pattern P_PAYMENT = Pattern.compile(
            "승인|결제|출금|입금|잔액|일시불|할부|체크카드|신용카드|이체|누적", F);

    static final Pattern P_WEB = Pattern.compile("\\[\\s*web\\s*발신\\s*]", F);

    public static class Options {
        public long cutoffMs;
        public boolean ad, otp, delivery, payment, web, unknown;
        public boolean excludeContacts;
        public boolean excludeReplied;
        /** 기간이 지난 문자 전부 (보낸·받은 문자 모두, 잠금 문자만 제외) */
        public boolean all;

        public boolean needsContacts() {
            return !all && (unknown || excludeContacts);
        }

        public boolean anyCategory() {
            return all || ad || otp || delivery || payment || web || unknown;
        }
    }

    /** 010 등 개인 휴대폰 번호인지 */
    public static boolean isPersonalMobile(String address) {
        if (address == null) return false;
        String d = address.replaceAll("[^0-9]", "");
        if (d.startsWith("82")) d = "0" + d.substring(2);
        return d.matches("01[016789]\\d{7,8}");
    }

    /**
     * 해당하는 분류 이름을 돌려줍니다. 해당 없음이면 null.
     * 개인 휴대폰 번호에서 온 일반 대화는 '택배', '결제' 같은 단어가 있어도 배송·결제·인증 알림으로 보지 않습니다.
     */
    public static String classify(String text, boolean isContact, boolean personalMobile, Options o) {
        String t = text == null ? "" : text;
        boolean business = !personalMobile || P_WEB.matcher(t).find();
        if (o.ad && P_AD.matcher(t).find()) return AD;
        if (o.otp && business && P_OTP.matcher(t).find()) return OTP;
        if (o.delivery && business && P_DELIVERY.matcher(t).find()) return DELIVERY;
        if (o.payment && business && P_PAYMENT.matcher(t).find()) return PAYMENT;
        if (o.web && P_WEB.matcher(t).find()) return WEB;
        if (o.unknown && !isContact) return UNKNOWN;
        return null;
    }
}

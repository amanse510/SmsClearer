package com.smsclean.app;

/** 검색된 문자 한 건. */
public class MessageItem {
    public final long id;
    public final boolean isMms;
    public final String address;
    public final long dateMs;
    public final String body;
    public final String category;
    public boolean selected = true;
    /** 내가 보낸 문자인지 */
    public boolean sent;

    public MessageItem(long id, boolean isMms, String address, long dateMs, String body, String category) {
        this.id = id;
        this.isMms = isMms;
        this.address = address == null ? "" : address;
        this.dateMs = dateMs;
        this.body = body == null ? "" : body;
        this.category = category;
    }
}

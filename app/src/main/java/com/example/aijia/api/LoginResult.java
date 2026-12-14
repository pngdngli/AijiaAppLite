package com.example.aijia.api;

/** 扫码登录结果 */
public class LoginResult {
    public enum Type { SUCCESS, WAITING, EXPIRED, ERROR }
    public final Type type;
    public final String phone;
    public final String vssToken;
    public final long vssExpire;
    public final String message;

    private LoginResult(Type type, String phone, String vssToken, long vssExpire, String message) {
        this.type = type;
        this.phone = phone;
        this.vssToken = vssToken;
        this.vssExpire = vssExpire;
        this.message = message;
    }
    public static LoginResult success(String phone, String token, long expire) {
        return new LoginResult(Type.SUCCESS, phone, token, expire, null);
    }
    public static LoginResult waiting(String msg) { return new LoginResult(Type.WAITING, null, null, 0, msg); }
    public static LoginResult expired(String msg) { return new LoginResult(Type.EXPIRED, null, null, 0, msg); }
    public static LoginResult error(String msg) { return new LoginResult(Type.ERROR, null, null, 0, msg); }
    public boolean isSuccess() { return type == Type.SUCCESS; }
}

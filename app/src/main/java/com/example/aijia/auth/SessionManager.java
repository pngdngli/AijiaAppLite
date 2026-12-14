package com.example.aijia.auth;

import android.content.Context;

import com.example.aijia.api.ApiException;
import com.example.aijia.api.Device;
import com.example.aijia.api.LoginResult;
import com.example.aijia.api.YdkjApi;

import org.json.JSONObject;

import java.util.List;

/**
 * 登录会话管理：扫码登录、thirdLogin、凭据保存、token 自动续期。
 * 完全对应源码 YdkjClient 的登录与续期流程。所有方法为同步阻塞，调用方放到后台线程。
 */
public class SessionManager {
    private final CredentialStore store;
    private final YdkjApi api;

    public SessionManager(Context context) {
        store = new CredentialStore(context.getApplicationContext());
        if (store.getDeviceId().isEmpty()) store.setDeviceId(YdkjApi.newDeviceId());
        api = new YdkjApi(store.getDeviceId());
    }

    public CredentialStore credentials() { return store; }
    public YdkjApi api() { return api; }
    public boolean isLoggedIn() { return store.isLoggedIn(); }

    // ---------- 多账号 ----------
    /** 已保存账号（最近使用优先） */
    public List<String> listAccounts() { return store.listAccounts(); }
    /** 当前账号手机号 */
    public String currentAccount() { return store.currentAccount(); }
    /** 切换到指定账号，成功后调用方需刷新设备/回放数据 */
    public boolean switchAccount(String phone) { return store.switchTo(phone); }
    /** 移除账号；返回是否还有剩余账号 */
    public boolean removeAccount(String phone) { return store.removeAccount(phone); }

    /**
     * 加载设备列表，带 token 自愈：
     * 服务端返回 token 失效(1011/1008/401)时，先用 refreshToken 续期再重试一次。
     */
    public List<Device> getDevicesSafe() throws ApiException {
        try {
            return api.getDevices(store.getPhone(), store.getVssToken());
        } catch (ApiException e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("1011") || msg.contains("1008") || msg.contains("401")
                    || msg.contains("TOKEN") || msg.contains("token")) {
                try { forceRefreshVss(); } catch (Exception ignored) {}
                return api.getDevices(store.getPhone(), store.getVssToken());
            }
            throw e;
        }
    }

    /** 强制续期 vssToken（忽略时间阈值） */
    private boolean forceRefreshVss() throws ApiException {
        if (store.getPhone().isEmpty() || store.getRefreshToken().isEmpty()) return false;
        JSONObject resp = api.refreshVssToken(store.getPhone(), store.getRefreshToken(), store.getVssToken());
        int code = resp.optInt("code", -1);
        if (code != 0 && code != 1008) return false;
        JSONObject d = resp.optJSONObject("data");
        if (d == null) return false;
        String tok = d.optString("token");
        if (tok.isEmpty()) return false;
        store.setVssToken(tok);
        String rt = d.optString("refreshToken");
        if (!rt.isEmpty()) store.setRefreshToken(rt);
        long exp = d.optLong("expired", 0);
        store.setVssExpire(exp > 0 ? normalizeMs(exp) : System.currentTimeMillis() + 3 * 86400_000L);
        return true;
    }

    /** 获取二维码，返回 {qrUrl, qrToken} */
    public String[] fetchQrcode() throws ApiException { return api.queryQrcode(); }

    /** 轮询扫码结果；成功时自动完成 thirdLogin 并保存凭据 */
    public LoginResult pollAndFinish(String qrToken) throws ApiException {
        LoginResult r = api.pollLogin(qrToken);
        if (!r.isSuccess()) return r;
        try {
            JSONObject data = api.thirdLogin(r.phone, r.vssToken);
            String sd = data.optString("token");
            String refresh = data.optString("refreshToken");
            long expMs = normalizeMs(data.optLong("expireDate", 0));
            store.saveLogin(
                    r.phone, r.vssToken,
                    r.vssExpire > 0 ? normalizeMs(r.vssExpire) : System.currentTimeMillis() + 3 * 86400_000L,
                    sd, refresh, expMs);
            return LoginResult.success(r.phone, r.vssToken, r.vssExpire);
        } catch (Exception e) {
            // 保存基础登录态，sdToken 续期在后台再试
            store.saveLogin(
                    r.phone, r.vssToken,
                    r.vssExpire > 0 ? normalizeMs(r.vssExpire) : System.currentTimeMillis() + 3 * 86400_000L,
                    store.getSdToken(), store.getRefreshToken(), store.getTokenExpire());
            return LoginResult.success(r.phone, r.vssToken, r.vssExpire);
        }
    }

    /** 启动时的静默续期：临期才续，不需再次扫码 */
    public boolean ensureValid() {
        if (!isLoggedIn()) return false;
        refreshVssIfNeeded();
        refreshSdIfNeeded();
        return isLoggedIn();
    }

    private double hoursLeft(long expireMs) {
        if (expireMs <= 0) return -1.0;
        return (expireMs - System.currentTimeMillis()) / 3_600_000.0;
    }

    private void refreshSdIfNeeded() {
        if (store.getVssToken().isEmpty() || store.getPhone().isEmpty()) return;
        if (hoursLeft(store.getTokenExpire()) > 48) return;
        try {
            JSONObject data = api.thirdLogin(store.getPhone(), store.getVssToken());
            String t = data.optString("token");
            if (!t.isEmpty()) store.setSdToken(t);
            String rt = data.optString("refreshToken");
            if (!rt.isEmpty()) store.setRefreshToken(rt);
            long exp = data.optLong("expireDate", 0);
            if (exp > 0) store.setTokenExpire(normalizeMs(exp));
        } catch (Exception ignored) {}
    }

    private void refreshVssIfNeeded() {
        if (store.getPhone().isEmpty() || store.getRefreshToken().isEmpty()) return;
        if (hoursLeft(store.getVssExpire()) > 6) return;
        try {
            JSONObject resp = api.refreshVssToken(store.getPhone(), store.getRefreshToken(), store.getVssToken());
            if (!"0".equals(resp.optString("code"))) return;
            JSONObject d = resp.optJSONObject("data");
            if (d == null) return;
            String tok = d.optString("token");
            if (tok.isEmpty()) return;
            store.setVssToken(tok);
            String rt = d.optString("refreshToken");
            if (!rt.isEmpty()) store.setRefreshToken(rt);
            long exp = d.optLong("expired", 0);
            store.setVssExpire(exp > 0 ? normalizeMs(exp) : System.currentTimeMillis() + 3 * 86400_000L);
        } catch (Exception ignored) {}
    }

    private long normalizeMs(long exp) {
        return (exp > 0 && exp < 99_999_999_999L) ? exp * 1000 : exp;
    }

    public void logout() { store.clearLogin(); }
}

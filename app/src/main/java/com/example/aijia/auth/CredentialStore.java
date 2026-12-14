package com.example.aijia.auth;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 加密凭据存储（零依赖）：Android Keystore 持有 AES-GCM 密钥，
 * 值加密后以 Base64 存普通 SharedPreferences。等价于 EncryptedSharedPreferences，
 * 是"只登录一次"的核心。
 *
 * 多账号：账号快照列表以加密 JSON 存在同一 prefs 中；对外始终只暴露"当前活动账号"
 * 的固定 key，切换账号时把目标快照写回活动 key，因此 API/播放器/云台等模块无需改动。
 */
public class CredentialStore {
    private static final String PREF = "aijia_secure_prefs_lite";
    private static final String KEY_ALIAS = "aijia_aes_key";
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";

    private static final String KEY_DEVICE_ID = "device_id";
    private static final String KEY_PHONE = "phone";
    private static final String KEY_VSS_TOKEN = "vss_token";
    private static final String KEY_SD_TOKEN = "sd_token";
    private static final String KEY_REFRESH_TOKEN = "refresh_token";
    private static final String KEY_VSS_EXPIRE = "vss_expire";
    private static final String KEY_TOKEN_EXPIRE = "token_expire";
    /** 所有已登录账号的凭据快照（加密 JSON 数组） */
    private static final String KEY_ACCOUNTS = "accounts_json_v1";

    private final SharedPreferences prefs;
    private final SecretKey secretKey;
    private final SecureRandom random = new SecureRandom();

    public CredentialStore(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
        try { secretKey = getOrCreateKey(); }
        catch (Exception e) { throw new RuntimeException("凭据存储初始化失败: " + e.getMessage(), e); }
        // 旧版单账号数据迁移：快照列表为空但已有登录态时，把当前账号持久化为快照，
        // 否则登录第二个账号覆盖活动凭据后，第一个账号会彻底丢失。
        if (!getPhone().isEmpty() && readAccounts().length() == 0) syncCurrent();
    }

    private SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        SecretKey existing = (SecretKey) ks.getKey(KEY_ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator kg = KeyGenerator.getInstance("AES", ANDROID_KEYSTORE);
        kg.init(new android.security.keystore.KeyGenParameterSpec.Builder(
                KEY_ALIAS, android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
                        | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return kg.generateKey();
    }

    private String enc(String plain) {
        if (plain == null) return "";
        if (plain.isEmpty()) return "";
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, secretKey);
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(plain.getBytes("UTF-8"));
            byte[] out = new byte[12 + ct.length];
            System.arraycopy(iv, 0, out, 0, 12);
            System.arraycopy(ct, 0, out, 12, ct.length);
            return Base64.encodeToString(out, Base64.NO_WRAP);
        } catch (Exception e) {
            return plain; // 极端情况降级存储，保证可用性
        }
    }

    private String dec(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        try {
            byte[] raw = Base64.decode(stored, Base64.NO_WRAP);
            if (raw.length < 12) return stored;
            byte[] iv = new byte[12];
            byte[] ct = new byte[raw.length - 12];
            System.arraycopy(raw, 0, iv, 0, 12);
            System.arraycopy(raw, 12, ct, 0, ct.length);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(128, iv));
            return new String(c.doFinal(ct), "UTF-8");
        } catch (Exception e) {
            // 兼容降级明文
            return stored;
        }
    }

    // 字符串
    private String getS(String k) { return dec(prefs.getString(k, "")); }
    private void putS(String k, String v) { prefs.edit().putString(k, enc(v)).apply(); }
    // long
    private long getL(String k) {
        String s = getS(k);
        try { return s.isEmpty() ? 0 : Long.parseLong(s); } catch (Exception e) { return 0; }
    }
    private void putL(String k, long v) { putS(k, String.valueOf(v)); }

    public String getDeviceId() { return getS(KEY_DEVICE_ID); }
    public void setDeviceId(String v) { putS(KEY_DEVICE_ID, v); }

    public String getPhone() { return getS(KEY_PHONE); }
    public String getVssToken() { return getS(KEY_VSS_TOKEN); }
    public String getSdToken() { return getS(KEY_SD_TOKEN); }
    public String getRefreshToken() { return getS(KEY_REFRESH_TOKEN); }
    public long getVssExpire() { return getL(KEY_VSS_EXPIRE); }
    public long getTokenExpire() { return getL(KEY_TOKEN_EXPIRE); }

    public boolean isLoggedIn() { return !getVssToken().isEmpty() && !getPhone().isEmpty(); }

    public void saveLogin(String phone, String vssToken, long vssExpire,
                          String sdToken, String refreshToken, long tokenExpire) {
        // 先固化当前账号快照，再写入新账号，确保"添加账号"不会把旧账号冲掉
        syncCurrent();
        SharedPreferences.Editor e = prefs.edit();
        e.putString(KEY_PHONE, enc(phone));
        e.putString(KEY_VSS_TOKEN, enc(vssToken));
        e.putString(KEY_VSS_EXPIRE, enc(String.valueOf(vssExpire)));
        e.putString(KEY_SD_TOKEN, enc(sdToken == null ? "" : sdToken));
        e.putString(KEY_REFRESH_TOKEN, enc(refreshToken == null ? "" : refreshToken));
        e.putString(KEY_TOKEN_EXPIRE, enc(String.valueOf(tokenExpire)));
        e.apply();
        syncCurrent(); // 写入账号快照（新账号成为当前账号）
    }

    public void setSdToken(String t) { putS(KEY_SD_TOKEN, t); syncCurrent(); }
    public void setRefreshToken(String t) { putS(KEY_REFRESH_TOKEN, t); syncCurrent(); }
    public void setTokenExpire(long t) { putL(KEY_TOKEN_EXPIRE, t); syncCurrent(); }
    public void setVssToken(String t) { putS(KEY_VSS_TOKEN, t); syncCurrent(); }
    public void setVssExpire(long t) { putL(KEY_VSS_EXPIRE, t); syncCurrent(); }

    /** 退出全部账号：清除活动凭据与账号列表 */
    public void clearLogin() {
        clearActiveOnly();
        prefs.edit().remove(KEY_ACCOUNTS).apply();
    }

    // ==================== 多账号 ====================

    /** 已保存账号的手机号列表，最近使用/登录的排在前面 */
    public List<String> listAccounts() {
        JSONArray arr = readAccounts();
        List<String> out = new ArrayList<>();
        for (int i = arr.length() - 1; i >= 0; i--) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String p = o.optString("phone");
            if (!p.isEmpty() && !out.contains(p)) out.add(p);
        }
        // 兼容旧版单账号数据：快照为空但活动账号存在
        String active = getS(KEY_PHONE);
        if (!active.isEmpty() && !out.contains(active)) out.add(active);
        return out;
    }

    /** 当前活动账号手机号 */
    public String currentAccount() { return getS(KEY_PHONE); }

    /** 把当前活动凭据同步到快照（token 续期后保持最新） */
    private void syncCurrent() {
        String phone = getS(KEY_PHONE);
        if (phone.isEmpty()) return;
        JSONArray arr = readAccounts();
        boolean found = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && phone.equals(o.optString("phone"))) {
                fillAccount(o);
                found = true;
                break;
            }
        }
        if (!found) {
            JSONObject o = new JSONObject();
            fillAccount(o);
            arr.put(o);
        }
        prefs.edit().putString(KEY_ACCOUNTS, enc(arr.toString())).apply();
    }

    private void fillAccount(JSONObject o) {
        try {
            o.put("phone", getS(KEY_PHONE));
            o.put("vss", getS(KEY_VSS_TOKEN));
            o.put("sd", getS(KEY_SD_TOKEN));
            o.put("rt", getS(KEY_REFRESH_TOKEN));
            o.put("ve", getVssExpire());
            o.put("te", getTokenExpire());
        } catch (Exception ignored) {}
    }

    private JSONArray readAccounts() {
        String raw = dec(prefs.getString(KEY_ACCOUNTS, ""));
        if (raw.isEmpty()) return new JSONArray();
        try {
            JSONArray arr = new JSONArray(raw);
            return arr;
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** 切换到指定账号：先把当前状态存回快照，再把目标快照写回活动 key */
    public boolean switchTo(String phone) {
        if (phone == null || phone.isEmpty()) return false;
        syncCurrent();
        JSONArray arr = readAccounts();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && phone.equals(o.optString("phone"))) {
                applyAccount(o);
                return true;
            }
        }
        // 兼容旧版：快照里没记录，但请求的正是当前账号
        return phone.equals(getS(KEY_PHONE));
    }

    private void applyAccount(JSONObject o) {
        SharedPreferences.Editor e = prefs.edit();
        e.putString(KEY_PHONE, enc(o.optString("phone")));
        e.putString(KEY_VSS_TOKEN, enc(o.optString("vss")));
        e.putString(KEY_SD_TOKEN, enc(o.optString("sd")));
        e.putString(KEY_REFRESH_TOKEN, enc(o.optString("rt")));
        e.putString(KEY_VSS_EXPIRE, enc(String.valueOf(o.optLong("ve"))));
        e.putString(KEY_TOKEN_EXPIRE, enc(String.valueOf(o.optLong("te"))));
        e.apply();
    }

    /** 移除账号；若移除的是当前账号，自动切到另一个。返回是否还有账号 */
    public boolean removeAccount(String phone) {
        if (phone == null || phone.isEmpty()) return !listAccounts().isEmpty();
        syncCurrent();
        boolean wasCurrent = phone.equals(getS(KEY_PHONE));
        JSONArray arr = readAccounts();
        JSONArray rest = new JSONArray();
        JSONObject newest = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            if (phone.equals(o.optString("phone"))) continue;
            rest.put(o);
            newest = o; // 保留最后一个（最早登录的）作为回退
        }
        prefs.edit().putString(KEY_ACCOUNTS, enc(rest.toString())).apply();
        if (wasCurrent) {
            if (newest != null) applyAccount(newest);
            else clearActiveOnly();
        }
        return rest.length() > 0;
    }

    private void clearActiveOnly() {
        prefs.edit()
                .remove(KEY_PHONE).remove(KEY_VSS_TOKEN).remove(KEY_SD_TOKEN)
                .remove(KEY_REFRESH_TOKEN).remove(KEY_VSS_EXPIRE).remove(KEY_TOKEN_EXPIRE)
                .apply();
    }
}

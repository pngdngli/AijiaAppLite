package com.example.aijia.api;

import android.util.Base64;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 移植自源码 ydkj_core.py 的三套签名体系 + web 签名。
 * A. VSS 签名 (HMAC-SHA256)        扫码登录 / authByLgToken / 回放接口
 * B. h5player MD5 + 旋转 Base64      thirdLogin
 * C. 业务/PC MD5 URL 签名            queryList 设备 / getLiveAddress 直播
 */
public final class Sign {
    public static final String VSS_BASE = "https://video.komect.com";
    public static final String VSS_TENANT = "95667344";
    public static final String VSS_APPKEY = "VBM25nuRMSJj";
    public static final String VSS_SECRET = "gXdmxU485rTJaHw7";

    public static final String H5_BASE = "https://h5player-lf.camera.komect.com";
    public static final String H5_SECRET = "html5_open_api_check_secret";

    public static final String BIZ_SECRET = "r8rw4d1kjwqgqqto9dwsq3ew0ip2np1b";
    public static final String PRODUCT_KEY = "148cd55a-2eb";

    public static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/155.0.0.0 Safari/537.36";

    private static final char[] ALNUM = buildAlnum();

    private Sign() {}

    private static char[] buildAlnum() {
        StringBuilder sb = new StringBuilder();
        for (char c = 'a'; c <= 'z'; c++) sb.append(c);
        for (char c = '0'; c <= '9'; c++) sb.append(c);
        return sb.toString().toCharArray();
    }

    public static String md5(String s) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    public static String hmacSha256Base64(String data, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSha256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSha256"));
            return Base64.encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** 对应 Python quote(s, safe="!'()*~").replace('*','%2A') —— JS encodeURIComponent 风格 */
    public static String jsUri(String s) {
        StringBuilder out = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            char ch = (char) c;
            if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                    || ch == '-' || ch == '_' || ch == '.' || ch == '!' || ch == '~'
                    || ch == '\'' || ch == '(' || ch == ')' || ch == '*') {
                out.append(ch);
            } else {
                out.append('%').append(String.format("%02X", c));
            }
        }
        return out.toString().replace("*", "%2A");
    }

    /** 对应 Python quote(s, safe='@*_+-./') */
    private static String jsEscape(String s) {
        StringBuilder out = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            char ch = (char) c;
            if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                    || ch == '-' || ch == '_' || ch == '.' || ch == '~'
                    || ch == '@' || ch == '*' || ch == '+' || ch == '/') {
                out.append(ch);
            } else {
                out.append('%').append(String.format("%02X", c));
            }
        }
        return out.toString();
    }

    public static String nonce6() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 6; i++) sb.append(ALNUM[ThreadLocalRandom.current().nextInt(ALNUM.length)]);
        return sb.toString();
    }

    // ============ A. VSS 签名 (HMAC-SHA256) ============
    public static String vssSign(String method, Map<String, String> params) {
        List<String> keys = new ArrayList<>(params.keySet());
        Collections.sort(keys);
        StringBuilder q = new StringBuilder();
        for (String k : keys) {
            if (q.length() > 0) q.append('&');
            q.append(jsUri(k)).append('=').append(jsUri(params.containsKey(k) ? params.get(k) : ""));
        }
        String ss = method.toUpperCase() + "&" + jsUri("/") + "&" + jsUri(q.toString());
        return hmacSha256Base64(ss, VSS_SECRET + "&");
    }

    // ============ B. h5player MD5 签名 + 旋转 Base64 ============
    public static String h5Sign(Map<String, Object> params) {
        StringBuilder buf = new StringBuilder(H5_SECRET);
        List<String> keys = new ArrayList<>(params.keySet());
        Collections.sort(keys);
        for (String k : keys) {
            Object v = params.get(k);
            if (v == null || k.equals("signature")) continue;
            String vs;
            if (v instanceof Boolean) vs = ((Boolean) v) ? "true" : "false";
            else vs = v.toString();
            buf.append(k).append('=').append(vs);
        }
        return md5(buf.toString());
    }

    /** 旋转一半 + escape + base64 + 10位随机前缀，对应 _h5_encode */
    public static String h5Encode(String objJson) {
        int t = objJson.length() / 2;
        String rotated = objJson.substring(t) + objJson.substring(0, t);
        String esc = jsEscape(rotated);
        String b64 = Base64.encodeToString(esc.getBytes(StandardCharsets.ISO_8859_1), Base64.NO_WRAP);
        long rand = ThreadLocalRandom.current().nextLong(10_000_000_000L, 20_000_000_000L);
        String prefix = Base64.encodeToString(Long.toString(rand).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        return prefix.substring(0, 10) + b64;
    }

    /** 对应 _h5_decode：去10位前缀 -> base64 -> URL解码 -> 旋转回来 */
    public static String h5Decode(String text) {
        if (text.length() < 10) return text;
        String raw = new String(Base64.decode(text.substring(10), Base64.DEFAULT), StandardCharsets.ISO_8859_1);
        String e;
        try { e = java.net.URLDecoder.decode(raw, "UTF-8"); }
        catch (Exception ex) { e = raw; }
        int t = e.length();
        int r = t / 2;
        return e.substring(t - r) + e.substring(0, t - r);
    }

    // ============ C. 业务 MD5 URL 签名 ============
    /** 对应 biz_signed_url：sign/time/nonce 放前面 + 原参数 */
    public static String bizSignedUrl(Map<String, Object> params, String path) {
        return bizSignedUrl(params, path, VSS_BASE);
    }

    public static String bizSignedUrl(Map<String, Object> params, String path, String base) {
        LinkedHashMap<String, String> p = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : params.entrySet()) p.put(e.getKey(), String.valueOf(e.getValue()));
        String nonce = String.valueOf(ThreadLocalRandom.current().nextInt(100000, 1000000));
        String time = String.valueOf(System.currentTimeMillis());
        p.put("nonce", nonce);
        p.put("time", time);
        List<String> keys = new ArrayList<>(p.keySet());
        Collections.sort(keys);
        StringBuilder d = new StringBuilder();
        for (String k : keys) d.append(k).append(p.get(k));
        d.append(path).append(BIZ_SECRET);
        String sign = md5(d.toString());
        StringBuilder orig = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, Object> e : params.entrySet()) {
            if (!first) orig.append('&');
            first = false;
            orig.append(enc(e.getKey())).append('=').append(enc(String.valueOf(e.getValue())));
        }
        return base + path + "?sign=" + sign + "&time=" + time + "&nonce=" + nonce + "&" + orig;
    }

    /** 对应 pc_signed_url：所有参数(含sign/nonce/time)进 query，直播/保活用 */
    public static String pcSignedUrl(String baseUrl, String path, Map<String, Object> params) {
        LinkedHashMap<String, String> p = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : params.entrySet()) p.put(e.getKey(), String.valueOf(e.getValue()));
        p.put("nonce", String.valueOf(ThreadLocalRandom.current().nextInt(10000, 100000)));
        p.put("time", String.valueOf(System.currentTimeMillis()));
        List<String> keys = new ArrayList<>(p.keySet());
        Collections.sort(keys);
        StringBuilder d = new StringBuilder();
        for (String k : keys) d.append(k).append(p.get(k));
        d.append(path).append(BIZ_SECRET);
        p.put("sign", md5(d.toString()));
        StringBuilder qs = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> e : p.entrySet()) {
            if (!first) qs.append('&');
            first = false;
            qs.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        return stripEnd(baseUrl, '/') + path + "?" + qs;
    }

    /** 对应 web_sign_q：官方网页版接口签名 */
    public static String webSignQ(Map<String, Object> data, String path) {
        long t = System.currentTimeMillis();
        int n = ThreadLocalRandom.current().nextInt(100000, 1000000);
        LinkedHashMap<String, Object> d = new LinkedHashMap<>(data);
        d.put("nonce", n);
        d.put("time", t);
        List<String> keys = new ArrayList<>(d.keySet());
        Collections.sort(keys);
        StringBuilder s = new StringBuilder();
        for (String k : keys) s.append(k).append(String.valueOf(d.get(k)));
        s.append(path).append(BIZ_SECRET);
        return "sign=" + md5(s.toString()) + "&time=" + t + "&nonce=" + n;
    }

    /**
     * webSignQ 的完整 query 版：业务参数 + sign/time/nonce 全部放进 query。
     * 用于 GET 类 app 接口（如 ptzControl/macCap）——参数必须在 URL 里，
     * 而 webSignQ() 只返回签名三元组（配合 POST body 用）。
     */
    public static String webSignedQuery(Map<String, Object> data, String path) {
        long t = System.currentTimeMillis();
        int n = ThreadLocalRandom.current().nextInt(100000, 1000000);
        LinkedHashMap<String, String> p = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : data.entrySet()) p.put(e.getKey(), String.valueOf(e.getValue()));
        p.put("nonce", String.valueOf(n));
        p.put("time", String.valueOf(t));
        List<String> keys = new ArrayList<>(p.keySet());
        Collections.sort(keys);
        StringBuilder d = new StringBuilder();
        for (String k : keys) d.append(k).append(p.get(k));
        d.append(path).append(BIZ_SECRET);
        p.put("sign", md5(d.toString()));
        StringBuilder qs = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> e : p.entrySet()) {
            if (!first) qs.append('&');
            first = false;
            qs.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        return qs.toString();
    }

    public static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }

    private static String stripEnd(String s, char c) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == c) end--;
        return s.substring(0, end);
    }

    public static String stripEndPublic(String s, char c) { return stripEnd(s, c); }
}

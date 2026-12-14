package com.example.aijia.api;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

/**
 * 移动爱家(ydkj) API 客户端 —— 零依赖版，网络层用原生 HttpURLConnection。
 * 完整移植自源码 ydkj_core.py，三套签名逻辑与已验证版本逐字节一致。
 */
public class YdkjApi {
    private static final int TIMEOUT = 25000;
    /** 云台需要快速响应，抓包实测 80~400ms；单独缩短超时，避免长按时旧请求堆积。 */
    private static final int PTZ_TIMEOUT = 4000;
    private final String deviceId;

    public YdkjApi(String deviceId) { this.deviceId = deviceId; }

    public static String newDeviceId() { return UUID.randomUUID().toString(); }

    /** 轻量 HTTP 响应 */
    private static class Resp {
        int code;
        String body;
    }

    /** 原生 GET */
    private Resp get(String url, Map<String, String> headers) throws ApiException {
        return get(url, headers, TIMEOUT);
    }

    /** 原生 GET（可指定超时，云台长按需用短超时） */
    private Resp get(String url, Map<String, String> headers, int timeout) throws ApiException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(timeout);
            conn.setReadTimeout(timeout);
            conn.setInstanceFollowRedirects(true);
            if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
            return readResp(conn);
        } catch (java.io.IOException e) {
            throw new ApiException("网络请求失败: " + safeMsg(e));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 原生 POST (body 为字节，contentType 指定类型) */
    private Resp post(String url, Map<String, String> headers, byte[] body, String contentType) throws ApiException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT);
            conn.setReadTimeout(TIMEOUT);
            conn.setDoOutput(true);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Content-Type", contentType);
            if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
            if (body != null && body.length > 0) {
                OutputStream os = conn.getOutputStream();
                os.write(body);
                os.flush();
                os.close();
            }
            return readResp(conn);
        } catch (java.io.IOException e) {
            throw new ApiException("网络请求失败: " + safeMsg(e));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 读取响应：自动处理 gzip，UA 头避免服务端拦截 */
    private Resp readResp(HttpURLConnection conn) throws java.io.IOException {
        Resp r = new Resp();
        r.code = conn.getResponseCode();
        InputStream in = (r.code >= 200 && r.code < 400) ? conn.getInputStream() : conn.getErrorStream();
        if (in == null) { r.body = ""; return r; }
        InputStream use = in;
        String enc = conn.getContentEncoding();
        if (enc != null && enc.toLowerCase().contains("gzip")) use = new GZIPInputStream(in);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = use.read(buf)) != -1) bos.write(buf, 0, n);
        use.close();
        r.body = new String(bos.toByteArray(), StandardCharsets.UTF_8);
        return r;
    }

    /** 基础 header（对齐源码 UA / appname / version / devicetype） */
    private LinkedHashMap<String, String> baseHeaders() {
        LinkedHashMap<String, String> h = new LinkedHashMap<>();
        h.put("Accept", "application/json, text/plain, */*");
        h.put("appname", "ydkj");
        h.put("AppName", "ydkj");
        h.put("version", "1.8.0");
        h.put("Version", "1.8.0");
        h.put("appversion", "8.0.0");
        h.put("AppVersion", "8.0.0");
        h.put("devicetype", "WEB");
        h.put("DeviceType", "WEB");
        h.put("deviceid", deviceId);
        h.put("User-Agent", Sign.UA);
        h.put("Origin", "https://video.komect.com");
        h.put("Referer", "https://video.komect.com/ydkj/");
        return h;
    }

    private JSONObject parseJson(String body, String tag) throws ApiException {
        if (body == null || body.trim().isEmpty()) throw new ApiException(tag + ": 服务端返回空响应");
        String t = body.trim();
        char first = t.charAt(0);
        if (first != '{' && first != '[') {
            throw new ApiException(tag + ": 服务端返回非JSON(" + t.substring(0, Math.min(80, t.length())) + ")");
        }
        try { return new JSONObject(t); }
        catch (Exception e) { throw new ApiException(tag + ": JSON解析失败(" + safeMsg(e) + ")"); }
    }

    private static String safeMsg(Throwable e) {
        String m = e.getMessage();
        return (m == null || m.isEmpty()) ? e.getClass().getSimpleName() : m;
    }

    // ============ A. VSS 网关 POST ============
    private JSONObject vssPost(String path, Map<String, Object> body, String authToken) throws ApiException {
        String ts = String.valueOf(System.currentTimeMillis());
        String nc = Sign.nonce6();
        String content = Json.stringify(body, false);

        LinkedHashMap<String, String> p = new LinkedHashMap<>();
        p.put("timestamp", ts);
        p.put("nonce", nc);
        p.put("tenantCode", Sign.VSS_TENANT);
        p.put("appKey", Sign.VSS_APPKEY);
        p.put("deviceId", deviceId);
        p.put("deviceType", "WEB");
        if (authToken != null) p.put("authorizationToken", authToken);
        p.put("content", content);
        String sign = Sign.vssSign("POST", p);

        LinkedHashMap<String, String> h = baseHeaders();
        h.put("Content-Type", "application/json");
        h.put("vss-app-key", Sign.VSS_APPKEY);
        h.put("vss-device-id", deviceId);
        h.put("vss-device-type", "WEB");
        h.put("vss-tenant-code", Sign.VSS_TENANT);
        h.put("vss-timestamp", ts);
        h.put("vss-nonce", nc);
        h.put("vss-sign", sign);
        if (authToken != null) {
            h.put("AuthorizationToken", authToken);
            h.put("authorizationtoken", authToken);
            h.put("vss-authorization-token", authToken);
        }
        Resp r = post(Sign.VSS_BASE + path, h, content.getBytes(StandardCharsets.UTF_8), "application/json");
        return parseJson(r.body, path);
    }

    private JSONObject vssPost(String path, Map<String, Object> body) throws ApiException {
        return vssPost(path, body, null);
    }

    // ============ B. h5player POST (thirdLogin) ============
    private JSONObject h5Post(String path, Map<String, Object> params) throws ApiException {
        LinkedHashMap<String, Object> p = new LinkedHashMap<>(params);
        p.put("_timestamp", System.currentTimeMillis());
        p.put("signature", Sign.h5Sign(p));
        String objJson = Json.stringify(p, true);
        String encoded = Sign.h5Encode(objJson);
        String formBody = "_paramStr_=" + Sign.enc(encoded);

        LinkedHashMap<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", Sign.UA);
        h.put("Origin", "https://video.komect.com");
        h.put("Referer", "https://video.komect.com/");
        Resp r = post(Sign.H5_BASE + path, h, formBody.getBytes(StandardCharsets.UTF_8),
                "application/x-www-form-urlencoded");
        String raw = r.body.trim();
        try { return new JSONObject(Sign.h5Decode(raw)); }
        catch (Exception e) { return parseJson(raw, path); }
    }

    // ============ web 接口 (refreshToken) ============
    private JSONObject webPost(String path, Map<String, Object> data, String token) throws ApiException {
        String qs = Sign.webSignQ(data, path);
        StringBuilder fb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, Object> e : data.entrySet()) {
            if (!first) fb.append('&');
            first = false;
            fb.append(Sign.enc(e.getKey())).append('=').append(Sign.enc(String.valueOf(e.getValue())));
        }
        LinkedHashMap<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/x-www-form-urlencoded");
        h.put("AppName", "ydkj");
        h.put("DeviceId", UUID.randomUUID().toString());
        h.put("Version", "1.0.0");
        h.put("DeviceType", "WEB");
        h.put("AuthorizationToken", token);
        h.put("Origin", Sign.VSS_BASE);
        h.put("Referer", Sign.VSS_BASE + "/ydkj/");
        Resp r = post(Sign.VSS_BASE + path + "?" + qs, h,
                fb.toString().getBytes(StandardCharsets.UTF_8), "application/x-www-form-urlencoded");
        return parseJson(r.body, path);
    }

    // ---------- 1. 扫码：获取二维码 URL ----------
    public String[] queryQrcode() throws ApiException {
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("clientId", "YDKJ-WEB");
        body.put("packageName", "com.cmcc.ydkj.web");
        body.put("deviceUuid", deviceId);
        JSONObject resp = vssPost("/vss/biz/gateway/auth/login/queryLgToken", body);
        if (resp.optInt("code", -1) != 0) throw new ApiException("queryLgToken: " + resp.optString("msg"));
        String qrUrl = resp.optString("data");
        int idx = qrUrl.indexOf("token=");
        String token = "";
        if (idx >= 0) {
            String rest = qrUrl.substring(idx + 6);
            int amp = rest.indexOf('&');
            token = amp >= 0 ? rest.substring(0, amp) : rest;
        }
        if (qrUrl.isEmpty() || token.isEmpty()) throw new ApiException("二维码 URL 解析失败");
        return new String[]{qrUrl, token};
    }

    // ---------- 2. 扫码：轮询登录状态 ----------
    public LoginResult pollLogin(String qrToken) throws ApiException {
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("token", qrToken);
        body.put("deviceUuid", deviceId);
        JSONObject resp;
        try { resp = vssPost("/vss/biz/gateway/auth/login/authByLgToken", body); }
        catch (ApiException e) { return LoginResult.waiting(safeMsg(e)); }
        if (resp.optInt("code", -1) == 0 && resp.opt("data") instanceof JSONObject) {
            JSONObject d = resp.optJSONObject("data");
            String token = d.optString("token");
            String phone = d.optString("phone");
            if (!token.isEmpty() && !phone.isEmpty())
                return LoginResult.success(phone, token, d.optLong("expired", 0));
            return LoginResult.waiting("已在手机上确认，正在登录...");
        }
        String msg = resp.optString("msg");
        if (msg.contains("二维码") || msg.contains("失效") || msg.contains("过期")) return LoginResult.expired(msg);
        return LoginResult.waiting(msg.isEmpty() ? "等待扫码" : msg);
    }

    // ---------- 3. VSS token -> sdToken ----------
    public JSONObject thirdLogin(String phone, String vssToken) throws ApiException {
        LinkedHashMap<String, Object> extraMap = new LinkedHashMap<>();
        extraMap.put("token", vssToken);
        extraMap.put("phone", phone);
        extraMap.put("deviceType", "WEB");
        extraMap.put("deviceId", deviceId);
        extraMap.put("appName", "ydkj");
        extraMap.put("version", "1.0.0");
        String extra = Json.stringify(extraMap, false);
        LinkedHashMap<String, Object> p = new LinkedHashMap<>();
        p.put("productKey", Sign.PRODUCT_KEY);
        p.put("account", phone);
        p.put("loginType", "BiFang");
        p.put("extra", extra);
        JSONObject resp = h5Post("/h5player/api/open/cloud/thirdLogin", p);
        if (!"200".equals(resp.optString("code")) || resp.opt("data") == null)
            throw new ApiException("thirdLogin: " + resp.toString().substring(0, Math.min(200, resp.toString().length())));
        Object data = resp.opt("data");
        if (data instanceof JSONObject) return (JSONObject) data;
        throw new ApiException("thirdLogin 无 data");
    }

    // ---------- 4. VSS token 续期 ----------
    public JSONObject refreshVssToken(String phone, String refreshToken, String vssToken) throws ApiException {
        LinkedHashMap<String, Object> data = new LinkedHashMap<>();
        data.put("phone", phone);
        data.put("refreshToken", refreshToken);
        return webPost("/user/login/refreshToken", data, vssToken);
    }

    // ---------- 5. 设备列表 ----------
    public List<Device> getDevices(String phone, String vssToken) throws ApiException {
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("user_id", phone);
        params.put("page", 0);
        params.put("number", 200);
        String url = Sign.bizSignedUrl(params, "/camera/core/api/bind/queryList");
        LinkedHashMap<String, String> h = baseHeaders();
        h.put("cache-control", "no-cache");
        h.put("pragma", "no-cache");
        h.put("expires", "-1");
        h.put("authorizationtoken", vssToken);
        h.put("AuthorizationToken", vssToken);
        Resp r = get(url, h);
        JSONObject resp = parseJson(r.body, "queryList");
        if (resp.optInt("code", -1) != 0)
            throw new ApiException("queryList: " + resp.optString("msg") + " (code=" + resp.optInt("code") + ")");
        JSONArray arr = resp.optJSONArray("data");
        List<Device> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject d = arr.optJSONObject(i);
            if (d == null) continue;
            String mac = d.optString("mac_id");
            if (mac.isEmpty()) continue;
            String name = d.optString("mac_name");
            if (name.isEmpty()) name = mac;
            // 解析是否支持云台：functionConfig 中 functionId=1(云台控制) 且 switchKey=on
            boolean ptz = false;
            JSONArray fc = d.optJSONArray("functionConfig");
            if (fc != null) {
                for (int j = 0; j < fc.length(); j++) {
                    JSONObject f = fc.optJSONObject(j);
                    if (f != null && "1".equals(f.optString("functionId"))
                            && "on".equalsIgnoreCase(f.optString("switchKey"))) { ptz = true; break; }
                }
            }
            out.add(new Device(mac, name, d.optInt("cloud_status", 0),
                    d.optString("jwtoken"), d.optString("baseUrl"), ptz));
        }
        return out;
    }

    // ---------- 6. 直播地址 ----------
    public JSONObject getLiveData(Device dev) throws ApiException {
        if (dev.jwtoken == null || dev.jwtoken.isEmpty() || dev.baseUrl == null || dev.baseUrl.isEmpty())
            throw new ApiException("设备直播会话暂不可用(后台未下发凭证)，请稍后重试或先在手机端停止观看该设备");
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("macId", dev.macId);
        String url = Sign.pcSignedUrl(dev.baseUrl, "/dcs/device/getLiveAddress", params);
        LinkedHashMap<String, String> h = new LinkedHashMap<>();
        h.put("AuthorizationJwtoken", dev.jwtoken);
        h.put("authorizationjwtoken", dev.jwtoken);
        h.put("Accept", "application/json");
        h.put("User-Agent", Sign.UA);
        h.put("Referer", "https://video.komect.com/");
        Resp r = get(url, h);
        JSONObject resp = parseJson(r.body, "getLiveAddress");
        try { keepAlive(dev); } catch (Exception ignored) {}
        Object data = resp.opt("data");
        return data instanceof JSONObject ? (JSONObject) data : resp;
    }

    // ---------- 7. 保活 ----------
    public JSONObject keepAlive(Device dev) throws ApiException {
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("macId", dev.macId);
        String url = Sign.pcSignedUrl(dev.baseUrl, "/dcs/device/keepLiveAddress", params);
        LinkedHashMap<String, String> h = new LinkedHashMap<>();
        h.put("AuthorizationJwtoken", dev.jwtoken);
        h.put("authorizationjwtoken", dev.jwtoken);
        h.put("Content-Type", "application/json");
        h.put("Accept", "application/json");
        h.put("User-Agent", Sign.UA);
        h.put("Referer", "https://video.komect.com/");
        Resp r = post(url, h, new byte[0], "application/json");
        return parseJson(r.body, "keepLiveAddress");
    }

    // ---------- 8. 云回放：查询可用时段 ----------
    public List<PlaybackSegment> getPlaybackChannels(String macId, long startSec, long endSec, String vssToken) throws ApiException {
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("macId", macId);
        body.put("startTime", startSec);
        body.put("endTime", endSec);
        JSONObject resp = vssPost("/vss/biz/gateway/camera_stream/appapi/playback/getLiveChannel", body, vssToken);
        if (resp.optInt("code", -1) != 0) throw new ApiException("getLiveChannel: " + resp.optString("msg"));
        JSONArray arr = resp.optJSONArray("data");
        List<PlaybackSegment> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject c = arr.optJSONObject(i);
            if (c == null) continue;
            long s = c.optLong("start_time", 0);
            long e = c.optLong("end_time", 0);
            if (e > s) out.add(new PlaybackSegment(s, e));
        }
        return out;
    }

    // ---------- 9. 云回放：创建回放会话 -> HLS(m3u8) ----------
    public String createPlayback(String macId, long startMs, long endMs, String vssToken) throws ApiException {
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("macId", macId);
        body.put("startTime", startMs);
        body.put("endTime", endMs);
        JSONObject resp = vssPost("/vss/biz/gateway/camera_stream/appapi/playback/createPlayback", body, vssToken);
        if (resp.optInt("code", -1) != 0) throw new ApiException("createPlayback: " + resp.optString("msg"));
        Object data = resp.opt("data");
        String url = "";
        if (data instanceof JSONObject) url = ((JSONObject) data).optString("url");
        else if (data instanceof String) url = (String) data;
        if (url.isEmpty()) throw new ApiException("createPlayback 未返回流地址");
        return url;
    }

    // ---------- 10. 我的分组：查询 ----------
    /** 对应 web POST getDeviceGroups：body=userId，query=sign/time/nonce（webSignQ） */
    public List<DeviceGroup> getDeviceGroups(String phone, String vssToken) throws ApiException {
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("userId", phone);
        Resp r = webPostForm("/fusion/deviceGroup/getDeviceGroups", body, vssToken);
        JSONObject resp = parseJson(r.body, "getDeviceGroups");
        if (resp.optInt("code", -1) != 0)
            throw new ApiException("getDeviceGroups: " + resp.optString("msg"));
        List<DeviceGroup> out = new ArrayList<>();
        JSONArray arr = resp.optJSONArray("data");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject g = arr.optJSONObject(i);
            if (g == null) continue;
            String name = g.optString("groupName");
            List<String> ids = new ArrayList<>();
            String dl = g.optString("deviceList");
            if (!dl.isEmpty()) {
                try {
                    JSONArray ja = new JSONArray(dl);
                    for (int j = 0; j < ja.length(); j++) ids.add(ja.optString(j));
                } catch (Exception ignored) {}
            }
            out.add(new DeviceGroup(g.optString("groupId"), name, ids));
        }
        return out;
    }

    // ---------- 11. 我的分组：创建 ----------
    /** 对应 web POST createDeviceGroup：body=groupName/deviceList(JSON数组字符串)/userId */
    public void createDeviceGroup(String phone, String groupName, List<String> deviceIds,
                                  String vssToken) throws ApiException {
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("groupName", groupName);
        JSONArray ids = new JSONArray();
        for (String id : deviceIds) ids.put(id);
        body.put("deviceList", ids.toString());
        body.put("userId", phone);
        Resp r = webPostForm("/fusion/deviceGroup/createDeviceGroup", body, vssToken);
        JSONObject resp = parseJson(r.body, "createDeviceGroup");
        if (resp.optInt("code", -1) != 0)
            throw new ApiException("createDeviceGroup: " + resp.optString("msg"));
    }

    /** 分组接口专用 POST：query=webSignQ 签名，body=表单，header 对齐网页 XHR */
    private Resp webPostForm(String path, Map<String, Object> data, String token) throws ApiException {
        String qs = Sign.webSignQ(data, path);
        StringBuilder fb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, Object> e : data.entrySet()) {
            if (!first) fb.append('&');
            first = false;
            fb.append(Sign.enc(e.getKey())).append('=').append(Sign.enc(String.valueOf(e.getValue())));
        }
        LinkedHashMap<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/x-www-form-urlencoded");
        h.put("X-Requested-With", "XMLHttpRequest");
        h.put("User-Agent", Sign.UA);
        h.put("Origin", "https://video.komect.com");
        h.put("Referer", "https://video.komect.com/ydkj/deviceList");
        Resp r = post(Sign.VSS_BASE + path + "?" + qs, h,
                fb.toString().getBytes(StandardCharsets.UTF_8), "application/x-www-form-urlencoded");
        return r;
    }

    // ---------- 12. 云台控制 ----------
    /**
     * 对应 GET /dcs/device/ptzControl。app 抓包(爱家.har)实证参数：
     *   ?action=start&ctrlType=0&direction=1&macId=<mac>&nonce=&sign=&time=
     * 无 speed 参数；webSignQ 业务签名(k+v 排序 + path + BIZ_SECRET 取 MD5)。
     *
     * 关键鉴权：app 同时带 AuthorizationJwtoken(设备令牌) + AuthorizationToken(sdToken)，
     * 以及整套 app header(AppName=hejiaqin/DeviceType=ANDROID/PhoneNum...)。
     * 只有 jwtoken 时服务端虽回 SUCCESS 但电机不会执行——这是此前"无效"的根因。
     *
     * direction: 1=上 2=下 3=左 4=右。
     */
    public JSONObject ptzControl(Device dev, String action, int direction, int ctrlType,
                                 String sdToken, String phone) throws ApiException {
        if (dev.baseUrl == null || dev.baseUrl.isEmpty())
            throw new ApiException("云台控制凭证不可用，请重新进入监控页");
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("action", action);
        params.put("ctrlType", ctrlType);
        params.put("direction", direction);
        params.put("macId", dev.macId);
        String qs = Sign.webSignedQuery(params, "/dcs/device/ptzControl");
        String url = Sign.stripEndPublic(dev.baseUrl, '/') + "/dcs/device/ptzControl?" + qs;
        LinkedHashMap<String, String> h = appDeviceHeaders(dev, sdToken, phone);
        Resp r = get(url, h, PTZ_TIMEOUT);
        JSONObject resp = parseJson(r.body, "ptzControl");
        String code = resp.optString("code");
        if (!"0".equals(code) && !"200".equals(code)) {
            String m = resp.optString("message");
            if (m.isEmpty()) m = resp.optString("msg");
            throw new ApiException("云台指令被拒绝(code=" + code + "): " + m);
        }
        return resp;
    }

    /** 对齐 app 抓包的设备接口 header 集（云台/能力查询等 2443 接口共用） */
    private LinkedHashMap<String, String> appDeviceHeaders(Device dev, String sdToken, String phone) {
        LinkedHashMap<String, String> h = new LinkedHashMap<>();
        if (dev.jwtoken != null && !dev.jwtoken.isEmpty()) {
            h.put("AuthorizationJwtoken", dev.jwtoken);
            h.put("authorizationjwtoken", dev.jwtoken);
        }
        if (sdToken != null && !sdToken.isEmpty()) {
            h.put("AuthorizationToken", sdToken);
            h.put("authorizationtoken", sdToken);
        }
        h.put("macId", dev.macId);
        h.put("AppName", "hejiaqin");
        h.put("DeviceId", deviceId);
        h.put("Version", "6.11.1");
        h.put("DeviceType", "ANDROID");
        h.put("appVersion", "10.13.0");
        if (phone != null && !phone.isEmpty()) h.put("PhoneNum", phone);
        h.put("OsType", "14");
        h.put("Accept", "*/*");
        h.put("Accept-Encoding", "gzip");
        h.put("Connection", "Keep-Alive");
        h.put("User-Agent", "okhttp/4.11.0");
        return h;
    }

    /**
     * 查询设备 TF 卡状态（app 抓包 222(1).har）：
     * GET /dcs/device/getTfCardStatusV2?macId=&sign=&time=&nonce=
     * 手机点击 live_video_save 后会调用；data 含 total/free/state。
     */
    public JSONObject getTfCardStatusV2(Device dev, String sdToken, String phone) throws ApiException {
        if (dev == null || dev.baseUrl == null || dev.baseUrl.isEmpty())
            throw new ApiException("TF卡状态查询凭证不可用");
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("macId", dev.macId);
        String qs = Sign.webSignedQuery(params, "/dcs/device/getTfCardStatusV2");
        String url = Sign.stripEndPublic(dev.baseUrl, '/') + "/dcs/device/getTfCardStatusV2?" + qs;
        Resp r = get(url, appDeviceHeaders(dev, sdToken, phone));
        JSONObject resp = parseJson(r.body, "getTfCardStatusV2");
        Object data = resp.opt("data");
        return data instanceof JSONObject ? (JSONObject) data : resp;
    }

    /**
     * 查询设备能力（app 抓包 macCap）。用于判断云台/语音对讲/画质能力。
     * data 中 ptz=true 表示支持云台；talk_protocol=ccrtc 表示语音对讲走私有实时协议。
     */
    public JSONObject getMacCap(Device dev, String sdToken, String phone) throws ApiException {
        if (dev.baseUrl == null || dev.baseUrl.isEmpty())
            throw new ApiException("设备能力查询凭证不可用");
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("macId", dev.macId);
        String qs = Sign.webSignedQuery(params, "/dcs/device/macCap");
        String url = Sign.stripEndPublic(dev.baseUrl, '/') + "/dcs/device/macCap?" + qs;
        Resp r = get(url, appDeviceHeaders(dev, sdToken, phone));
        JSONObject resp = parseJson(r.body, "macCap");
        Object data = resp.opt("data");
        return data instanceof JSONObject ? (JSONObject) data : resp;
    }
}

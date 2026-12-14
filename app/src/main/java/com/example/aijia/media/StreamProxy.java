package com.example.aijia.media;

import com.example.aijia.api.Sign;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 零依赖本地流转发服务。
 *
 * 1. 官方 ijkplayer 0.8.8 预编译 so 没有 OpenSSL，无法打开 https:// 流；
 * 2. 系统 MediaPlayer 对“直接给一个 .ts URL”的直播源兼容性差，容易黑屏。
 *
 * 因此这里做两层处理：
 * - HLS(.m3u8)：用系统 HttpURLConnection 拉 HTTPS，改写清单里的分片地址；
 * - 单段 TS：在本地滚存成标准 HLS 分片列表，再交给系统 MediaPlayer 播放。
 * 全程只使用 Java/Android 原生 API，无任何第三方库。
 */
public final class StreamProxy {
    private static final Pattern URI_ATTR = Pattern.compile("URI=\"([^\"]+)\"");
    private static final Pattern SEG_PATTERN = Pattern.compile("/ts_(\\d+)\\.ts");
    private static final int BUFFER_SIZE = 16 * 1024;

    private final String referer;
    private final List<Socket> activeSockets = Collections.synchronizedList(new ArrayList<Socket>());
    private ServerSocket serverSocket;
    private String baseUrl;
    private volatile boolean closed;
    private TsHlsMuxer muxer;

    /** 本地录像：把正在转发的 TS 字节直接写入手机文件，不重新编码。 */
    private volatile boolean recording;
    private File recordFile;
    private OutputStream recordOut;
    private String recordDisplayPath;

    public StreamProxy(String referer) {
        this.referer = (referer == null || referer.isEmpty())
                ? "https://video.komect.com/ydkj/backPlay" : referer;
    }

    /** 启动本地服务，返回 http://127.0.0.1:<port>/ */
    public String start() throws IOException {
        if (serverSocket != null) return baseUrl;
        serverSocket = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
        baseUrl = "http://127.0.0.1:" + serverSocket.getLocalPort() + "/";
        Thread acceptThread = new Thread(new Runnable() {
            @Override public void run() {
                while (!closed) {
                    try {
                        final Socket socket = serverSocket.accept();
                        activeSockets.add(socket);
                        new Thread(new Runnable() {
                            @Override public void run() { handle(socket); }
                        }, "aijia-stream-request").start();
                    } catch (IOException e) {
                        if (!closed) break;
                    }
                }
            }
        }, "aijia-stream-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return baseUrl;
    }

    /** 生成 ExoPlayer 可直接播放的本地地址 */
    public String entryUrl(String remoteUrl) {
        if (isManifestUrl(remoteUrl)) {
            return baseUrl + "playlist.m3u8?u=" + encodeRemote(remoteUrl);
        }
        // 直播接口返回的是连续 TS 流。之前自制的 TsHlsMuxer 靠解析 PAT/PMT 和
        // H264 关键帧切分片，解析失败就产出空 playlist，ExoPlayer 报 IO_UNSPECIFIED。
        // 现在直接透明转发原始 TS，交给 ExoPlayer 内建 TsExtractor 解复用，
        // 与回放分片使用同一套成熟机制，稳定且无需自己维护节目表。
        return baseUrl + "seg.ts?u=" + encodeRemote(remoteUrl);
    }

    /** 开始把当前转发的直播 TS 写入本地文件，返回文件路径。 */
    public synchronized String startRecording(File file) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        startRecording(new FileOutputStream(file), file.getAbsolutePath());
        return file.getAbsolutePath();
    }

    /** 以任意输出流录像（MediaStore 公共目录场景），displayPath 仅用于界面提示。 */
    public synchronized void startRecording(OutputStream out, String displayPath) throws IOException {
        stopRecording();
        if (closed) throw new IOException("流转发服务已停止");
        recordOut = out;
        recordDisplayPath = displayPath;
        recordFile = null;
        recording = true;
    }

    /** 停止录像并关闭文件，返回文件路径。 */
    public synchronized String stopRecording() {
        recording = false;
        String path = recordDisplayPath != null ? recordDisplayPath
                : (recordFile == null ? null : recordFile.getAbsolutePath());
        if (recordOut != null) {
            try { recordOut.flush(); } catch (IOException ignored) {}
            try { recordOut.close(); } catch (IOException ignored) {}
            recordOut = null;
        }
        recordFile = null;
        recordDisplayPath = null;
        return path;
    }

    public boolean isRecording() { return recording; }

    public void stop() {
        closed = true;
        stopRecording();
        if (muxer != null) muxer.stop();
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        synchronized (activeSockets) {
            for (Socket s : new ArrayList<Socket>(activeSockets)) {
                try { s.close(); } catch (Exception ignored) {}
            }
        }
        activeSockets.clear();
    }

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(15000);
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
            String requestLine = reader.readLine();
            if (requestLine == null || requestLine.trim().isEmpty()) return;
            String[] parts = requestLine.trim().split("\\s+");
            if (parts.length < 2) return;

            Map<String, String> requestHeaders = new LinkedHashMap<String, String>();
            String headerLine;
            while ((headerLine = reader.readLine()) != null && !headerLine.isEmpty()) {
                int colon = headerLine.indexOf(':');
                if (colon > 0) {
                    String name = headerLine.substring(0, colon).trim().toLowerCase(Locale.US);
                    requestHeaders.put(name, headerLine.substring(colon + 1).trim());
                }
            }

            String target = parts[1];
            int q = target.indexOf('?');
            String pathOnly = q >= 0 ? target.substring(0, q) : target;

            // 本地滚动 HLS：播放列表
            if ("/live.m3u8".equals(pathOnly)) {
                if (muxer == null) {
                    sendStatus(socket, 404, "Not Found");
                    return;
                }
                socket.setSoTimeout(0);
                sendBytes(socket, "application/vnd.apple.mpegurl", muxer.playlist(5000));
                return;
            }

            // 本地滚动 HLS：TS 分片
            Matcher segMatch = SEG_PATTERN.matcher(pathOnly);
            if (segMatch.matches()) {
                if (muxer == null) {
                    sendStatus(socket, 404, "Not Found");
                    return;
                }
                byte[] data = muxer.segment(Long.parseLong(segMatch.group(1)));
                if (data == null) {
                    sendStatus(socket, 404, "Not Found");
                    return;
                }
                socket.setSoTimeout(0);
                sendBytes(socket, "video/MP2T", data);
                return;
            }

            Map<String, String> query = parseQuery(target);
            String encoded = query.get("u");
            if (encoded == null) {
                sendStatus(socket, 400, "Bad Request");
                return;
            }
            String remoteUrl;
            try { remoteUrl = decodeRemote(encoded); }
            catch (Exception e) {
                sendStatus(socket, 400, "Bad Request");
                return;
            }

            socket.setSoTimeout(0);
            fetchAndForward(socket, remoteUrl, requestHeaders);
        } catch (IOException ignored) {
            // 播放器停止/切换片源时会主动断开，属于正常情况
        } finally {
            activeSockets.remove(socket);
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private HttpURLConnection openRemote(String remoteUrl) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(remoteUrl).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", Sign.UA);
        conn.setRequestProperty("Origin", "https://video.komect.com");
        conn.setRequestProperty("Referer", referer);
        conn.setRequestProperty("Accept", "*/*");
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        conn.setRequestProperty("Connection", "close");
        return conn;
    }

    private void fetchAndForward(Socket socket, String remoteUrl, Map<String, String> requestHeaders) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = openRemote(remoteUrl);
            String range = requestHeaders.get("range");
            if (range != null && !range.isEmpty()) conn.setRequestProperty("Range", range);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) {
                sendStatus(socket, code >= 400 ? code : 502, "Bad Gateway");
                return;
            }

            String contentType = conn.getContentType();
            InputStream in = conn.getInputStream();
            if (isManifest(remoteUrl, contentType)) {
                byte[] raw = readAll(in, 4 * 1024 * 1024);
                String manifest = rewriteManifest(new String(raw, StandardCharsets.UTF_8), remoteUrl);
                sendBytes(socket, "application/vnd.apple.mpegurl",
                        manifest.getBytes(StandardCharsets.UTF_8));
            } else {
                String type = (contentType == null || contentType.isEmpty()) ? "video/MP2T" : contentType;
                long length = conn.getContentLengthLong();
                Map<String, String> extra = new LinkedHashMap<String, String>();
                if (code == 206) {
                    String contentRange = conn.getHeaderField("Content-Range");
                    String acceptRanges = conn.getHeaderField("Accept-Ranges");
                    if (contentRange != null) extra.put("Content-Range", contentRange);
                    if (acceptRanges != null) extra.put("Accept-Ranges", acceptRanges);
                }
                sendHeader(socket, code, code == 206 ? "Partial Content" : "OK",
                        type, length >= 0 ? length : -1, extra);
                boolean tsStream = remoteUrl.toLowerCase(Locale.US).contains(".ts")
                        || type.toLowerCase(Locale.US).contains("mp2t");
                copy(in, socket.getOutputStream(), tsStream);
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void sendBytes(Socket socket, String contentType, byte[] data) throws IOException {
        sendHeader(socket, contentType, data.length);
        OutputStream out = socket.getOutputStream();
        out.write(data);
        out.flush();
    }

    private void sendStatus(Socket socket, int code, String reason) throws IOException {
        byte[] data = reason.getBytes(StandardCharsets.US_ASCII);
        String head = "HTTP/1.0 " + code + " " + reason + "\r\n"
                + "Content-Type: text/plain; charset=us-ascii\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    private void sendHeader(Socket socket, String contentType, long contentLength) throws IOException {
        sendHeader(socket, 200, "OK", contentType, contentLength, null);
    }

    private void sendHeader(Socket socket, int statusCode, String reason, String contentType,
                            long contentLength, Map<String, String> extra) throws IOException {
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.0 ").append(statusCode).append(' ').append(reason).append("\r\n");
        head.append("Content-Type: ").append(contentType == null ? "video/MP2T" : contentType).append("\r\n");
        head.append("Access-Control-Allow-Origin: *\r\n");
        head.append("Cache-Control: no-cache\r\n");
        if (contentLength >= 0) head.append("Content-Length: ").append(contentLength).append("\r\n");
        if (extra != null) for (Map.Entry<String, String> e : extra.entrySet()) {
            head.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        }
        head.append("Connection: close\r\n\r\n");
        socket.getOutputStream().write(head.toString().getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
    }

    private void copy(InputStream in, OutputStream out, boolean record) throws IOException {
        byte[] buf = new byte[BUFFER_SIZE];
        int n;
        while (!closed && (n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
            out.flush();
            if (record) writeRecord(buf, 0, n);
        }
    }

    private void writeRecord(byte[] buf, int off, int len) {
        if (!recording || recordOut == null) return;
        try {
            synchronized (this) {
                if (recording && recordOut != null) recordOut.write(buf, off, len);
            }
        } catch (IOException e) {
            stopRecording();
        }
    }

    private byte[] readAll(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[BUFFER_SIZE];
        int n;
        while ((n = in.read(buf)) != -1 && bos.size() < limit) {
            int take = Math.min(n, limit - bos.size());
            bos.write(buf, 0, take);
        }
        return bos.toByteArray();
    }

    private String rewriteManifest(String manifest, String remoteUrl) {
        StringBuilder out = new StringBuilder();
        String[] lines = manifest.split("\\r?\\n", -1);
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                out.append(line).append('\n');
                continue;
            }
            if (trimmed.startsWith("#")) {
                out.append(rewriteUriAttributes(line, remoteUrl)).append('\n');
                continue;
            }
            String resolved = resolve(remoteUrl, trimmed);
            out.append(resolved == null ? line : localUrl("seg", resolved)).append('\n');
        }
        return out.toString();
    }

    private String rewriteUriAttributes(String line, String remoteUrl) {
        Matcher m = URI_ATTR.matcher(line);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String resolved = resolve(remoteUrl, m.group(1));
            String replacement = resolved == null ? m.group(1) : localUrl("key", resolved);
            m.appendReplacement(sb, Matcher.quoteReplacement("URI=\"" + replacement + "\""));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private String resolve(String base, String ref) {
        try {
            URI uri = new URI(base).resolve(ref);
            String s = uri.toString();
            return s.startsWith("http://") || s.startsWith("https://") ? s : ref;
        } catch (Exception e) {
            return ref.startsWith("http://") || ref.startsWith("https://") ? ref : null;
        }
    }

    private String localUrl(String kind, String remoteUrl) {
        String suffix = isManifestUrl(remoteUrl) ? ".m3u8" : (kind.equals("key") ? ".key" : ".ts");
        return baseUrl + kind + suffix + "?u=" + encodeRemote(remoteUrl);
    }

    private static boolean isManifest(String remoteUrl, String contentType) {
        if (isManifestUrl(remoteUrl)) return true;
        if (contentType == null) return false;
        String ct = contentType.toLowerCase(Locale.US);
        return ct.contains("mpegurl") || ct.contains("m3u8");
    }

    private static boolean isManifestUrl(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.US);
        return lower.contains(".m3u8") || lower.contains("m3u8?");
    }

    private static String encodeRemote(String remoteUrl) {
        String b64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(remoteUrl.getBytes(StandardCharsets.UTF_8));
        try { return URLEncoder.encode(b64, "UTF-8"); }
        catch (Exception e) { return b64; }
    }

    private static String decodeRemote(String value) {
        String decoded = URLDecoder.decode(value, StandardCharsets.UTF_8);
        return new String(Base64.getUrlDecoder().decode(decoded), StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseQuery(String path) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        int q = path.indexOf('?');
        if (q < 0 || q == path.length() - 1) return out;
        String[] pairs = path.substring(q + 1).split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            try {
                String key = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                String value = URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                out.put(key, value);
            } catch (Exception ignored) {}
        }
        return out;
    }

    /** 把直播接口返回的单个 TS 流滚存成标准 HLS 分片列表 */
    private final class TsHlsMuxer {
        private static final int MAX_SEGMENTS = 8;
        private final String remoteUrl;
        private final Object lock = new Object();
        private final ArrayDeque<TsSegment> segments = new ArrayDeque<TsSegment>();
        private long nextSequence = 0;
        private volatile boolean running = true;

        private volatile byte[] patPacket;
        private volatile byte[] pmtPacket;
        private volatile int patContinuity = -1;
        private volatile int pmtContinuity = -1;
        private volatile int videoPid = -1;
        private volatile int pmtPid = -1;

        TsHlsMuxer(String remoteUrl) { this.remoteUrl = remoteUrl; }

        void start() {
            Thread t = new Thread(new Runnable() {
                @Override public void run() { pump(); }
            }, "aijia-ts-to-hls");
            t.setDaemon(true);
            t.start();
        }

        void stop() {
            running = false;
            synchronized (lock) { lock.notifyAll(); }
        }

        private void pump() {
            while (running) {
                HttpURLConnection conn = null;
                try {
                    conn = openRemote(remoteUrl);
                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 400) {
                        sleep(2000);
                        continue;
                    }
                    InputStream in = conn.getInputStream();
                    byte[] streamBuffer = new byte[65536 + BUFFER_SIZE];
                    int buffered = 0;
                    ByteArrayOutputStream segmentData = new ByteArrayOutputStream();
                    long segmentStart = System.currentTimeMillis();
                    byte[] buf = new byte[BUFFER_SIZE];
                    int n;

                    while (running && (n = in.read(buf)) != -1) {
                        System.arraycopy(buf, 0, streamBuffer, buffered, n);
                        buffered += n;
                        int offset = 0;
                        while (buffered - offset >= 188) {
                            if (streamBuffer[offset] != 0x47) {
                                offset++;
                                continue;
                            }
                            byte[] packet = Arrays.copyOfRange(streamBuffer, offset, offset + 188);
                            boolean keyFrame = inspectPacket(packet);
                            if (keyFrame && segmentData.size() > 0) {
                                flushSegment(segmentData, segmentStart);
                                segmentStart = System.currentTimeMillis();
                            }
                            segmentData.write(packet, 0, 188);
                            offset += 188;
                        }
                        if (offset > 0) {
                            System.arraycopy(streamBuffer, offset, streamBuffer, 0, buffered - offset);
                            buffered -= offset;
                        }
                    }
                    if (running && segmentData.size() >= 188) {
                        flushSegment(segmentData, segmentStart);
                    }
                } catch (Exception ignored) {
                    // 网络抖动或 URL 到期，稍后重连
                } finally {
                    if (conn != null) conn.disconnect();
                }
                if (running) sleep(800);
            }
        }

        /** 解析 TS 包：缓存 PAT/PMT，并在视频关键帧处切分 */
        private boolean inspectPacket(byte[] pkt) {
            if (pkt[0] != 0x47) return false;
            int pid = ((pkt[1] & 0x1F) << 8) | (pkt[2] & 0xFF);
            boolean payloadStart = (pkt[1] & 0x40) != 0;
            int payload = payloadOffset(pkt);
            if (payload < 0) return false;

            if (pid == 0 && payloadStart) {
                patPacket = pkt.clone();
                parsePat(pkt, payload);
            }
            if (pmtPid >= 0 && pid == pmtPid && payloadStart) {
                pmtPacket = pkt.clone();
                parsePmt(pkt, payload);
            }
            if (videoPid >= 0 && pid == videoPid && payloadStart) {
                return containsVideoKeyFrame(pkt, payload);
            }
            return false;
        }

        private int payloadOffset(byte[] pkt) {
            int control = (pkt[3] >> 4) & 0x03;
            if (control == 1) return 4;
            if (control == 3) {
                int adaptLen = pkt[4] & 0xFF;
                int start = 5 + adaptLen;
                return start < 188 ? start : -1;
            }
            return -1;
        }

        private void parsePat(byte[] pkt, int payload) {
            int pointer = pkt[payload] & 0xFF;
            int off = payload + 1 + pointer;
            if (off + 12 >= pkt.length || (pkt[off] & 0xFF) != 0x00) return;
            int sectionLen = ((pkt[off + 1] & 0x0F) << 8) | (pkt[off + 2] & 0xFF);
            int end = off + 3 + sectionLen - 4;
            for (int i = off + 8; i + 4 <= end; i += 4) {
                int program = ((pkt[i] & 0xFF) << 8) | (pkt[i + 1] & 0xFF);
                int pid = ((pkt[i + 2] & 0x1F) << 8) | (pkt[i + 3] & 0xFF);
                if (program > 0) {
                    pmtPid = pid;
                    return;
                }
            }
        }

        private void parsePmt(byte[] pkt, int payload) {
            int pointer = pkt[payload] & 0xFF;
            int off = payload + 1 + pointer;
            if (off + 16 >= pkt.length || (pkt[off] & 0xFF) != 0x02) return;
            int sectionLen = ((pkt[off + 1] & 0x0F) << 8) | (pkt[off + 2] & 0xFF);
            int programInfoLen = ((pkt[off + 10] & 0x0F) << 8) | (pkt[off + 11] & 0xFF);
            int i = off + 12 + programInfoLen;
            int end = off + 3 + sectionLen - 4;
            while (i + 5 <= end) {
                int streamType = pkt[i] & 0xFF;
                int pid = ((pkt[i + 1] & 0x1F) << 8) | (pkt[i + 2] & 0xFF);
                int esInfoLen = ((pkt[i + 3] & 0x0F) << 8) | (pkt[i + 4] & 0xFF);
                if (isVideoStreamType(streamType)) {
                    videoPid = pid;
                    return;
                }
                i += 3 + esInfoLen;
            }
        }

        private boolean isVideoStreamType(int type) {
            return type == 0x1B || type == 0x24 || type == 0x02 || type == 0x04 || type == 0x10;
        }

        /** H.264 IDR(NAL=5) 或 HEVC IDR(NAL=19/20) 作为分片起点 */
        private boolean containsVideoKeyFrame(byte[] pkt, int payload) {
            for (int i = payload; i + 4 < pkt.length; i++) {
                if (pkt[i] == 0 && pkt[i + 1] == 0 && pkt[i + 2] == 1) {
                    int type = pkt[i + 3] & 0x1F;
                    if (type == 5 || type == 19 || type == 20) return true;
                }
                if (pkt[i] == 0 && pkt[i + 1] == 0 && pkt[i + 2] == 0 && pkt[i + 3] == 1 && i + 4 < pkt.length) {
                    int type = pkt[i + 4] & 0x1F;
                    if (type == 5 || type == 19 || type == 20) return true;
                }
            }
            return false;
        }

        private byte[] withNextContinuity(byte[] source, boolean isPat) {
            byte[] copy = source.clone();
            int current = isPat ? patContinuity : pmtContinuity;
            if (current < 0) current = source[3] & 0x0F;
            int next = (current + 1) & 0x0F;
            copy[3] = (byte) ((copy[3] & 0xF0) | next);
            if (isPat) patContinuity = next; else pmtContinuity = next;
            return copy;
        }

        private void flushSegment(ByteArrayOutputStream segmentData, long segmentStart) {
            if (segmentData.size() < 188) return;
            ByteArrayOutputStream framed = new ByteArrayOutputStream(segmentData.size() + 376);
            // 每个 HLS 分片都重新带上 PAT/PMT，否则后续分片只能解出音频、没有画面。
            // TS 复制包的 continuity counter 必须递增，否则会被解复用器当成重复包丢弃。
            if (patPacket != null) {
                byte[] pat = withNextContinuity(patPacket, true);
                framed.write(pat, 0, 188);
            }
            if (pmtPacket != null) {
                byte[] pmt = withNextContinuity(pmtPacket, false);
                framed.write(pmt, 0, 188);
            }
            framed.write(segmentData.toByteArray(), 0, segmentData.size());
            segmentData.reset();

            long duration = (System.currentTimeMillis() - segmentStart) / 1000L;
            if (duration < 1L) duration = 2L;
            if (duration > 5L) duration = 5L;

            synchronized (lock) {
                segments.addLast(new TsSegment(nextSequence++, framed.toByteArray(), duration));
                while (segments.size() > MAX_SEGMENTS) segments.removeFirst();
                lock.notifyAll();
            }
        }

        byte[] playlist(long waitMs) {
            long deadline = System.currentTimeMillis() + waitMs;
            synchronized (lock) {
                while (running && segments.size() < 2 && System.currentTimeMillis() < deadline) {
                    long left = deadline - System.currentTimeMillis();
                    if (left <= 0) break;
                    try { lock.wait(left); } catch (InterruptedException ignored) { break; }
                }
                StringBuilder sb = new StringBuilder();
                sb.append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:5\n");
                if (!segments.isEmpty()) {
                    sb.append("#EXT-X-MEDIA-SEQUENCE:").append(segments.peekFirst().seq).append('\n');
                    for (TsSegment seg : segments) {
                        sb.append("#EXTINF:").append(seg.duration).append(".00,\n");
                        sb.append("ts_").append(seg.seq).append(".ts\n");
                    }
                }
                return sb.toString().getBytes(StandardCharsets.UTF_8);
            }
        }

        byte[] segment(long seq) {
            synchronized (lock) {
                for (TsSegment seg : segments) if (seg.seq == seq) return seg.data;
            }
            return null;
        }

        private void sleep(long ms) {
            try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
        }

        private final class TsSegment {
            final long seq;
            final byte[] data;
            final long duration;
            TsSegment(long seq, byte[] data, long duration) {
                this.seq = seq;
                this.data = data;
                this.duration = duration;
            }
        }
    }
}

package com.wenku8.reader.util;

import com.wenku8.reader.App;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 极简 HTTP 客户端：只用 HttpURLConnection，不依赖第三方库。
 * 负责 UA、Cookie、GBK 解码、gzip 解压。
 */
public final class Http {

    public static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/121.0.0.0 Safari/537.36";

    /**
     * wenku8 的镜像域名（尤其是 .cc）用的是和域名不匹配的证书，
     * 系统校验会直接抛 SSLHandshakeException，导致搜索、目录、正文全部失败。
     * 这里只对本站放行证书校验，其余逻辑不变。
     */
    static {
        try {
            TrustManager[] trustAll = new TrustManager[]{new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }};
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(null, trustAll, new SecureRandom());
            HttpsURLConnection.setDefaultSSLSocketFactory(sc.getSocketFactory());
            HttpsURLConnection.setDefaultHostnameVerifier(new HostnameVerifier() {
                @Override
                public boolean verify(String hostname, SSLSession session) {
                    return hostname != null && hostname.contains("wenku8");
                }
            });
        } catch (Exception ignored) {
        }
    }

    private static final Pattern CHARSET_HDR =
            Pattern.compile("charset\\s*=\\s*[\"']?([\\w\\-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CHARSET_META =
            Pattern.compile("charset\\s*=\\s*[\"']?([\\w\\-]+)", Pattern.CASE_INSENSITIVE);

    public static class Resp {
        public int code;
        public String finalUrl;
        public String contentType;
        public Map<String, List<String>> headers = new LinkedHashMap<>();
        public byte[] data = new byte[0];
        public String text = "";

        public String header(String name) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                    return e.getValue() != null && !e.getValue().isEmpty() ? e.getValue().get(0) : null;
                }
            }
            return null;
        }
    }

    private Http() {
    }

    public static Resp get(String url, String referer) throws IOException {
        return request("GET", url, null, referer, 15000, 40000);
    }

    public static Resp get(String url, String referer, int connectMs, int readMs) throws IOException {
        return request("GET", url, null, referer, connectMs, readMs);
    }

    public static Resp post(String url, Map<String, String> form, String referer) throws IOException {
        StringBuilder sb = new StringBuilder();
        if (form != null) {
            for (Map.Entry<String, String> e : form.entrySet()) {
                if (sb.length() > 0) sb.append('&');
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8"));
                sb.append('=');
                sb.append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
            }
        }
        return request("POST", url, sb.toString().getBytes(StandardCharsets.UTF_8), referer, 15000, 40000);
    }

    private static Resp request(String method, String url, byte[] body, String referer,
                                int connectMs, int readMs) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept",
                    "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            conn.setRequestProperty("Cache-Control", "no-cache");
            if (referer != null && referer.length() > 0) {
                conn.setRequestProperty("Referer", referer);
            }
            String cookie = cookieHeader();
            // WebView 里的登录态只存在 CookieManager，按请求域实时合并进来，
            // 否则「在网页里登录 → 下载」会拿不到 Cookie，被站点当成未登录。
            try {
                String webCk = android.webkit.CookieManager.getInstance().getCookie(url);
                if (webCk != null && webCk.length() > 0) cookie = mergeCookies(cookie, webCk);
            } catch (Throwable ignored) {
            }
            if (cookie.length() > 0) {
                conn.setRequestProperty("Cookie", cookie);
            }
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                conn.setFixedLengthStreamingMode(body.length);
                OutputStream os = conn.getOutputStream();
                os.write(body);
                os.flush();
                os.close();
            }

            Resp r = new Resp();
            r.code = conn.getResponseCode();
            r.finalUrl = conn.getURL().toString();
            r.contentType = conn.getContentType();
            r.headers = conn.getHeaderFields();

            InputStream is = null;
            if (r.code >= 400) {
                is = conn.getErrorStream();
            } else {
                is = conn.getInputStream();
            }
            if (is == null) {
                r.data = new byte[0];
            } else {
                String enc = conn.getContentEncoding();
                if (enc != null && enc.toLowerCase().contains("gzip")) {
                    is = new GZIPInputStream(is);
                }
                r.data = readAll(is);
                is.close();
            }
            r.text = decode(r.data, r.contentType);
            // 服务端会在响应里刷新 cookie（登录态、访问统计），不同步回来本地就是旧值
            try {
                Session.absorb(r.headers);
            } catch (Throwable ignored) {
            }
            return r;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 合并两份 Cookie，同名时以 b 为准 */
    private static String mergeCookies(String a, String b) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        collect(map, a);
        collect(map, b);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static void collect(Map<String, String> map, String raw) {
        if (raw == null) return;
        for (String part : raw.split(";")) {
            String p = part.trim();
            if (p.length() == 0) continue;
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            map.put(p.substring(0, eq).trim(), p.substring(eq + 1).trim());
        }
    }

    /** 额外的 Cookie（例如从浏览器手工导入的登录态），会与本地保存的 Cookie 合并 */
    public static volatile String extraCookie = null;

    public static String cookieHeader() {
        try {
            StringBuilder sb = new StringBuilder();
            if (App.prefs != null) {
                String c = App.prefs.getCookie();
                if (c != null && c.trim().length() > 0) sb.append(c.trim());
            }
            if (extraCookie != null && extraCookie.trim().length() > 0) {
                if (sb.length() > 0 && !sb.toString().endsWith(";")) sb.append("; ");
                sb.append(extraCookie.trim());
            }
            return sb.toString();
        } catch (Throwable t) {
            return extraCookie == null ? "" : extraCookie;
        }
    }

    public static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(4096, is.available()));
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    /**
     * 按响应头或页面 meta 解码，默认 GBK（wenku8 全站 GBK）。
     */
    public static String decode(byte[] data, String contentType) {
        String cs = null;
        if (contentType != null) {
            Matcher m = CHARSET_HDR.matcher(contentType);
            if (m.find()) cs = m.group(1);
        }
        if (cs == null || cs.length() == 0) {
            int len = Math.min(data.length, 3000);
            String head = new String(data, 0, len, StandardCharsets.ISO_8859_1);
            Matcher m = CHARSET_META.matcher(head);
            if (m.find()) cs = m.group(1);
        }
        if (cs == null || cs.length() == 0) cs = "GBK";
        // 修正不规范写法
        if (cs.equalsIgnoreCase("gb2312") || cs.equalsIgnoreCase("gbk")) cs = "GBK";
        try {
            Charset c = Charset.forName(cs);
            return new String(data, c);
        } catch (Exception e) {
            try {
                return new String(data, "GBK");
            } catch (Exception ignored) {
                return new String(data, StandardCharsets.UTF_8);
            }
        }
    }
}

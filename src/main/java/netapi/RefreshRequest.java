package netapi;

import com.coloryr.allmusic.libs.org.apache.hc.client5.http.classic.methods.HttpPost;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.config.Configurable;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.config.RequestConfig;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.cookie.Cookie;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.cookie.CookieOrigin;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.cookie.CookieSpec;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.cookie.CookieStore;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.cookie.MalformedCookieException;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.cookie.StandardCookieSpec;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.entity.UrlEncodedFormEntity;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.impl.cookie.BasicClientCookie;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.impl.cookie.RFC6265LaxSpec;
import com.coloryr.allmusic.libs.org.apache.hc.core5.http.Header;
import com.coloryr.allmusic.libs.org.apache.hc.core5.http.message.BasicNameValuePair;
import com.coloryr.allmusic.server.core.music.MusicHttpClient;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

/** 仅供网易云登录续期使用。普通点歌请求仍由 HttpClient 按域名和路径管理 Cookie。 */
final class RefreshRequest {
    private static final String PATH = "/api/login/token/refresh";
    private static final String DEVICE_ID = deviceId();
    private static final String OS_NAME = System.getProperty("os.name", "");
    private static final String HOST = OS_NAME.startsWith("Mac") ? "osx" : OS_NAME.startsWith("Linux") ? "linux" : "pc";
    private static final String USER_AGENT = "NeteaseMusic 9.0.90/5038 (iPhone; iOS 16.2; zh_CN)";
    private static final String MAC_USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private final URI endpoint;
    private final Map<String, Cookie> cookies = new HashMap<>();

    RefreshRequest(CookieStore session, URI account, URI endpoint) {
        this.endpoint = endpoint.resolve(PATH.replace("/api/", "/eapi/"));
        if (!account.getScheme().equalsIgnoreCase(endpoint.getScheme())
                || !(account.getHost().equalsIgnoreCase(endpoint.getHost())
                || ("music.163.com".equalsIgnoreCase(account.getHost())
                && "interfacepc.music.163.com".equalsIgnoreCase(endpoint.getHost())))) {
            throw new IllegalArgumentException("续期域名与登录会话不匹配");
        }
        // 只使用刚通过网页登录检查的会话，避免选中其他域或其他路径下的同名凭据。
        for (Cookie cookie : NetApiHttpClient.cookiesFor(session, account)) {
            if (cookie.getValue() == null || cookie.getValue().isEmpty()) continue;
            Cookie old = cookies.get(cookie.getName());
            if (old == null || cookie.getPath().length() > old.getPath().length()) {
                cookies.put(cookie.getName(), cookie);
            }
        }
        for (Cookie cookie : NetApiHttpClient.cookiesFor(session, this.endpoint)) {
            if ("NMTID".equals(cookie.getName())) cookies.put("NMTID", cookie);
        }
    }

    private static String deviceId() {
        byte[] bytes = new byte[26];
        new SecureRandom().nextBytes(bytes);
        return CryptoUtil.byteArrToHex(bytes);
    }

    private String value(String key, String fallback) {
        Cookie cookie = cookies.get(key);
        return cookie == null ? fallback : cookie.getValue();
    }

    String loginToken() {
        return value("MUSIC_U", null);
    }

    // 字段和缺省值与 SPlayer-Next 的 processCookieObject 和 EAPI 分支一致。
    private JsonObject header(long now, int sequence) {
        String os = value("os", HOST);
        String appver;
        String osver;
        String channel = "netease";
        switch (os) {
            case "linux": appver = "1.2.1.0428"; osver = "Deepin 20.9"; break;
            case "osx": appver = "3.1.10.5100"; osver = "15.5"; break;
            case "android": appver = "8.20.20.231215173437"; osver = "14"; channel = "xiaomi"; break;
            case "iphone":
            case "iPhone OS": appver = "9.0.90"; osver = "16.2"; channel = "distribution"; break;
            default: appver = "3.1.29.205117"; osver = "Microsoft-Windows-10-Professional-build-19045-64bit";
        }
        if (!cookies.containsKey("os")) {
            String type = "osx".equals(HOST) ? "Darwin" : OS_NAME.startsWith("Windows") ? "Windows_NT" : OS_NAME;
            osver = type + " " + System.getProperty("os.version", "");
        }
        JsonObject header = new JsonObject();
        header.addProperty("osver", value("osver", osver));
        header.addProperty("deviceId", value("deviceId", DEVICE_ID));
        header.addProperty("os", os);
        header.addProperty("appver", value("appver", appver));
        header.addProperty("versioncode", value("versioncode", "140"));
        header.addProperty("mobilename", value("mobilename", ""));
        header.addProperty("buildver", value("buildver", Long.toString(now / 1000)));
        header.addProperty("resolution", value("resolution", "1920x1080"));
        header.addProperty("__csrf", value("__csrf", ""));
        header.addProperty("channel", value("channel", channel));
        header.addProperty("requestId", String.format(Locale.ROOT, "%d_%04d", now, sequence));
        header.addProperty("MUSIC_U", loginToken());
        if (cookies.containsKey("MUSIC_A")) header.addProperty("MUSIC_A", value("MUSIC_A", ""));
        if (cookies.containsKey("NMTID")) header.addProperty("NMTID", value("NMTID", ""));
        return header;
    }

    private static String encode(String value) throws IOException {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20").replace("%21", "!")
                .replace("%27", "'").replace("%28", "(").replace("%29", ")").replace("%7E", "~");
    }

    HttpPost build(long now, int sequence) throws IOException {
        JsonObject header = header(now, sequence);
        StringJoiner cookie = new StringJoiner("; ");
        for (Map.Entry<String, JsonElement> field : header.entrySet()) {
            cookie.add(field.getKey() + "=" + encode(field.getValue().getAsString()));
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("e_r", false);
        payload.add("header", header);

        HttpPost request = new HttpPost(endpoint);
        RequestConfig defaults = MusicHttpClient.client instanceof Configurable
                ? ((Configurable) MusicHttpClient.client).getConfig() : RequestConfig.DEFAULT;
        // 禁止转发登录凭据。收到成功响应后再合并 Set-Cookie。
        request.setConfig(RequestConfig.copy(defaults).setRedirectsEnabled(false)
                .setCookieSpec(StandardCookieSpec.IGNORE).build());
        request.setHeader("Content-Type", "application/x-www-form-urlencoded");
        request.setHeader("Cookie", cookie.toString());
        request.setHeader("User-Agent", "osx".equals(header.get("os").getAsString()) ? MAC_USER_AGENT : USER_AGENT);
        // JSON.stringify 使用紧凑 JSON，不能用 AllMusic 配置文件的缩进格式。
        request.setEntity(new UrlEncodedFormEntity(Collections.singletonList(
                new BasicNameValuePair("params", CryptoUtil.eapi(PATH, payload.toString()).params))));
        return request;
    }

    enum Update { MISSING, INVALID, RENEWED }

    Update apply(CookieStore session, Header[] headers) {
        boolean secure = "https".equalsIgnoreCase(endpoint.getScheme());
        int port = endpoint.getPort() >= 0 ? endpoint.getPort() : secure ? 443 : 80;
        CookieOrigin origin = new CookieOrigin(endpoint.getHost(), port, endpoint.getPath(), secure);
        CookieSpec spec = new RFC6265LaxSpec();
        Map<String, Cookie> received = new HashMap<>();
        for (Header header : headers) {
            try {
                for (Cookie cookie : spec.parse(header, origin)) {
                    spec.validate(cookie, origin);
                    received.put(cookie.getName(), cookie);
                }
            } catch (MalformedCookieException ignored) {
                // 异常消息可能包含 Cookie 原文。
            }
        }
        Cookie nmtid = received.get("NMTID");
        if (nmtid != null) session.addCookie(nmtid);
        Cookie token = received.get("MUSIC_U");
        if (token == null) return Update.MISSING;
        if (token.isExpired(Instant.now())) {
            // 只有通过业务校验的响应才能显式删除登录 Cookie。
            session.addCookie(replacement(token));
            return Update.INVALID;
        }
        if (token.getValue() == null || token.getValue().isEmpty()) {
            return Update.INVALID;
        }
        Cookie renewed = replacement(token);
        session.addCookie(renewed);
        Cookie csrf = received.get("__csrf");
        if (csrf != null) session.addCookie(replacement(csrf));
        cookies.put("MUSIC_U", renewed);
        return Update.RENEWED;
    }

    // 新登录凭据替换原网页会话的对应条目，不覆盖其他域、其他路径下的同名 Cookie。
    private Cookie replacement(Cookie issued) {
        Cookie scope = cookies.getOrDefault(issued.getName(), cookies.get("MUSIC_U"));
        BasicClientCookie result = new BasicClientCookie(issued.getName(), issued.getValue());
        result.setDomain(scope.getDomain());
        if (scope.containsAttribute("domain")) result.setAttribute("domain", scope.getDomain());
        result.setPath(scope.getPath());
        result.setSecure(issued.isSecure() || scope.isSecure());
        result.setHttpOnly(issued.isHttpOnly() || scope.isHttpOnly());
        result.setExpiryDate(issued.getExpiryInstant());
        return result;
    }
}

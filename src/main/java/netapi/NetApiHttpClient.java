package netapi;

import com.coloryr.allmusic.libs.org.apache.hc.client5.http.classic.methods.HttpGet;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.classic.methods.HttpPost;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.cookie.Cookie;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.cookie.CookieStore;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.entity.UrlEncodedFormEntity;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.protocol.HttpClientContext;
import com.coloryr.allmusic.libs.org.apache.hc.core5.http.HttpEntity;
import com.coloryr.allmusic.libs.org.apache.hc.core5.http.ParseException;
import com.coloryr.allmusic.libs.org.apache.hc.core5.http.NameValuePair;
import com.coloryr.allmusic.libs.org.apache.hc.core5.http.io.entity.EntityUtils;
import com.coloryr.allmusic.libs.org.apache.hc.core5.http.message.BasicNameValuePair;
import com.coloryr.allmusic.server.core.AllMusic;
import com.coloryr.allmusic.server.core.music.MusicHttpClient;
import com.coloryr.allmusic.server.core.objs.HttpResObj;
import com.coloryr.allmusic.libs.org.apache.hc.core5.http.Header;
import netapi.obj.EncResObj;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.time.Instant;
import java.util.stream.Collectors;
import java.util.List;
import java.util.Map;

public class NetApiHttpClient {

    public static HttpResObj get(String path, String data) {
        try {
            data = URLEncoder.encode(data, StandardCharsets.UTF_8.toString());
            HttpGet request = new HttpGet(path + data);
            request.setHeader("referer", "https://music.163.com");
            request.setHeader("content-type", "application/json;charset=UTF-8");
            request.setHeader("user-agent", MusicHttpClient.UserAgent);
            HttpClientContext context = HttpClientContext.create();
            CookieStore cookieStore = MusicHttpClient.createCookieStore();
            context.setCookieStore(cookieStore);
            try (CloseableHttpResponse response = MusicHttpClient.client.execute(request, context)) {
                MusicHttpClient.saveCookies(cookieStore);
                int httpCode = response.getCode();
                HttpEntity entity = response.getEntity();
                if (entity == null) {
                    AllMusic.log.data("<light_purple>[AllMusic3]<red>获取网页错误");
                    return null;
                }
                InputStream inputStream = entity.getContent();
                boolean ok = httpCode == 200;
                ByteArrayOutputStream result = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int length;
                while ((length = inputStream.read(buffer)) != -1) {
                    result.write(buffer, 0, length);
                }
                inputStream.close();
                EntityUtils.consume(entity);
                String data1 = result.toString(StandardCharsets.UTF_8.toString());
                if (!ok) {
                    AllMusic.log.data("<light_purple>[AllMusic3]<red>服务器返回错误：" + data1);
                }
                return new HttpResObj(data1, ok);
            }
        } catch (Exception e) {
            AllMusic.log.data("<light_purple>[AllMusic3]<red>获取网页错误");
            e.printStackTrace();
        }
        return null;
    }

    public static HttpResObj post(String url, JsonObject data, EncryptType type, String ourl) {
        try {
            return post(url, data, type, ourl, MusicHttpClient.createCookieStore());
        } catch (Exception e) {
            AllMusic.log.data("<light_purple>[AllMusic3]<red>获取网页错误");
            e.printStackTrace();
            return null;
        }
    }

    enum CookieUpdate { NOT_SENT, NOT_APPLIED, SAVED, WRITE_FAILED }

    static final class Result extends HttpResObj {
        final CookieUpdate cookieUpdate;
        final int status;

        Result(String body, int status, CookieUpdate cookieUpdate) {
            super(body, status == 200);
            this.status = status;
            this.cookieUpdate = cookieUpdate;
        }
    }

    static List<Cookie> cookiesFor(CookieStore store, URI uri) {
        String host = uri.getHost();
        return store.getCookies().stream().filter(cookie -> {
            String domain = cookie.getDomain();
            if (domain.startsWith(".")) domain = domain.substring(1);
            return !cookie.isExpired(Instant.now()) && pathMatches(uri.getPath(), cookie.getPath())
                    && (!cookie.isSecure() || "https".equals(uri.getScheme()))
                    && (host.equalsIgnoreCase(domain)
                    || (cookie.containsAttribute("domain") && host.endsWith("." + domain)));
        }).collect(Collectors.toList());
    }

    private static boolean pathMatches(String path, String scope) {
        if (scope == null || scope.isEmpty() || scope.equals("/")) return true;
        return path.equals(scope) || path.startsWith(scope.endsWith("/") ? scope : scope + "/");
    }

    static Result post(String url, JsonObject data, EncryptType type, String ourl, CookieStore cookieStore)
            throws IOException, URISyntaxException, ParseException {
        HttpPost request = new HttpPost(url);
        request.setHeader("Content-Type", "application/x-www-form-urlencoded");
        request.setHeader("Referer", "https://music.163.com");
        HttpClientContext context = HttpClientContext.create();
        context.setCookieStore(cookieStore);
        EncResObj res;
        if (type == EncryptType.WEAPI) url = url.replaceFirst("/(?:we)?api/", "/weapi/");
        if (type == EncryptType.EAPI) url = url.replaceFirst("/e?api/", "/eapi/");
        request.setUri(URI.create(url));
        List<Cookie> cookies = cookiesFor(cookieStore, request.getUri());
        if (type == EncryptType.WEAPI) {
            request.setHeader("User-Agent", MusicHttpClient.UserAgent);
            String csrfToken = "";
            for (Cookie cookie : cookies) {
                if (cookie.getName().equalsIgnoreCase("__csrf")) {
                    csrfToken = cookie.getValue();
                }
            }
            data.addProperty("csrf_token", csrfToken);
            res = CryptoUtil.weapiEncrypt(AllMusic.gson.toJson(data));
            List<NameValuePair> params = new ArrayList<>();
            params.add(new BasicNameValuePair("params", res.params));
            params.add(new BasicNameValuePair("encSecKey", res.encSecKey));
            request.setEntity(new UrlEncodedFormEntity(params));
        } else if (type == EncryptType.EAPI) {
            request.setHeader("User-Agent", "Mozilla/5.0 (Linux; Android 9; PCT-AL10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/70.0.3538.64 HuaweiBrowser/10.0.3.311 Mobile Safari/537.36");
            JsonObject header = new JsonObject();
            header.addProperty("appver", "8.10.90");
            header.addProperty("versioncode", "140");
            header.addProperty("buildver", Long.toString(Instant.now().getEpochSecond()));
            header.addProperty("resolution", "1920x1080");
            header.addProperty("os", "android");
            String requestId = System.currentTimeMillis() + "_" + (int) (Math.random() * 10000);
            header.addProperty("requestId", requestId);
            for (Cookie cookie : cookies) {
                if (cookie.getName().equalsIgnoreCase("MUSIC_U")) {
                    header.addProperty("MUSIC_U", cookie.getValue());
                } else if (cookie.getName().equalsIgnoreCase("MUSIC_A")) {
                    header.addProperty("MUSIC_A", cookie.getValue());
                } else if (cookie.getName().equalsIgnoreCase("channel")) {
                    header.addProperty("channel", cookie.getValue());
                } else if (cookie.getName().equalsIgnoreCase("mobilename")) {
                    header.addProperty("mobilename", cookie.getValue());
                } else if (cookie.getName().equalsIgnoreCase("osver")) {
                    header.addProperty("osver", cookie.getValue());
                } else if (cookie.getName().equalsIgnoreCase("__csrf")) {
                    header.addProperty("__csrf", cookie.getValue());
                }
            }
            data.add("header", header);
            data.addProperty("e_r", false);
            res = CryptoUtil.eapi(ourl, data);
            List<NameValuePair> params = new ArrayList<>();
            params.add(new BasicNameValuePair("params", res.params));
            request.setEntity(new UrlEncodedFormEntity(params));
        } else {
            List<NameValuePair> params = new ArrayList<>();
            for (Map.Entry<String, JsonElement> item : data.entrySet()) {
                params.add(new BasicNameValuePair(item.getKey(), item.getValue().getAsString()));
            }
            request.setEntity(new UrlEncodedFormEntity(params));
        }
        try (CloseableHttpResponse response = MusicHttpClient.client.execute(request, context)) {
            int httpCode = response.getCode();
            boolean saved = MusicHttpClient.persistCookies(cookieStore);
            HttpEntity entity = response.getEntity();
            String body = entity == null ? "" : EntityUtils.toString(entity, StandardCharsets.UTF_8);
            CookieUpdate update = CookieUpdate.NOT_SENT;
            if (!saved) {
                update = CookieUpdate.WRITE_FAILED;
            } else if ("/api/login/token/refresh".equals(ourl)) {
                update = refreshCookie(response, cookieStore, request.getUri());
            }
            return new Result(body, httpCode, update);
        }
    }

    private static CookieUpdate refreshCookie(CloseableHttpResponse response, CookieStore store, URI uri) {
        CookieUpdate update = CookieUpdate.NOT_SENT;
        for (Header header : response.getHeaders("Set-Cookie")) {
            String pair = header.getValue().split(";", 2)[0].trim();
            if (!pair.startsWith("MUSIC_U=")) continue;
            update = CookieUpdate.NOT_APPLIED;
            String token = pair.substring(8);
            if (!token.isEmpty() && cookiesFor(store, uri).stream().anyMatch(cookie ->
                    cookie.getName().equals("MUSIC_U") && cookie.getValue().equals(token))) {
                return CookieUpdate.SAVED;
            }
        }
        return update;
    }
}

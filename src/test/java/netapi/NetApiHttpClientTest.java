package netapi;

import com.coloryr.allmusic.libs.org.apache.hc.client5.http.DnsResolver;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.classic.methods.HttpPost;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.cookie.CookieStore;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.impl.classic.HttpClients;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.impl.cookie.BasicClientCookie;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import com.coloryr.allmusic.libs.org.apache.hc.core5.http.io.entity.EntityUtils;
import com.coloryr.allmusic.server.core.AllMusic;
import com.coloryr.allmusic.server.core.music.MusicHttpClient;
import com.coloryr.allmusic.server.core.side.IAllMusicLogger;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NetApiHttpClientTest {
    @TempDir Path dir;
    private HttpServer server;
    private Path cookieFile;
    private String web;
    private String client;
    private String webCookie;
    private String refreshCookie;
    private String userAgent;
    private String form;
    private int cookieHeaders;
    private int refreshes;
    private int redirects;
    private int responseStatus = 200;
    private String responseDomain = "Domain=.music.163.com; ";
    private final List<String> logs = new ArrayList<>();

    @BeforeEach
    void init() throws Exception {
        AllMusic.log = new IAllMusicLogger() {
            public void data(String message) { logs.add(message); }
            public void data(Component message) {}
        };
        cookieFile = dir.resolve("cookie.json");
        Files.write(cookieFile, ("[{\"name\":\"MUSIC_U\",\"value\":\"initial\","
                + "\"domain\":\"music.163.com\",\"hostOnly\":true,\"path\":\"/\"}]")
                .getBytes(StandardCharsets.UTF_8));
        MusicHttpClient.loadCookies(cookieFile);

        InetAddress loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        server = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        web = "http://music.163.com:" + server.getAddress().getPort();
        client = "http://interfacepc.music.163.com:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String cookies = exchange.getRequestHeaders().getFirst("Cookie");
            if (path.equals("/weapi/w/nuser/account/get")) {
                webCookie = cookies;
            } else if (path.equals("/eapi/login/token/refresh")) {
                refreshCookie = cookies;
                userAgent = exchange.getRequestHeaders().getFirst("User-Agent");
                cookieHeaders = exchange.getRequestHeaders().get("Cookie").size();
                refreshes++;
                form = new BufferedReader(new InputStreamReader(exchange.getRequestBody(), StandardCharsets.UTF_8)).readLine();
                exchange.getResponseHeaders().add("Set-Cookie",
                        "MUSIC_U=rotated; " + responseDomain + "Path=/; Max-Age=86400; HttpOnly");
                exchange.getResponseHeaders().add("Set-Cookie",
                        "__csrf=csrf-rotated; " + responseDomain + "Path=/; Max-Age=86400; HttpOnly");
                if (responseStatus == 307) exchange.getResponseHeaders().add("Location", web + "/unexpected");
            } else {
                redirects++;
            }
            byte[] response = (path.equals("/eapi/login/token/refresh")
                    ? "{\"code\":200,\"bizCode\":\"200\"}"
                    : "{\"code\":200,\"profile\":{\"userId\":1}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(path.equals("/eapi/login/token/refresh") ? responseStatus : 200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        DnsResolver resolver = new DnsResolver() {
            public InetAddress[] resolve(String host) { return new InetAddress[] {loopback}; }
            public String resolveCanonicalHostname(String host) { return host; }
        };
        MusicHttpClient.client = HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(resolver).build())
                .build();
    }

    @AfterEach
    void close() throws IOException {
        if (server != null) server.stop(0);
        if (MusicHttpClient.client != null) MusicHttpClient.client.close();
    }

    private void put(String name, String value, String domain, String path) {
        BasicClientCookie cookie = new BasicClientCookie(name, value);
        cookie.setDomain(domain);
        cookie.setPath(path);
        MusicHttpClient.createCookieStore().addCookie(cookie);
    }

    private void prepareWebSession() {
        put("deviceId", "test-device", "music.163.com", "/");
        put("NMTID", "test-nmtid", "music.163.com", "/");
        put("__csrf", "old-csrf", "music.163.com", "/");
        put("os", "pc", "music.163.com", "/");
        put("osver", "OS + 1", "music.163.com", "/");
        put("other", "web-only", "music.163.com", "/");
        put("MUSIC_U", "unrelated", "example.org", "/");
        put("MUSIC_U", "wrong-path", "music.163.com", "/other");
    }

    @Test void matchesSPlayerRefreshRequest() throws Exception {
        prepareWebSession();
        // SPlayer-Next 398b513d 的 login_refresh + createRequest，同一组测试数据和固定时间、序号。
        RefreshRequest refresh = new RefreshRequest(MusicHttpClient.createCookieStore(),
                URI.create("https://music.163.com/weapi/w/nuser/account/get"),
                URI.create("https://interfacepc.music.163.com"));
        HttpPost post = refresh.build(1800000000123L, 42);
        String fields = String.join("\n", post.getUri().toString(), post.getMethod(),
                post.getFirstHeader("User-Agent").getValue(), post.getFirstHeader("Content-Type").getValue(),
                post.getFirstHeader("Cookie").getValue(), EntityUtils.toString(post.getEntity()));
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(fields.getBytes(StandardCharsets.UTF_8));
        assertEquals("1AE530B4C90F7FACBA4012838E3E13FDB9A49CB3F344138F940378C15F2ED067",
                CryptoUtil.byteArrToHex(digest));
    }

    @Test void refreshUsesIdenticalFieldsInCookieAndEapiPayload() throws Exception {
        prepareWebSession();
        LoginRefresh refresh = new LoginRefresh(web, client);
        refresh.check(MusicHttpClient.createCookieStore());
        assertTrue(logs.isEmpty());
        assertTrue(webCookie.contains("MUSIC_U=initial"));
        assertEquals(1, cookieHeaders);
        assertTrue(userAgent.startsWith("NeteaseMusic "));
        assertTrue(refreshCookie.contains("osver=OS%20%2B%201"));
        JsonObject header = new JsonObject();
        for (String field : refreshCookie.split("; ")) {
            String[] pair = field.split("=", 2);
            assertFalse(header.has(pair[0]));
            header.addProperty(pair[0], URLDecoder.decode(pair[1], "UTF-8"));
        }
        assertEquals(13, header.size());
        assertEquals("initial", header.get("MUSIC_U").getAsString());
        assertEquals("old-csrf", header.get("__csrf").getAsString());
        assertEquals("test-device", header.get("deviceId").getAsString());
        assertEquals("test-nmtid", header.get("NMTID").getAsString());
        assertEquals("140", header.get("versioncode").getAsString());
        assertTrue(header.get("requestId").getAsString().matches("[0-9]+_0[0-9]{3}"));
        assertFalse(header.has("other"));
        JsonObject payload = new JsonObject();
        payload.addProperty("e_r", false);
        payload.add("header", header);
        assertEquals("params=" + CryptoUtil.eapi("/api/login/token/refresh", payload.toString()).params, form);

        MusicHttpClient.loadCookies(cookieFile);
        CookieStore reloaded = MusicHttpClient.createCookieStore();
        refresh.check(reloaded);
        assertTrue(webCookie.contains("MUSIC_U=rotated"));
        assertTrue(webCookie.contains("__csrf=csrf-rotated"));
        assertFalse(webCookie.contains("MUSIC_U=initial"));
        assertEquals(1, refreshes);
        assertTrue(NetApiHttpClient.cookiesFor(reloaded, URI.create("https://example.org/")).stream()
                .anyMatch(c -> "unrelated".equals(c.getValue())));
        assertTrue(NetApiHttpClient.cookiesFor(reloaded, URI.create(web + "/other")).stream()
                .anyMatch(c -> "wrong-path".equals(c.getValue())));
    }

    @Test void hostOnlyResponseUpdatesTheOriginalWebSession() throws Exception {
        responseDomain = "";
        LoginRefresh refresh = new LoginRefresh(web, client);
        refresh.check(MusicHttpClient.createCookieStore());
        assertTrue(logs.isEmpty());
        assertTrue(refreshCookie.matches(".*deviceId=[A-F0-9]{52}.*"));
        assertTrue(refreshCookie.contains("mobilename=;"));
        assertTrue(refreshCookie.contains("__csrf=;"));
        MusicHttpClient.loadCookies(cookieFile);
        refresh.check(MusicHttpClient.createCookieStore());
        assertTrue(webCookie.contains("MUSIC_U=rotated"));
        assertTrue(webCookie.contains("__csrf=csrf-rotated"));
        assertEquals(1, refreshes);
    }

    @Test void redirectDoesNotForwardCredentialsOrWriteCookies() throws Exception {
        responseStatus = 307;
        new LoginRefresh(web, client).check(MusicHttpClient.createCookieStore());
        assertEquals(0, redirects);
        assertEquals(1, refreshes);
        assertFalse(new String(Files.readAllBytes(cookieFile), StandardCharsets.UTF_8).contains("rotated"));
    }

    @Test void rejectsForeignCookieDomains() throws Exception {
        responseDomain = "Domain=example.org; ";
        new LoginRefresh(web, client).check(MusicHttpClient.createCookieStore());
        assertEquals(1, logs.size());
        assertFalse(new String(Files.readAllBytes(cookieFile), StandardCharsets.UTF_8).contains("rotated"));
    }
}

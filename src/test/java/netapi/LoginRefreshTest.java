package netapi;

import com.coloryr.allmusic.libs.org.apache.hc.client5.http.cookie.CookieStore;
import com.coloryr.allmusic.libs.org.apache.hc.client5.http.impl.classic.HttpClients;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import com.coloryr.allmusic.server.core.AllMusic;
import com.coloryr.allmusic.server.core.music.MusicHttpClient;
import com.coloryr.allmusic.server.core.side.IAllMusicLogger;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class LoginRefreshTest {
    @TempDir Path dir;
    Path file;
    final List<String> logs = new CopyOnWriteArrayList<>();
    static final String MISSING = "[AllMusic/netapi] 账号已登录，续期未收到 MUSIC_U（200），将自动重试";
    static final String RECOVERED = "[AllMusic/netapi] 登录续期已恢复";
    volatile String responseCookie;
    String statusBody = "{\"code\":200,\"profile\":{\"userId\":123}}";
    HttpServer server;
    String base;
    volatile CountDownLatch checked = new CountDownLatch(1);
    final CountDownLatch recovered = new CountDownLatch(1);
    int refreshes;
    volatile String accountCookie;
    LoginRefresh refresh;

    @BeforeEach void init() throws Exception {
        file = dir.resolve("cookie.json");
        importToken("initial");
        AllMusic.log = new IAllMusicLogger() {
            public void data(String msg) {
                logs.add(msg);
                if (RECOVERED.equals(msg)) recovered.countDown();
            }
            public void data(Component msg) {}
        };
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            boolean renew = exchange.getRequestURI().getPath().equals("/eapi/login/token/refresh");
            if (renew) {
                refreshes++;
                if (responseCookie != null) exchange.getResponseHeaders().add("Set-Cookie", responseCookie);
            } else {
                accountCookie = exchange.getRequestHeaders().getFirst("Cookie");
            }
            byte[] bytes = (renew ? "{\"code\":200}" : statusBody).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
            if (renew) checked.countDown();
        });
        server.start();
        MusicHttpClient.client = HttpClients.custom().disableAutomaticRetries().build();
        refresh = new LoginRefresh(base, base);
    }

    void importToken(String token) throws IOException {
        String json = "[{\"name\":\"MUSIC_U\",\"value\":\"" + token + "\",\"domain\":\"127.0.0.1\",\"path\":\"/\",\"hostOnly\":false}]";
        Files.write(file, json.getBytes(StandardCharsets.UTF_8));
        MusicHttpClient.loadCookies(file);
    }

    String token() {
        return NetApiHttpClient.cookiesFor(MusicHttpClient.createCookieStore(), URI.create(base + "/")).stream()
                .filter(c -> c.getName().equals("MUSIC_U")).map(c -> c.getValue()).findFirst().orElse(null);
    }

    @AfterEach void close() throws IOException { refresh.stop(); server.stop(0); MusicHttpClient.client.close(); }

    @Test void rotationSurvivesLateSaveAndRestart() throws Exception {
        CookieStore first = MusicHttpClient.createCookieStore();
        CookieStore pending = MusicHttpClient.createCookieStore();
        responseCookie = "MUSIC_U=rotated; Path=/; HttpOnly; Max-Age=86400";
        refresh.check(first);
        assertEquals("rotated", token());
        assertTrue(logs.isEmpty());
        assertFalse(Files.exists(dir.resolve("netapi-last-refresh.txt")));
        MusicHttpClient.saveCookies(pending);
        refresh.check(first);
        assertEquals(1, refreshes);
        assertTrue(accountCookie.contains("MUSIC_U=rotated"));
        MusicHttpClient.loadCookies(file);
        refresh.check(MusicHttpClient.createCookieStore());
        assertEquals(1, refreshes);
        assertTrue(logs.isEmpty());
        assertEquals("rotated", token());
        assertTrue(MusicHttpClient.createCookieStore().getCookies().get(0).isHttpOnly());
        assertNotNull(MusicHttpClient.createCookieStore().getCookies().get(0).getExpiryInstant());
        importToken("manual");
        assertFalse(MusicHttpClient.persistCookies(first));
        MusicHttpClient.loadCookies(file);
        assertEquals("manual", token());
    }

    @Test void deletionAndNoSetCookieDoNotCountAsRenewal() throws Exception {
        refresh.check(MusicHttpClient.createCookieStore());
        assertEquals(Collections.singletonList(MISSING), logs);
        assertEquals("initial", token());
        responseCookie = "MUSIC_U=; Path=/; Max-Age=0";
        refresh.check(MusicHttpClient.createCookieStore());
        assertEquals(2, refreshes);
        MusicHttpClient.loadCookies(file);
        assertNull(token());
        assertEquals(Arrays.asList(MISSING, "[AllMusic/netapi] 续期返回的 MUSIC_U 未生效，将自动重试"), logs);
    }

    @Test void repeatedMissingCookieLogsOnceAcrossReloadAndOnceOnRecovery() throws Exception {
        CookieStore session = MusicHttpClient.createCookieStore();
        for (int i = 0; i < 24; i++) refresh.check(session);
        MusicHttpClient.loadCookies(file);
        checked = new CountDownLatch(1);
        refresh.start();
        assertTrue(checked.await(5, TimeUnit.SECONDS));
        assertEquals(25, refreshes);
        assertEquals(Collections.singletonList(MISSING), logs);
        session = MusicHttpClient.createCookieStore();
        responseCookie = "MUSIC_U=rotated; Path=/";
        refresh.start();
        assertTrue(recovered.await(5, TimeUnit.SECONDS));
        refresh.check(session);
        assertEquals(26, refreshes);
        assertEquals(Arrays.asList(MISSING, RECOVERED), logs);
    }

    @Test void statusOutageDuringCooldownReportsItsOwnRecovery() {
        CookieStore session = MusicHttpClient.createCookieStore();
        responseCookie = "MUSIC_U=rotated; Path=/";
        refresh.check(session);
        String loggedIn = statusBody;
        statusBody = "{\"code\":503}";
        refresh.check(session);
        refresh.check(session);
        statusBody = loggedIn;
        refresh.check(session);
        refresh.check(session);
        assertEquals(1, refreshes);
        assertEquals(Arrays.asList("[AllMusic/netapi] 账号状态查询失败（503），将自动重试",
                "[AllMusic/netapi] 账号检查已恢复"), logs);
    }

    @Test void failedWriteDoesNotMarkSuccessAndCanBeRetried() throws Exception {
        CookieStore session = MusicHttpClient.createCookieStore();
        Files.move(file, dir.resolve("original.json"));
        Files.createDirectory(file);
        responseCookie = "MUSIC_U=rotated; Path=/";
        refresh.check(session);
        assertEquals("rotated", token());
        refresh.check(session);
        assertEquals(1, logs.size());
        assertTrue(logs.get(0).contains("保存 cookie.json 失败："));
        assertTrue(logs.get(0).contains(file.getFileName().toString()));
        Files.delete(file);
        refresh.check(session);
        assertEquals(2, logs.size());
        assertEquals(RECOVERED, logs.get(1));
        MusicHttpClient.loadCookies(file);
        assertEquals("rotated", token());
    }

    @Test void reloadReusesWorkerAndStopEndsIt() throws Exception {
        refresh.start();
        assertTrue(checked.await(4, TimeUnit.SECONDS));
        checked = new CountDownLatch(1);
        refresh.start();
        assertTrue(checked.await(4, TimeUnit.SECONDS));
        assertEquals(1, Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.getName().equals("AllMusic-netapi-refresh")).count());
        refresh.stop();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.getName().equals("AllMusic-netapi-refresh")) {
                t.join(4000);
                assertFalse(t.isAlive());
            }
        }
    }

    @Test void networkFailureAndLoggedOut() throws Exception {
        statusBody = "{\"code\":200,\"profile\":null}";
        refresh.check(MusicHttpClient.createCookieStore());
        refresh.check(MusicHttpClient.createCookieStore());
        server.stop(0);
        refresh.check(MusicHttpClient.createCookieStore());
        refresh.check(MusicHttpClient.createCookieStore());
        assertEquals("initial", token());
        assertEquals(0, refreshes);
        assertEquals(Arrays.asList("[AllMusic/netapi] 账号已退出，请更新 cookie.json 后执行 /music reload",
                "[AllMusic/netapi] 网易云请求失败，将自动重试"), logs);
    }
}

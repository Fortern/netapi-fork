package netapi;

import com.coloryr.allmusic.libs.org.apache.hc.client5.http.cookie.CookieStore;
import com.coloryr.allmusic.server.core.AllMusic;
import com.coloryr.allmusic.server.core.music.MusicHttpClient;
import com.google.gson.JsonObject;

import java.net.URI;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

final class LoginRefresh {
    private static final String REFRESH = "/api/login/token/refresh";
    private final String accountUrl;
    private final String refreshUrl;
    private long nextRefreshMillis;
    private ScheduledExecutorService worker;
    private ScheduledFuture<?> scheduled;

    LoginRefresh() {
        this("https://music.163.com", "https://interfacepc.music.163.com");
    }

    LoginRefresh(String web, String client) {
        accountUrl = web + "/api/w/nuser/account/get";
        refreshUrl = client + REFRESH;
    }

    synchronized void start() {
        if (worker == null) {
            worker = Executors.newSingleThreadScheduledExecutor(task -> {
                Thread thread = new Thread(task, "AllMusic-netapi-refresh");
                thread.setDaemon(true);
                return thread;
            });
        }
        if (scheduled != null) scheduled.cancel(false);
        CookieStore session = MusicHttpClient.createCookieStore();
        if (NetApiHttpClient.cookiesFor(session, URI.create(accountUrl)).stream()
                .noneMatch(cookie -> cookie.getName().equals("MUSIC_U") && !cookie.getValue().isEmpty())) return;

        scheduled = worker.scheduleWithFixedDelay(() -> {
            try {
                check(session);
            } catch (RuntimeException e) {
                log("续期检查未完成，稍后重试");
            }
        }, 0, 1, TimeUnit.HOURS);
    }

    synchronized void stop() {
        if (worker != null) worker.shutdownNow();
        worker = null;
        scheduled = null;
    }

    void check(CookieStore session) {
        NetApiHttpClient.Result status = NetApiHttpClient.post(accountUrl, new JsonObject(), EncryptType.WEAPI, null, session);
        JsonObject account = body(status);
        int code = code(status, account);
        JsonObject identity = account.has("account") && account.get("account").isJsonObject()
                ? account.getAsJsonObject("account") : null;
        boolean guest = (account.has("profile") && account.get("profile").isJsonNull())
                || (identity != null && identity.has("anonimous") && identity.get("anonimous").getAsBoolean());
        if (code == 301 || code == 401 || (code == 200 && guest)) {
            expired(session);
            return;
        }
        if (code != 200 || !account.has("profile") || !account.get("profile").isJsonObject()
                || !account.getAsJsonObject("profile").has("userId")) {
            log("账号状态查询失败 (" + code + ")，稍后重试");
            return;
        }
        if (System.currentTimeMillis() < nextRefreshMillis) return;
        if (session != MusicHttpClient.createCookieStore()) return;
        NetApiHttpClient.Result result = NetApiHttpClient.post(refreshUrl,
                new JsonObject(), EncryptType.EAPI, REFRESH, session);
        int refreshCode = code(result, body(result));
        if (refreshCode == 301 || refreshCode == 401) {
            expired(session);
        } else if (refreshCode == 200 && result.renewed && session == MusicHttpClient.createCookieStore()) {
            nextRefreshMillis = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1);
            log("登录已续期");
        } else {
            log("未确认登录续期 (" + refreshCode + ")，稍后重试");
        }
    }

    private static JsonObject body(NetApiHttpClient.Result result) {
        if (result == null || !result.ok || result.data.isEmpty()) return new JsonObject();
        return AllMusic.gson.fromJson(result.data, JsonObject.class);
    }

    private static int code(NetApiHttpClient.Result result, JsonObject body) {
        if (result == null) return -1;
        if (!result.ok) return result.status;
        return body.has("code") ? body.get("code").getAsInt() : -1;
    }

    private synchronized void expired(CookieStore session) {
        if (session != MusicHttpClient.createCookieStore() || scheduled == null) return;
        scheduled.cancel(false);
        log("账号已退出，请重新导入 cookie.json 并执行 /music reload");
    }

    private static void log(String message) {
        AllMusic.log.data("[AllMusic/netapi] " + message);
    }
}

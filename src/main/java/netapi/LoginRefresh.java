package netapi;

import com.coloryr.allmusic.libs.org.apache.hc.client5.http.cookie.CookieStore;
import com.coloryr.allmusic.libs.org.apache.hc.core5.http.ParseException;
import com.coloryr.allmusic.server.core.AllMusic;
import com.coloryr.allmusic.server.core.music.MusicHttpClient;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

final class LoginRefresh {
    private static final String REFRESH = "/api/login/token/refresh";
    private static final String WRITE_FAILED = "保存 cookie.json 失败";
    private String lastProblem;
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

        scheduled = worker.scheduleWithFixedDelay(() -> check(session), 0, 1, TimeUnit.HOURS);
    }

    synchronized void stop() {
        if (worker != null) worker.shutdownNow();
        worker = null;
        scheduled = null;
    }

    void check(CookieStore session) {
        try {
            checkLogin(session);
        } catch (IOException e) {
            problem(session, "网易云请求失败，将自动重试");
        } catch (ParseException | URISyntaxException | RuntimeException e) {
            problem(session, "登录检查异常，将自动重试");
        }
    }

    private void checkLogin(CookieStore session) throws IOException, URISyntaxException, ParseException {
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
            problem(session, code == -1 ? "账号状态响应无效，将自动重试" : "账号状态查询失败（" + code + "），将自动重试");
            return;
        }
        if (System.currentTimeMillis() < nextRefreshMillis) {
            if (status.cookieUpdate == NetApiHttpClient.CookieUpdate.WRITE_FAILED) problem(session, WRITE_FAILED);
            else healthy(session, false);
            return;
        }
        if (session != MusicHttpClient.createCookieStore()) return;
        NetApiHttpClient.Result result = NetApiHttpClient.post(refreshUrl,
                new JsonObject(), EncryptType.EAPI, REFRESH, session);
        int refreshCode = code(result, body(result));
        if (refreshCode == 301 || refreshCode == 401) {
            expired(session);
        } else if (refreshCode != 200) {
            problem(session, refreshCode == -1 ? "续期响应无效，将自动重试" : "登录续期失败（" + refreshCode + "），将自动重试");
        } else {
            switch (result.cookieUpdate) {
                case NOT_SENT:
                    problem(session, "账号已登录，续期未收到 MUSIC_U（200），将自动重试");
                    break;
                case NOT_APPLIED:
                    problem(session, "续期返回的 MUSIC_U 未生效，将自动重试");
                    break;
                case WRITE_FAILED:
                    problem(session, WRITE_FAILED);
                    break;
                case SAVED:
                    healthy(session, true);
                    break;
            }
        }
    }

    private static JsonObject body(NetApiHttpClient.Result result) {
        if (!result.ok || result.data.isEmpty()) return new JsonObject();
        return AllMusic.gson.fromJson(result.data, JsonObject.class);
    }

    private static int code(NetApiHttpClient.Result result, JsonObject body) {
        if (!result.ok) return result.status;
        return body.has("code") ? body.get("code").getAsInt() : -1;
    }

    private synchronized void expired(CookieStore session) {
        if (session != MusicHttpClient.createCookieStore()) return;
        if (scheduled != null) scheduled.cancel(false);
        problem(session, "账号已退出，请更新 cookie.json 后执行 /music reload");
    }

    private synchronized void problem(CookieStore session, String message) {
        if (session != MusicHttpClient.createCookieStore() || message.equals(lastProblem)) return;
        lastProblem = message;
        // 保存失败时 AllMusic 已记录具体文件错误。
        if (!WRITE_FAILED.equals(message)) log(message);
    }

    private synchronized void healthy(CookieStore session, boolean renewed) {
        if (session != MusicHttpClient.createCookieStore()) return;
        if (renewed) nextRefreshMillis = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1);
        if (lastProblem != null) {
            log(renewed ? "登录续期已恢复" : "账号检查已恢复");
            lastProblem = null;
        }
    }

    private static void log(String message) {
        AllMusic.log.data("[AllMusic/netapi] " + message);
    }
}

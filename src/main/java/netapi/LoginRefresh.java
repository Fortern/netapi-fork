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
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

final class LoginRefresh {
    private static final String WRITE_FAILED = "保存 cookie.json 失败";
    private String lastProblem;
    private final URI accountUrl;
    private final URI refreshUrl;
    private final LongSupplier clock;
    private String attemptedToken;
    private String refreshProblem;
    private long nextRefreshMillis;
    private ScheduledExecutorService worker;
    private ScheduledFuture<?> scheduled;

    LoginRefresh() {
        this("https://music.163.com", "https://interfacepc.music.163.com");
    }

    LoginRefresh(String web, String client) {
        this(web, client, System::currentTimeMillis);
    }

    LoginRefresh(String web, String client, LongSupplier clock) {
        accountUrl = URI.create(web + "/weapi/w/nuser/account/get");
        refreshUrl = URI.create(client);
        this.clock = clock;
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
        if (NetApiHttpClient.cookiesFor(session, accountUrl).stream()
                .noneMatch(cookie -> "MUSIC_U".equals(cookie.getName()) && !cookie.getValue().isEmpty())) return;

        scheduled = worker.scheduleWithFixedDelay(() -> check(session), 0, 1, TimeUnit.HOURS);
    }

    synchronized void stop() {
        if (worker != null) worker.shutdownNow();
        worker = null;
        scheduled = null;
        attemptedToken = null;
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
        NetApiHttpClient.Result status = checkAccount(session);
        if (status == null || session != MusicHttpClient.createCookieStore()) return;
        RefreshRequest request = new RefreshRequest(session, accountUrl, refreshUrl);
        String token = request.loginToken();
        if (token == null) {
            problem(session, "账号已登录，未找到可续期的 MUSIC_U，将重新检查");
            return;
        }
        // 同一份凭据每天只尝试一次。检查通过不能清除之前的续期故障。
        if (token.equals(attemptedToken) && clock.getAsLong() < nextRefreshMillis) {
            if (!status.saved) problem(session, WRITE_FAILED);
            else if (refreshProblem != null) problem(session, refreshProblem);
            else healthy(session, WRITE_FAILED.equals(lastProblem));
            return;
        }
        NetApiHttpClient.Result response;
        JsonObject reply;
        try {
            response = NetApiHttpClient.execute(request.build(clock.getAsLong(), ThreadLocalRandom.current().nextInt(1000)), null);
            reply = response.ok ? json(response.data) : new JsonObject();
        } catch (IOException e) {
            problem(session, "网易云续期请求失败，将自动重试");
            return;
        } catch (ParseException | RuntimeException e) {
            problem(session, "续期响应无效，将自动重试");
            return;
        }
        if (session != MusicHttpClient.createCookieStore()) return;
        int code = response.ok ? number(reply, "code") : response.status;
        boolean hasBizCode = code == 200 && reply.has("bizCode") && !reply.get("bizCode").isJsonNull();
        if (hasBizCode) code = number(reply, "bizCode");
        if (code != 200) {
            // 续期接口拒绝请求时，只有网页登录检查能确认账号已退出。
            if ((code == 301 || code == 401) && checkAccount(session) == null) return;
            String reason = code == -1 ? "续期响应无效，将自动重试"
                    : "登录续期失败（" + (hasBizCode ? "bizCode=" : "") + code + "），将自动重试";
            if (code == -1 || (code >= 500 && code < 600)) problem(session, reason);
            else complete(session, token, reason);
            return;
        }
        RefreshRequest.Update update = request.apply(session, response.setCookies);
        if (update == RefreshRequest.Update.MISSING) {
            complete(session, token, "账号已登录，续期未收到 MUSIC_U（200），将自动重试");
        } else if (update == RefreshRequest.Update.INVALID) {
            complete(session, token, "续期返回的 MUSIC_U 未生效，将自动重试");
        } else {
            complete(session, request.loginToken(), null);
        }
    }

    private NetApiHttpClient.Result checkAccount(CookieStore session) throws IOException, URISyntaxException, ParseException {
        NetApiHttpClient.Result status = NetApiHttpClient.post(accountUrl.toString(), new JsonObject(), EncryptType.WEAPI, null, session);
        JsonObject account = status.ok ? json(status.data) : new JsonObject();
        int code = status.ok ? number(account, "code") : status.status;
        JsonObject identity = account.has("account") && account.get("account").isJsonObject()
                ? account.getAsJsonObject("account") : null;
        boolean guest = (account.has("profile") && account.get("profile").isJsonNull())
                || (identity != null && identity.has("anonimous") && identity.get("anonimous").getAsBoolean());
        if (code == 301 || code == 401 || (code == 200 && guest)) {
            expired(session);
            return null;
        }
        if (code != 200 || !account.has("profile") || !account.get("profile").isJsonObject()
                || !account.getAsJsonObject("profile").has("userId")) {
            problem(session, code == -1 ? "账号状态响应无效，将自动重试" : "账号状态查询失败（" + code + "），将自动重试");
            return null;
        }
        return status;
    }

    private static JsonObject json(String text) {
        JsonObject object = AllMusic.gson.fromJson(text, JsonObject.class);
        return object == null ? new JsonObject() : object;
    }

    private static int number(JsonObject body, String field) {
        if (!body.has(field) || !body.get(field).isJsonPrimitive()) return -1;
        String value = body.get(field).getAsString();
        return value.matches("-?[0-9]{1,6}") ? Integer.parseInt(value) : -1;
    }

    private synchronized void complete(CookieStore session, String token, String failure) {
        if (session != MusicHttpClient.createCookieStore()) return;
        attemptedToken = token;
        nextRefreshMillis = clock.getAsLong() + TimeUnit.DAYS.toMillis(1);
        refreshProblem = failure;
        if (!MusicHttpClient.persistCookies(session)) problem(session, WRITE_FAILED);
        else if (failure != null) problem(session, failure);
        else healthy(session, true);
    }

    private synchronized void expired(CookieStore session) {
        if (session != MusicHttpClient.createCookieStore()) return;
        if (scheduled != null) scheduled.cancel(false);
        attemptedToken = null;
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
        if (lastProblem != null) {
            log(renewed ? "登录续期已恢复" : "账号检查已恢复");
            lastProblem = null;
        }
    }

    private static void log(String message) {
        AllMusic.log.data("[AllMusic/netapi] " + message);
    }
}

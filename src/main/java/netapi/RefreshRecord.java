package netapi;

import com.coloryr.allmusic.server.core.AllMusic;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.TimeUnit;

/** 只将成功续期的时间和新凭据的摘要写入磁盘。 */
final class RefreshRecord {
    private long lastRefreshAt = -1;
    private String tokenSha256;

    private RefreshRecord() {} // Gson

    RefreshRecord(String token, long now) {
        lastRefreshAt = now;
        tokenSha256 = fingerprint(token);
    }

    boolean isRecent(String token, long now) {
        return lastRefreshAt >= 0 && lastRefreshAt <= now
                && now - lastRefreshAt < TimeUnit.DAYS.toMillis(1)
                && fingerprint(token).equals(tokenSha256);
    }

    private static String fingerprint(String token) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return CryptoUtil.byteArrToHex(sha256.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static RefreshRecord load(Path file) {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return AllMusic.gson.fromJson(reader, RefreshRecord.class);
        } catch (IOException | JsonParseException | SecurityException ignored) {
            // 首次运行或记录损坏时，照常尝试续期。
            return null;
        }
    }

    boolean save(Path file) {
        try {
            Path temp = Files.createTempFile(file.getParent(), "netapi-refresh-", ".tmp");
            try {
                Files.write(temp, AllMusic.gson.toJson(this).getBytes(StandardCharsets.UTF_8));
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
            return true;
        } catch (IOException | SecurityException e) {
            return false;
        }
    }
}

package com.fitmatch.security;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;

/** Only hashes are persisted; atomic consumption prevents concurrent reuse. */
@Component
@RequiredArgsConstructor
public class RefreshTokenStore {
    public enum Consumption { VALID, REPLAY, INVALID }
    private final JdbcTemplate jdbc;
    public void register(String token, Long userId, int version, long ttlMillis) {
        jdbc.update("INSERT INTO refresh_sessions(token_hash,user_id,token_version,expires_at) VALUES (?,?,?,?)",
                hash(token), userId, version, LocalDateTime.now().plusNanos(ttlMillis * 1_000_000));
    }
    public Consumption consume(String token, Long userId, int version) {
        int changed = jdbc.update("UPDATE refresh_sessions SET used_at=? WHERE token_hash=? AND user_id=? AND token_version=? AND used_at IS NULL AND expires_at>?",
                LocalDateTime.now(), hash(token), userId, version, LocalDateTime.now());
        if (changed == 1) return Consumption.VALID;
        Boolean replay = jdbc.query("SELECT used_at FROM refresh_sessions WHERE token_hash=? AND user_id=? AND token_version=? AND expires_at>? FOR UPDATE",
                rs -> rs.next() && rs.getTimestamp(1) != null, hash(token), userId, version, LocalDateTime.now());
        return Boolean.TRUE.equals(replay) ? Consumption.REPLAY : Consumption.INVALID;
    }
    public boolean isActive(String token, Long userId, int version) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM refresh_sessions WHERE token_hash=? AND user_id=? AND token_version=? AND used_at IS NULL AND expires_at>?",
                Integer.class, hash(token), userId, version, LocalDateTime.now());
        return count != null && count == 1;
    }
    @Scheduled(cron = "0 45 3 * * *")
    public void cleanup() { jdbc.update("DELETE FROM refresh_sessions WHERE expires_at < ?", LocalDateTime.now()); }
    private String hash(String token) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}

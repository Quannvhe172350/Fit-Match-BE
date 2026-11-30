CREATE TABLE refresh_sessions (
    token_hash CHAR(64) NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    token_version INT NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    used_at DATETIME(6) NULL,
    CONSTRAINT fk_refresh_session_user FOREIGN KEY (user_id) REFERENCES users(id),
    INDEX idx_refresh_expiry (expires_at)
);

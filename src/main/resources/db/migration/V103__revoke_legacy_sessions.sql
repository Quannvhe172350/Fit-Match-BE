-- Retire bearer/refresh credentials issued before the secure-cookie cutover.
UPDATE users SET token_version = token_version + 1;

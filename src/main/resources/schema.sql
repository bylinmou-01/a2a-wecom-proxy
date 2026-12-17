-- Session mapping: one row per chat user (session key) -> A2A contextId / last taskId.
-- Portable SQL (H2, MySQL, PostgreSQL). Epoch millis in BIGINT.
CREATE TABLE IF NOT EXISTS proxy_session (
    session_key VARCHAR(255) NOT NULL PRIMARY KEY,
    context_id  VARCHAR(255),
    task_id     VARCHAR(255),
    task_state  VARCHAR(64),
    user_id     VARCHAR(255),
    turns       INT NOT NULL DEFAULT 0,
    created_at  BIGINT NOT NULL,
    updated_at  BIGINT NOT NULL
);

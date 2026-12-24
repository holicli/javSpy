package org.holic.javspy.javbusapi.client;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 115 授权凭证的持久化。只保存一行（id = 1），首次使用时自动建表。
 * 表结构见 src/main/resources/sql/pan115_token_ddl.sql。
 */
@Component
public class Pan115TokenStore {

    private static final String DDL = "CREATE TABLE IF NOT EXISTS javspy_pan115_token ("
            + " id TINYINT NOT NULL,"
            + " client_id VARCHAR(128) NOT NULL,"
            + " access_token TEXT NOT NULL,"
            + " refresh_token TEXT NOT NULL,"
            + " expires_at BIGINT NOT NULL,"
            + " updated_at BIGINT NOT NULL,"
            + " PRIMARY KEY (id)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";

    private final JdbcTemplate jdbcTemplate;
    private final AtomicBoolean schemaReady = new AtomicBoolean(false);

    public List<String> loadSettings() {
        ensureSchema();
        return jdbcTemplate.query("SELECT client_id, save_dir_id FROM javspy_pan115_config WHERE id = 1",
                rs -> rs.next() ? List.of(rs.getString(1), rs.getString(2)) : List.of());
    }

    @org.springframework.transaction.annotation.Transactional
    public void saveSettings(String clientId, String saveDirId, boolean resetAuth) {
        ensureSchema();
        jdbcTemplate.update("INSERT INTO javspy_pan115_config (id, client_id, save_dir_id) VALUES (1, ?, ?)"
                + " ON DUPLICATE KEY UPDATE client_id = VALUES(client_id), save_dir_id = VALUES(save_dir_id)",
                clientId, saveDirId);
        if (resetAuth) clear();
    }

    public Pan115TokenStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Token load() {
        ensureSchema();
        List<Token> rows = jdbcTemplate.query(
                "SELECT client_id, access_token, refresh_token, expires_at FROM javspy_pan115_token WHERE id = 1",
                (rs, rowNum) -> new Token(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4)));
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void save(Token token) {
        ensureSchema();
        long now = System.currentTimeMillis();
        int updated = update(token, now);
        if (updated == 0) {
            try {
                jdbcTemplate.update("INSERT INTO javspy_pan115_token"
                                + " (id, client_id, access_token, refresh_token, expires_at, updated_at)"
                                + " VALUES (1, ?, ?, ?, ?, ?)",
                        token.getClientId(), token.getAccessToken(), token.getRefreshToken(),
                        token.getExpiresAt(), now);
            } catch (DuplicateKeyException e) {
                // 另一个实例刚刚写入了这一行，改为覆盖更新
                update(token, now);
            }
        }
    }

    public void clear() {
        ensureSchema();
        jdbcTemplate.update("DELETE FROM javspy_pan115_token WHERE id = 1");
    }

    private int update(Token token, long now) {
        return jdbcTemplate.update("UPDATE javspy_pan115_token SET client_id = ?, access_token = ?,"
                        + " refresh_token = ?, expires_at = ?, updated_at = ? WHERE id = 1",
                token.getClientId(), token.getAccessToken(), token.getRefreshToken(), token.getExpiresAt(), now);
    }

    private void ensureSchema() {
        if (schemaReady.get()) {
            return;
        }
        synchronized (this) {
            if (!schemaReady.get()) {
                // 已手工建表时无需 CREATE 权限。
                try {
                    jdbcTemplate.queryForList("SELECT id FROM javspy_pan115_token LIMIT 0");
                    jdbcTemplate.queryForList("SELECT id FROM javspy_pan115_config LIMIT 0");
                } catch (org.springframework.jdbc.BadSqlGrammarException missingTable) {
                    jdbcTemplate.execute(DDL);
                    jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS javspy_pan115_config ("
                            + "id TINYINT PRIMARY KEY, client_id VARCHAR(128) NOT NULL,"
                            + "save_dir_id VARCHAR(32) NOT NULL) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
                }
                schemaReady.set(true);
            }
        }
    }

    /** 一行授权凭证。expiresAt 为 access_token 的过期时间（epoch 毫秒）。 */
    public static final class Token {
        private final String clientId;
        private final String accessToken;
        private final String refreshToken;
        private final long expiresAt;

        public Token(String clientId, String accessToken, String refreshToken, long expiresAt) {
            this.clientId = clientId;
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.expiresAt = expiresAt;
        }

        public String getClientId() {
            return clientId;
        }

        public String getAccessToken() {
            return accessToken;
        }

        public String getRefreshToken() {
            return refreshToken;
        }

        public long getExpiresAt() {
            return expiresAt;
        }
    }
}

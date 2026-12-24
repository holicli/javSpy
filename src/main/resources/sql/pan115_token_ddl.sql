-- 115 云下载授权凭证表（单行，id 固定为 1）。
CREATE TABLE IF NOT EXISTS javspy_pan115_config (
    id TINYINT PRIMARY KEY,
    client_id VARCHAR(128) NOT NULL,
    save_dir_id VARCHAR(32) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 正常运行时应用会在首次访问 115 功能时自动执行等价 DDL；数据库账号没有建表权限时可手动执行本文件。
CREATE TABLE IF NOT EXISTS javspy_pan115_token (
    id            TINYINT      NOT NULL                          COMMENT '固定为 1，只保存当前一份授权',
    client_id     VARCHAR(128) NOT NULL                          COMMENT '签发该凭证的 115 开放平台 AppID',
    access_token  TEXT         NOT NULL                          COMMENT 'access_token（仅保存在数据库，不写日志）',
    refresh_token TEXT         NOT NULL                          COMMENT 'refresh_token（每次刷新后轮换）',
    expires_at    BIGINT       NOT NULL                          COMMENT 'access_token 过期时间（epoch 毫秒）',
    updated_at    BIGINT       NOT NULL                          COMMENT '最近写入时间（epoch 毫秒）',
    PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '115 云下载授权凭证（请勿泄露，迁移/备份时注意保护）';

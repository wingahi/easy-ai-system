-- 聊天窗口存量分享 token 回填到 wgh_share_link
--
-- 背景：聊天窗口「复制链接」已改为在 wgh_share_link 建/复用 WINDOW 链接，
-- wgh_chat_window.share_token 保留只读、不再写入。本脚本把存量 token 补成
-- share_link 记录，保证已发出的旧链接仍可解析（按 token 唯一、幂等）。
--
-- 失效语义保持不变：
--   * 迁移时窗口仍在分享且启用（share_enabled=1 / status=1 / 未删除）→ revoked=0，旧链接继续可用；
--   * 其余历史窗口 → revoked=1，记录仅用于审计/兼容，旧链接仍不可访问。
--
-- 可重复执行：NOT EXISTS + ON CONFLICT (token) DO NOTHING。
-- 需在业务 SQL（01-schema.sql）之后、应用新版本启动前执行。

INSERT INTO wgh_share_link (
    token,
    name,
    scope,
    target_id,
    expires_at,
    password_hash,
    max_uses,
    use_count,
    revoked,
    embed_enabled,
    created_by,
    tenant_id,
    create_by,
    update_by,
    deleted
)
SELECT
    w.share_token,
    COALESCE(NULLIF(btrim(w.name), ''), '聊天分享'),
    'WINDOW',
    w.id,
    NULL,
    NULL,
    0,
    0,
    CASE
        WHEN w.share_enabled = 1 AND w.status = 1 AND w.deleted = 0 THEN 0
        ELSE 1
    END,
    0,
    COALESCE(NULLIF(w.create_by, ''), 'system'),
    COALESCE(NULLIF(w.tenant_id, ''), 'default'),
    COALESCE(w.create_by, 'system'),
    COALESCE(w.update_by, 'system'),
    0
FROM wgh_chat_window w
WHERE w.share_token IS NOT NULL
  AND btrim(w.share_token) <> ''
  AND NOT EXISTS (
      SELECT 1 FROM wgh_share_link l WHERE l.token = w.share_token
  )
ON CONFLICT (token) DO NOTHING;

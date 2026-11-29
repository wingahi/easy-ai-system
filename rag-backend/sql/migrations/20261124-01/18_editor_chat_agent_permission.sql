-- ===== editor 角色权限补齐（幂等；只动当前库，不跨库） =====
-- 背景：聊天窗口/工具管理与多 Agent Crew 编排的实际校验码为 chat:manage / agent:manage，
--       内置 editor 角色此前未授予，菜单可见但接口返回 1004 无权限。
-- 内容：
--   1) 确保 chat:manage、agent:manage 权限码存在（与 sql/seed/02-data.sql 定义一致）；
--   2) 为内置 editor 角色授予与种子文件一致的 10 项权限。
-- 说明：仅做增量授权，不回收任何既有权限；重复执行无副作用。不涉及 DDL。
-- 执行用户：迁移账号（需具备 wgh_permission / wgh_role_permission 读写权限）。

BEGIN;

INSERT INTO wgh_permission (perm_code, perm_name, resource_type) VALUES
('chat:manage',  '管理聊天窗口',    'CHAT'),
('agent:manage', '管理多Agent编排', 'AGENT')
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO wgh_role_permission (role_id, permission_id)
SELECT r.id, p.id
  FROM wgh_role r
  JOIN wgh_permission p ON p.perm_code IN
       ('kb:read', 'kb:write', 'agent:use', 'agent:manage', 'chat:manage',
        'workflow:use', 'workflow:edit', 'tool:use', 'prompt:edit', 'model:read')
 WHERE r.role_code = 'editor'
ON CONFLICT DO NOTHING;

COMMIT;

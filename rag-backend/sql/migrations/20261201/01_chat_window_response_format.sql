-- 聊天窗口返回格式配置：TEXT / JSON_OBJECT / JSON_SCHEMA
ALTER TABLE wgh_chat_window
    ADD COLUMN IF NOT EXISTS response_format VARCHAR(20) NOT NULL DEFAULT 'TEXT',
    ADD COLUMN IF NOT EXISTS response_schema TEXT,
    ADD COLUMN IF NOT EXISTS response_schema_name VARCHAR(64);

COMMENT ON COLUMN wgh_chat_window.response_format IS '返回格式：TEXT/JSON_OBJECT/JSON_SCHEMA';
COMMENT ON COLUMN wgh_chat_window.response_schema IS 'JSON_SCHEMA 模式使用的 JSON Schema 原文（Draft 2020-12）';
COMMENT ON COLUMN wgh_chat_window.response_schema_name IS 'OpenAI response_format.json_schema.name，默认 wgh.output';

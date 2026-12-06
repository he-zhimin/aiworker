-- ============================================================================
-- V197 · Provider API Key 密文存储（H2）
--
-- API Key 改为 AES-256-GCM 密文（enc:v1:<base64(iv||ciphertext)>），比明文
-- 长约 1.4 倍并额外 +28 字节。原 VARCHAR(256) 对 170 字符以上的 Key 不够用，
-- 这里只放宽列宽；历史明文值由读取侧兼容（无 enc:v1: 前缀即按明文返回），
-- 下一次保存时自动加密，不做批量数据迁移。
-- ============================================================================

ALTER TABLE aiworker_model_provider ALTER COLUMN api_key SET DATA TYPE VARCHAR(1024);

-- 回滚（仅当所有值已缩短回 256 以内时可用）：
-- ALTER TABLE aiworker_model_provider ALTER COLUMN api_key SET DATA TYPE VARCHAR(256);
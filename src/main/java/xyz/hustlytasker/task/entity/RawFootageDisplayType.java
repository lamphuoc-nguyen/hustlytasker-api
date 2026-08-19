package xyz.hustlytasker.task.entity;

// Enum native Postgres đã có sẵn trong DB (V1__baseline.sql) — không cần migration mới.
public enum RawFootageDisplayType {
    PER_LINK,
    BATCH,
    MULTI_HOOK_MAP
}

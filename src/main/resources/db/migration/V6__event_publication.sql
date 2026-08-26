-- F06 B1 · Spring Modulith durable events (thay Inngest của hệ Next.js cũ — quyết định A1).
--
-- `spring-modulith-starter-jpa` đăng ký 2 @Entity (DefaultJpaEventPublication -> EVENT_PUBLICATION,
-- ArchivedJpaEventPublication -> EVENT_PUBLICATION_ARCHIVE). Dự án chạy `ddl-auto: validate` và Flyway
-- giữ toàn quyền schema, nên KHÔNG bật `spring.modulith.events.jdbc.schema-initialization` — bảng phải
-- do migration này tạo, nếu không app fail ngay lúc boot ở bước Hibernate validate.
--
-- DDL chép nguyên văn từ schema chính chủ trong jar:
--   spring-modulith-events-jdbc-2.1.0.jar!/org/springframework/modulith/events/jdbc/schemas/v2/
--     schema-postgresql.sql  +  schema-postgresql-archive.sql
-- (v2, đúng bản của Modulith 2.1.0). Đừng "sửa cho đẹp" tên cột/kiểu — Modulith map cứng.
--
-- Bảng archive chỉ được dùng khi `spring.modulith.events.completion-mode=archive`
-- (xem ArchivingAutoConfiguration @ConditionalOnProperty). Tạo sẵn để đổi completion-mode sau này
-- không phải chờ một migration nữa; bảng rỗng không tốn gì.

CREATE TABLE IF NOT EXISTS event_publication
(
    id                     UUID NOT NULL,
    listener_id            TEXT NOT NULL,
    event_type             TEXT NOT NULL,
    serialized_event       TEXT NOT NULL,
    publication_date       TIMESTAMP WITH TIME ZONE NOT NULL,
    completion_date        TIMESTAMP WITH TIME ZONE,
    status                 TEXT,
    completion_attempts    INT,
    last_resubmission_date TIMESTAMP WITH TIME ZONE,
    PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS event_publication_serialized_event_hash_idx
    ON event_publication USING hash (serialized_event);
CREATE INDEX IF NOT EXISTS event_publication_by_completion_date_idx
    ON event_publication (completion_date);

CREATE TABLE IF NOT EXISTS event_publication_archive
(
    id                     UUID NOT NULL,
    listener_id            TEXT NOT NULL,
    event_type             TEXT NOT NULL,
    serialized_event       TEXT NOT NULL,
    publication_date       TIMESTAMP WITH TIME ZONE NOT NULL,
    completion_date        TIMESTAMP WITH TIME ZONE,
    status                 TEXT,
    completion_attempts    INT,
    last_resubmission_date TIMESTAMP WITH TIME ZONE,
    PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS event_publication_archive_serialized_event_hash_idx
    ON event_publication_archive USING hash (serialized_event);
CREATE INDEX IF NOT EXISTS event_publication_archive_by_completion_date_idx
    ON event_publication_archive (completion_date);

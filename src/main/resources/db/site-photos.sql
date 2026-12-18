-- attachments에 파일 메타데이터를 보관하고 원본 해상도의 정제본과 미리보기는 인증된 화면에서만 읽는다.
CREATE TABLE IF NOT EXISTS interior_cms.site_photos (
    attachment_id BIGINT PRIMARY KEY,
    company_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    room_name VARCHAR(100) NOT NULL CHECK (LENGTH(TRIM(room_name)) > 0),
    phase VARCHAR(10) NOT NULL CHECK (phase IN ('BEFORE', 'DURING', 'AFTER')),
    notes VARCHAR(1000),
    width INTEGER NOT NULL CHECK (width BETWEEN 1 AND 8192),
    height INTEGER NOT NULL CHECK (height BETWEEN 1 AND 8192),
    image_bytes BYTEA NOT NULL,
    thumbnail_bytes BYTEA NOT NULL,
    request_key VARCHAR(36) NOT NULL,
    request_digest VARCHAR(64) NOT NULL,
    file_index INTEGER NOT NULL CHECK (file_index BETWEEN 0 AND 4),
    updated_by BIGINT NOT NULL,
    UNIQUE (company_id, project_id, request_key, file_index),
    FOREIGN KEY (company_id, attachment_id) REFERENCES interior_cms.attachments(company_id, id),
    FOREIGN KEY (company_id, project_id) REFERENCES interior_cms.construction_projects(company_id, id),
    FOREIGN KEY (company_id, updated_by) REFERENCES interior_cms.staff_accounts(company_id, id),
    CHECK (width * height <= 24000000),
    CHECK (OCTET_LENGTH(image_bytes) BETWEEN 1 AND 10485760),
    CHECK (OCTET_LENGTH(thumbnail_bytes) BETWEEN 1 AND 524288)
);
CREATE INDEX IF NOT EXISTS ix_site_photos_room
    ON interior_cms.site_photos (company_id, project_id, room_name, phase, attachment_id);
CREATE INDEX IF NOT EXISTS ix_site_photos_recent
    ON interior_cms.site_photos (company_id, project_id, attachment_id);
CREATE INDEX IF NOT EXISTS ix_site_photos_editor
    ON interior_cms.site_photos (company_id, updated_by);

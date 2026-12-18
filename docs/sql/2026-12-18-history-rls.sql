-- Supabase 전용. 두 이력 테이블 생성 스크립트 적용 후 같은 트랜잭션에서 실행한다.
-- 직원 인증 및 회사 범위 조회는 서버 JDBC 연결에서 처리한다.
ALTER TABLE interior_cms.project_history ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.project_history_items ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.common_item_changes ENABLE ROW LEVEL SECURITY;

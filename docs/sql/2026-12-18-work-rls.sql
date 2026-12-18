-- Supabase 전용. 담당자·빠른 상담·후속 업무 테이블 생성 직후 같은 트랜잭션에서 적용한다.
-- 직원 인증과 회사별 접근 범위는 서버 JDBC 연결에서 처리하며 클라이언트에 직접 공개하지 않는다.
ALTER TABLE interior_cms.project_assignments ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.assignment_history ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.quick_inquiries ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.followup_tasks ENABLE ROW LEVEL SECURITY;

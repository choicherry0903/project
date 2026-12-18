-- 기존 직접 입력 실측과 revision 이력을 유지한다. 가로·세로는 직사각형 계산 시에만 저장한다.
ALTER TABLE interior_cms.room_measurements ADD COLUMN IF NOT EXISTS width_m NUMERIC(12,2);
ALTER TABLE interior_cms.room_measurements ADD COLUMN IF NOT EXISTS depth_m NUMERIC(12,2);

-- Supabase 전용. 기존 자료에는 접근 정책을 변경하지 않는다.
ALTER TABLE interior_cms.site_photos ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.estimate_events ENABLE ROW LEVEL SECURITY;

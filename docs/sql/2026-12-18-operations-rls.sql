-- Supabase 전용. 기존과 같이 서버의 전용 DB 연결에서만 접근한다.
ALTER TABLE interior_cms.partner_workers ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.partner_assignments ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.work_log_photos ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.purchase_order_events ENABLE ROW LEVEL SECURITY;

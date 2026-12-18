-- 신규 테이블은 기존 서버 전용 데이터와 같은 범위로 보호한다.
ALTER TABLE interior_cms.finance_members ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.worker_daily_rates ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.project_budgets ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.project_budget_items ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.cost_payments ENABLE ROW LEVEL SECURITY;
ALTER TABLE interior_cms.purchase_order_returns ENABLE ROW LEVEL SECURITY;

-- Supabase 전용. 등록자가 확인되는 5단계 순입고분을 품목당 한 번만 이관한다.
-- 별도 비용을 수기로 기록한 환경은 이관 전 중복분을 확인한다.
INSERT INTO interior_cms.project_costs
    (company_id,created_at,updated_at,project_id,incurred_date,category,supply_amount,payment_status,
     source_key,memo,payee,title,process_name,created_by,order_item_id)
SELECT o.company_id,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,o.project_id,
       (COALESCE((SELECT MIN(v.created_at) FROM interior_cms.purchase_order_events v
          WHERE v.company_id=i.company_id AND v.purchase_order_id=o.id AND v.item_id=i.id AND v.event_type='RECEIVE'),
          i.updated_at) AT TIME ZONE 'Asia/Seoul')::date,
       'MATERIAL',ROUND(i.received_quantity*i.unit_cost)::bigint,'UNPAID','order-item:' || i.id,
       '발주 #' || o.id || ' · 순입고 ' || trim_scale(i.received_quantity) || m.unit || ' × 단가 ' || i.unit_cost || '원',
       o.supplier_name,m.name,m.category,o.created_by,i.id
FROM interior_cms.purchase_order_items i
JOIN interior_cms.purchase_orders o ON o.company_id=i.company_id AND o.id=i.purchase_order_id
JOIN interior_cms.materials m ON m.company_id=i.company_id AND m.id=i.material_id
WHERE i.received_quantity>0 AND i.received_quantity<=i.quantity AND i.unit_cost>=0
  AND o.created_by IS NOT NULL AND o.request_key IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM interior_cms.project_costs c WHERE c.source_key='order-item:' || i.id);

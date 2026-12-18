-- 한 번 적용하는 4단계 확장. 기존 계약·입금 원본과 생성 시각은 변경하지 않는다.
-- total_amount는 최초 계약 금액이며, 이후 증감액은 contract_changes에서 합산한다.
ALTER TABLE interior_cms.construction_contracts ADD COLUMN IF NOT EXISTS start_date DATE;
ALTER TABLE interior_cms.construction_contracts ADD COLUMN IF NOT EXISTS end_date DATE;
ALTER TABLE interior_cms.construction_contracts ADD COLUMN IF NOT EXISTS customer_name VARCHAR(100);
ALTER TABLE interior_cms.construction_contracts ADD COLUMN IF NOT EXISTS customer_phone VARCHAR(30);
ALTER TABLE interior_cms.construction_contracts ADD COLUMN IF NOT EXISTS site_name VARCHAR(200);
ALTER TABLE interior_cms.construction_contracts ADD COLUMN IF NOT EXISTS site_address VARCHAR(500);
ALTER TABLE interior_cms.construction_contracts ADD COLUMN IF NOT EXISTS issuer VARCHAR(200);
ALTER TABLE interior_cms.construction_contracts ADD COLUMN IF NOT EXISTS excluded_work VARCHAR(2000);
ALTER TABLE interior_cms.construction_contracts ADD COLUMN IF NOT EXISTS quoted_amount BIGINT;
ALTER TABLE interior_cms.construction_contracts ADD COLUMN IF NOT EXISTS created_by BIGINT;
ALTER TABLE interior_cms.construction_contracts ADD COLUMN IF NOT EXISTS request_key VARCHAR(36);
ALTER TABLE interior_cms.construction_contracts ADD CONSTRAINT fk_construction_contracts_creator
    FOREIGN KEY (company_id, created_by) REFERENCES interior_cms.staff_accounts(company_id, id);
CREATE INDEX IF NOT EXISTS ix_construction_contracts_creator ON interior_cms.construction_contracts(company_id, created_by);
CREATE UNIQUE INDEX IF NOT EXISTS uq_construction_contracts_request ON interior_cms.construction_contracts(company_id, request_key);

ALTER TABLE interior_cms.contract_changes ADD COLUMN IF NOT EXISTS consent_method VARCHAR(200);
ALTER TABLE interior_cms.contract_changes ADD COLUMN IF NOT EXISTS created_by BIGINT;
ALTER TABLE interior_cms.contract_changes ADD COLUMN IF NOT EXISTS request_key VARCHAR(36);
ALTER TABLE interior_cms.contract_changes ADD CONSTRAINT fk_contract_changes_creator
    FOREIGN KEY (company_id, created_by) REFERENCES interior_cms.staff_accounts(company_id, id);
CREATE INDEX IF NOT EXISTS ix_contract_changes_creator ON interior_cms.contract_changes(company_id, created_by);
CREATE UNIQUE INDEX IF NOT EXISTS uq_contract_changes_request ON interior_cms.contract_changes(company_id, request_key);

ALTER TABLE interior_cms.payment_transactions ADD COLUMN IF NOT EXISTS created_by BIGINT;
ALTER TABLE interior_cms.payment_transactions ADD CONSTRAINT fk_payment_transactions_creator
    FOREIGN KEY (company_id, created_by) REFERENCES interior_cms.staff_accounts(company_id, id);
CREATE INDEX IF NOT EXISTS ix_payment_transactions_creator ON interior_cms.payment_transactions(company_id, created_by);

CREATE INDEX IF NOT EXISTS ix_contract_changes_contract ON interior_cms.contract_changes(company_id, contract_id, id);
CREATE INDEX IF NOT EXISTS ix_payment_plans_contract ON interior_cms.payment_plans(company_id, contract_id, due_date, id);
CREATE INDEX IF NOT EXISTS ix_payment_transactions_contract ON interior_cms.payment_transactions(company_id, contract_id, plan_id, id);

# 현재 구조

Java 25, Spring Boot 4.0.8, Spring MVC, Thymeleaf, Spring JDBC, Supabase PostgreSQL.
Java 패키지는 `com.roofandwall.interior`입니다.

| 패키지 | 역할 |
| --- | --- |
| `auth`, `config` | 직원 로그인, 세션, CSRF 보호와 접근 제어 |
| `customer` | 고객 검색·등록·수정·보관, 기존 고객의 현장 추가, 공통 상담 관리 |
| `scene` | 별도 상세 화면 `GET /customers/detail` |
| `history` | 현장 상담·정정, 진행 단계 변경, 이력 조회와 테이블 준비 여부 확인 |
| `work` | 홈·알림, 활성 직원 조회, 업무 테이블 준비 여부 확인, 등록 시 담당자와 후속 업무 처리 |
| `assignment` | 고객·현장 담당자 배정, 변경 및 해제 이력 |
| `inquiry` | 빠른 상담 접수·검색·상세·현장 전환 |
| `tasks` | 후속 업무 등록·수정·완료·다시 열기 |
| `site` | 현장 자료용 스키마 준비 여부 확인 |
| `photo` | 사진 검증·재인코딩, 공간·시공 시점별 조회와 설명 수정 |
| `measurement` | 공간별 실측 계산, 변경 이력과 최신 면적 제공 |
| `estimate` | 견적 작성·차수 비교·확정, PDF 생성, 수동 발송·회신 기록 |
| `billing` | 계약·수금 화면 접근 검사, 계약 잔액과 거래 검증, 업체별 미수금 집계 |
| `contract` | 최초 계약 등록, 추가·감액 합의와 수금 계획 조정, 계약서·합의서 PDF |
| `payment` | 회차별 수금 계획과 입금·환불·오입력 취소 기록 |
| `operations` | 시공 관리 접근 검사와 현장 잠금, 협력 인력 명부, 홈 시공 현황 집계 |
| `operations.schedule`, `operations.order`, `operations.log` | 공정과 작업자 배정, 자재와 입고, 작업일지와 문제 처리 |
| `finance` | 경영 권한, 현장별 원장, 지급·취소와 미지급 잔액 |
| `finance.material`, `finance.expense`, `finance.report` | 입고·반품에 따른 자재원가, 인건비·외주비·경비, 예산과 손익 집계 |
| `aicounsult` | 현장 자료 구성과 Python AI 서비스 호출 |

## 목록 조회

`CustomerController → CustomerWorkspace → CustomerQueryService → CustomerRepository → PostgreSQL`

`GET /customers`는 로그인 직원의 `company_id`로 범위를 제한하고 보관 고객을 제외합니다. `CustomerRepository`는 `construction_projects`와 `customers`를 조인해 검색어와 상태 조건을 적용합니다. `CustomerWorkspace`는 결과를 고객별로 묶고 선택한 현장 상세를 채웁니다. `view=table`이면 표만 표시합니다.

`SceneController`도 `CustomerWorkspace.detail`을 사용해 별도 상세 화면에 같은 현장 이력과 공통 상담을 표시합니다.

## 저장과 이력

- `CustomerQueryService`가 고객과 첫 현장을 함께 등록합니다. `ProjectRegistrationService`는 연락처 중복 확인과 기존 고객의 새 현장 등록을 처리합니다. 고객 수정·보관 시 `version`으로 충돌을 감지합니다.
- `customers.memo`는 고객 공통 메모입니다. 현장이 지정되지 않은 기존 상담은 `customer_consultation_items`에 보존합니다. `CustomerRepository`는 정정·제외 사유와 변경 내용을 `common_item_changes`에 추가하고 조회 시 최신 변경을 반영합니다.
- `ProjectHistoryController`와 `ProjectHistoryService`가 현장 상담과 단계 변경을 처리합니다. `project_history`에 변경 건을 기록하고 `project_history_items`에 상담 항목을 저장합니다. 정정본은 원본 ID와 차수로 연결합니다. 진행 단계 변경과 이력 추가는 한 트랜잭션에서 처리합니다.

## 빠른 상담과 업무 관리

| `interior_cms` 저장 위치 | 역할 |
| --- | --- |
| `customers.manager_id` | 고객의 모든 현장에서 공유하는 영업 담당자 |
| `project_assignments` | 현장별 담당자와 변경 충돌 확인용 버전 |
| `assignment_history` | 변경 전후 담당자, 변경 직원과 시각. `project_id`가 비어 있으면 고객 영업 담당 변경 |
| `quick_inquiries` | 빠른 상담 원문과 최초 접수 내역. 현장 전환 후 `project_id` 연결 |
| `followup_tasks` | 미전환 상담 또는 현장에 속하는 후속 업무와 담당자·기한·완료 정보 |
| `notifications` | 직원별 업무 알림 읽음 상태 |

`InquiryService.convert`는 현장을 만들고 접수 메모가 있으면 현장 상담으로 기록합니다. 해당 상담의 업무는 기존 행의 연결 대상을 현장으로 변경합니다. 이 과정은 하나의 트랜잭션에서 처리합니다.

`WorkBoardService`는 `WorkRepository`와 `TaskService`의 조회 결과를 한국 시각 기준으로 집계합니다. 전환된 상담은 최초 접수일을 유지하고 한 번만 집계합니다. 알림은 화면을 요청할 때 계산합니다. 읽음 요청은 현재 직원에게 유효한 알림인지 다시 확인한 뒤 저장합니다. 집계 범위와 재연락 권고 기준은 [화면 구성](screen-map.md)에 정리했습니다.

## 현장 사진·실측·견적

세 화면은 `/customers/{projectId}` 아래에 있습니다. 로그인 직원의 업체와 선택한 현장으로 조회 범위를 제한하고 보관한 고객은 제외합니다.

| `interior_cms` 저장 위치 | 역할 |
| --- | --- |
| `room_measurements` | 기존 실측에 `width_m`, `depth_m`을 추가합니다. `room_key`가 같은 공간을 수정하면 `revision`을 늘려 새 행에 저장합니다. |
| `attachments`, `site_photos` | 기존 첨부 행에 파일명·형식·크기·업로더를 기록합니다. 연결된 사진 행에 공간명·시공 시점·메모와 재인코딩한 이미지·미리보기를 `BYTEA`로 저장합니다. |
| `estimates`, `estimate_items` | 현장별 견적 차수, 공사 범위, 할인·세율·합계와 품목을 보관합니다. 수량·단가 미정 여부는 별도 열로 관리합니다. |
| `estimate_events` | 견적별 확정·발송·회신의 처리자와 시각을 기록합니다. 확정 시 고객명·현장명·주소·발행 업체 정보를, 발송·회신 시 연락 수단과 메모를 보관합니다. |

- `MeasurementService.latest(companyId, projectId)`는 공간별 최신 기록을 반환합니다. 사진 등록 시 공간명을 추천하고 견적 작성 시 선택한 시공 면적을 품목 수량으로 복사합니다. 실측을 바꿔도 저장한 견적 수량은 유지됩니다.
- `PhotoProcessor`는 확장자·콘텐츠 유형과 이미지 데이터를 검증합니다. JPEG 방향을 보정한 뒤 촬영 메타데이터를 제외해 다시 인코딩합니다. `PhotoService`에서 사진 묶음을 한 트랜잭션으로 저장하고 요청 키와 내용 해시로 재전송을 구분합니다. 이미지 조회에도 같은 접근 범위를 적용합니다.
- `EstimateDraftService`는 저장 시 금액을 재계산합니다. 초안만 직접 편집할 수 있고, 새 차수로 복사하면 기존 차수는 유지됩니다. `EstimateBook`은 버전과 상태를 확인한 뒤 견적 상태 변경과 이벤트 추가를 함께 처리합니다. `EstimatePdf`는 확정 정보를 사용해 요청 시 A4 PDF를 생성합니다.
- `WorkRepository`는 현장별 최근 발송과 회신을 기존 상담·업무 기록과 함께 집계합니다. [알림 기준](screen-map.md#홈과-업무-알림)은 현장 단위로 적용합니다. 고객 회신은 현장 진행 단계를 자동 변경하지 않습니다.

## 계약·수금

`BillingAccess`는 계약·수금 화면과 PDF 요청에서 스키마 준비 여부와 직원의 현재 계정 상태를 확인합니다. 로그인한 업체의 활성 직원이 접근할 수 있으며 이메일이 등록된 계정은 확인이 필요합니다. 영업·현장 담당 지정은 수금 알림의 수신 대상을 정합니다. `BillingLedger`는 업체와 현장 ID로 조회하고 보관 고객을 제외합니다.

| `interior_cms` 저장 위치 | 저장 원칙 |
| --- | --- |
| `construction_contracts` | 현장당 한 건. 기준 견적, 견적액, 계약 당시 고객·연락처·현장·시공 업체·공사 기간·범위·제외 사항·특약과 동의 정보를 보관합니다. `total_amount`는 최초 계약금액입니다. |
| `contract_changes` | 합의별 기준 견적·증감액·사유·동의 일시와 방법을 추가합니다. 저장 순서대로 `delta_amount`를 누적해 각 변경 전후 금액을 계산합니다. |
| `payment_plans` | 계약에 속한 수금 회차의 이름·예정일·금액을 저장합니다. 계획을 등록하면 합계가 변경을 반영한 계약금액과 일치해야 합니다. |
| `payment_transactions` | 회차별 입금(`RECEIPT`), 환불(`REFUND`), 오입력 취소(`CANCEL`)을 별도 행으로 저장합니다. 환불·취소는 `original_transaction_id`로 원입금에 연결합니다. |

- `ContractService`는 고객과 현장을 잠근 뒤 기준 견적과 버전을 확인합니다. 변경 합의가 있으면 변경 기록과 기존 수금 계획 조정을 한 트랜잭션에서 처리합니다. 현장 진행 단계는 별도 변경합니다.
- `PaymentService`는 회차별 합계와 실입금·원입금 잔액을 검증합니다. 거래 금액은 양수로 저장하며 실입금 집계에서 환불·취소를 뺍니다. 계약 변경·수금 계획·거래 기록은 계약 행 잠금과 공통 버전으로 충돌을 감지합니다. 계약 등록·변경과 거래 등록에는 중복 제출 방지용 요청 키도 사용합니다.
- `BillingLedger.Account.managed()`는 계약 당시 확정 정보의 유무를, `reliable()`은 견적 연결과 계약·계획·거래의 일관성을 확인합니다. 확인이 필요한 기존 자료는 조회만 허용합니다. `ContractPdf`는 최초 계약 정보와 선택한 변경 건으로 PDF를 생성합니다. 이후 수금 계획과 내부 메모는 출력하지 않으며 자동 서명이나 실제 결제·송금은 수행하지 않습니다.
- `CollectionBoard`가 업체 전체의 미수금을 집계하고 `WorkBoardService`가 담당자별 수금 알림을 구성합니다. `WorkDirectory.archiveImpact`는 보관 전 계약 건수와 버전도 확인합니다. [홈 지표와 수금 알림](screen-map.md#수금-현황과-알림)에 기간과 대상 기준을 정리했습니다.

## 시공 관리

`OperationsAccess`가 시공 관리 요청에서 스키마 준비 여부와 직원의 활성 상태를 검사합니다. `OperationsSite`는 로그인한 업체의 보관되지 않은 현장을 조회하고, 현장에 기록할 때는 트랜잭션 안에서 고객 행을 먼저 잠급니다.

| 테이블 | 저장 규칙 |
| --- | --- |
| `work_schedules`, `worker_assignments` | 공정별 시작·종료, 상태와 지연 사유를 기록합니다. 직원 배정은 기존 테이블을 사용합니다. |
| `partner_workers`, `partner_assignments` | 로그인 계정과 별도로 업체별 협력 인력과 공정별 배정·팀장 여부를 관리합니다. 직원과 협력 인력 모두 선택한 인력의 행을 잠근 뒤 시간이 겹치는 배정을 검사합니다. |
| `materials`, `purchase_orders`, `purchase_order_items` | 업체 공용 자재와 현장별 발주를 분리합니다. 품목에 필요 수량, 발주·입고 수량과 구매 단가를 저장합니다. 견적 초안 수정으로 품목이 사라져도 발주가 남도록 `estimate_item_id`는 참조값으로만 둡니다. |
| `purchase_order_events` | 입고(`RECEIVE`)와 취소(`CANCEL`) 시 처리자·시각·메모를 기록합니다. 입고 수량과 발주 상태 갱신, 이력 추가는 한 트랜잭션입니다. |
| `work_logs`, `work_log_photos` | 일정에 작업일·인원·내용·다음 계획·문제 및 해결 정보를 저장합니다. 사진은 같은 현장의 첨부 ID를 연결해 사용합니다. |

`OperationsBoard`는 한국 시각 기준으로 현장·공정·발주·일지를 집계합니다. `WorkBoardService`는 이 결과에서 담당자별 알림을 만들며 종류·대상 ID·버전으로 읽음 상태를 구분합니다. [시공 현황과 알림](screen-map.md#시공-현황과-알림)에 항목별 기준을 정리했습니다.

## 원가·정산과 경영 현황

`FinanceSchema.ready()`는 시공 스키마와 6단계 테이블·열을 확인합니다. `FinanceAccess`가 경영 화면의 접근을 제한하고 `FinancePermissions`는 요청 시점의 활성 계정과 권한을 조회합니다. 관리자는 `ADMIN` 계정입니다. 다른 직원에게는 `finance_members`로 권한을 부여·회수합니다. 발주 화면은 기존 접근 규칙을 유지하며 반품과 원가 링크에서만 경영 권한을 검사합니다.

| 테이블 | 저장 규칙 |
| --- | --- |
| `project_costs` | 현장별 발생일, 비용 구분, 공정, 지급처, 금액과 지급 누계를 기록합니다. 자재비는 `order_item_id`와 `source_key`(`order-item:{품목 ID}`)로 품목당 한 행만 유지합니다. |
| `purchase_order_returns` | 수량·사유·처리자·시각을 추가합니다. `received_quantity`는 순입고량이며 발주량에서 순입고량과 반품 누계를 빼면 미입고 또는 취소 수량입니다. |
| `worker_daily_rates` | 업체별 직원·협력 인력의 기본 일당을 저장합니다. 인건비 등록 시 작업자 행을 잠그고 당일 중복 여부와 근무 합계를 확인합니다. |
| `cost_payments` | 지급을 건별로 저장하고 취소 사유·담당자·시각을 남깁니다. `CostLedger`는 원가를 잠근 뒤 지급 이력 합계와 원가의 지급 누계를 대조합니다. |
| `project_budgets`, `project_budget_items` | 현장별 기준 견적·목표 이익률과 공정별 예상 원가를 저장합니다. 버전으로 동시 변경을 검사합니다. |

`OrderService`와 `MaterialCostService`는 고객·발주·원가 순으로 잠그고 입고·반품 이력과 원가를 한 트랜잭션에서 반영합니다. 최초 입고일과 지급 내역을 보존하고 누적 순입고량에 구매 단가를 곱해 원 단위로 반올림합니다. 기지급액 미만으로의 반품은 차단합니다. 원가가 0원이 되어도 품목 연결은 유지합니다.

`FinanceReportService`는 보관 고객, 취소된 비용, 작성자가 없거나 금액이 0원 이하인 원가를 집계에서 제외합니다. [경영 현황과 지급 관리](screen-map.md#경영-현황과-지급-관리)에 월별·누적 지표의 기준을 정리했습니다.

## 준공 및 사후관리

`CareSchema.ready()`는 6단계 이후의 테이블과 열을 확인합니다. 준비 전에는 메뉴와 현황을 숨기고 신규 경로에 503을 반환합니다. `CareAccess`는 활성 직원을 확인합니다. 검토 권한은 현재 계정의 관리자 여부로, A/S 정산은 기존 경영 권한으로 검사합니다.

| 테이블 | 저장 규칙 |
| --- | --- |
| `completion_inspections` | 요청마다 점검표를 보관합니다. 최신 건에 승인 또는 보완 결과를 남깁니다. 고객 인수 기록에 고객·현장·시공사 정보를 함께 보관하며, 기존 단계 변경과 동일한 서비스를 통해 준공 상태와 이력을 한 트랜잭션으로 저장합니다. |
| `completion_warranties` | 승인된 검사에 공종별 기간과 조건을 연결합니다. 등록·수정 시 검사 버전도 증가합니다. |
| `after_service_requests` | 담당자·방문·기한·비용 구분·상태·처리 결과와 고객 확인·종결 시각을 기록합니다. 재접수는 별도 행으로 원접수를 참조합니다. |
| `repair_events`, `repair_photos` | 처리자와 단계별 메모를 이력에 남깁니다. 현장 사진은 첨부 파일 ID로 연결하며 연결 해제 시 사진을 보존합니다. |
| `repair_receipts`, `project_costs` | 유상 청구액은 접수 건에, 입금·오입력 취소는 전용 원장에 기록합니다. 기존 원가를 접수 건에 연결해 중복 합산을 방지합니다. |

업무 홈의 `CareBoard`는 한국 시간과 기존 현장 공개 범위를 사용합니다. 승인·방문·보증·기한 알림은 기존 직원별 읽음 기록을 공유합니다. 고객 보관 직전에는 준공·접수 건의 버전 합계까지 비교합니다. [화면과 집계 기준](screen-map.md#준공-및-하자-현황과-알림)을 참고하세요.

## 경영 분석과 업무 브리핑

- `AnalyticsController`는 경영 권한 검사 후 현재 계정의 관리자 여부를 확인합니다. 조회 트랜잭션은 읽기 전용 `REPEATABLE_READ`입니다. `FinanceReportService`에서 검증한 계약·변경·입금의 월별 합계와 현장별 손익을 `PerformanceAnalysis`, `OperationsAnalysis`에 전달합니다. 월별 원장을 반복해서 읽지 않습니다.
- [경영 분석의 기간과 분모](screen-map.md#경영-분석)는 화면에서 구분합니다. 누적 손익은 6·7단계와 같은 원장을 사용합니다. 현장과 공종명이 일치하는 확정 견적 품목에 한해 견적 기준 차액을 계산합니다.
- `WorkBoardService`가 동일한 기준 시각과 업체별 접수 목록을 반환합니다. `BriefingService`는 기존 업무·수금·공정·사후관리 현황과 재접수 기록을 조합합니다. 예산과 이익률 계산에는 경영 권한이 필요합니다. 기존 알림을 읽어도 미해결 항목은 브리핑에 남습니다.
- `BriefingController`와 `DraftController`는 7단계 스키마와 현재 활성 계정을 확인합니다. 자동 조회는 Java에서 처리합니다. 브리핑 추천 요청은 서버가 재계산한 고정 분류와 개수만 사용합니다. 문서는 `DraftComposer`가 업체·현장별 원장을 읽고 `DraftMask`가 등록 정보와 숫자 등을 기호로 치환합니다. 미리보기 후 원기록이나 문안이 바뀌면 다시 확인합니다.
- 명시적 AI 요청에서만 `WritingAssistant`가 Python `POST /draft`를 호출합니다. 응답의 숫자 추가나 기호 누락·중복·순서 변경을 감지하면 해당 문안 제안을 폐기합니다. 원문 편집과 복사는 AI 없이도 가능합니다. [화면별 사용법](customer-list.md)에서 전송 전 확인 사항을 참고하세요.

## AI 질문

`AICounsultController`는 선택한 현장을 직원의 업체 범위에서 다시 조회합니다. Python `ai-service/main.py`의 `POST /chat`으로 현장 ID·이름·상태와 정정 후 상담 항목(`projectConsultations`)을 전달합니다. 직원이 공통 상담 포함을 선택한 경우에만 현장 미지정 항목을 `consultations`에 채웁니다. 현장을 고르지 않으면 `project`는 `null`입니다.

Python은 OpenAI에 질문과 자료를 전달합니다. 고객 공통 메모, 상담 작성자, 변경 사유, 이전 버전은 전송 항목에서 제외합니다. 자유 입력한 질문과 상담 내용은 그대로 전달됩니다.

## 화면

Thymeleaf 템플릿은 `src/main/resources/templates`에 있습니다.

| 경로 | 내용 |
| --- | --- |
| `customer/customer-list.html`, `customer/customer-detail.html` | 분할 화면, 표 보기, 별도 상세 |
| `customer/common.html` | 고객 공통 메모와 현장 미지정 상담, 원문 및 변경 이력 |
| `customer/customer-registration.html`, `customer/project-registration.html`, `customer/customer-delete.html` | 고객 등록·수정, 기존 고객 현장 추가, 보관 확인 |
| `history/consultation.html`, `history/stage.html`, `history/timeline.html` | 상담 추가·정정, 단계 변경, 현장 이력 |
| `work/`, `assignment/` | 홈·알림, 담당자 요약·변경·이력 |
| `inquiry/`, `tasks/` | 빠른 상담 목록·접수·상세, 후속 업무 목록·등록·수정 |
| `site/nav.html`, `photo/`, `measurement/`, `estimate/` | 현장 요약과 연결하는 탭, 사진, 실측, 견적 화면 |
| `contract/`, `payment/`, `work/collections.html` | 계약과 변경 합의, 수금 계획과 거래 내역, 홈 수금 현황 |
| `schedule/`, `workers/`, `order/`, `log/` | 공사 캘린더와 현장 일정, 협력 인력, 발주·입고, 작업일지 |
| `ai-counsult/ai-counsult.html` | AI 질문, 답변과 근거 확인 |
| `layout/base.html` | 공통 head, 메뉴와 로그인 직원 표시 |

## 설정과 테스트

Supabase에 적용할 때는 [README의 적용 순서](../README.md)를 따릅니다. 개발 DB의 세 이력 테이블에는 RLS를 적용했고 클라이언트용 허용 정책은 만들지 않았습니다. 앱은 서버 JDBC로만 읽고 쓰며, 회사 범위는 로그인 직원의 회사 ID를 이용해 제한합니다. 별도 DB 역할로 배포한다면 해당 역할의 테이블과 시퀀스 접근, RLS 적용 범위를 확인해야 합니다.

`application.yml`은 `.env` 또는 환경 변수에서 Supabase 연결 정보를 읽습니다. 기본 서버 주소는 `127.0.0.1:8080`입니다.

기본 설정은 `spring.sql.init.mode=never`입니다. 기존 스키마에 [project-history.sql](../src/main/resources/db/project-history.sql)과 [common-history.sql](../src/main/resources/db/common-history.sql)을 수동 적용합니다. `HistorySchema.ready()`는 세 이력 테이블의 존재를 확인합니다. 준비 전에는 기존 조회와 신규 고객 기본 등록을 지원하고 등록 시 상담을 고객 공통 항목에 저장합니다.

2단계는 [assignments.sql](../src/main/resources/db/assignments.sql), [quick-inquiries.sql](../src/main/resources/db/quick-inquiries.sql), [followup-tasks.sql](../src/main/resources/db/followup-tasks.sql) 순으로 적용합니다. `WorkDirectory.ready()`는 이력 테이블과 업무용 네 테이블, 기존 `notifications`를 확인합니다. 준비 전에는 홈과 알림 요청을 기존 AI 화면으로 보냅니다.

3단계는 2단계 적용 후 [measurements.sql](../src/main/resources/db/measurements.sql), [site-photos.sql](../src/main/resources/db/site-photos.sql), [estimate-events.sql](../src/main/resources/db/estimate-events.sql), [현장 테이블 RLS](sql/2026-12-18-site-rls.sql)를 순서대로 한 트랜잭션에서 실행합니다. `SiteSchema.ready()`가 필요한 테이블과 실측 열을 확인하기 전에는 탭을 숨기고 해당 경로에 직접 접근하면 HTTP 503을 반환합니다.

4단계는 3단계 적용 후 [contract-billing.sql](../src/main/resources/db/contract-billing.sql) **한 파일만 한 트랜잭션에서 1회 추가 실행**합니다. 기존 네 테이블을 사용하고 계약 당시 정보와 작성자·요청 키를 위한 열, 외래 키와 인덱스를 추가합니다. 과거 확정 정보를 현재 값으로 채우지 않습니다. `BillingSchema.ready()`는 현장 스키마와 계약·수금 열을 확인합니다. 준비 전에는 해당 탭과 홈 지표를 숨기고 계약·수금 경로는 HTTP 503을 반환합니다.

5단계는 4단계 적용 후 [site-operations.sql](../src/main/resources/db/site-operations.sql), [시공 관리 RLS](sql/2026-12-18-operations-rls.sql) 순으로 **한 트랜잭션에서 1회** 실행합니다. 새 테이블 네 개에 RLS를 활성화하며 클라이언트용 허용 정책은 추가하지 않습니다. `OperationsSchema.ready()`가 계약·수금 스키마와 시공 관리 테이블·열을 확인하기 전에는 시공 관련 메뉴·홈 지표를 숨깁니다.

6단계는 5단계 적용 후 [finance.sql](../src/main/resources/db/finance.sql), [경영 관리 RLS와 입고 이관](sql/2026-12-18-finance.sql) 순으로 **한 트랜잭션에서 1회** 실행합니다. 새 테이블 여섯 개에 RLS를 적용합니다. 등록자·요청 키가 확인되는 유효 입고분은 최초 입고 이력 날짜를 기준으로 이관하고 이력이 없으면 품목 수정일을 사용합니다.

7단계는 6단계 적용 후 [care.sql](../src/main/resources/db/care.sql), [준공 및 사후관리 RLS](sql/2026-12-18-care-rls.sql)를 순서대로 **한 트랜잭션에서 1회** 실행합니다. 기존 검사와 접수는 보존하며 새 테이블 네 개에는 클라이언트용 허용 정책을 추가하지 않습니다.

`test` 프로필은 메모리 H2에서 `test-schema.sql`, 두 이력 SQL, 세 업무 SQL, 기존 현장 테이블을 구성하는 [site-base.sql](../src/test/resources/site-base.sql), 실측·사진·견적 SQL, 기존 계약·수금 테이블을 구성하는 [billing-base.sql](../src/test/resources/billing-base.sql), `contract-billing.sql`, [operations-base.sql](../src/test/resources/operations-base.sql), `site-operations.sql`, [finance-base.sql](../src/test/resources/finance-base.sql), `finance.sql`, [care-base.sql](../src/test/resources/care-base.sql), `care.sql`을 실행합니다. Supabase 전용 RLS·이관 스크립트는 H2 초기화에서 제외합니다. [요청 경로와 저장 규칙](customer-list.md), [실행 및 검증 방법](../README.md)을 참고하세요.

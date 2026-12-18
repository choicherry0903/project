# 지붕과벽 CMS

Java 25 / Spring Boot 4.0.8 / Spring MVC / Thymeleaf / Spring JDBC / Supabase PostgreSQL.

## 상담 접수와 오늘의 업무

1. **홈**에서 오늘 기한인 업무, 기한 초과, 신규 접수, 담당 미배정 건을 확인합니다. [내 오늘 업무](http://localhost:8080/home?mine=true&view=today)는 한국 시각 기준으로 오늘 기한인 미완료 업무를 보여줍니다.
2. 현장명이나 주소가 미정이면 **빠른 상담**으로 접수합니다. 나중에 현장으로 전환하면 최초 접수 기록과 후속 업무가 연결됩니다. 현장을 바로 등록할 때는 기존 **고객 등록**을 사용합니다.
3. 고객별 영업 담당과 현장별 담당을 지정합니다. 재연락·방문·실측·견적 등 후속 업무는 각각 담당자와 기한을 정해 관리합니다.
4. **업무 알림**에서 본인 업무의 기한, 업체의 담당 미배정 건, 재연락·견적 회신 확인이 필요한 건을 봅니다. 화면 조회 시 계산하는 앱 내 알림이며 외부 메시지는 발송하지 않습니다.

## 고객과 현장 관리

- **고객** 메뉴에서 현장 목록과 선택한 현장의 상세를 함께 봅니다. 고객명·연락처·현장명·주소를 검색하고 진행 상태로 좁힐 수 있습니다. 표 보기와 별도 상세 화면도 지원합니다.
- 새 고객을 등록할 때 연락처가 같은 고객을 확인합니다. 기존 현장을 열거나, 기존 고객에 현장을 추가하거나, 같은 번호를 쓰는 별도 고객을 등록할 수 있습니다.
- 같은 등록 화면에서 동일한 내용을 다시 제출해도 중복 저장되지 않습니다. 새로 제출한 내용과 이미 저장된 기록이 다르면 입력값과 미저장 안내가 표시됩니다. 담당자나 업무가 나중에 변경된 경우에도 기존 기록을 먼저 확인하세요.
- 고객명·연락처·공통 메모는 같은 고객의 모든 현장에서 공유합니다. 현장명·주소·진행 상태·현장 상담은 현장별로 관리합니다.
- 현장별로 상담과 단계 변경을 기록합니다. 상담을 정정하면 원본과 정정 이력이 남습니다. 기존 현장 미지정 상담은 고객 공통으로 유지합니다.
- **고객 삭제**를 확인하면 해당 고객의 모든 현장이 숨겨집니다. 고객·현장·상담 기록은 보관합니다.
- **AI 상담 정리**에서 현장 기록에 대해 질문할 수 있습니다. 현장을 선택하지 않으면 일반 질문으로 처리합니다.

## 현장 사진과 실측부터 견적 회신까지

1. 고객 화면에서 현장을 선택합니다. **현장 사진**에 공간별 시공 전·중·후 사진을 올리고, **실측 정보**에서 가로·세로 또는 둘레를 입력해 벽과 천장의 시공 면적을 계산합니다. 실측을 수정해도 이전 기록이 남습니다.
2. **견적 관리**에서 최신 실측 면적을 불러오거나 수량을 직접 입력합니다. 초안을 검토해 확정한 뒤 PDF를 내려받습니다. 확정 후 변경이 필요하면 새 차수로 복사하고 이전 견적과 비교합니다.
3. 직원이 고객에게 직접 견적서를 전달한 뒤 발송과 회신 결과를 기록합니다. **업무 알림**에서 발송 후 3일이 지나도록 새 상담·회신 기록이 없는 건을 확인합니다. 대상 단계와 담당자 기준은 [홈과 업무 알림](docs/screen-map.md#홈과-업무-알림)을 참고하세요.

견적을 편집하는 동안 다른 직원이 먼저 확정하면 저장 화면에 미반영 내용이 남습니다. **확정본을 새 차수로 복사**를 눌러 새 탭을 열고, 원래 탭에서 필요한 변경 내용을 옮겨 저장하세요.

## 계약부터 수금까지

1. 확정한 견적의 **이 견적으로 계약 등록** 또는 현장의 **계약 관리**에서 고객과 합의한 금액·기간·공사 범위와 동의 일시·방법을 기록합니다. 현장당 최초 계약은 한 건입니다. 진행 단계는 **단계 변경**에서 따로 관리합니다.
2. **수금 관리**에서 계약금·중도금·잔금 등 회차별 예정일과 금액을 정합니다. 추가 공사나 감액에 합의하면 **계약 변경**으로 사유와 금액을 남기고 수금 계획에 반영합니다. 최초 계약서와 변경별 합의서를 각각 PDF로 내려받을 수 있습니다.
3. 실제로 받은 금액은 회차별 **입금 기록**에 남깁니다. 일부만 받았을 때는 같은 회차에 나누어 기록합니다. 거래 내역에서 원입금을 선택해 **환불** 또는 **오입력 취소**를 기록할 수 있습니다.
4. [홈 수금 현황](http://localhost:8080/home?payments=all#collections)에서 업체 전체의 미수금, 오늘부터 7일간 입금 예정액과 지연액을 확인합니다. 각 항목을 펼치면 해당 현장의 수금 관리로 이동할 수 있습니다.

PDF에는 서명란이 있으며 자동으로 서명하거나 고객에게 발송하지 않습니다. 입금·환불·취소는 직원이 확인한 결과를 기록하며 실제 송금이나 카드 결제·취소는 처리하지 않습니다. [계약과 수금 사용 규칙](docs/customer-list.md#계약-관리)을 참고하세요.

## 시공 일정부터 입고와 작업일지까지

1. [공사 일정](http://localhost:8080/schedule)에서 월·주·일별 일정을 확인합니다. **작업자 관리**에서 협력 인력을 등록하고 현장의 **공사 일정**에서 공정별 기간, 직원·협력 인력과 팀장을 지정합니다.
2. **자재 발주**에서 현장 견적 품목을 불러오거나 자재를 직접 입력합니다. 필요 수량과 발주 수량, 구매 단가, 공급처와 입고 예정일을 확인한 뒤 발주를 기록합니다. 공급처로 자동 발송하지 않습니다.
3. 자재가 도착하면 품목별 수량을 나누어 기록하거나 남은 수량 전체를 입고 처리합니다. 현장 일정에서 **일지 작성**을 눌러 작업 내용과 인원, 사진, 문제와 다음 계획을 남깁니다.
4. [홈 시공 현황](http://localhost:8080/home?field=sites#construction)에서 오늘 시공 현장과 내일 착공, 공사 지연, 작업자 미배정, 입고 지연, 미해결 문제를 확인합니다. 항목을 선택하면 해당 일정·발주·일지로 이동합니다.

각 화면의 URL은 [화면 구성](docs/screen-map.md), 검색·등록·정정 규칙은 [고객 목록과 등록](docs/customer-list.md)에 정리했습니다.

## 원가와 지급, 현장별 손익

관리자와 **경영 현황 → 직원 권한**에서 관리자가 허용한 활성 직원이 사용합니다. 권한이 없어도 기존 발주·입고는 계속할 수 있습니다.

1. 현장의 **원가·수익 → 예산 설정**에서 확정 견적을 고르고 공정별 예상 원가와 목표 이익률을 입력합니다.
2. 자재비는 입고할 때 발주 품목별로 자동 반영됩니다. 반품은 발주 화면에서 처리하고 인건비·외주비·경비는 현장 원장에 직접 기록합니다.
3. **지급 관리**에서 지급처별 미지급금과 기한이 지난 건을 확인합니다. 실제로 지급한 금액과 날짜는 해당 현장 원장에 기록합니다. 송금 기능은 없습니다.
4. 홈에서 이번 달 계약·수금·지급과 현재 미지급금을 확인합니다. **경영 현황**에서는 월별 실적과 누적 손익, 목표 이익률 미달 현장을 확인할 수 있습니다.

## 준공과 하자·A/S

1. 고객의 현장에서 **준공 관리**를 엽니다. 미완료 일정·문제·미수금·시공 후 사진을 확인하고 점검을 요청합니다. 관리자가 보완을 요청하면 보완 후 다시 제출합니다.
2. 승인 후 공종별 보증 내용과 고객 인수 사실을 기록합니다. 준공을 완료하면 확인서·인수인계서·보증기간 안내서와 선택한 시공 전후 사진 보고서를 PDF로 받을 수 있습니다. 기존 수동 단계 변경도 계속 사용할 수 있습니다.
3. **하자·A/S**에서 증상과 사진을 등록하고 방문과 처리를 기록합니다. 고객 확인 후 종결한 건은 원접수와 연결해 다시 접수할 수 있습니다. 경영 권한이 있는 직원은 별도 청구·수금과 비용을 관리합니다.
4. [홈 준공·A/S 현황](http://localhost:8080/home?care=visit#care)에서 준공 예정, 승인, 인계, 보증과 오늘 방문·긴급·기한 초과 건을 확인합니다.

## 경영 분석과 업무 브리핑

1. [업무 홈](http://localhost:8080/home)에서 오늘의 우선순위를 확인합니다. **전체 보기 · AI 추천**으로 들어가면 항목별 근거를 보고 현장이나 업무 화면을 열 수 있습니다. [주의 현장](http://localhost:8080/briefing?filter=risk)에는 지연, 장기 미수, 하자 재발과 고객 연락 누락 가능성 등을 모았습니다. 예산과 손익 관련 항목은 경영 권한이 있는 직원에게만 표시됩니다.
2. 관리자는 **경영 현황 → [경영 분석](http://localhost:8080/finance/analytics)**에서 월별 추이와 누적 손익, 공종별 원가, 상담 전환율, 직원별 실적과 하자 지표를 조회합니다. 매출 지표로 계약 실입금을 사용합니다. [지표별 집계 기준](docs/screen-map.md#경영-분석)을 확인하세요.
3. [문서 초안 작성](http://localhost:8080/drafts)에서 현장과 문서 종류를 선택합니다. 상담 요약, 견적 발송 안내, 계약 전 확인, 미수금 안내, 작업일지 요약, 준공 및 A/S 안내를 지원합니다. 검토 후 직접 복사합니다.

## 실행

프로젝트 루트에서 실행합니다.

```powershell
.\scripts\run-local.ps1
```

- [홈](http://localhost:8080/home)
- [빠른 상담](http://localhost:8080/inquiries)
- [업무 알림](http://localhost:8080/alerts)
- [공사 일정](http://localhost:8080/schedule)
- [작업자 관리](http://localhost:8080/workers)
- [고객](http://localhost:8080/customers)
- [고객 표 보기](http://localhost:8080/customers?view=table)
- [고객 등록](http://localhost:8080/customers/regform)
- [고객 상세 선택 안내](http://localhost:8080/customers/detail)
- [AI 상담 정리](http://localhost:8080/aicounsult)

기본값은 dev 프로필이며 서버는 `127.0.0.1:8080`에 열립니다.
JDK 25가 필요합니다. IntelliJ는 Maven 재로드 후 **Interior CMS Local**을 실행합니다.

## Render 배포

[render.yaml](render.yaml)은 `main` 브랜치에서 [Dockerfile](Dockerfile)을 빌드해 싱가포르 리전의 무료 웹 서비스 한 개를 구성합니다. Render 대시보드에서 **New → Blueprint**로 해당 저장소와 `main`을 연결하고 리소스 목록에서 기존 서비스 변경 없이 새 Free 웹 서비스만 생성되는지 확인하세요. 연결을 마치면 배포 대상 파일이 `main`에서 변경될 때 자동으로 재배포됩니다.

| Render 환경 변수 | 값 |
| --- | --- |
| `DB_URL` | 운영 대상으로 선택한 Supabase의 JDBC URL. SSL과 `currentSchema=interior_cms` 설정 포함 |
| `DB_USERNAME`, `DB_PASSWORD` | 해당 데이터베이스용 서버 계정과 비밀번호 |
| `OPENAI_API_KEY`, `OPENAI_MODEL` | AI 서비스 전용 키와 모델명. API 사용료는 Render 요금과 별개입니다. |

비밀값은 Render 환경 설정에서만 입력합니다. 로컬 `.env` 파일이나 서비스 키를 Git에 올리지 마세요. 이 구성은 DB와 테이블을 자동 생성하지 않습니다. 배포 전에 대상 DB에 필요한 단계별 스키마가 적용돼 있어야 합니다.

Spring Boot는 Render에서 지정한 `PORT`를 사용하고 AI 서버는 컨테이너 내부의 `127.0.0.1:8000`에서만 동작합니다. [시작 스크립트](scripts/start-render.sh)가 각 서버에 필요한 자격 증명만 전달합니다. 상태 확인 경로는 `/login`입니다. 배포 후 HTTPS에서 로그인 화면이 표시되는지 확인하고, 직원 계정으로 로그인해 데이터베이스 연결을 별도 확인하세요.

같은 워크스페이스의 무료 웹 서비스는 월별 무료 가동 시간을 공유합니다. [Render 무료 인스턴스 제한](https://render.com/docs/free)과 대시보드의 Billing 사용량을 확인하세요.

## Supabase 연결

프로젝트 루트의 기존 `.env`에서 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`를 읽습니다.
DB_URL은 `jdbc:postgresql://...` 형식이며 비밀번호는 별도 키에 둡니다.
환경 변수로도 설정할 수 있으며 실제 비밀값은 Git에 저장하지 않습니다.

업체 범위는 로그인 세션의 `company_id`로 정합니다. 목록은 `interior_cms.construction_projects`와 `interior_cms.customers`를 조인하고 보관 고객(`archived=true`)을 제외합니다.

### 1단계 · 현장별 이력 설정

일반 실행 시 자동 DDL과 마이그레이션은 비활성입니다. 개발 DB에는 1단계 이력 설정을 적용했습니다. 다른 환경에서는 기존 `interior_cms` 스키마에 [고객 공통 상담 항목 테이블](docs/sql/2026-10-16-customer-consultation-items.sql)이 있는지 확인하고 아래 순서로 적용합니다.

1. [project-history.sql](src/main/resources/db/project-history.sql)로 현장별 상담과 단계 변경 이력 테이블을 만듭니다.
2. [common-history.sql](src/main/resources/db/common-history.sql)로 기존 고객 공통 상담의 정정·제외 이력 테이블을 만듭니다.
3. Supabase에서는 같은 트랜잭션에서 [이력 테이블 RLS](docs/sql/2026-12-18-history-rls.sql)를 적용합니다. 서버의 JDBC 계정에 이력 조회·기록 권한이 필요합니다.

두 파일의 테이블이 모두 준비되기 전에도 기존 조회와 기본 고객 등록은 가능합니다. 이때 등록한 상담은 고객 공통으로 저장됩니다. 기존 고객에 현장 추가, 현장별 상담과 단계 변경, 기존 공통 상담 정정·제외는 이력 테이블이 필요합니다. 기존 상담을 특정 현장으로 자동 배정하지 않습니다.

### 2단계 · 담당자, 빠른 상담, 후속 업무 설정

개발 DB에는 2단계 업무 설정을 적용했습니다. 기존 `customers.manager_id`, `customers.source`, `notifications`와 1단계 이력 테이블을 사용합니다. 다른 환경의 기존 스키마에는 다음 순서로 적용합니다.

1. [assignments.sql](src/main/resources/db/assignments.sql)로 현장 담당자와 담당자 변경 이력을 추가합니다.
2. [quick-inquiries.sql](src/main/resources/db/quick-inquiries.sql)로 빠른 상담 접수 테이블을 추가합니다.
3. [followup-tasks.sql](src/main/resources/db/followup-tasks.sql)로 현장 또는 빠른 상담에 연결하는 후속 업무 테이블을 추가합니다.
4. Supabase에서는 [업무 테이블 RLS](docs/sql/2026-12-18-work-rls.sql)도 같은 트랜잭션에서 적용합니다.

업무 테이블이 준비되기 전에는 기존 메뉴와 1단계 기능을 유지하고 `/home`에서 `/aicounsult`로 이동합니다.

### 3단계 · 현장 사진, 실측, 견적 설정

개발 DB에는 3단계 설정을 적용했습니다. 2단계까지 준비된 `interior_cms` 스키마에서 기존 `room_measurements`, `attachments`, `estimates`, `estimate_items`를 사용합니다. 다른 Supabase 환경에서는 아래 네 파일을 **순서대로 한 트랜잭션에서** 적용합니다.

1. [measurements.sql](src/main/resources/db/measurements.sql)로 실측에 가로·세로 열을 추가합니다. 기존 둘레와 면적은 유지합니다.
2. [site-photos.sql](src/main/resources/db/site-photos.sql)로 기존 첨부 정보와 연결하는 `site_photos`를 만듭니다.
3. [estimate-events.sql](src/main/resources/db/estimate-events.sql)로 확정·발송·회신을 기록하는 `estimate_events`를 만듭니다.
4. [현장 테이블 RLS](docs/sql/2026-12-18-site-rls.sql)로 새 두 테이블에 행 수준 보안을 적용합니다.

준비 전에는 현장 사진·실측 정보·견적 관리 탭을 숨기고 기존 화면을 유지합니다. 사진은 서버에서 다시 인코딩해 미리보기와 함께 DB에 저장합니다. [사진 용량과 등록 규칙](docs/customer-list.md#현장-사진)을 확인하세요.

### 4단계 · 계약과 수금 설정

개발 DB에는 4단계 설정을 적용했습니다. 아래 절차는 아직 적용하지 않은 환경에서 사용합니다.

**3단계 적용 후 [src/main/resources/db/contract-billing.sql](src/main/resources/db/contract-billing.sql) 한 파일만 한 트랜잭션에서 1회 추가 실행합니다.** 기존 `construction_contracts`, `contract_changes`, `payment_plans`, `payment_transactions`를 사용합니다. 외래 키 제약을 추가하므로 이미 적용한 환경에서는 다시 실행하지 않습니다. `src/test/resources/billing-base.sql`은 H2 테스트 전용입니다.

적용 전에는 3단계 화면을 유지하고 계약·수금 탭과 홈의 수금 현황을 숨깁니다. 적용 후에는 같은 업체의 활성 직원이 보관하지 않은 고객의 현장에 접근할 수 있습니다. 계약 당시 고객·현장·기간·견적금액 등 확정 정보가 남아 있지 않은 기존 계약은 조회만 가능하며 PDF 발행과 변경·수금 입력을 제한합니다. 이 현장은 홈에서 집계와 분리해 표시합니다.

견적서·계약서·변경 합의서 PDF는 [Apache PDFBox 3.0.8](https://pdfbox.apache.org/download.html)로 생성합니다. 인쇄용 한글 글꼴은 [Google Fonts의 나눔고딕](https://github.com/google/fonts/tree/main/ofl/nanumgothic)입니다. `NanumGothic-Regular.ttf`와 [SIL Open Font License 1.1 전문](src/main/resources/fonts/OFL.txt)을 함께 배포합니다.

### 5단계 · 공사 일정, 인력, 자재 발주, 작업일지 설정

개발 DB에는 5단계 설정을 적용했습니다. 아래 절차는 아직 적용하지 않은 환경에서 사용합니다.

4단계까지 적용한 Supabase 환경에서 아래 두 파일을 **순서대로 한 트랜잭션에서 1회** 실행합니다. 열·테이블·인덱스를 추가하므로 이미 적용한 환경에서는 다시 실행하지 않습니다.

1. [site-operations.sql](src/main/resources/db/site-operations.sql)로 기존 공정·일지·자재·발주 테이블을 확장하고 협력 인력과 배정, 일지 사진 연결, 입고·취소 이력 테이블을 추가합니다.
2. [시공 관리 RLS](docs/sql/2026-12-18-operations-rls.sql)로 새 테이블 네 개에 행 수준 보안을 적용합니다.

준비 전에는 4단계 화면을 유지하고 공사 일정 메뉴, 현장별 시공 탭과 홈 시공 현황을 숨깁니다. [시공 관리 사용법](docs/customer-list.md#공사-일정과-인력)을 참고하세요.

### 6단계 · 원가, 정산, 경영 현황 설정

개발 DB에는 6단계 설정을 적용했습니다. 다음 절차는 아직 적용하지 않은 환경에서 사용합니다.

5단계까지 적용한 환경에서 기존 입고분과 수기 비용의 중복 여부를 먼저 점검하세요. 다음 두 파일을 순서대로 **한 트랜잭션에서 1회** 실행합니다.

1. [finance.sql](src/main/resources/db/finance.sql)로 기존 원가 테이블을 확장하고 권한·반품·기본 일당·예산·지급 이력 테이블을 추가합니다.
2. [경영 관리 RLS와 입고 이관](docs/sql/2026-12-18-finance.sql)으로 새 테이블에 행 수준 보안을 적용하고 등록자와 요청 키가 있는 기존 발주의 유효 입고분을 품목별 미지급 자재비로 이관합니다. 이관 후 실제 지급 내역과 대조하세요.

적용 전에는 기존 5단계 입고·취소가 유지되며 원가 자동 반영과 반품은 사용할 수 없습니다. 적용 후 [원가와 지급 관리](docs/customer-list.md#원가와-지급-관리)를 참고하세요.

### 7단계 · 준공, 하자·A/S 설정

개발 DB에는 7단계 설정을 적용했습니다. 다른 환경은 6단계까지 적용한 뒤 기존 `completion_inspections`와 `after_service_requests` 테이블을 확인하세요. 아래 두 파일을 순서대로 **한 트랜잭션에서 1회** 실행합니다.

1. [care.sql](src/main/resources/db/care.sql)로 준공 검사·A/S 접수와 원가를 확장하고 공종별 보증, 처리 이력, 사진 연결과 별도 수금 테이블을 추가합니다.
2. [준공 및 사후관리 RLS](docs/sql/2026-12-18-care-rls.sql)로 새 테이블 네 개에 행 수준 보안을 적용합니다.

적용 전에도 기존 현장 관리·경영 현황을 사용할 수 있습니다. 적용 후 [준공 관리와 하자 접수](docs/customer-list.md#준공-관리)를 참고하세요.

### 8단계 · 경영 분석, 브리핑, 문서 초안 설정

7단계까지의 테이블을 그대로 사용합니다. 별도 SQL은 없습니다. Java 앱만으로 경영 분석, 우선순위와 기본 문안을 확인할 수 있습니다. **AI 추천 받기**와 **확인하고 AI 다듬기**는 새 `POST /draft`가 있는 Python 서비스와 [AI 환경 설정](#ai-현장-질문)이 필요합니다.

브리핑은 전체 항목명과 건수만, 문서 다듬기는 직원이 미리 본 가림 문안과 종류만 전송합니다. 직접 작성한 정보가 남을 수 있으므로 실제 전송 내용을 확인하세요. 외부 AI 연결이 끊겨도 원기록과 편집 문안은 화면에 남습니다. 초안은 DB에 저장하거나 고객에게 자동 발송하지 않습니다.

## 구조

```text
src/main/java/com/roofandwall/interior/customer/
  controller/CustomerController.java
  controller/CustomerWorkspace.java
  service/CustomerQueryService.java
  service/ProjectRegistrationService.java
  repository/CustomerRepository.java
  dto/CustomerItem.java
src/main/java/com/roofandwall/interior/history/
  ProjectHistoryController.java
  ProjectHistoryService.java
  HistorySchema.java
  HistoryEntry.java
  HistoryForm.java
src/main/java/com/roofandwall/interior/scene/
  SceneController.java
src/main/java/com/roofandwall/interior/aicounsult/
  AICounsultController.java
src/main/java/com/roofandwall/interior/
  work/
  assignment/
  inquiry/
  tasks/
  site/
  photo/
  measurement/
  estimate/
  billing/
  contract/
  payment/
  operations/
    schedule/
    order/
    log/
  finance/
    material/
    expense/
    report/
    repair/
    analytics/
  briefing/
  draft/
  care/
    completion/
    repair/
src/main/resources/templates/customer/
  customer-list.html
  common.html
  customer-registration.html
  project-registration.html
  customer-detail.html
  customer-delete.html
src/main/resources/templates/history/
  consultation.html
  stage.html
  timeline.html
src/main/resources/templates/ai-counsult/
  ai-counsult.html
```

컨트롤러별 역할과 저장 경로는 [애플리케이션 구조](docs/architecture.md)를 참고하세요.

## 검증

```powershell
.\scripts\run-local.ps1 -Task test
.\scripts\run-local.ps1 -Task package
```

Java 통합 테스트는 `test` 프로필에서 메모리 H2에 테스트 스키마, 두 이력 SQL, 세 업무 SQL, [현장 기본 테이블](src/test/resources/site-base.sql), 3단계의 실측·사진·견적 SQL, [계약·수금 기본 테이블](src/test/resources/billing-base.sql), 4단계의 계약·수금 SQL, [시공 기본 테이블](src/test/resources/operations-base.sql), 5단계의 `site-operations.sql`, [원가 기본 테이블](src/test/resources/finance-base.sql), 6단계의 `finance.sql`, [준공·A/S 기본 테이블](src/test/resources/care-base.sql), 7단계의 `care.sql`을 순서대로 로드합니다. Supabase 연결 설정은 필요하지 않습니다.
산출물은 `target/interior-cms-0.0.1-SNAPSHOT.jar`입니다.

### Supabase 다중 직원 통합 테스트

기본 빌드와 분리해 실행합니다. 프로젝트 루트의 `.env`에 **개발용** Supabase 세션 풀러 접속 정보가 있어야 합니다. 개발 프로젝트의 참조 ID를 직접 지정합니다. 이 값이 `DB_USERNAME`의 프로젝트와 다르면 실행을 중단합니다.

```powershell
.\mvnw.cmd '-Dcms.qa.project=<개발 프로젝트 참조 ID>' '-Dtest=*RaceIT' test
```

- [SupabaseSandbox](src/test/java/com/roofandwall/interior/SupabaseSandbox.java)가 개발 프로젝트의 PostgreSQL 서버에 `cms_qa_`로 시작하는 임시 DB를 만듭니다. DB 생성 권한이 필요합니다. 프로젝트의 세션 풀러 5432 포트와 SSL 연결 설정을 사용합니다.
- [기본 구조](docs/sql/2026-10-16-production-schema.sql)와 단계별 SQL로 빈 DB를 구성합니다. [구조 대조용 SQL](src/test/resources/qa-structure.sql)은 기존 DB에서 읽기 전용으로 테이블, 열, 제약 조건, 인덱스, 행 단위 보안 설정을 비교합니다. 기존 업무 데이터는 복사하지 않습니다.
- 매 테스트 전 임시 DB 이름과 내부 식별자를 확인하고 가상 고객과 직원으로 초기화합니다. 직원별 로그인 세션으로 동시 접수, 견적·일정 변경, 수금·원가·A/S 충돌과 업체 간 접근 제한을 검증합니다. 실제 HTTP 검증은 루프백의 임의 포트에서 실행합니다.
- 종료 시 이번 실행에서 생성한 DB만 삭제합니다. 로그에 `QA database removed.`가 표시되는지 확인하세요. 프로세스가 강제 종료되면 임시 DB가 남을 수 있습니다.

HTML/CSS는 dev 프로필에서 저장 후 새로고침, Java는 IDE 빌드 이후 DevTools 재시작으로 반영됩니다.

## AI 현장 질문

Java 서버와 `ai-service`의 Python 서버를 함께 실행합니다. `ai-service/.env`에 `OPENAI_API_KEY`와 `OPENAI_MODEL`을 설정하고, 별도 터미널에서 실행합니다.

```powershell
cd ai-service
.\.venv\Scripts\python.exe -m uvicorn main:app --reload --host 127.0.0.1 --port 8000
```

고객 화면에서 현장을 선택하고 **AI 상담 정리**를 누르면 해당 현장이 선택된 상태로 열립니다. “현재 진행 단계와 고객 요청사항을 알려줘”처럼 질문하면 Java가 업체 범위에서 현장을 다시 조회합니다. 화면에서 현장 상담과 고객 공통 상담을 구분해 원문을 확인할 수 있습니다.

기본으로 질문, 현장 ID·현장명·진행 상태, 정정 사항을 반영한 현장 상담 항목을 Python `/chat`으로 보냅니다. **이번 질문에 고객 공통 상담도 포함**을 선택하면 현장 미지정 항목도 별도로 보냅니다. 현장 사진·실측 정보·견적서·계약서·수금 내역은 자동으로 첨부하지 않습니다.

Python은 이 자료를 OpenAI에 전달합니다. 고객명·연락처·주소·고객 공통 메모·작성자·변경 사유를 별도 필드로 보내지 않습니다. 빠른 상담을 현장으로 전환하면 접수 메모가 현장 상담 항목에 포함됩니다. **질문·현장명·상담 내용에 직접 적힌 개인정보는 그대로 전달됩니다.** 이전 대화는 다음 질문에 사용하지 않습니다.

AI 연동은 Java의 `AICounsultIntegrationTest`, `BriefingIntegrationTest`, `DraftIntegrationTest`와 Python의 `ai-service/test_chat.py`에서 모의 응답으로 검증합니다. Python 테스트는 `ai-service`에서 `.\.venv\Scripts\python.exe -m unittest -v`로 실행합니다.

## 로그인

`/login`에서 기존 Supabase `interior_cms.staff_accounts`의 아이디와 비밀번호를 사용합니다.
아이디는 앞뒤 공백과 대소문자를 구분하지 않으며 기존 BCrypt 해시를 검증합니다.
비활성 계정 또는 이메일이 있으나 확인되지 않은 계정은 로그인할 수 없습니다. 로그인 이후 계정이 비활성화되거나 이메일 인증이 해제되거나 소속 업체가 바뀌면 다음 업무 화면 조회 또는 저장 요청을 차단하고 세션을 종료합니다.
계정 생성·비밀번호 초기화·이메일 발송·회원가입은 추가하지 않았습니다.
로그인 성공 후 홈(`/home`)으로 이동합니다. 업무 테이블이 준비되기 전에는 AI 상담 정리(`/aicounsult`)가 열립니다. 메뉴의 로그아웃 버튼으로 세션을 종료합니다.
업무 화면은 로그인이 필요하고 조회 업체는 로그인 직원 계정의 `company_id`입니다.
POST 요청은 CSRF 토큰이 필요합니다. 사용자명 표시와 로그아웃은 공통 메뉴에 포함됩니다.

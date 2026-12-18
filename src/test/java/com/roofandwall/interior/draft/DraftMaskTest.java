package com.roofandwall.interior.draft;

import com.roofandwall.interior.customer.dto.CustomerItem;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DraftMaskTest {
    private final CustomerItem project =
            new CustomerItem(42L,"site","client","01012345678","서울시 성수로 7","IN_PROGRESS");

    @Test
    void addressesBeginningWithProjectOrCustomerNameMustBeMaskedInFull() {
        String original="client@example.org · site@example.org · HTTPS://private.example.org/note";
        var mask=DraftMask.prepare(original,project);
        assertThat(mask.preview()).isEqualTo("[[A]] · [[B]] · [[C]]");
        assertThat(mask.restore(mask.preview())).isEqualTo(original);
    }

    @Test
    void rejectsAlteredAmountsEvenWhenAllTokensArePresentInOrder() {
        var mask=DraftMask.prepare("수금 예정액 3,000원",project);
        assertThat(mask.preview()).isEqualTo("수금 예정액 [[A]]원");
        assertThat(mask.restore("예정 금액은 [[A]]원입니다.")).isEqualTo("예정 금액은 3,000원입니다.");
        assertThat(mask.restore("예정 금액은 [[A]]만원입니다.")).isNull();
        assertThat(mask.restore("예정 금액은 [[A]]억 원입니다.")).isNull();
        assertThat(mask.restore("예정 금액은 [[A]]달러입니다.")).isNull();
    }

    @Test
    void keepsOverdueAndFuturePaymentsTogetherAndRequiresOneStandaloneMarker() {
        String facts="2026-12-18 기준\n총 100,000원\n예정일이 지난 잔액은 20,000원입니다.\n\n회차별 예정일과 잔액\n"
                +"• 계약금 · 2000-01-01 · 20,000원\n• 잔금 · 2099-01-01 · 80,000원";
        String original="client님\n"+facts+"\n\n확인 부탁드립니다.";
        var mask=DraftMask.prepare(original,project,DraftKind.RECEIVABLE);
        assertThat(mask.preview()).isEqualTo("[[A]]님\n[[수금내역]]\n\n확인 부탁드립니다.");
        assertThat(mask.restore("[[A]]님\n[[수금내역]]\n확인해 주세요."))
                .isEqualTo("client님\n"+facts+"\n확인해 주세요.");
        for (String invalid : List.of("", "[[수금내역]]원", "[[수금내역]]\n[[수금내역]]",
                "총 [[수금내역]]", "[[수금내역]]\n1원", "[[B]]")) {
            assertThat(mask.restore("[[A]]님\n"+invalid+"\n확인해 주세요.")).as(invalid).isNull();
        }
        String manual="입금 확인 10,000원";
        assertThat(DraftMask.prepare(manual,project,DraftKind.RECEIVABLE)).isEqualTo(DraftMask.prepare(manual,project));
        var sameName=new CustomerItem(42L,"잔액","고객","01012345678","서울","IN_PROGRESS");
        var masked=DraftMask.prepare(original,sameName,DraftKind.RECEIVABLE);
        assertThat(masked.preview()).contains("[[수금내역]]").doesNotContain("계약금");
        assertThat(masked.restore(masked.preview())).isEqualTo(original);
    }

    @Test
    void preservesIssueStatusAndResolutionInWorkLogs() {
        for (String facts : List.of("미해결 문제 · 표면 갈라짐 2곳","해결한 문제 · 표면 갈라짐 2곳\n조치 · 2차 보수")) {
            String original="작업 내용 · 도장\n"+facts+"\n다음 계획 · 표면 재확인";
            var mask=DraftMask.prepare(original,project,DraftKind.WORK_LOG);
            assertThat(mask.preview()).isEqualTo("작업 내용 · 도장\n[[문제기록]]\n다음 계획 · 표면 재확인");
            assertThat(mask.restore("도장 작업\n[[문제기록]]\n표면 재확인 예정"))
                    .isEqualTo("도장 작업\n"+facts+"\n표면 재확인 예정");
            assertThat(mask.restore("도장 작업\n해결 여부 미확인")).isNull();
            assertThat(mask.restore("도장 작업\n[[문제기록]] 해결")).isNull();
        }
    }

    @Test
    void requiresExactTokenSequenceAndDoesNotIntroduceLinksOrMoreDigits() {
        var mask=DraftMask.prepare("총 4회 중 2회",project);
        for (String unsafe : new String[]{"[[B]]회 중 [[A]]회","[[A]]회","[[A]]회 [[A]]회 [[B]]회",
                "[[A]]회 중 [[B]]회 [[C]]","[[A]]회 중 [[B]]회 ３건", "[[A]]회 중 [[B]]회 HTTPS://example.org"}) {
            assertThat(mask.restore(unsafe)).as(unsafe).isNull();
        }
        String longText="면적 123㎡ ".repeat(30);
        var many=DraftMask.prepare(longText,project);
        assertThat(many.preview()).contains("[[Z]]","[[AA]]","[[AD]]");
        assertThat(many.restore(many.preview())).isEqualTo(longText);
    }
}

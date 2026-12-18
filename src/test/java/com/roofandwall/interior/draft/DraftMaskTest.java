package com.roofandwall.interior.draft;

import com.roofandwall.interior.customer.dto.CustomerItem;
import org.junit.jupiter.api.Test;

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

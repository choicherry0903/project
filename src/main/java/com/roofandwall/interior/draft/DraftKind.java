package com.roofandwall.interior.draft;

public enum DraftKind {
    CONSULTATION("상담 요약","내부 공유"),
    ESTIMATE("견적 발송 안내","고객 안내"),
    CONTRACT("계약 전 확인","고객 안내"),
    RECEIVABLE("미수금 안내","고객 안내"),
    WORK_LOG("작업일지 요약","내부 공유"),
    COMPLETION("준공 안내","고객 안내"),
    REPAIR("A/S 안내","고객 안내");

    public final String label;
    public final String audience;

    DraftKind(String label, String audience) {
        this.label=label;
        this.audience=audience;
    }

    static DraftKind parse(String value) {
        for (var kind : values()) if (kind.name().equals(value)) return kind;
        return null;
    }
}

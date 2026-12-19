package com.roofandwall.interior.auth.service;

import com.roofandwall.interior.finance.FinancePermissions;
import com.roofandwall.interior.finance.FinancePermissions.Member;
import com.roofandwall.interior.work.WorkDirectory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/** 화면을 조회하는 한 요청 안에서만 공통 권한 검사 결과를 시공·준공 현황과 공유한다. */
@Component
public class BoardAccess {
    private static final String KEY = BoardAccess.class.getName();
    private record Verified(long company, Member member) {}

    private final FinancePermissions finance;
    private final WorkDirectory directory;

    public BoardAccess(FinancePermissions finance, WorkDirectory directory) {
        this.finance = finance;
        this.directory = directory;
    }

    // 재요청 시 비활성화·권한 회수를 반영하도록 첫 검사는 항상 DB에서 한다.
    public Member verify(StaffPrincipal staff, HttpServletRequest request) {
        request.removeAttribute(KEY);
        var member = finance.membership(staff.getCompanyId(), staff.getAccountId());
        if ("GET".equals(request.getMethod()) && member != null) {
            request.setAttribute(KEY, new Verified(staff.getCompanyId(), member));
        }
        return member;
    }

    private Member verified(long company, long staff) {
        var request = RequestContextHolder.getRequestAttributes();
        if (request != null && request.getAttribute(KEY, RequestAttributes.SCOPE_REQUEST) instanceof Verified current
                && current.company() == company && current.member().id() == staff) {
            return current.member();
        }
        return null;
    }

    public boolean active(long company, long staff) {
        return verified(company, staff) != null || directory.active(company, staff);
    }

    public Member membership(long company, long staff) {
        var member = verified(company, staff);
        return member != null ? member : finance.membership(company, staff);
    }
}

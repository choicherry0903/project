package com.roofandwall.interior.auth.controller;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.finance.FinancePermissions;
import com.roofandwall.interior.work.WorkDirectory;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.server.ResponseStatusException;

@ControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CurrentStaffAdvice {
    private final WorkDirectory directory;
    private final FinancePermissions finance;
    private final SecurityContextLogoutHandler logout = new SecurityContextLogoutHandler();

    public CurrentStaffAdvice(WorkDirectory directory, FinancePermissions finance) {
        this.directory = directory;
        this.finance = finance;
    }

    @ModelAttribute("workReady")
    public boolean workReady(@AuthenticationPrincipal StaffPrincipal staff) {
        return staff != null && directory.ready();
    }

    @ModelAttribute("currentStaff")
    public StaffPrincipal currentStaff(@AuthenticationPrincipal StaffPrincipal staff,
                                       HttpServletRequest request, HttpServletResponse response, Model model) {
        // membership도 같은 소속·활성 상태·이메일 인증을 확인한다. 재무 스키마가 없는 업체는 기존 검사를 사용한다.
        var member = staff == null ? null : finance.membership(staff.getCompanyId(), staff.getAccountId());
        if (staff != null && member == null && !directory.active(staff.getCompanyId(),staff.getAccountId())) {
            logout.logout(request,response,SecurityContextHolder.getContext().getAuthentication());
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        model.addAttribute("financeReady", member != null && (member.admin() || member.enabled()));
        model.addAttribute("financeAdmin", member != null && member.admin());
        model.addAttribute("hasMembership", member != null);
        return staff;
    }
}

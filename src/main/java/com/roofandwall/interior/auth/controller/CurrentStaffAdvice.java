package com.roofandwall.interior.auth.controller;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.work.WorkDirectory;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.server.ResponseStatusException;

@ControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CurrentStaffAdvice {
    private final WorkDirectory directory;
    private final SecurityContextLogoutHandler logout = new SecurityContextLogoutHandler();

    public CurrentStaffAdvice(WorkDirectory directory) {
        this.directory = directory;
    }

    @ModelAttribute("workReady")
    public boolean workReady(@AuthenticationPrincipal StaffPrincipal staff) {
        return staff != null && directory.ready();
    }

    @ModelAttribute("currentStaff")
    public StaffPrincipal currentStaff(@AuthenticationPrincipal StaffPrincipal staff,
                                       HttpServletRequest request, HttpServletResponse response) {
        // 로그인 후 계정 비활성화·소속 변경·이메일 인증 해제도 다음 화면과 저장 요청에 적용한다.
        if (staff != null && !directory.active(staff.getCompanyId(),staff.getAccountId())) {
            logout.logout(request,response,SecurityContextHolder.getContext().getAuthentication());
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return staff;
    }
}

package com.roofandwall.interior.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Set;

/** Reuse the same view and access checks for direct and in-page navigation. */
@Configuration
public class FragmentViews implements WebMvcConfigurer, HandlerInterceptor {
    private static final Set<String> LISTS = Set.of("inquiry/list", "log/list", "repair/list",
            "report/index", "costs/settlements", "analytics/index", "briefing/index");
    private static final Set<String> ASSISTANTS = Set.of("ai-counsult/ai-counsult", "briefing/index");

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public void postHandle(HttpServletRequest request, HttpServletResponse response,
                           Object handler, ModelAndView view) {
        if (view == null || view.getViewName() == null || !"main".equals(request.getHeader("X-Cms-Fragment"))) return;
        String name = view.getViewName();
        if (("GET".equals(request.getMethod()) && LISTS.contains(name)) ||
                ("POST".equals(request.getMethod()) && ASSISTANTS.contains(name))) {
            view.setViewName(name + " :: #main");
        }
    }
}

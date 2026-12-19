package com.timelineofwealth.config;

import com.timelineofwealth.service.LoginAttemptService;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * Runs before Spring Security checks the password: while LoginAttemptService has paused an email or an IP address,
 * a sign-in attempt goes straight back to the sign-in page, even with the right password.
 */
public class LoginThrottleFilter extends OncePerRequestFilter {

    private final LoginAttemptService loginAttemptService;

    public LoginThrottleFilter(LoginAttemptService loginAttemptService) {
        this.loginAttemptService = loginAttemptService;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !("POST".equalsIgnoreCase(request.getMethod()) && "/userlogin".equals(request.getServletPath()));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (loginAttemptService.isBlocked(request.getParameter("username"), request.getRemoteAddr())) {
            response.sendRedirect("/userlogin?error=locked");
            return;
        }
        chain.doFilter(request, response);
    }
}

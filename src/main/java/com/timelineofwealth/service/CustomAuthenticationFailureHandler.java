package com.timelineofwealth.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * A failed sign-in is counted by LoginAttemptService (which pauses sign-in after repeated failures) and sends the
 * visitor back to the sign-in page: ?error=inactive for an account set inactive (users.active = 4), else ?error=true.
 * It no longer deactivates accounts.
 */
public class CustomAuthenticationFailureHandler implements AuthenticationFailureHandler {

    private static final Logger logger = LoggerFactory.getLogger(CustomAuthenticationFailureHandler.class);

    private final LoginAttemptService loginAttemptService;

    public CustomAuthenticationFailureHandler(LoginAttemptService loginAttemptService) {
        this.loginAttemptService = loginAttemptService;
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException, ServletException {
        String username = request.getParameter("username");
        String ip = request.getRemoteAddr();
        loginAttemptService.loginFailed(username, ip);
        logger.info("Sign-in failed for " + username + " from " + ip + ": " + exception.getClass().getSimpleName());

        if (isDisabled(exception)) {
            response.sendRedirect("/userlogin?error=inactive");
            return;
        }
        response.sendRedirect("/userlogin?error=true");
    }

    /** DaoAuthenticationProvider wraps the DisabledException thrown by CustomUserDetailsService. */
    private static boolean isDisabled(Throwable e) {
        for (int i = 0; e != null && i < 5; i++, e = e.getCause()) {
            if (e instanceof DisabledException) return true;
        }
        return false;
    }
}

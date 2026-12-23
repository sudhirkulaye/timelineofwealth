package com.timelineofwealth.config;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.util.UriUtils;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * One address per public page, for search engines.
 *
 * 1. www.sudhirkulaye.com/... is sent to sudhirkulaye.com/... with a permanent redirect (page views only, not posts).
 * 2. Public pages get a "canonical" model attribute. fragments/header.html prints it as the canonical link and loads
 *    Google Analytics only when it is there, so admin, adviser and sign-in pages are neither counted nor indexed.
 */
@Configuration
public class SeoConfig implements WebMvcConfigurer {

    public static final String SITE = "https://sudhirkulaye.com";
    private static final String WWW_HOST = "www.sudhirkulaye.com";

    /** Full address of a page; path is not encoded (/public/stockanalysis/BAJAJ-AUTO). */
    public static String address(String path) {
        return SITE + UriUtils.encodePath(path, "UTF-8");
    }

    @Bean
    public FilterRegistrationBean<OncePerRequestFilter> wwwRedirect() {
        OncePerRequestFilter filter = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                boolean pageView = "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod());
                if (pageView && WWW_HOST.equalsIgnoreCase(request.getServerName())) {
                    String query = request.getQueryString();
                    response.setStatus(HttpServletResponse.SC_MOVED_PERMANENTLY);
                    response.setHeader("Location", SITE + request.getRequestURI() + (query == null ? "" : "?" + query));
                    return;
                }
                chain.doFilter(request, response);
            }
        };
        FilterRegistrationBean<OncePerRequestFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setName("wwwRedirect"); // the default name is the same as cloudflareRealIp's, and a second one is skipped
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 1); // after the real-IP filter, before Spring Security
        reg.addUrlPatterns("/*");
        return reg;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public void postHandle(HttpServletRequest request, HttpServletResponse response, Object handler, ModelAndView mav) {
                // a redirect would carry the attribute along in its address
                if (mav == null || mav.getViewName() == null || mav.getViewName().startsWith("redirect:")) return;
                if (mav.getModel().containsKey("canonical")) return; // set by the controller
                String path = request.getServletPath();
                if (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
                mav.addObject("canonical", address(path));
            }
        }).addPathPatterns("/", "/public/**");
    }
}

package com.timelineofwealth.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Public pages and feeds take a stock symbol in the address (/public/stockanalysis/{ticker},
 * /public/api/getstockdetails/{ticker} ...). A symbol is only letters, digits, &amp;, '.', '_' and '-' (like M&amp;M,
 * BAJAJ-AUTO or 500325); anything else is answered with 400 before it reaches a query or a file name.
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    static final Pattern TICKER = Pattern.compile("^[A-Za-z0-9&._-]{1,30}$");

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            @SuppressWarnings("unchecked")
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
                Object vars = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
                if (vars instanceof Map) {
                    for (Map.Entry<String, String> e : ((Map<String, String>) vars).entrySet()) {
                        if (e.getKey().toLowerCase().contains("ticker") && !TICKER.matcher(e.getValue()).matches()) {
                            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid stock symbol");
                            return false;
                        }
                    }
                }
                return true;
            }
        }).addPathPatterns("/public/**");
    }
}

package com.timelineofwealth.config;

import com.timelineofwealth.service.visitors.Visit;
import com.timelineofwealth.service.visitors.VisitLogService;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import java.io.IOException;
import java.net.URI;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Notes every public page opened, for Admin > Visitors (VisitLogService). fragments/header.html calls /public/api/seen
 * once somebody uses a public page; that address is answered here and marks the visitor as a person.
 *
 * The owner's visits are not noted: this laptop and the home network, anyone signed in, a browser that opened
 * ?notrack=1, and for a day everything else from an internet address where one of those was used (the phone at home).
 */
@Configuration
public class VisitFilter {

    private static final String SEEN = "/public/api/seen";
    /** The home page and the public pages; not the sign-in, admin or adviser pages, files or data calls. */
    private static final Pattern PAGE = Pattern.compile("/|/public/(?!api(/|$)).+");
    private static final long OWN_ADDRESS_MS = 24 * 60 * 60 * 1000L;

    /** Internet addresses the owner used, with the time. */
    private final Map<String, Long> ownAddresses = new ConcurrentHashMap<>();

    @Bean
    public FilterRegistrationBean<OncePerRequestFilter> visitLogFilter(VisitLogService log) {
        OncePerRequestFilter filter = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                String path = request.getRequestURI();
                if (SEEN.equals(path)) {
                    String page = request.getParameter("p");
                    if (page != null && PAGE.matcher(page).matches() && !own(request)) log.record(visit(request, page, true));
                    response.setHeader("Cache-Control", "no-store");
                    response.setStatus(HttpServletResponse.SC_NO_CONTENT);
                    return;
                }
                boolean page = PAGE.matcher(path).matches();
                Visit v = page && !own(request) ? visit(request, path, false) : null;
                chain.doFilter(request, response);
                int status = response.getStatus();
                // an address that does not exist, or only leads elsewhere, is no visit
                if (v != null && (status == 200 || status == 304)) log.record(v);
            }
        };
        FilterRegistrationBean<OncePerRequestFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setName("visitLog");
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 2); // after the real-IP and www filters, before Spring Security
        reg.addUrlPatterns("/*");
        return reg;
    }

    private boolean own(HttpServletRequest request) {
        String ip = request.getRemoteAddr();
        if (VisitLogService.isLocal(ip)) return true;
        long now = System.currentTimeMillis();
        if (signedIn(request) || notrack(request)) {
            ownAddresses.values().removeIf(t -> now - t > OWN_ADDRESS_MS);
            if (ownAddresses.size() < 1000) ownAddresses.put(ip, now); // the cookie can be faked: keep the list small
            return true;
        }
        Long used = ownAddresses.get(ip);
        return used != null && now - used <= OWN_ADDRESS_MS;
    }

    private static boolean notrack(HttpServletRequest request) {
        String query = request.getQueryString();
        if (query != null && query.matches("(.*&)?notrack=1(&.*)?")) return true; // the visit that sets the cookie
        Cookie[] cookies = request.getCookies();
        if (cookies != null) for (Cookie c : cookies) if ("tw-notrack".equals(c.getName()) && "1".equals(c.getValue())) return true;
        return false;
    }

    private static Visit visit(HttpServletRequest request, String path, boolean seen) {
        Visit v = new Visit();
        v.time = LocalDateTime.now();
        v.seen = seen;
        v.ip = request.getRemoteAddr();
        v.path = path.replaceAll(";.*", ""); // no session id
        if (v.path.length() > 1 && v.path.endsWith("/")) v.path = v.path.substring(0, v.path.length() - 1);
        String agent = request.getHeader("User-Agent");
        v.agent = agent == null ? "" : agent;
        String country = request.getHeader("CF-IPCountry");
        if (country != null && country.matches("[A-Z][A-Z0-9]")) v.country = country;
        if (!seen) v.source = source(request);
        return v;
    }

    /** Only the adviser and the administrator can sign in. */
    private static boolean signedIn(HttpServletRequest request) {
        try {
            HttpSession s = request.getSession(false);
            return s != null && s.getAttribute("SPRING_SECURITY_CONTEXT") != null;
        } catch (IllegalStateException e) {
            return false; // the session has just ended
        }
    }

    /** Name of the site the visitor came from, never the full address. ChatGPT and others add utm_source to their links. */
    private static String source(HttpServletRequest request) {
        String host = null;
        try {
            String referrer = request.getHeader("Referer");
            if (referrer != null) host = new URI(referrer).getHost();
        } catch (Exception ignored) {
            // not an address
        }
        if (host != null && (host.equalsIgnoreCase(request.getServerName()) || host.endsWith("sudhirkulaye.com"))) return "";
        String query = request.getQueryString();
        if (host == null && query != null) {
            java.util.regex.Matcher m = Pattern.compile("(?:^|&)utm_source=([\\w.-]{2,60})").matcher(query);
            if (m.find()) host = m.group(1);
        }
        return host == null ? "" : host.toLowerCase(java.util.Locale.ENGLISH).replaceFirst("^www\\.", "");
    }
}

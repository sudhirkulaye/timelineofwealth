package com.timelineofwealth.config;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * The site is reached through Cloudflare, so the connection comes from a Cloudflare server and getRemoteAddr() is
 * Cloudflare's address. When (and only when) the connection really comes from Cloudflare, this filter makes
 * getRemoteAddr() return the visitor's address from the CF-Connecting-IP header, so the sign-in pause, the contact
 * form limit and the logs work per visitor. A header sent by anyone else is ignored, so it cannot be faked.
 *
 * Cloudflare's addresses as of December 2026 (https://www.cloudflare.com/ips/); update if Cloudflare adds ranges.
 */
@Configuration
public class CloudflareRealIpFilter {

    static final String[] CLOUDFLARE = {
            "173.245.48.0/20", "103.21.244.0/22", "103.22.200.0/22", "103.31.4.0/22", "141.101.64.0/18",
            "108.162.192.0/18", "190.93.240.0/20", "188.114.96.0/20", "197.234.240.0/22", "198.41.128.0/17",
            "162.158.0.0/15", "104.16.0.0/13", "104.24.0.0/14", "172.64.0.0/13", "131.0.72.0/22",
            "2400:cb00::/32", "2606:4700::/32", "2803:f800::/32", "2405:b500::/32", "2405:8100::/32",
            "2a06:98c0::/29", "2c0f:f248::/32"
    };

    private static final List<byte[][]> RANGES = new ArrayList<>(); // {network, mask}

    static {
        for (String cidr : CLOUDFLARE) {
            try {
                String[] parts = cidr.split("/");
                byte[] net = InetAddress.getByName(parts[0]).getAddress();
                int bits = Integer.parseInt(parts[1]);
                byte[] mask = new byte[net.length];
                for (int i = 0; i < mask.length; i++) {
                    int b = Math.max(0, Math.min(8, bits - i * 8));
                    mask[i] = (byte) (b == 0 ? 0 : 0xFF << (8 - b));
                }
                RANGES.add(new byte[][]{net, mask});
            } catch (Exception ignored) {
                // a malformed entry is skipped
            }
        }
    }

    static boolean isCloudflare(String ip) {
        if (!looksLikeIp(ip)) return false;
        try {
            byte[] a = InetAddress.getByName(ip).getAddress(); // literal address only (checked above): no DNS lookup
            for (byte[][] r : RANGES) {
                byte[] net = r[0], mask = r[1];
                if (net.length != a.length) continue;
                boolean match = true;
                for (int i = 0; i < a.length && match; i++) match = (a[i] & mask[i]) == (net[i] & mask[i]);
                if (match) return true;
            }
        } catch (Exception ignored) {
            // not an address
        }
        return false;
    }

    static boolean looksLikeIp(String s) {
        return s != null && s.length() <= 45 && s.matches("[0-9A-Fa-f:.]+");
    }

    @Bean
    public FilterRegistrationBean<OncePerRequestFilter> cloudflareRealIp() {
        OncePerRequestFilter filter = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                String visitor = request.getHeader("CF-Connecting-IP");
                if (visitor != null) visitor = visitor.trim();
                if (looksLikeIp(visitor) && isCloudflare(request.getRemoteAddr())) {
                    final String ip = visitor;
                    request = new HttpServletRequestWrapper(request) {
                        @Override public String getRemoteAddr() { return ip; }
                        @Override public String getRemoteHost() { return ip; }
                    };
                }
                chain.doFilter(request, response);
            }
        };
        FilterRegistrationBean<OncePerRequestFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE); // before Spring Security
        reg.addUrlPatterns("/*");
        return reg;
    }
}

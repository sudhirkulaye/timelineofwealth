package com.timelineofwealth.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Slows down password guessing without letting strangers lock clients out for good.
 *
 * 5 failed sign-ins for one email within 15 minutes, or 20 from one IP address, pause sign-in for that email or that
 * IP for 15 minutes (LoginThrottleFilter refuses the attempt before the password is checked). A successful sign-in
 * clears the email's count. Counts are kept in memory, so a restart of the site clears them.
 *
 * This replaces the old rule that set users.active = 4 after 3 failures, which let anyone who knew a client's email
 * deactivate the account permanently. Accounts already set to 4 stay inactive until changed in the database.
 */
@Service
public class LoginAttemptService {

    private static final Logger logger = LoggerFactory.getLogger(LoginAttemptService.class);

    static final int MAX_PER_USER = 5;
    static final int MAX_PER_IP = 20;
    static final long WINDOW_MS = 15 * 60 * 1000L;
    static final long BLOCK_MS = 15 * 60 * 1000L;

    private static final class Tracker {
        final Deque<Long> failures = new ArrayDeque<>();
        long blockedUntil;
    }

    private final Map<String, Tracker> trackers = new ConcurrentHashMap<>();

    public boolean isBlocked(String username, String ip) {
        long now = System.currentTimeMillis();
        return blocked(userKey(username), now) || blocked(ipKey(ip), now);
    }

    public void loginFailed(String username, String ip) {
        long now = System.currentTimeMillis();
        if (username != null && !username.trim().isEmpty()) record(userKey(username), MAX_PER_USER, now);
        record(ipKey(ip), MAX_PER_IP, now);
        if (trackers.size() > 20_000) trackers.clear(); // keep memory bounded if someone sprays usernames
    }

    public void loginSucceeded(String username) {
        trackers.remove(userKey(username));
    }

    @EventListener
    public void onSuccess(AuthenticationSuccessEvent event) {
        loginSucceeded(event.getAuthentication().getName());
        Object details = event.getAuthentication().getDetails();
        if (details instanceof WebAuthenticationDetails) {
            logger.info("Sign-in succeeded from " + ((WebAuthenticationDetails) details).getRemoteAddress());
        }
    }

    private boolean blocked(String key, long now) {
        if (key == null) return false;
        Tracker t = trackers.get(key);
        if (t == null) return false;
        synchronized (t) {
            return t.blockedUntil > now;
        }
    }

    private void record(String key, int max, long now) {
        if (key == null) return;
        Tracker t = trackers.computeIfAbsent(key, k -> new Tracker());
        synchronized (t) {
            while (!t.failures.isEmpty() && now - t.failures.peekFirst() > WINDOW_MS) t.failures.pollFirst();
            t.failures.addLast(now);
            if (t.failures.size() >= max && t.blockedUntil <= now) {
                t.blockedUntil = now + BLOCK_MS;
                t.failures.clear();
                logger.warn("Sign-in paused for 15 minutes: " + key);
            }
        }
    }

    private static String userKey(String username) {
        return username == null || username.trim().isEmpty() ? null : "u:" + username.trim().toLowerCase(Locale.ROOT);
    }

    private static String ipKey(String ip) {
        return ip == null ? null : "ip:" + ip;
    }
}

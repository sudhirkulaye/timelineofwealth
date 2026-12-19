package com.timelineofwealth.config;

import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Configuration;

/**
 * Redirects are sent as relative addresses ("Location: /default") instead of absolute ones.
 *
 * Cloudflare serves the site over HTTPS but talks to the laptop over plain HTTP, so an absolute redirect would point
 * to http://www.sudhirkulaye.com/... After a form post (sign-in) the browser refuses such a redirect from an https
 * page because of the Content-Security-Policy form-action rule, and sign-in fails. A relative address keeps whatever
 * the visitor used: https through Cloudflare, http on localhost.
 */
@Configuration
public class TomcatRedirectConfig implements WebServerFactoryCustomizer<TomcatServletWebServerFactory> {

    @Override
    public void customize(TomcatServletWebServerFactory factory) {
        factory.addContextCustomizers(context -> context.setUseRelativeRedirects(true));
    }
}

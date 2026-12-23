package com.timelineofwealth.controllers;

import com.timelineofwealth.config.SeoConfig;
import com.timelineofwealth.service.CommonService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;

/** robots.txt and sitemap.xml for search engines. */
@RestController
public class SeoController {

    /** Pages in the left menu plus Contact and Privacy. Add a new public page here as well as to the menu. */
    private static final String[] PAGES = {
            "/", "/public/economy", "/public/sectors", "/public/consensus", "/public/nifty50stats",
            "/public/indexreturnstats", "/public/stocklist", "/public/stockcompare", "/public/stockcompareplus",
            "/public/mflist", "/public/mftypes", "/public/retirementfundcalculation", "/public/retirementfundlasting",
            "/public/contactus", "/public/privacy"
    };

    private final CommonService commonService;

    public SeoController(CommonService commonService) {
        this.commonService = commonService;
    }

    /** /public/api is not blocked: the pages load their figures from it, and Google needs them to see the content. */
    @GetMapping("/robots.txt")
    public ResponseEntity<String> robots() {
        return ResponseEntity.ok().contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body("User-agent: *\nDisallow: /admin/\nDisallow: /adviser/\n\nSitemap: " + SeoConfig.SITE + "/sitemap.xml\n");
    }

    @GetMapping("/sitemap.xml")
    public ResponseEntity<String> sitemap() {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n");
        for (String page : PAGES) append(xml, page);
        for (String ticker : commonService.getIndexTickers()) append(xml, "/public/stockanalysis/" + ticker);
        return ResponseEntity.ok().contentType(new MediaType("application", "xml", StandardCharsets.UTF_8))
                .body(xml.append("</urlset>\n").toString());
    }

    private static void append(StringBuilder xml, String path) {
        xml.append("  <url><loc>").append(HtmlUtils.htmlEscape(SeoConfig.address(path))).append("</loc></url>\n");
    }
}

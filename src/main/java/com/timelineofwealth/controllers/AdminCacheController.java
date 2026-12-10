package com.timelineofwealth.controllers;

import com.timelineofwealth.service.CommonService;
import com.timelineofwealth.service.MarketHomeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

/**
 * POST /admin/clearcaches: forget everything the site keeps in memory from the database (stock list with CMP and
 * 1D/1W/... returns, selected MF stats, index monthly returns, home page valuation blocks), so pages show the data
 * of the latest EOD / index processing without restarting the site. Called by EODProcess 3 (process_index_data.py).
 */
@RestController
public class AdminCacheController {
    private static final Logger logger = LoggerFactory.getLogger(AdminCacheController.class);
    private final CacheManager cacheManager;
    private final CommonService commonService;
    private final MarketHomeService marketHomeService;

    public AdminCacheController(CacheManager cacheManager, CommonService commonService,
                                MarketHomeService marketHomeService) {
        this.cacheManager = cacheManager;
        this.commonService = commonService;
        this.marketHomeService = marketHomeService;
    }

    @RequestMapping(value = "/admin/clearcaches", method = RequestMethod.POST, produces = "text/plain")
    public String clearCaches() {
        List<String> names = new ArrayList<>(cacheManager.getCacheNames());
        for (String name : names) {
            Cache cache = cacheManager.getCache(name);
            if (cache != null) cache.clear();
        }
        commonService.resetStockList();
        marketHomeService.expireDatabaseBlocks();
        String msg = "Cleared " + names.size() + " cache(s)" + (names.isEmpty() ? "" : ": " + String.join(", ", names))
                + "; stock list and home page valuation will reload";
        logger.info(msg);
        return msg;
    }
}

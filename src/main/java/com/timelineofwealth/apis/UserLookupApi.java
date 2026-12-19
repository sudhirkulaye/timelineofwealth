package com.timelineofwealth.apis;

import com.timelineofwealth.dto.BenchmarkTwrrMonthlyDTO;
import com.timelineofwealth.dto.BenchmarkTwrrSummaryDTO;
import com.timelineofwealth.dto.MutualFundDTO;
import com.timelineofwealth.service.CommonService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Lookups used only by signed-in client pages (add/sell assets, SIP, benchmark returns). They were under /public/api;
 * under /user/api they need a signed-in client (WebSecurityConfigurer: /user/** has role END_USER).
 */
@RestController
@RequestMapping(value = "/user/api")
public class UserLookupApi {
    private final Logger logger = LoggerFactory.getLogger(UserLookupApi.class);
    private final CommonService commonService;

    public UserLookupApi(CommonService commonService) {
        this.commonService = commonService;
    }

    @RequestMapping(value = "/getdistinctfundhouse", method = RequestMethod.GET)
    public List<String> getDistinctFundHouse() {
        logger.debug(String.format("Call user/api/getdistinctfundhouse/"));

        return commonService.getDistinctFundHouse();
    }

    @RequestMapping(value = "/getschemenames/{fundHouse}", method = RequestMethod.GET)
    public List<MutualFundDTO> getSchemeNames(@PathVariable String fundHouse) {
        logger.debug(String.format("Call user/api/getschemenames/" + fundHouse));

        return commonService.getSchemeNames(fundHouse);
    }

    @RequestMapping(value = "/getschemenames/{fundHouse}/{directRegular}", method = RequestMethod.GET)
    public List<MutualFundDTO> getSchemeNames(@PathVariable String fundHouse, @PathVariable String directRegular) {
        logger.debug(String.format("Call user/api/getschemenames/"+fundHouse+"/"+directRegular));

        return commonService.getSchemeNames(fundHouse,directRegular);
    }

    @RequestMapping(value = "/getschemenames/{fundHouse}/{directRegular}/{dividendGrowth}", method = RequestMethod.GET)
    public List<MutualFundDTO> getSchemeNames(@PathVariable String fundHouse, @PathVariable String directRegular, @PathVariable String dividendGrowth) {
        logger.debug(String.format("Call user/api/getschemenames/"+fundHouse+"/"+directRegular+"/"+dividendGrowth));

        return commonService.getSchemeNames(fundHouse,directRegular,dividendGrowth);
    }

    @RequestMapping(value = "/getbenchmarktwrrsummary", method = RequestMethod.GET)
    public List<BenchmarkTwrrSummaryDTO> getBenchmarkTwrrSummary() {
        logger.debug(String.format("Call user/api/getbenchmarktwrrsummary/"));

        return commonService.getBenchmarkTwrrSummary();
    }

    @RequestMapping(value = "/getbenchmarktwrrmonthly", method = RequestMethod.GET)
    public List<BenchmarkTwrrMonthlyDTO> getBenchmarkTwrrMonthly() {
        logger.debug(String.format("Call user/api/getbenchmarktwrrmonthly/"));
        return commonService.getBenchmarkTwrrMonthly();
    }
}

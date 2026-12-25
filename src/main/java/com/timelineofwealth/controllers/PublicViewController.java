package com.timelineofwealth.controllers;

import com.timelineofwealth.apis.PublicApi;
import com.timelineofwealth.config.SeoConfig;
import com.timelineofwealth.dto.NseBse500;
import com.timelineofwealth.service.CommonService;
import com.timelineofwealth.service.IndexReturnDistributionService;
import com.timelineofwealth.service.StockFactsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.FileCopyUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.*;
import java.net.URLConnection;
import java.sql.Date;

@Controller
public class PublicViewController {

    private final Logger logger = LoggerFactory.getLogger(PublicViewController.class);
    private final CommonService commonService;
    private final PublicApi publicApi;
    private final IndexReturnDistributionService indexReturns;
    private final StockFactsService stockFacts;

    private Date dateToday;

    public PublicViewController(CommonService commonService,
                                PublicApi publicApi,
                                IndexReturnDistributionService indexReturns,
                                StockFactsService stockFacts){
        this.commonService = commonService;
        this.publicApi = publicApi;
        this.indexReturns = indexReturns;
        this.stockFacts = stockFacts;
    }

    @RequestMapping(value = "/access-denied")
    public String accessDenied(Model model){
        return "public/access-denied";
    }

    @RequestMapping(value = "/")
    public String index(HttpServletRequest request, Model model){
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited Homepage: IP -  - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Markets today: India and world markets, sectors and research");
        model.addAttribute("description", "Indian and world markets with 1-month to 1-year returns, sector performance, "
                + "the NIFTY 50 valuation, headlines from the financial press, and weekly research on the economy, sectors and stocks.");
        return "public/home";
    }

    @RequestMapping(value = "/userlogin", method = RequestMethod.GET)
    public String  login(HttpServletRequest request, Model model, String error, String logout){
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited Login: IP -  - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Login");
        if (error != null)
            model.addAttribute("error", "Your username and password is invalid.");

        if (logout != null)
            model.addAttribute("message", "You have been logged out successfully.");

        return "public/userlogin";
    }

    @RequestMapping("/default")
    public String defaultAfterLogin(HttpServletRequest request, @AuthenticationPrincipal UserDetails userDetails) {

        logger.debug(String.format("New Login As: /%s", userDetails.getUsername()));
        // set user to save last login time
        commonService.updateLastLoginStatus(userDetails);
        if (commonService.isAdmin(userDetails)){
            return "redirect:admin/uploadnsedailypricedata";
        }
        if (commonService.isAdviser(userDetails)){
            return "redirect:adviser/modelportfolios";
        }
        return "redirect:/";  // client pages were removed; only admin and adviser can sign in
    }

    @RequestMapping(value = "/public/services")
    public String services(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/services - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Services");
        return "public/services";
    }

    @RequestMapping(value = "/public/contactus")
    public String contactus(HttpServletRequest request, Model model){
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/contactus - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Contact");
        model.addAttribute("description", "Personal websites on your own domain and data-driven in-house research. Send a message.");
        return "public/contactus";
    }

    /** India macro summary (Economy sheet of the research workbook, via /public/api/geteconomy). */
    @RequestMapping(value = "/public/economy")
    public String economy(HttpServletRequest request, Model model){
        logger.debug("Visited /public/economy - " + request.getRemoteAddr());
        model.addAttribute("title", "Indian economy and stock market outlook");
        model.addAttribute("description", "India's macro picture and what it means for the stock market, ranked by how much each factor can move the market.");
        return "public/economy";
    }

    /** Weekly analyst-consensus dashboard with daily prices (via /public/api/getconsensusdashboard). */
    @RequestMapping(value = "/public/consensus")
    public String consensus(HttpServletRequest request, Model model){
        logger.debug("Visited /public/consensus - " + request.getRemoteAddr());
        model.addAttribute("title", "Analyst consensus: earnings upgrades and downgrades in India");
        model.addAttribute("description", "Which way analysts are revising earnings forecasts for about 500 Indian stocks, week by week, and how prices are reacting.");
        return "public/consensus";
    }

    /** Sector scoreboard (Sector sheet of the research workbook, via /public/api/getsectors). */
    @RequestMapping(value = "/public/sectors")
    public String sectors(HttpServletRequest request, Model model){
        logger.debug("Visited /public/sectors - " + request.getRemoteAddr());
        model.addAttribute("title", "Indian stock market sectors: outlook and scoreboard");
        model.addAttribute("description", "Where each Indian sector stands and which way it is heading, with likely winners and losers and what to watch.");
        return "public/sectors";
    }

    /** Macro and market trends, updated daily (the trends tracker, via /public/api/gettrends). */
    @RequestMapping(value = "/public/trends")
    public String trends(HttpServletRequest request, Model model){
        logger.debug("Visited /public/trends - " + request.getRemoteAddr());
        model.addAttribute("title", "Market trends and news: what is moving Indian stocks");
        model.addAttribute("description", "The global and Indian trends behind the market, updated daily: what changed, which sectors gain or lose, and what is coming up.");
        return "public/trends";
    }

    /**
     * Public pages that are not in the left menu (fragments/publicsidebarmenu.html) redirect to the home page:
     * services, pmsapp, wealthmanagementapp, ethicalstandards, whyindependentadvice, saa, research,
     * downloadresearch, indianeconomy, benchmarkreturns, bankanalysis1..3, stockbubblechart (blog0001 has its own flag).
     * Still served though not in the menu: home, userlogin, stockanalysis/{ticker} (opened from the screener and search)
     * privacy and contactus (footer and sign-in page). Set to true to serve the unlisted pages again.
     */
    private static final boolean UNLISTED_PAGES_ENABLED = false;

    /**
     * The only blog post (chapter notes on the book "Financial Shenanigans") follows the book's structure, headings and
     * case examples closely, so it is not published. The template stays in the repo; set to true to serve it again.
     */
    private static final boolean BLOG_ENABLED = false;

    @RequestMapping(value = "/public/blog0001")
    public String blog0001(HttpServletRequest request, Model model){
        if (!BLOG_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/blog0001 - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Notes on Financial Shenanigans");
        return "public/blog0001";
    }

    @RequestMapping(value = "/public/wealthmanagementapp")
    public String wealthManagementapp(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/wealthmanagementapp - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Sudhir Kulaye");
        return "public/wealthmanagementapp";
    }

    @RequestMapping(value = "/public/pmsapp")
    public String pmsApp(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/pmsapp - " + ipAddress + ", browser - " + browser + ", OS - " + os));

        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Sudhir Kulaye");
        return "public/pmsapp";
    }

    @RequestMapping(value = "/public/ethicalstandards")
    public String ethicalStandards(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/ethicalstandards - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Ethical Standards");
        return "public/ethicalstandards";
    }

    @RequestMapping(value = "/public/whyindependentadvice")
    public String whyIndependentAdvice(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/whyindependentadvice - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Sudhir Kulaye");
        return "public/whyindependentadvice";
    }

    @RequestMapping(value = "/public/privacy")
    public String privacy(Model model, HttpServletRequest request){
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/privacy - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Privacy Policy");
        return "public/privacy";
    }


    @RequestMapping(value = "/public/saa")
    public String assetClasses(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/saa - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Sudhir Kulaye");
        return "public/saa";
    }

    @RequestMapping(value = "/public/mftypes")
    public String mutualFundTypes(HttpServletRequest request, Model model){
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/mftypes - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Mutual fund types in India: a plain guide");
        model.addAttribute("description", "What each type of Indian mutual fund does, in plain words, and what a professional looks at before choosing one.");
        return "public/mftypes";
    }

    @RequestMapping(value = "/public/mflist")
    public String mutualFundList(HttpServletRequest request, Model model){
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/mflist - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Mutual fund returns by year: selected Indian funds");
        model.addAttribute("description", "Year-wise and trailing 1, 3, 5 and 10-year returns of selected Indian mutual funds (growth option), with sector allocation and top holdings.");
        return "public/mflist";
    }

    @RequestMapping(value = "/public/nifty50stats")
    public String indexStats(HttpServletRequest request, Model model){
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/nifty50stats - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "NIFTY 50, midcap and smallcap index returns and NIFTY PE ratio history");
        model.addAttribute("description", "NIFTY 50, BSE MidCap and BSE SmallCap returns over every 1, 3, 5 and 10-year period: average, best, worst and bell curve. NIFTY 50 PE ratio history and calendar returns since 2000.");
        for (IndexReturnDistributionService.Distribution d : indexReturns.nifty()) {
            model.addAttribute("returns" + d.years, d); // returns1, returns3, returns5, returns10
        }
        model.addAttribute("questions", indexReturns.questions());
        return "public/nifty50stats";
    }

    @RequestMapping(value = "/public/stocklist")
    public String stockList(HttpServletRequest request, Model model){
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/stocklist - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Indian stock screener: fundamentals, valuation and returns");
        model.addAttribute("description", "NSE and BSE stocks with market cap, sales and profit growth, margins, ROE, ROCE, debt, PE, PB and price returns.");
        return "public/stocklist";
    }

    @RequestMapping(value = "/public/research")
    public String research(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/research - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Research");
        return "public/research";
    }

    @RequestMapping(value = "/public/stockanalysis/{ticker}")
    public String stockAnalysis(HttpServletRequest request, @PathVariable("ticker") String ticker, Model model){
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/stockanalysis/" + ticker + " - IP Add:  - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        NseBse500 stock = commonService.getStock(ticker); // 404 if there is no such stock
        String name = stock.getName() != null ? stock.getName() : stock.getTicker();
        model.addAttribute("name", name);
        model.addAttribute("title", name + " (" + stock.getTicker() + ") share: analyst targets, results and valuation");
        StockFactsService.Facts facts = stockFacts.facts(stock, name);
        model.addAttribute("facts", facts);
        model.addAttribute("description", facts != null && facts.description != null ? facts.description
                : name + ": price chart, analyst consensus and broker target prices, revenue, EBITDA and EPS, and peer comparison.");
        model.addAttribute("canonical", SeoConfig.address("/public/stockanalysis/" + stock.getTicker()));
        model.addAttribute("ticker", ticker);
        return "public/stockanalysis";
    }

    @RequestMapping("/public/stockcompare")
    public String stockComparePage(HttpServletRequest request, Model model) {
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/stockcompare/" + " - IP Add:  - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Compare stock fundamentals side by side");
        model.addAttribute("description", "Compare the fundamentals of up to five Indian stocks side by side on charts.");
        return "public/stockcompare"; 
    }

    @RequestMapping("/public/stockcompareplus")
    public String stockComparePlusPage(HttpServletRequest request, Model model) {
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/stockcompareplus/" + " - IP Add:  - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Compare stock valuations: PE, price to book, returns");
        model.addAttribute("description", "Compare up to five Indian stocks on market cap, returns against NIFTY 50, trailing and forward PE, price to book and EV/EBITA.");
        return "public/stockcompareplus";
    }

    @RequestMapping(value = "/public/indianeconomy")
    public String indianEconomy(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/indianeconomy - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Indian Economic Indicators");
        return "public/indianeconomy";
    }

    @RequestMapping(value = "/public/retirementfundcalculation")
    public String retirementFundCalculation(HttpServletRequest request, Model model){
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/retirementfundcalculation - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Retirement fund calculator: how much do I need?");
        model.addAttribute("description", "How much money you need on the day you retire, as a range from thousands of simulated futures "
                + "for markets and inflation, with returns from your investment mix and the monthly SIP that gets you there.");
        return "public/retirementfundcalculation";
    }

    /** How long a retirement fund lasts: Monte Carlo simulation run in the browser (custom/public/retirementengine.js). */
    @RequestMapping(value = "/public/retirementfundlasting")
    public String retirementFundLasting(HttpServletRequest request, Model model){
        logger.debug("Visited /public/retirementfundlasting - " + request.getRemoteAddr());
        model.addAttribute("title", "How long will my retirement fund last?");
        model.addAttribute("description", "Test a retirement fund against thousands of simulated futures for markets and inflation: "
                + "how long the money lasts in a typical, a bad and a good future, with returns from your investment mix.");
        return "public/retirementfundlasting";
    }

    /** Now part of the index page. A relative address: behind Cloudflare a full one would point to http. */
    @RequestMapping(value = "/public/indexreturnstats")
    public ResponseEntity<Void> indexReturnStats(){
        return ResponseEntity.status(HttpStatus.MOVED_PERMANENTLY).header("Location", "/public/nifty50stats").build();
    }

    @RequestMapping(value = "/public/benchmarkreturns")
    public String benchmarkReturns(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/benchmarkreturns - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Benchmarks Returns");
        return "public/benchmarkreturns";
    }

    @RequestMapping(value = "/public/bankanalysis1")
    public String bankAnalysis1(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/bankanalysis1 - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Banking Stocks Analysis - Large Cap");
        return "public/bankanalysis1";
    }

    @RequestMapping(value = "/public/bankanalysis2")
    public String bankAnalysis2(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/bankanalysis2 - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Banking Stocks Analysis - Mid Cap");
        return "public/bankanalysis2";
    }

    @RequestMapping(value = "/public/bankanalysis3")
    public String bankAnalysis3(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/bankanalysis3 - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Banking Stocks Analysis - Small Cap");
        return "public/bankanalysis3";
    }

    @RequestMapping(value = "/public/stockbubblechart")
    public String stockBubbleChart(HttpServletRequest request, Model model){
        if (!UNLISTED_PAGES_ENABLED) return "redirect:/";
        String ipAddress = request.getRemoteAddr();
        String browser = request.getHeader("User-Agent");
        String os = System.getProperty("os.name");
        logger.debug(String.format("Visited /public/stockbubblechart - " + ipAddress + ", browser - " + browser + ", OS - " + os));
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("dateToday", dateToday);
        model.addAttribute("title", "Stock Bubble Chart");
        return "/public/stockbubblechart";
    }

    @RequestMapping(value = "/public/downloadresearch/{ticker}")
    public void downloadresearch(@PathVariable String ticker, Model model, HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!UNLISTED_PAGES_ENABLED) { response.sendRedirect("/"); return; }
        logger.debug(String.format("/public/downloadresearch/ %s", ticker));

        String fileName = ticker+".pdf";

        logger.debug(String.format("Downloading file %s", fileName));
        File file = new File("C:\\MyDocuments\\03Business\\05ResearchAndAnalysis\\StockInvestments\\QuarterResultsScreenerExcels\\FinancialModelling\\download\\"+ticker+".pdf" );
        final int BUFFER_SIZE = 4095;
        if(file.exists()){
            try {
                //FileInputStream inputStream = new FileInputStream(file);
                InputStream inputStream = new BufferedInputStream(new FileInputStream(file));

                String mimeType = URLConnection.guessContentTypeFromName(file.getName());// context.getMimeType(fullPath);
                if (mimeType == null) {
                    //unknown mimetype so set the mimetype to application/octet-stream
                    mimeType = "application/octet-stream";
                }
                response.setContentType(mimeType);
                //response.setHeader("content-disposition","inline; filename="+fileName);
                response.setHeader("content-disposition", String.format("attachment; filename=\"" + file.getName() + "\""));
                response.setContentLength((int) file.length());

                OutputStream outputStream = response.getOutputStream();
                FileCopyUtils.copy(inputStream, response.getOutputStream());

            } catch (Exception e) {
                logger.debug(String.format("Error in downloading file %s", fileName));
            }
        }
    }

}

package com.timelineofwealth.controllers;

import com.timelineofwealth.apis.PublicApi;
import com.timelineofwealth.dto.ClientDTO;
import com.timelineofwealth.entities.Member;
import com.timelineofwealth.entities.User;
import com.timelineofwealth.repositories.MemberRepository;
import com.timelineofwealth.service.AdviserService;
import com.timelineofwealth.service.CommonService;
import com.timelineofwealth.service.PmsPortfolioReport;
import com.timelineofwealth.service.MemberService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.FileCopyUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;
import javax.servlet.ServletContext;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.*;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

@Controller
public class AdviserViewController {

    private final Logger logger = LoggerFactory.getLogger(AdviserViewController.class);

    private java.sql.Date dateToday; // = publicApi.getSetupDates().getDateToday();
    @PersistenceContext
    private EntityManager entityManager;
    private final ServletContext context;
    private final CommonService commonService;
    private final PublicApi publicApi;
    private final AdviserService adviserService;
    private final PmsPortfolioReport pmsPortfolioReport;

    @Autowired
    public AdviserViewController(Environment environment,
                                 ServletContext context,
                                 CommonService commonService,
                                 PublicApi publicApi,
                                 AdviserService adviserService,
                                 PmsPortfolioReport pmsPortfolioReport){
        this.context = context;
        this.commonService = commonService;
        this.publicApi = publicApi;
        this.adviserService = adviserService;
        this.pmsPortfolioReport = pmsPortfolioReport;
    }

    @RequestMapping(value = "/adviser/generatepdfreport", method = RequestMethod.GET)
    public String generatePDFReport(Model model, @AuthenticationPrincipal UserDetails userDetails, HttpServletRequest request, HttpServletResponse response) throws IOException {
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("processingDate", dateToday.toString()/*commonService.getProcessingDate()*/);
        model.addAttribute("title", "Generate PDF Reports");
        model.addAttribute("welcomeMessage", commonService.getWelcomeMessage(commonService.getLoggedInUser(userDetails)));
        return "adviser/generatepdfreport";

    }

    @RequestMapping(value = "/adviser/modelportfolios", method = RequestMethod.GET)
    public String getModelPortfolios(Model model, @AuthenticationPrincipal UserDetails userDetails, HttpServletRequest request, HttpServletResponse response) throws IOException {
        dateToday = publicApi.getSetupDates().getDateToday();
        model.addAttribute("processingDate", dateToday.toString()/*commonService.getProcessingDate()*/);
        model.addAttribute("title", "Composites/Model Portfolios");
        model.addAttribute("welcomeMessage", commonService.getWelcomeMessage(commonService.getLoggedInUser(userDetails)));
        return "adviser/modelportfolios";

    }

    /** Orders that bring each client of a composite in line with its model portfolio, plus a model playground. */
    @RequestMapping(value = "/adviser/generatetransactions", method = RequestMethod.GET)
    public String generateTransactions(Model model, @AuthenticationPrincipal UserDetails userDetails) {
        model.addAttribute("title", "Generate Transactions");
        model.addAttribute("mode", "weights");
        model.addAttribute("welcomeMessage", commonService.getWelcomeMessage(commonService.getLoggedInUser(userDetails)));
        return "adviser/generatetransactions";
    }

    /** Same page in trades mode: change the model by trades (sell x% of A, buy B with the proceeds) and see the orders. */
    @RequestMapping(value = "/adviser/whatiftrades", method = RequestMethod.GET)
    public String whatIfTrades(Model model, @AuthenticationPrincipal UserDetails userDetails) {
        model.addAttribute("title", "What-if Trades");
        model.addAttribute("mode", "trades");
        model.addAttribute("welcomeMessage", commonService.getWelcomeMessage(commonService.getLoggedInUser(userDetails)));
        return "adviser/generatetransactions";
    }

    /** A composite's model portfolio: performance vs indices since inception, holdings, consensus and broker views. */
    @RequestMapping(value = "/adviser/modelperformance", method = RequestMethod.GET)
    public String getModelPerformance(Model model, @AuthenticationPrincipal UserDetails userDetails) {
        model.addAttribute("title", "Model Portfolio Performance");
        model.addAttribute("welcomeMessage", commonService.getWelcomeMessage(commonService.getLoggedInUser(userDetails)));
        return "adviser/modelperformance";
    }

    /** How past buys and sells of a model portfolio worked out over the following months. */
    @RequestMapping(value = "/adviser/decisionreview", method = RequestMethod.GET)
    public String getDecisionReview(Model model, @AuthenticationPrincipal UserDetails userDetails) {
        model.addAttribute("title", "Decision Review");
        model.addAttribute("welcomeMessage", commonService.getWelcomeMessage(commonService.getLoggedInUser(userDetails)));
        return "adviser/decisionreview";
    }

    /** Money added to or taken out of each portfolio, with days that look like a missed cash flow. */
    @RequestMapping(value = "/adviser/cashflows", method = RequestMethod.GET)
    public String getCashflows(Model model, @AuthenticationPrincipal UserDetails userDetails) {
        model.addAttribute("title", "Cash In / Out");
        model.addAttribute("welcomeMessage", commonService.getWelcomeMessage(commonService.getLoggedInUser(userDetails)));
        return "adviser/cashflows";
    }

    /** Buys and sells typed straight into a composite's model portfolio. */
    @RequestMapping(value = "/adviser/modeltransactions", method = RequestMethod.GET)
    public String getModelTransactions(Model model, @AuthenticationPrincipal UserDetails userDetails) {
        model.addAttribute("title", "Model Transactions");
        model.addAttribute("welcomeMessage", commonService.getWelcomeMessage(commonService.getLoggedInUser(userDetails)));
        return "adviser/modeltransactions";
    }

    /** New PMS client (login, member, MOSL code) and new portfolio for an existing client. */
    @RequestMapping(value = "/adviser/newclient", method = RequestMethod.GET)
    public String getNewClient(Model model, @AuthenticationPrincipal UserDetails userDetails) {
        model.addAttribute("title", "New Client / Portfolio");
        model.addAttribute("welcomeMessage", commonService.getWelcomeMessage(commonService.getLoggedInUser(userDetails)));
        return "adviser/newclient";
    }

    /** Old address of the page above, from when it showed Focus Five only. */
    @RequestMapping(value = "/adviser/focusfiveconsensus", method = RequestMethod.GET)
    public String getFocusFiveConsensus() {
        return "redirect:/adviser/modelperformance";
    }

    /** Month-end statements are saved under this folder, in yyyy\\yyyymmdd, where the email drafter looks for them. */
    @org.springframework.beans.factory.annotation.Value("${pms.reports.folder:C:\\MyDocuments\\03Business\\06ClientData\\PMS\\ClientReports}")
    private String reportsFolder;

    /** One portfolio's statement, downloaded to the browser. */
    @RequestMapping(value = "/adviser/portfoliopdf/{memberid}/{portfolioid}", method = RequestMethod.GET)
    public void portfolioPdf(@PathVariable long memberid, @PathVariable int portfolioid,
                             @AuthenticationPrincipal UserDetails userDetails, HttpServletResponse response) throws IOException {
        User user = commonService.getLoggedInUser(userDetails);
        if (!adviserService.canSeePortfolio(user.getEmail(), memberid, portfolioid)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "Not one of your portfolios");
            return;
        }
        try {
            PmsPortfolioReport.Data d = pmsPortfolioReport.load(memberid, portfolioid,
                    publicApi.getSetupDates().getDateToday().toLocalDate());
            byte[] pdf = pmsPortfolioReport.build(d);
            response.setContentType("application/pdf");
            response.setHeader("Content-Disposition", "attachment; filename=\"" + PmsPortfolioReport.fileName(d) + "\"");
            response.setContentLength(pdf.length);
            response.getOutputStream().write(pdf);
        } catch (Exception e) {
            logger.error("Could not build the statement for {}/{}", memberid, portfolioid, e);
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Could not build the statement: " + e.getMessage());
        }
    }

    /**
     * Submit all: one PDF per active portfolio (every client portfolio and every model portfolio) saved to
     * ClientReports\\yyyy\\yyyymmdd. Returns one line per file, for the page to list.
     */
    @RequestMapping(value = "/adviser/api/generateallportfoliopdfs", method = RequestMethod.POST)
    @org.springframework.web.bind.annotation.ResponseBody
    public java.util.Map<String, Object> generateAllPortfolioPdfs(@AuthenticationPrincipal UserDetails userDetails) {
        User user = commonService.getLoggedInUser(userDetails);
        java.time.LocalDate statementDate = publicApi.getSetupDates().getDateToday().toLocalDate();
        String day = statementDate.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
        Path folder = Paths.get(reportsFolder, day.substring(0, 4), day);
        List<java.util.Map<String, Object>> results = new ArrayList<>();
        int ok = 0;
        try {
            Files.createDirectories(folder);
        } catch (IOException e) {
            java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
            out.put("error", "Could not create " + folder + ": " + e.getMessage());
            return out;
        }
        for (java.util.Map<String, Object> group : adviserService.getPdfPortfolios(user.getEmail())) {
            List<java.util.Map<String, Object>> rows = new ArrayList<>();
            if (group.get("model") != null) rows.add((java.util.Map<String, Object>) group.get("model"));
            rows.addAll((List<java.util.Map<String, Object>>) group.get("rows"));
            for (java.util.Map<String, Object> row : rows) {
                long memberid = ((Number) row.get("memberid")).longValue();
                int portfolioid = ((Number) row.get("portfolioid")).intValue();
                java.util.Map<String, Object> r = new java.util.LinkedHashMap<>();
                r.put("composite", group.get("name"));
                r.put("name", row.get("name"));
                r.put("moslCode", row.get("moslCode"));
                r.put("portfolioid", portfolioid);
                try {
                    PmsPortfolioReport.Data d = pmsPortfolioReport.load(memberid, portfolioid, statementDate);
                    Path file = folder.resolve(PmsPortfolioReport.fileName(d));
                    Files.write(file, pmsPortfolioReport.build(d));
                    r.put("file", file.getFileName().toString());
                    ok++;
                } catch (Exception e) {
                    logger.error("Could not build the statement for {}/{}", memberid, portfolioid, e);
                    r.put("error", String.valueOf(e.getMessage()));
                }
                results.add(r);
            }
        }
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("folder", folder.toString());
        out.put("saved", ok);
        out.put("results", results);
        return out;
    }
}

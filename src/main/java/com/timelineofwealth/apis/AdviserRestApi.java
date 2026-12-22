package com.timelineofwealth.apis;

import com.timelineofwealth.dto.ClientDTO;
import com.timelineofwealth.entities.Composite;
import com.timelineofwealth.entities.User;
import com.timelineofwealth.service.AdviserService;
import com.timelineofwealth.service.CommonService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

import javax.servlet.ServletContext;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

@RestController
@RequestMapping(value = "adviser/api/")
public class AdviserRestApi {
    private static final Logger logger = LoggerFactory.getLogger(AdviserRestApi.class);

    // ✅ Inject all needed services
    private final AdviserService adviserService;
    private final CommonService commonService;
    private final ServletContext context;

    // ✅ Constructor injection
    @Autowired
    public AdviserRestApi(AdviserService adviserService,
                          CommonService commonService,
                          ServletContext context) {
        this.adviserService = adviserService;
        this.commonService = commonService;
        this.context = context;
    }


    @RequestMapping(value = "/getpmsclients", method = RequestMethod.GET)
    public List<ClientDTO> getPMSClients() {
        logger.debug(String.format("Call adviser/api/getpmsclients/"));

        UserDetails userDetails =
                (UserDetails) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        User user = commonService.getLoggedInUser(userDetails);
        return adviserService.getPMSClients(user.getEmail());
    }

    @RequestMapping(value = "/getcomposites", method = RequestMethod.GET)
    public List<Composite> getComposites() {
        logger.debug(String.format("Call adviser/api/getcomposites "));

        return adviserService.getComposites();
    }

    @Autowired
    private com.timelineofwealth.service.ConsensusService consensusService;

    /**
     * Model portfolio page: holdings with consensus and broker views, and daily performance against
     * NIFTY, NIFTY200, BSEMidCap and BSESmallCap since inception, for one of the adviser's composites.
     */
    @RequestMapping(value = "/getmodelperformance/{compositeid}", method = RequestMethod.GET)
    public org.springframework.http.ResponseEntity<java.util.Map<String, Object>> getModelPerformance(@PathVariable long compositeid) {
        try {
            com.timelineofwealth.entities.Composite c = adviserService.getOwnComposite(loggedInEmail(), compositeid);
            return org.springframework.http.ResponseEntity.ok(
                    consensusService.modelPortfolio(c.getAdviserMemberid(), c.getPortfolioid(), c.getName()));
        } catch (IllegalArgumentException e) {
            return org.springframework.http.ResponseEntity.badRequest()
                    .body(java.util.Collections.singletonMap("error", e.getMessage()));
        }
    }

    @Autowired
    private com.timelineofwealth.service.ModelDecisionService modelDecisionService;

    /** Past buys and sells of a composite's model portfolio, with the stock's move afterwards against an index. */
    @RequestMapping(value = "/getmodeldecisions/{compositeid}", method = RequestMethod.GET)
    public org.springframework.http.ResponseEntity<java.util.Map<String, Object>> getModelDecisions(
            @PathVariable long compositeid,
            @org.springframework.web.bind.annotation.RequestParam(value = "index", defaultValue = "NIFTY") String index) {
        try {
            com.timelineofwealth.entities.Composite c = adviserService.getOwnComposite(loggedInEmail(), compositeid);
            java.util.Map<String, Object> out = modelDecisionService.decisions(c.getAdviserMemberid(), c.getPortfolioid(), index);
            out.put("composite", c.getName());
            return org.springframework.http.ResponseEntity.ok(out);
        } catch (IllegalArgumentException e) {
            return org.springframework.http.ResponseEntity.badRequest()
                    .body(java.util.Collections.singletonMap("error", e.getMessage()));
        }
    }

    @Autowired
    private com.timelineofwealth.service.PmsCashflowService pmsCashflowService;

    /** Cash In / Out page: every active portfolio with its cash flows and days that look like a missed flow. */
    @RequestMapping(value = "/getcashflows", method = RequestMethod.GET)
    public java.util.Map<String, Object> getCashflows(
            @org.springframework.web.bind.annotation.RequestParam(value = "threshold", required = false) Double threshold) {
        return pmsCashflowService.overview(loggedInEmail(), threshold);
    }

    /** {memberid, portfolioid, date, type IN|OUT, amount, description}: local DB plus a SQL file for the other laptop. */
    @RequestMapping(value = "/addcashflow", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> addCashflow(@RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> pmsCashflowService.addFlow(loggedInEmail(),
                Long.parseLong(String.valueOf(body.get("memberid")).trim()),
                Integer.parseInt(String.valueOf(body.get("portfolioid")).trim()),
                body.get("date"), body.get("type"), body.get("amount"), body.get("description")));
    }

    /** {memberid, portfolioid, date}: removes a wrongly entered cash flow. */
    @RequestMapping(value = "/deletecashflow", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> deleteCashflow(@RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> pmsCashflowService.deleteFlow(loggedInEmail(),
                Long.parseLong(String.valueOf(body.get("memberid")).trim()),
                Integer.parseInt(String.valueOf(body.get("portfolioid")).trim()),
                body.get("date")));
    }

    @Autowired
    private com.timelineofwealth.service.PmsClientService pmsClientService;

    /** New client / portfolio page: composites, existing clients, next member id. */
    @RequestMapping(value = "/getclientsetup", method = RequestMethod.GET)
    public java.util.Map<String, Object> getClientSetup() {
        return pmsClientService.setup(loggedInEmail());
    }

    /** New client (login, member, MOSL code), optionally with a first portfolio. */
    @RequestMapping(value = "/createclient", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> createClient(@RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> pmsClientService.createClient(loggedInEmail(), body));
    }

    /** New portfolio for an existing client, linked to a composite. */
    @RequestMapping(value = "/createportfolio", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> createPortfolio(@RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> pmsClientService.createPortfolio(loggedInEmail(), body));
    }

    @Autowired
    private com.timelineofwealth.service.ModelTransactionService modelTransactionService;

    /** Model Transactions page: cash, open buys and sales of a composite's model portfolio. */
    @RequestMapping(value = "/getmodeltransactions/{compositeid}", method = RequestMethod.GET)
    public org.springframework.http.ResponseEntity<java.util.Map<String, Object>> getModelTransactions(@PathVariable long compositeid) {
        try {
            return org.springframework.http.ResponseEntity.ok(modelTransactionService.overview(loggedInEmail(), compositeid));
        } catch (IllegalArgumentException e) {
            return org.springframework.http.ResponseEntity.badRequest()
                    .body(java.util.Collections.singletonMap("error", e.getMessage()));
        }
    }

    /** Buy or sell in a composite's model portfolio, cash included: local DB plus a SQL file. */
    @RequestMapping(value = "/addmodeltransaction", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> addmodeltransaction(@RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> modelTransactionService.add(loggedInEmail(), body));
    }

    /** Corrects an open buy (date, quantity, price, charges). */
    @RequestMapping(value = "/editmodelbuy", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> editmodelbuy(@RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> modelTransactionService.editLot(loggedInEmail(), body));
    }

    /** Removes a wrongly entered buy and returns its cost to cash. */
    @RequestMapping(value = "/removemodelbuy", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> removemodelbuy(@RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> modelTransactionService.removeLot(loggedInEmail(), body));
    }

    /** Corrects a sale (date, price, charges). */
    @RequestMapping(value = "/editmodelsale", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> editmodelsale(@RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> modelTransactionService.editSale(loggedInEmail(), body));
    }

    /** Undoes a sale: shares back to the holding, proceeds out of cash. */
    @RequestMapping(value = "/undomodelsale", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> undomodelsale(@RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> modelTransactionService.undoSale(loggedInEmail(), body));
    }

    /** Latest premium of an option the model holds (EOD has no price for it). */
    @RequestMapping(value = "/setmodeloptionprice", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> setmodeloptionprice(@RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> modelTransactionService.setPrice(loggedInEmail(), body));
    }

    /** Works out the model portfolio's value and returns for the last EOD date again. */
    @RequestMapping(value = "/recalculatemodel", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> recalculatemodel(@RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> modelTransactionService.recalculate(loggedInEmail(), body));
    }

    /** PDF page: composites, each with its model portfolio and its clients' active portfolios. */
    @RequestMapping(value = "/getpdfportfolios", method = RequestMethod.GET)
    public List<java.util.Map<String, Object>> getPdfPortfolios() {
        return adviserService.getPdfPortfolios(loggedInEmail());
    }

    /** Model and active client portfolios of one composite, for the Generate Transactions page. */
    @RequestMapping(value = "/getrebalancedata/{compositeid}", method = RequestMethod.GET)
    public org.springframework.http.ResponseEntity<java.util.Map<String, Object>> getRebalanceData(
            @PathVariable long compositeid) {
        try {
            return org.springframework.http.ResponseEntity.ok(adviserService.getRebalanceData(loggedInEmail(), compositeid));
        } catch (IllegalArgumentException e) {
            return org.springframework.http.ResponseEntity.badRequest()
                    .body(java.util.Collections.singletonMap("error", e.getMessage()));
        }
    }

    /**
     * Saves the instruction lines to JupyterProjects\EmailAutomation\transactions.txt, the file
     * 1_TransactionEmailDrafts.bat opens and turns into Gmail drafts. Body: {"text": "..."}.
     */
    @RequestMapping(value = "/savetransactionstext", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> saveTransactionsText(
            @RequestBody java.util.Map<String, String> body) {
        try {
            java.nio.file.Path file = java.nio.file.Paths.get(transactionsFile);
            String text = String.valueOf(body.get("text")).replace("\r\n", "\n").replace("\n", "\r\n");
            java.nio.file.Files.write(file, text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return org.springframework.http.ResponseEntity.ok(java.util.Collections.singletonMap("file", file.toString()));
        } catch (Exception e) {
            return org.springframework.http.ResponseEntity.badRequest()
                    .body(java.util.Collections.singletonMap("error", "Could not save " + transactionsFile + ": " + e.getMessage()));
        }
    }

    @org.springframework.beans.factory.annotation.Value(
            "${pms.transactions.file:C:\\MyDocuments\\03Business\\06ClientData\\PMS\\transactions.txt}")
    private String transactionsFile;

    @RequestMapping(value = "/getbenchmarks", method = RequestMethod.GET)
    public List<com.timelineofwealth.entities.Benchmark> getBenchmarks() {
        return adviserService.getBenchmarks();
    }

    /** Body: {"name": "NEW-ONE", "description": "...", "benchmarkid": 1}. Answers {"file"} or 400 {"error"}. */
    @RequestMapping(value = "/createcomposite", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> createComposite(
            @RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> adviserService.createComposite(loggedInEmail(), body.get("name"), body.get("description"),
                Integer.parseInt(String.valueOf(body.get("benchmarkid")).trim())));
    }

    /** Body: {"compositeid": 5}. Answers {"file"} or 400 {"error"}. */
    @RequestMapping(value = "/deletecomposite", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> deleteComposite(
            @RequestBody java.util.Map<String, String> body) {
        return sqlChange(() -> adviserService.deleteComposite(loggedInEmail(),
                Long.parseLong(String.valueOf(body.get("compositeid")).trim())));
    }

    private String loggedInEmail() {
        UserDetails userDetails =
                (UserDetails) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        return commonService.getLoggedInUser(userDetails).getEmail();
    }

    /** Runs a change that saves a SQL file; answers {"file": path} or 400 {"error": reason}. */
    private org.springframework.http.ResponseEntity<java.util.Map<String, String>> sqlChange(
            java.util.function.Supplier<String> change) {
        try {
            return org.springframework.http.ResponseEntity.ok(java.util.Collections.singletonMap("file", change.get()));
        } catch (NumberFormatException e) {
            return org.springframework.http.ResponseEntity.badRequest()
                    .body(java.util.Collections.singletonMap("error", "A number was expected"));
        } catch (IllegalArgumentException | java.io.UncheckedIOException e) {
            return org.springframework.http.ResponseEntity.badRequest()
                    .body(java.util.Collections.singletonMap("error", e.getMessage()));
        }
    }

    /** Composites with their model portfolio's real holdings (see AdviserService.getModelPortfolios). */
    @RequestMapping(value = "/getmodelportfolios", method = RequestMethod.GET)
    public List<com.timelineofwealth.dto.ModelPortfolioDTO> getModelPortfolios() {
        UserDetails userDetails =
                (UserDetails) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        User user = commonService.getLoggedInUser(userDetails);
        return adviserService.getModelPortfolios(user.getEmail());
    }

    /**
     * Creates a composite's model portfolio with its MOSL_CASH row. Body: {"compositeid": 3, "modelMemberid": 1,
     * "modelPortfolioid": 3, "startDate": "2026-12-19", "startingCash": 1000000}.
     * Answers {"file": SQL saved for the other laptop} or 400 {"error": reason}.
     */
    @RequestMapping(value = "/createmodelportfolio", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> createModelPortfolio(
            @RequestBody java.util.Map<String, String> body) {
        UserDetails userDetails =
                (UserDetails) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        User user = commonService.getLoggedInUser(userDetails);
        try {
            String file = adviserService.createModelPortfolio(user.getEmail(),
                    Long.parseLong(String.valueOf(body.get("compositeid")).trim()),
                    Long.parseLong(String.valueOf(body.get("modelMemberid")).trim()),
                    Integer.parseInt(String.valueOf(body.get("modelPortfolioid")).trim()),
                    String.valueOf(body.get("startDate")).trim(),
                    new java.math.BigDecimal(String.valueOf(body.get("startingCash")).trim()));
            return org.springframework.http.ResponseEntity.ok(java.util.Collections.singletonMap("file", file));
        } catch (NumberFormatException e) {
            return org.springframework.http.ResponseEntity.badRequest()
                    .body(java.util.Collections.singletonMap("error", "Member, portfolio number and cash must be numbers"));
        } catch (IllegalArgumentException | java.io.UncheckedIOException e) {
            return org.springframework.http.ResponseEntity.badRequest()
                    .body(java.util.Collections.singletonMap("error", e.getMessage()));
        }
    }

    /**
     * Closes a client's active portfolios. Body: {"memberid": 1063, "closeDate": "2026-12-19"}.
     * Answers {"file": path of the SQL saved for the other laptop} or 400 {"error": reason}.
     */
    @RequestMapping(value = "/closeclient", method = RequestMethod.POST)
    public org.springframework.http.ResponseEntity<java.util.Map<String, String>> closeClient(
            @RequestBody java.util.Map<String, String> body) {
        UserDetails userDetails =
                (UserDetails) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        User user = commonService.getLoggedInUser(userDetails);
        try {
            long memberid = Long.parseLong(String.valueOf(body.get("memberid")).trim());
            String file = adviserService.closeClient(user.getEmail(), memberid, String.valueOf(body.get("closeDate")).trim());
            return org.springframework.http.ResponseEntity.ok(java.util.Collections.singletonMap("file", file));
        } catch (NumberFormatException e) {
            return org.springframework.http.ResponseEntity.badRequest()
                    .body(java.util.Collections.singletonMap("error", "Unknown client"));
        } catch (IllegalArgumentException | java.io.UncheckedIOException e) {
            return org.springframework.http.ResponseEntity.badRequest()
                    .body(java.util.Collections.singletonMap("error", e.getMessage()));
        }
    }

}

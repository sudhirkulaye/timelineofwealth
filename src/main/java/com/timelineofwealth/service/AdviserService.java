package com.timelineofwealth.service;

import com.timelineofwealth.dto.ClientDTO;
import com.timelineofwealth.entities.*;
import com.timelineofwealth.repositories.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class AdviserService {
    private final Logger logger = LoggerFactory.getLogger(AdviserService.class);

    // ✅ All dependencies as instance fields (final for immutability)
    private final MemberService memberService;
    private final AdviserUserMappingRepository adviserUserMappingRepository;
    private final WealthDetailsRepository wealthDetailsRepository;
    private final PortfolioRepository portfolioRepository;
    private final CompositeRepository compositeRepository;
    private final PortfolioHoldingsRepository portfolioHoldingsRepository;
    private final MoslcodeMemberidRepository moslcodeMemberidRepository;
    private final CommonService commonService;  // ✅ Inject instead of static call
    private final PmsSqlScriptService pmsSqlScriptService;
    private final BenchmarkRepository benchmarkRepository;
    private final MemberRepository memberRepository;

    // ✅ Constructor injection for ALL dependencies
    @Autowired
    public AdviserService(
            MemberService memberService,
            AdviserUserMappingRepository adviserUserMappingRepository,
            WealthDetailsRepository wealthDetailsRepository,
            PortfolioRepository portfolioRepository,
            CompositeRepository compositeRepository,
            PortfolioHoldingsRepository portfolioHoldingsRepository,
            MoslcodeMemberidRepository moslcodeMemberidRepository,
            CommonService commonService,
            PmsSqlScriptService pmsSqlScriptService,
            BenchmarkRepository benchmarkRepository,
            MemberRepository memberRepository) {
        this.memberRepository = memberRepository;
        this.pmsSqlScriptService = pmsSqlScriptService;
        this.benchmarkRepository = benchmarkRepository;
        this.memberService = memberService;
        this.adviserUserMappingRepository = adviserUserMappingRepository;
        this.wealthDetailsRepository = wealthDetailsRepository;
        this.portfolioRepository = portfolioRepository;
        this.compositeRepository = compositeRepository;
        this.portfolioHoldingsRepository = portfolioHoldingsRepository;
        this.moslcodeMemberidRepository = moslcodeMemberidRepository;
        this.commonService = commonService;
    }

    /**
     * Closes all of a client's active portfolios: status 'Closed' and the given end date. Nothing is deleted,
     * so holdings, cash flows and past returns stay; the client just drops off the PMS client list, the
     * all-clients PDF run and the EOD returns calculation (which only take 'Active' portfolios).
     * @return the SQL file saved for the other laptop
     */
    public String closeClient(String adviserEmail, long memberid, String closeDate) {
        ClientDTO client = getPMSClients(adviserEmail).stream()
                .filter(c -> c.getMemberid() == memberid)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Client " + memberid + " is not one of your active PMS clients"));

        java.time.LocalDate endDate;
        try {
            endDate = java.time.LocalDate.parse(closeDate);
        } catch (Exception e) {
            throw new IllegalArgumentException("Close date must be a date like 2026-12-19");
        }
        if (endDate.isAfter(java.time.LocalDate.now())) {
            throw new IllegalArgumentException("Close date cannot be in the future");
        }

        List<Portfolio> portfolios = portfolioRepository.findAllByKeyMemberidInAndStatusOrderByKeyPortfolioid(
                java.util.Collections.singletonList(memberid), "ACTIVE");
        List<String> statements = new ArrayList<>();
        for (Portfolio p : portfolios) {
            if (p.getStartDate() != null && endDate.isBefore(p.getStartDate().toLocalDate())) {
                throw new IllegalArgumentException("Close date is before portfolio " + p.getKey().getPortfolioid()
                        + " started (" + p.getStartDate() + ")");
            }
            statements.add("UPDATE portfolio SET status = 'Closed', end_date = '" + endDate + "'"
                    + " WHERE memberid = " + memberid + " AND portfolioid = " + p.getKey().getPortfolioid());
        }
        String heading = "Close client " + memberid + " " + client.getMoslCode() + " " + client.getMemberName()
                + " on " + endDate + " (portfolios " + portfolios.stream()
                .map(p -> String.valueOf(p.getKey().getPortfolioid())).collect(Collectors.joining(", ")) + ")";
        logger.info(heading);
        return pmsSqlScriptService.applyAndSave(
                "close_client_" + memberid + "_" + client.getMoslCode(), heading, statements);
    }

    // ✅ Changed from static to instance method
    public List<ClientDTO> getPMSClients(String email) {
        logger.debug("In AdviserService.getPMSClients: Email {}", email);

        List<ClientDTO> clientDTOS = new ArrayList<>();
        List<AdviserUserMapping> clients = adviserUserMappingRepository.findByKeyAdviseridOrderByKeyUseridAsc(email);

        for (AdviserUserMapping client : clients) {
            List<Member> members = memberService.getUserMembers(client.getKey().getUserid());

            // ✅ Better way to collect member IDs using streams
            List<Long> membersIds = members.stream()
                    .map(Member::getMemberid)
                    .collect(Collectors.toList());

            List<Portfolio> portfolios = portfolioRepository.findAllByKeyMemberidInAndStatusOrderByKeyPortfolioid(membersIds, "ACTIVE");

            for (Portfolio portfolio : portfolios) {
                // ✅ Use findFirst() instead of get(0) to avoid IndexOutOfBoundsException
                Member member = members.stream()
                        .filter(m -> m.getMemberid() == portfolio.getKey().getMemberid())
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("Member not found for portfolio"));

                // ✅ Check if member already exists in DTO list
                boolean memberExists = clientDTOS.stream()
                        .anyMatch(d -> d.getMemberid() == portfolio.getKey().getMemberid());

                if (!memberExists) {
                    ClientDTO clientDTO = new ClientDTO();
                    clientDTO.setMemberid(portfolio.getKey().getMemberid());
                    clientDTO.setRelationship(member.getRelationship());
                    clientDTO.setUserid(member.getEmail());
                    clientDTO.setMemberName(member.getFirstName() + "_" + member.getLastName());
                    clientDTO.setFirstName(member.getFirstName());
                    clientDTO.setLastName(member.getLastName());

                    try {
                        MoslcodeMemberid moslcodeMemberid = moslcodeMemberidRepository.findByMemberid(member.getMemberid());
                        clientDTO.setMoslCode(moslcodeMemberid.getMoslcode());
                    } catch (Exception e) {
                        clientDTO.setMoslCode("HXXX");
                    }
                    clientDTOS.add(clientDTO);
                }
            }
        }
        clientDTOS.sort(Comparator.comparing(ClientDTO::getMemberid));
        return clientDTOS;
    }

    // ✅ Changed from static to instance method
    public List<Composite> getComposites() {
        UserDetails userDetails =
                (UserDetails) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        // ✅ Call instance method instead of static
        User user = commonService.getLoggedInUser(userDetails);

        logger.debug("In AdviserService.getComposites: Adviser Email {}", user.getEmail());

        return compositeRepository.findByFundManagerEmail(user.getEmail());
    }

    /**
     * All of the adviser's composites, each with its model portfolio: the placeholder client's real holdings
     * (e.g. H1 portfolio 2), largest position first. modelStatus is Active, Closed or Missing (not created yet).
     */
    public List<com.timelineofwealth.dto.ModelPortfolioDTO> getModelPortfolios(String adviserEmail) {
        List<com.timelineofwealth.dto.ModelPortfolioDTO> models = new ArrayList<>();
        List<Composite> composites = compositeRepository.findByFundManagerEmail(adviserEmail);
        composites.sort(Comparator.comparing(Composite::getCompositeid));
        long defaultModelMemberid = defaultModelMemberid(composites);

        for (Composite composite : composites) {
            long modelMemberid = composite.getAdviserMemberid();
            int modelPortfolioid = composite.getPortfolioid();

            com.timelineofwealth.dto.ModelPortfolioDTO dto = new com.timelineofwealth.dto.ModelPortfolioDTO();
            dto.setCompositeid(composite.getCompositeid());
            dto.setName(composite.getName());
            dto.setDescription(composite.getDescription());
            dto.setModelMemberid(modelMemberid > 0 ? modelMemberid : defaultModelMemberid);
            dto.setModelPortfolioid(modelPortfolioid);
            try {
                dto.setModelMoslCode(moslcodeMemberidRepository.findByMemberid(dto.getModelMemberid()).getMoslcode());
            } catch (Exception e) {
                dto.setModelMoslCode("");
            }
            models.add(dto);

            Portfolio model = modelMemberid <= 0 ? null : portfolioRepository
                    .findAllByKeyMemberidAndKeyPortfolioid(modelMemberid, modelPortfolioid).stream()
                    .findFirst().orElse(null);
            if (model == null) {
                dto.setModelStatus("Missing");
                continue;
            }
            dto.setModelStatus("Active".equalsIgnoreCase(model.getStatus()) ? "Active" : "Closed");
            dto.setStartDate(model.getStartDate());
            dto.setMarketValue(model.getMarketValue());
            dto.setActiveClientPortfolios((int) portfolioRepository
                    .findAllByCompositeidAndStatus((int) composite.getCompositeid(), "ACTIVE").stream()
                    .filter(p -> p.getKey().getMemberid() != modelMemberid)
                    .count());

            for (Object[] row : portfolioHoldingsRepository.getConsolidatedPortfolioHoldings(
                    java.util.Collections.singletonList(modelMemberid))) {
                if (((Number) row[1]).intValue() != modelPortfolioid) continue;
                com.timelineofwealth.dto.ConsolidatedPortfolioHoldings h = new com.timelineofwealth.dto.ConsolidatedPortfolioHoldings();
                h.setMemberid(((Number) row[0]).longValue());
                h.setPortfolioid(((Number) row[1]).intValue());
                h.setName((String) row[2]);
                h.setQuantity((java.math.BigDecimal) row[3]);
                h.setTotalCost((java.math.BigDecimal) row[4]);
                h.setMarketValue((java.math.BigDecimal) row[5]);
                h.setNetProfit((java.math.BigDecimal) row[6]);
                h.setWeight((java.math.BigDecimal) row[7]);
                h.setAbsoluteReturn((java.math.BigDecimal) row[8]);
                dto.getHoldings().add(h);
            }
        }
        return models;
    }

    /**
     * Everything the Generate Transactions page needs for one composite: the model portfolio's holdings and
     * each active client portfolio linked to the composite, holdings summed per ticker (MOSL_CASH is the cash).
     * Read only; the orders themselves are worked out in the page so the playground can change them live.
     */
    public java.util.Map<String, Object> getRebalanceData(String adviserEmail, long compositeid) {
        Composite composite = getOwnComposite(adviserEmail, compositeid);
        long modelMemberid = composite.getAdviserMemberid();
        int modelPortfolioid = composite.getPortfolioid();

        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("compositeid", compositeid);
        result.put("name", composite.getName());
        result.put("model", portfolioInfo(modelMemberid, modelPortfolioid));

        List<Object> clients = new ArrayList<>();
        for (Portfolio p : portfolioRepository.findAllByCompositeidAndStatus((int) compositeid, "ACTIVE")) {
            if (p.getKey().getMemberid() == modelMemberid && p.getKey().getPortfolioid() == modelPortfolioid) continue;
            clients.add(portfolioInfo(p.getKey().getMemberid(), p.getKey().getPortfolioid()));
        }
        clients.sort(Comparator.comparing(c -> String.valueOf(((java.util.Map<?, ?>) c).get("name"))));
        result.put("clients", clients);
        return result;
    }

    /**
     * The PDF page: every composite of the adviser with its model portfolio and the active client portfolios
     * linked to it, then a group for active client portfolios not linked to any of the adviser's composites.
     */
    public List<java.util.Map<String, Object>> getPdfPortfolios(String adviserEmail) {
        java.util.Map<Long, java.util.Map<String, Object>> groups = new java.util.LinkedHashMap<>();
        List<Composite> composites = new ArrayList<>(compositeRepository.findByFundManagerEmail(adviserEmail));
        composites.sort(Comparator.comparingLong(Composite::getCompositeid));
        for (Composite c : composites) {
            java.util.Map<String, Object> g = new java.util.LinkedHashMap<>();
            g.put("compositeid", c.getCompositeid());
            g.put("name", c.getName());
            g.put("description", c.getDescription());
            Object model = null;
            for (Portfolio p : portfolioRepository.findAllByKeyMemberidAndKeyPortfolioid(c.getAdviserMemberid(), c.getPortfolioid())) {
                if ("ACTIVE".equalsIgnoreCase(p.getStatus())) model = pdfRow(p, "Model portfolio", "", c.getAdviserMemberid());
            }
            g.put("model", model);
            g.put("rows", new ArrayList<>());
            groups.put(c.getCompositeid(), g);
        }
        java.util.Map<String, Object> other = new java.util.LinkedHashMap<>();
        other.put("compositeid", 0L);
        other.put("name", "Not linked to a composite");
        other.put("rows", new ArrayList<>());

        for (ClientDTO client : getPMSClients(adviserEmail)) {
            for (Portfolio p : portfolioRepository.findAllByKeyMemberid(client.getMemberid())) {
                if (!"ACTIVE".equalsIgnoreCase(p.getStatus())) continue;
                java.util.Map<String, Object> g = groups.getOrDefault((long) p.getCompositeid(), other);
                java.util.Map<String, Object> model = (java.util.Map<String, Object>) g.get("model");
                if (model != null && ((Number) model.get("memberid")).longValue() == client.getMemberid()
                        && ((Number) model.get("portfolioid")).intValue() == p.getKey().getPortfolioid()) continue;
                ((List<Object>) g.get("rows")).add(pdfRow(p, client.getFirstName() + " " + client.getLastName(),
                        client.getMoslCode(), client.getMemberid()));
            }
        }
        List<java.util.Map<String, Object>> out = new ArrayList<>(groups.values());
        if (!((List<?>) other.get("rows")).isEmpty()) out.add(other);
        for (java.util.Map<String, Object> g : out) {
            ((List<java.util.Map<String, Object>>) g.get("rows")).sort(Comparator.comparing(r -> String.valueOf(r.get("name"))));
        }
        return out;
    }

    private java.util.Map<String, Object> pdfRow(Portfolio p, String name, String moslCode, long memberid) {
        java.util.Map<String, Object> r = new java.util.LinkedHashMap<>();
        r.put("memberid", memberid);
        r.put("portfolioid", p.getKey().getPortfolioid());
        r.put("name", name);
        r.put("moslCode", moslCode);
        r.put("startDate", p.getStartDate() == null ? null : p.getStartDate().toString());
        r.put("netInvestment", p.getNetInvestment());
        r.put("marketValue", p.getMarketValue());
        return r;
    }

    /** True when the adviser may see this portfolio: a portfolio of one of their clients, or one of their model portfolios. */
    public boolean canSeePortfolio(String adviserEmail, long memberid, int portfolioid) {
        for (Composite c : compositeRepository.findByFundManagerEmail(adviserEmail)) {
            if (c.getAdviserMemberid() == memberid && c.getPortfolioid() == portfolioid) return true;
        }
        for (ClientDTO client : getPMSClients(adviserEmail)) {
            if (client.getMemberid() == memberid) return true;
        }
        return false;
    }

    /** The composite, if it belongs to this adviser; otherwise IllegalArgumentException. */
    public Composite getOwnComposite(String adviserEmail, long compositeid) {
        return compositeRepository.findByFundManagerEmail(adviserEmail).stream()
                .filter(c -> c.getCompositeid() == compositeid)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Composite " + compositeid + " is not one of yours"));
    }

    private java.util.Map<String, Object> portfolioInfo(long memberid, int portfolioid) {
        java.util.Map<String, Object> info = new java.util.LinkedHashMap<>();
        info.put("memberid", memberid);
        info.put("portfolioid", portfolioid);
        Member member = memberRepository.findByMemberid(memberid);
        info.put("name", member == null ? ("Member " + memberid) : (member.getFirstName() + " " + member.getLastName()));
        String moslCode = "";
        try {
            moslCode = moslcodeMemberidRepository.findByMemberid(memberid).getMoslcode();
        } catch (Exception e) {
            // no MOSL code mapped
        }
        info.put("moslCode", moslCode);

        java.util.Map<String, java.util.Map<String, Object>> byTicker = new java.util.LinkedHashMap<>();
        for (PortfolioHoldings h : portfolioHoldingsRepository
                .findAllByKeyMemberidInOrderByKeyMemberidAscKeyPortfolioidAscAssetClassidAscShortNameAscKeyBuyDateDesc(
                        java.util.Collections.singletonList(memberid))) {
            if (h.getKey().getPortfolioid() != portfolioid) continue;
            java.util.Map<String, Object> row = byTicker.computeIfAbsent(h.getKey().getTicker(), t -> {
                java.util.Map<String, Object> r = new java.util.LinkedHashMap<>();
                r.put("ticker", t);
                r.put("name", h.getShortName() == null ? t : h.getShortName());
                r.put("quantity", java.math.BigDecimal.ZERO);
                r.put("marketValue", java.math.BigDecimal.ZERO);
                r.put("cmp", h.getCmp());
                return r;
            });
            row.put("quantity", ((java.math.BigDecimal) row.get("quantity")).add(nz(h.getQuantity())));
            row.put("marketValue", ((java.math.BigDecimal) row.get("marketValue")).add(nz(h.getMarketValue())));
        }
        info.put("holdings", new ArrayList<>(byTicker.values()));
        return info;
    }

    private static java.math.BigDecimal nz(java.math.BigDecimal v) {
        return v == null ? java.math.BigDecimal.ZERO : v;
    }

    public List<Benchmark> getBenchmarks() {
        return benchmarkRepository.findAllByOrderByBenchmarkid();
    }

    /**
     * Adds a composite. compositeid is the next number after every composite in the table (explicit, so both
     * laptops get the same id); its model portfolio is set to the usual placeholder client and the next free
     * portfolio number there, and is created afterwards from the model portfolio page.
     * @return the SQL file saved for the other laptop
     */
    public String createComposite(String adviserEmail, String name, String description, int benchmarkid) {
        name = name == null ? "" : name.trim();
        description = description == null ? "" : description.trim();
        if (name.isEmpty() || name.length() > 20) {
            throw new IllegalArgumentException("Name is required and can be at most 20 characters");
        }
        if (description.length() > 200) {
            throw new IllegalArgumentException("Description can be at most 200 characters");
        }
        if (!benchmarkRepository.existsById((long) benchmarkid)) {
            throw new IllegalArgumentException("Unknown benchmark " + benchmarkid);
        }
        List<Composite> all = compositeRepository.findAll();
        final String newName = name;
        if (all.stream().anyMatch(c -> newName.equalsIgnoreCase(c.getName()))) {
            throw new IllegalArgumentException("A composite named " + name + " already exists");
        }
        List<Composite> mine = compositeRepository.findByFundManagerEmail(adviserEmail);
        long compositeid = all.stream().mapToLong(Composite::getCompositeid).max().orElse(0) + 1;
        long modelMemberid = defaultModelMemberid(mine);
        int portfolioid = 1 + Math.max(
                all.stream().filter(c -> c.getAdviserMemberid() == modelMemberid)
                        .mapToInt(Composite::getPortfolioid).max().orElse(0),
                modelMemberid <= 0 ? 0 : portfolioRepository.findAllByKeyMemberid(modelMemberid).stream()
                        .mapToInt(p -> p.getKey().getPortfolioid()).max().orElse(0));
        // copy the house values (AMC name, asset class) from an existing composite of this adviser
        Composite template = mine.stream().max(Comparator.comparing(Composite::getCompositeid)).orElse(null);
        String amc = template == null || template.getAmcName() == null ? "" : template.getAmcName();
        int assetClassid = template == null ? 0 : template.getAssetClassid();

        String statement = "INSERT IGNORE INTO composite (compositeid, name, description, min_size, benchmarkid, "
                + "asset_classid, amc_name, fund_manager_email, adviser_memberid, portfolioid) VALUES ("
                + compositeid + ", '" + sql(name) + "', '" + sql(description) + "', 0, " + benchmarkid + ", "
                + assetClassid + ", '" + sql(amc) + "', '" + sql(adviserEmail) + "', " + modelMemberid + ", "
                + portfolioid + ")";
        String heading = "Create composite " + compositeid + " " + name + " (model: member " + modelMemberid
                + " portfolio " + portfolioid + ", benchmark " + benchmarkid + ")";
        logger.info(heading);
        return pmsSqlScriptService.applyAndSave("create_composite_" + compositeid, heading,
                java.util.Collections.singletonList(statement));
    }

    /**
     * Deletes a composite that is no longer run. Refused while any Active client portfolio is linked to it
     * (close those clients first). Its model portfolio, if it has one, is marked Closed (holdings and history
     * stay), and its old target-weight rows are removed with it.
     * @return the SQL file saved for the other laptop
     */
    public String deleteComposite(String adviserEmail, long compositeid) {
        Composite composite = compositeRepository.findByFundManagerEmail(adviserEmail).stream()
                .filter(c -> c.getCompositeid() == compositeid)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Composite " + compositeid + " is not one of yours"));
        long modelMemberid = composite.getAdviserMemberid();
        int modelPortfolioid = composite.getPortfolioid();

        List<Portfolio> activeClients = portfolioRepository.findAllByCompositeidAndStatus((int) compositeid, "ACTIVE")
                .stream()
                .filter(p -> !(p.getKey().getMemberid() == modelMemberid && p.getKey().getPortfolioid() == modelPortfolioid))
                .collect(Collectors.toList());
        if (!activeClients.isEmpty()) {
            throw new IllegalArgumentException(composite.getName() + " still has " + activeClients.size()
                    + " active client portfolio(s) (members " + activeClients.stream()
                    .map(p -> String.valueOf(p.getKey().getMemberid())).distinct().collect(Collectors.joining(", "))
                    + "). Close them or move them to another composite first.");
        }

        List<String> statements = new ArrayList<>();
        boolean modelActive = modelMemberid > 0 && portfolioRepository
                .findAllByKeyMemberidAndKeyPortfolioid(modelMemberid, modelPortfolioid).stream()
                .anyMatch(p -> "Active".equalsIgnoreCase(p.getStatus()));
        if (modelActive) {
            statements.add("UPDATE portfolio SET status = 'Closed', end_date = '" + java.time.LocalDate.now() + "'"
                    + " WHERE memberid = " + modelMemberid + " AND portfolioid = " + modelPortfolioid
                    + " AND status = 'Active'");
        }
        statements.add("DELETE FROM composite_constituents WHERE compositeid = " + compositeid);
        statements.add("DELETE FROM composite WHERE compositeid = " + compositeid);

        String heading = "Delete composite " + compositeid + " " + composite.getName()
                + (modelActive ? " and close its model portfolio (member " + modelMemberid + " portfolio "
                + modelPortfolioid + ")" : "");
        logger.info(heading);
        return pmsSqlScriptService.applyAndSave("delete_composite_" + compositeid, heading, statements);
    }

    /** Escapes a text value for a single-quoted SQL literal. */
    private static String sql(String value) {
        return value.replace("\\", "\\\\").replace("'", "''");
    }

    /** The placeholder client most composites already use for their model portfolios (e.g. memberid 1 = H1). */
    private static long defaultModelMemberid(List<Composite> composites) {
        return composites.stream()
                .map(Composite::getAdviserMemberid)
                .filter(m -> m > 0)
                .collect(Collectors.groupingBy(m -> m, Collectors.counting()))
                .entrySet().stream()
                .max(java.util.Map.Entry.comparingByValue())
                .map(java.util.Map.Entry::getKey)
                .orElse(0L);
    }

    /**
     * Creates a composite's model portfolio on the placeholder client: the portfolio row (Active, linked to the
     * composite), the default MOSL_CASH holding with the starting cash, and the opening cash inflow (negative,
     * as portfolio_cashflow records inflows) so TWRR starts from it. Also points the composite at that model
     * portfolio if it did not already.
     * @return the SQL file saved for the other laptop
     */
    public String createModelPortfolio(String adviserEmail, long compositeid, long modelMemberid, int modelPortfolioid,
                                       String startDateText, java.math.BigDecimal startingCash) {
        List<Composite> composites = compositeRepository.findByFundManagerEmail(adviserEmail);
        Composite composite = composites.stream()
                .filter(c -> c.getCompositeid() == compositeid)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Composite " + compositeid + " is not one of yours"));
        if (modelMemberid <= 0 || modelPortfolioid <= 0) {
            throw new IllegalArgumentException("Model member and portfolio number must be positive");
        }
        java.time.LocalDate startDate;
        try {
            startDate = java.time.LocalDate.parse(startDateText);
        } catch (Exception e) {
            throw new IllegalArgumentException("Start date must be a date like 2026-12-19");
        }
        if (startDate.isAfter(java.time.LocalDate.now())) {
            throw new IllegalArgumentException("Start date cannot be in the future");
        }
        if (startingCash == null || startingCash.signum() <= 0) {
            throw new IllegalArgumentException("Starting cash must be more than zero");
        }
        if (!portfolioRepository.findAllByKeyMemberidAndKeyPortfolioid(modelMemberid, modelPortfolioid).isEmpty()) {
            throw new IllegalArgumentException("Portfolio " + modelPortfolioid + " of member " + modelMemberid
                    + " already exists; pick another portfolio number");
        }
        for (Composite other : composites) {
            if (other.getCompositeid() != compositeid && other.getAdviserMemberid() == modelMemberid
                    && other.getPortfolioid() == modelPortfolioid) {
                throw new IllegalArgumentException("Composite " + other.getName() + " already uses portfolio "
                        + modelPortfolioid + " of member " + modelMemberid + "; pick another portfolio number");
            }
        }

        String cash = startingCash.setScale(3, java.math.RoundingMode.HALF_UP).toPlainString();
        String name = composite.getName() == null ? ("Composite " + compositeid) : composite.getName();
        String description = (name + " model portfolio").replace("'", "''");
        String key = modelMemberid + ", " + modelPortfolioid;
        List<String> statements = new ArrayList<>();
        statements.add("INSERT IGNORE INTO portfolio (memberid, portfolioid, status, description, start_date, compositeid, "
                + "net_investment, market_value) VALUES (" + key + ", 'Active', '" + description + "', '" + startDate
                + "', " + compositeid + ", " + cash + ", " + cash + ")");
        statements.add("INSERT IGNORE INTO portfolio_holdings (memberid, portfolioid, buy_date, ticker, name, short_name, "
                + "asset_classid, subindustryid, quantity, rate, brokerage, tax, total_cost, net_rate, cmp, market_value, "
                + "holding_period, net_profit, absolute_return, annualized_return) VALUES (" + key + ", '" + startDate
                + "', 'MOSL_CASH', 'MOSL Cash', 'MOSL Cash', 101010, 0, 1, " + cash + ", 0, 0, " + cash + ", " + cash
                + ", " + cash + ", " + cash + ", 0, 0, 0, 0)");
        statements.add("INSERT IGNORE INTO portfolio_cashflow (memberid, portfolioid, date, cashflow, description) VALUES ("
                + key + ", '" + startDate + "', -" + cash + ", 'Initial capital')");
        statements.add("UPDATE composite SET adviser_memberid = " + modelMemberid + ", portfolioid = " + modelPortfolioid
                + " WHERE compositeid = " + compositeid);

        String heading = "Create model portfolio for composite " + compositeid + " " + name + ": member "
                + modelMemberid + " portfolio " + modelPortfolioid + ", start " + startDate + ", cash " + cash;
        logger.info(heading);
        return pmsSqlScriptService.applyAndSave(
                "create_model_" + compositeid + "_" + modelMemberid + "_" + modelPortfolioid, heading, statements);
    }
}
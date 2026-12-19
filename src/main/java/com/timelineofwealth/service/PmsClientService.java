package com.timelineofwealth.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.util.*;

/**
 * New PMS client and new portfolio, written to the local database and saved as SQL for the other laptop.
 *
 * A client is: user (the family login; clients cannot sign in, CustomUserDetailsService refuses every role but
 * admin and adviser, so the password is a placeholder that matches nothing), user_members + member (the person),
 * moslcode_memberid (the MOSL account) and adviser_user_mapping (makes it the adviser's client). A second family
 * member with their own MOSL account goes under the same login.
 * A portfolio is: portfolio (linked to a composite), a MOSL_CASH holding (EOD refreshes it from MOSL's cash balance)
 * and the first cash flow (money in, negative), which TWRR starts from - the same rows a model portfolio gets.
 * Ids are worked out here and written explicitly, so the SQL file gives the same rows on the other laptop.
 */
@Service
public class PmsClientService {
    private final Logger logger = LoggerFactory.getLogger(PmsClientService.class);
    static final String NO_LOGIN = "NO-LOGIN: PMS client, cannot sign in";

    private final JdbcTemplate jdbc;
    private final AdviserService adviserService;
    private final PmsSqlScriptService pmsSqlScriptService;

    public PmsClientService(JdbcTemplate jdbc, AdviserService adviserService, PmsSqlScriptService pmsSqlScriptService) {
        this.jdbc = jdbc;
        this.adviserService = adviserService;
        this.pmsSqlScriptService = pmsSqlScriptService;
    }

    /** For the page: the adviser's composites, their clients (members), and the next member id. */
    public Map<String, Object> setup(String adviserEmail) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> composites = new ArrayList<>();
        jdbc.query("SELECT compositeid, name, description FROM composite WHERE fund_manager_email = ? ORDER BY compositeid",
                (java.sql.ResultSet rs) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("compositeid", rs.getLong(1));
                    m.put("name", rs.getString(2));
                    m.put("description", rs.getString(3));
                    composites.add(m);
                }, adviserEmail);
        out.put("composites", composites);

        List<Map<String, Object>> clients = new ArrayList<>();
        jdbc.query("SELECT um.email, m.memberid, m.first_name, m.last_name, m.relationship, " +
                        "(SELECT MIN(moslcode) FROM moslcode_memberid x WHERE x.memberid = m.memberid) mosl, " +
                        "(SELECT COUNT(*) FROM portfolio p WHERE p.memberid = m.memberid AND p.status = 'Active') active, " +
                        "(SELECT IFNULL(MAX(portfolioid), 0) FROM portfolio p WHERE p.memberid = m.memberid) maxp " +
                        "FROM adviser_user_mapping a JOIN user_members um ON um.email = a.userid " +
                        "JOIN member m ON m.memberid = um.memberid WHERE a.adviserid = ? ORDER BY m.first_name, m.last_name",
                (java.sql.ResultSet rs) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("email", rs.getString(1));
                    m.put("memberid", rs.getLong(2));
                    m.put("name", rs.getString(3) + " " + rs.getString(4));
                    m.put("relationship", rs.getString(5));
                    m.put("moslCode", rs.getString(6));
                    m.put("activePortfolios", rs.getInt(7));
                    m.put("nextPortfolioid", rs.getInt(8) + 1);
                    clients.add(m);
                }, adviserEmail);
        out.put("clients", clients);
        out.put("nextMemberid", nextMemberid());
        out.put("processingDate", processingDate().toString());
        return out;
    }

    /**
     * New client: user (unless the login already exists, then the person is added to that family), member,
     * MOSL code and the adviser mapping; with compositeid > 0 also their first portfolio.
     */
    @Transactional
    public String createClient(String adviserEmail, Map<String, String> f) {
        String email = req(f, "email", "Email").toLowerCase(Locale.ROOT);
        if (!email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) throw new IllegalArgumentException("Email does not look right");
        String first = req(f, "firstName", "First name");
        String last = req(f, "lastName", "Last name");
        String gender = opt(f, "gender").toUpperCase(Locale.ROOT);
        if (!gender.matches("M|F|O")) throw new IllegalArgumentException("Choose the gender");
        String prefix = "M".equals(gender) ? "Mr." : "F".equals(gender) ? "Ms." : "Mx.";
        String cell = opt(f, "cellno").replaceAll("[^0-9+]", "");
        String mosl = req(f, "moslCode", "MOSL code").toUpperCase(Locale.ROOT).replaceAll("\\s", "");
        if (!mosl.matches("[A-Z0-9]{3,20}")) throw new IllegalArgumentException("MOSL code should be letters and digits, like H20405");
        String relationship = opt(f, "relationship").isEmpty() ? "Self" : opt(f, "relationship");
        LocalDate birth = opt(f, "birthDate").isEmpty() ? null : date(opt(f, "birthDate"), "Birth date");

        Integer moslUsed = jdbc.queryForObject("SELECT COUNT(*) FROM moslcode_memberid WHERE moslcode = ?", Integer.class, mosl);
        if (moslUsed != null && moslUsed > 0) throw new IllegalArgumentException("MOSL code " + mosl + " is already linked to a member");

        String role = jdbc.query("SELECT role_name FROM user WHERE email = ?", rs -> rs.next() ? rs.getString(1) : null, email);
        boolean newUser = role == null;
        if (!newUser && ("ROLE_ADMIN".equals(role) || "ROLE_ADVISER".equals(role)))
            throw new IllegalArgumentException(email + " is a sign-in login (" + role + "), not a client");
        if (!newUser && "Self".equalsIgnoreCase(relationship)) {
            Integer self = jdbc.queryForObject("SELECT COUNT(*) FROM user_members WHERE email = ? AND relationship = 'Self'", Integer.class, email);
            if (self != null && self > 0)
                throw new IllegalArgumentException(email + " already has a Self member; for a family member choose the relationship (Spouse, Son, ...)");
        }

        long memberid = nextMemberid();
        LocalDate today = processingDate();
        List<String> st = new ArrayList<>();
        if (newUser) {
            st.add("INSERT IGNORE INTO user (email, password, active, joining_date, prefix, name, last_name, cellno, role_name) VALUES ('"
                    + sql(email) + "', '" + NO_LOGIN + "', 1, '" + today + "', '" + prefix + "', '" + sql(first) + "', '" + sql(last)
                    + "', '" + sql(cell) + "', 'ROLE_USER')");
        }
        st.add("INSERT IGNORE INTO member (memberid, first_name, last_name, relationship, birth_date, gender, email, cellno, is_alive, date_last_update) VALUES ("
                + memberid + ", '" + sql(first) + "', '" + sql(last) + "', '" + sql(relationship) + "', "
                + (birth == null ? "NULL" : "'" + birth + "'") + ", '" + gender + "', '" + sql(email) + "', '" + sql(cell) + "', 'Yes', '" + today + "')");
        st.add("INSERT IGNORE INTO user_members (email, memberid, relationship) VALUES ('" + sql(email) + "', " + memberid + ", '" + sql(relationship) + "')");
        st.add("INSERT IGNORE INTO moslcode_memberid (memberid, moslcode) VALUES (" + memberid + ", '" + mosl + "')");
        st.add("INSERT IGNORE INTO adviser_user_mapping (adviserid, userid, is_adviser_manager) VALUES ('" + sql(adviserEmail) + "', '" + sql(email) + "', 'No')");

        String heading = "New client " + first + " " + last + " (" + mosl + "), member " + memberid + (newUser ? ", new login " : ", added to login ") + email;
        long compositeid = opt(f, "compositeid").isEmpty() ? 0 : Long.parseLong(opt(f, "compositeid"));
        if (compositeid > 0) {
            heading += "; " + portfolioStatements(adviserEmail, memberid, 1, compositeid, opt(f, "startDate"), opt(f, "startingCash"), st);
        }
        // same check the SQL file makes on the other laptop: if the member id is taken there by someone else, nothing lands silently
        List<String> checks = new ArrayList<>();
        checks.add("SELECT IF(COUNT(*) = 1, 'OK: member " + memberid + " is " + sql(first) + " " + sql(last) + "', "
                + "'CHECK: member " + memberid + " is a different person on this laptop') AS check_member FROM member WHERE memberid = "
                + memberid + " AND first_name = '" + sql(first) + "' AND last_name = '" + sql(last) + "'");
        logger.info(heading);
        return pmsSqlScriptService.applyAndSave("new_client_" + memberid + "_" + mosl, heading, st, checks);
    }

    /** New portfolio for an existing client of the adviser, linked to a composite. */
    @Transactional
    public String createPortfolio(String adviserEmail, Map<String, String> f) {
        long memberid = Long.parseLong(req(f, "memberid", "Client"));
        Integer mine = jdbc.queryForObject("SELECT COUNT(*) FROM adviser_user_mapping a JOIN user_members um ON um.email = a.userid "
                + "WHERE a.adviserid = ? AND um.memberid = ?", Integer.class, adviserEmail, memberid);
        if (mine == null || mine == 0) throw new IllegalArgumentException("Member " + memberid + " is not one of your clients");
        Integer maxp = jdbc.queryForObject("SELECT IFNULL(MAX(portfolioid), 0) FROM portfolio WHERE memberid = ?", Integer.class, memberid);
        int portfolioid = (maxp == null ? 0 : maxp) + 1;
        long compositeid = Long.parseLong(req(f, "compositeid", "Composite"));
        List<String> st = new ArrayList<>();
        String heading = "New portfolio for member " + memberid + ": "
                + portfolioStatements(adviserEmail, memberid, portfolioid, compositeid, opt(f, "startDate"), opt(f, "startingCash"), st);
        logger.info(heading);
        return pmsSqlScriptService.applyAndSave("new_portfolio_" + memberid + "_" + portfolioid, heading, st);
    }

    /** portfolio + MOSL_CASH holding + first cash flow; returns a one-line description. */
    private String portfolioStatements(String adviserEmail, long memberid, int portfolioid, long compositeid,
                                       String startText, String cashText, List<String> st) {
        Map<String, Object> comp = jdbc.query("SELECT name FROM composite WHERE compositeid = ? AND fund_manager_email = ?",
                rs -> {
                    if (!rs.next()) return null;
                    Map<String, Object> m = new HashMap<>();
                    m.put("name", rs.getString(1));
                    return m;
                }, compositeid, adviserEmail);
        if (comp == null) throw new IllegalArgumentException("Composite " + compositeid + " is not one of yours");
        LocalDate start = date(startText, "Start date");
        if (start.isAfter(processingDate())) throw new IllegalArgumentException("Start date is after today's processing date");
        BigDecimal cash;
        try {
            cash = new BigDecimal(String.valueOf(cashText).replace(",", "").trim()).setScale(3, RoundingMode.HALF_UP);
        } catch (Exception e) {
            throw new IllegalArgumentException("Starting cash must be a number");
        }
        if (cash.signum() <= 0) throw new IllegalArgumentException("Starting cash must be more than zero");
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM portfolio WHERE memberid = ? AND portfolioid = ?", Integer.class, memberid, portfolioid);
        if (exists != null && exists > 0) throw new IllegalArgumentException("Portfolio " + portfolioid + " of member " + memberid + " already exists");

        String c = cash.toPlainString(), key = memberid + ", " + portfolioid;
        String description = sql(comp.get("name") + " portfolio");
        st.add("INSERT IGNORE INTO portfolio (memberid, portfolioid, status, description, start_date, compositeid, net_investment, market_value) VALUES ("
                + key + ", 'Active', '" + description + "', '" + start + "', " + compositeid + ", " + c + ", " + c + ")");
        st.add("INSERT IGNORE INTO portfolio_holdings (memberid, portfolioid, buy_date, ticker, name, short_name, asset_classid, subindustryid, "
                + "quantity, rate, brokerage, tax, total_cost, net_rate, cmp, market_value, holding_period, net_profit, absolute_return, annualized_return) VALUES ("
                + key + ", '" + start + "', 'MOSL_CASH', 'MOSL Cash', 'MOSL Cash', 101010, 0, 1, " + c + ", 0, 0, " + c + ", " + c + ", " + c + ", " + c + ", 0, 0, 0, 0)");
        st.add("INSERT IGNORE INTO portfolio_cashflow (memberid, portfolioid, date, cashflow, description) VALUES ("
                + key + ", '" + start + "', -" + c + ", 'Initial capital')");
        return "portfolio " + portfolioid + " in " + comp.get("name") + ", start " + start + ", cash " + c;
    }

    private long nextMemberid() {
        Long max = jdbc.queryForObject("SELECT GREATEST(IFNULL((SELECT MAX(memberid) FROM member), 0), " +
                "IFNULL((SELECT MAX(memberid) FROM user_members), 0))", Long.class);
        return (max == null ? 0 : max) + 1;
    }

    private LocalDate processingDate() {
        Date d = jdbc.query("SELECT MAX(date_today) FROM setup_dates", rs -> rs.next() ? rs.getDate(1) : null);
        return d == null ? LocalDate.now() : d.toLocalDate();
    }

    private static LocalDate date(String s, String label) {
        try {
            return LocalDate.parse(String.valueOf(s).trim().substring(0, 10));
        } catch (Exception e) {
            throw new IllegalArgumentException(label + " must be a date like 2026-12-19");
        }
    }

    private static String req(Map<String, String> f, String k, String label) {
        String v = opt(f, k);
        if (v.isEmpty()) throw new IllegalArgumentException(label + " is needed");
        return v;
    }

    private static String opt(Map<String, String> f, String k) {
        Object v = f.get(k);
        return v == null ? "" : String.valueOf(v).replaceAll("[\\r\\n\\t]", " ").trim();
    }

    private static String sql(String s) {
        return s.replace("\\", "\\\\").replace("'", "''");
    }
}

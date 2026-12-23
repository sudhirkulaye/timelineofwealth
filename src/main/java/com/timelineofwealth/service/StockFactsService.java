package com.timelineofwealth.service;

import com.timelineofwealth.dto.NseBse500;
import com.timelineofwealth.entities.DailyDataS;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The main figures of a stock in plain sentences. They are part of the page the server sends, so search engines and AI
 * tools read them without running the page's scripts. A sentence is left out when its figures are missing.
 */
@Service
public class StockFactsService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    /** A larger change in quarterly sales or profit comes from a tiny base and says nothing. */
    private static final double MAX_GROWTH = 300;
    /** Profit close to zero. */
    private static final double MAX_PE = 300;
    /** % between target and price: more comes from a split that only one of the two is adjusted for. */
    private static final double MAX_GAP = 150, MIN_GAP = -60;

    private final ConsensusService consensusService;

    public StockFactsService(ConsensusService consensusService) {
        this.consensusService = consensusService;
    }

    public static class Facts {
        public List<String> sentences = new ArrayList<>();
        public String asOf;
        /** For search results; null when there is too little to say. */
        public String description;
    }

    /** Null when there are no daily figures. */
    public Facts facts(NseBse500 stock, String name) {
        DailyDataS d = stock.getDailyDataS();
        if (d == null || d.getKey() == null || number(d.getCmp()) <= 0) return null;
        boolean bank = String.valueOf(stock.getSectorNameDisplay()).toLowerCase(Locale.ENGLISH).contains("financ");
        Facts f = new Facts();
        f.asOf = LocalDate.parse(d.getKey().getDate().toString().substring(0, 10)).format(DAY);
        List<String> brief = new ArrayList<>();

        double pe = number(d.getPeTtm()), usual = number(d.getHistoricalPe3years()), pb = number(d.getPbTtm());
        if (pe > 0 && pe <= MAX_PE) {
            String s = name + " trades at " + one(pe) + " times its earnings of the last 12 months (PE)";
            brief.add("PE " + one(pe));
            if (usual > 0) {
                s += Math.abs(pe / usual - 1) < 0.05 ? ", close to its 3-year average of " + one(usual)
                        : ", " + (pe < usual ? "below" : "above") + " its 3-year average of " + one(usual);
                brief.set(0, "PE " + one(pe) + " (3-year average " + one(usual) + ")");
            }
            f.sentences.add(s + (pb > 0 ? ", and at " + one(pb) + " times its book value." : "."));
        } else if (pb > 0) {
            f.sentences.add(name + " trades at " + one(pb) + " times its book value.");
        }
        if (pb > 0) brief.add("price to book " + one(pb));

        if (d.getReturn1M() != null && d.getReturn1Y() != null && number(d.getReturn1Y()) != 0) {
            String s = "The share price is " + move(number(d.getReturn1M())) + " over one month and " + move(number(d.getReturn1Y())) + " over one year";
            double fall = number(d.getDown52wMax());
            f.sentences.add(s + (fall >= 1 ? ", and " + one(fall) + "% below its 52-week high." : fall >= 0 && d.getDown52wMax() != null ? ", and close to its 52-week high." : "."));
        }

        double ratio = number(bank ? d.getRoe() : d.getRoce()), ratioUsual = number(bank ? d.getAvgRoe3years() : d.getAvgRoce3years());
        if (ratio != 0) {
            f.sentences.add((bank ? "Return on equity (ROE) is " : "Return on capital employed (ROCE) is ") + one(ratio) + "%"
                    + (ratioUsual != 0 ? ", against a 3-year average of " + one(ratioUsual) + "%." : "."));
        }

        double sales = number(d.getYoyQuarterlySalesGrowth()), profit = number(d.getYoyQuarterlyProfitGrowth());
        int quarter = d.getLastResultDate(); // 202609
        if (quarter > 200000 && quarter % 100 >= 1 && quarter % 100 <= 12 && sales != 0 && Math.abs(sales) <= MAX_GROWTH) {
            // for a company that made a loss, a "rise in profit" can be a larger loss
            boolean withProfit = pe > 0 && profit != 0 && Math.abs(profit) <= MAX_GROWTH;
            f.sentences.add("In the quarter ended " + LocalDate.of(quarter / 100, quarter % 100, 1).format(MONTH) + ", sales "
                    + grew(sales) + (withProfit ? " and profit " + grew(profit) : "") + " from a year earlier.");
        }

        Map<String, Object> c = consensusService.latestByTicker().get(stock.getTicker());
        double target = c == null ? 0 : number(c.get("tpAvg")), analysts = c == null ? 0 : number(c.get("analysts"));
        double gap = (target / number(d.getCmp()) - 1) * 100;
        if (analysts >= 2 && gap > MIN_GAP && gap < MAX_GAP) {
            String rupees = "\u20B9" + String.format(Locale.ENGLISH, target < 100 ? "%,.1f" : "%,.0f", target);
            f.sentences.add("The average target price of " + (int) analysts + " analysts is " + rupees + ", "
                    + one(Math.abs(gap)) + "% " + (gap < 0 ? "below" : "above") + " the share price.");
            brief.add("average analyst target " + rupees);
        }
        if (f.sentences.isEmpty()) return null;
        if (brief.size() >= 2) {
            f.description = name + " share: " + String.join(", ", brief) + ". Price chart, PE history, results and peers.";
        }
        return f;
    }

    private static double number(Object v) {
        return v instanceof Number ? ((Number) v).doubleValue() : 0;
    }

    private static String one(double v) {
        return String.format(Locale.ENGLISH, "%,.1f", v);
    }

    private static String move(double v) {
        return Math.abs(v) < 0.05 ? "unchanged" : (v < 0 ? "down " : "up ") + one(Math.abs(v)) + "%";
    }

    private static String grew(double v) {
        return Math.abs(v) < 0.05 ? "did not change" : (v < 0 ? "fell " : "rose ") + one(Math.abs(v)) + "%";
    }
}

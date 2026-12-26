package com.timelineofwealth.service;

import org.apache.poi.ss.usermodel.*;

import java.util.*;

/**
 * Annual ratios of the HistoricalData sheet, worked out from its statement lines instead of its ratio rows, so every
 * stock gets them the same way: workbooks from before the December 2026 template have no rows for some of these ratios,
 * and count Screener's "Other Liabilities" as debt.
 *
 *   debt    Revolver/Borrowings + both Lease liabilities rows + Senior Secured Term Debt (interest-bearing only)
 *   equity  Shareholder's Equity
 *   tax     Tax Rate%, or 25% when the reported rate is below 0 or above 60% (very small or negative profit)
 * Averages are of the opening and closing balance; the first year uses its closing balance.
 */
class AnnualMetrics {
    static final Set<String> NAMES = new HashSet<>(Arrays.asList("total_debt", "debt_to_equity", "net_debt_ebitda",
            "interest_coverage", "interest_rate", "roce", "roic", "nopat", "capex", "free_cash_flow", "fcf_yield", "cash_conversion", "ev_ebit"));
    private static final String INCOME = "Annual Income Statement", CASH = "Annual Cash Flow",
            ASSETS = "Annual Balance Sheet (Assets)", LIABILITIES = "Annual Balance Sheet (Liabilities";

    private final StockFinancialsService.Block income, cash, assets, liabilities;

    AnnualMetrics(Sheet sheet, FormulaEvaluator ev) {
        income = StockFinancialsService.Block.find(sheet, INCOME, ev);
        cash = StockFinancialsService.Block.find(sheet, CASH, ev);
        assets = StockFinancialsService.Block.find(sheet, ASSETS, ev);
        liabilities = StockFinancialsService.Block.find(sheet, LIABILITIES, ev);
    }

    /** the metric for each period label (FY26...), null where an input is missing */
    List<Double> values(String name, List<String> labels) {
        if (income == null || assets == null || liabilities == null) return null;
        List<Double> out = new ArrayList<>();
        for (String l : labels) out.add(value(name, l));
        return out;
    }

    private Double value(String name, String fy) {
        Double ebit = nz(income.get("EBIT", fy)), ebitda = nz(income.get("EBITDA", fy)), mcap = nz(income.get("Market Cap", fy));
        boolean sheetFilled = nz(liabilities.get("Total Liabilities and Equity", fy)) != null;
        Double debt = sheetFilled ? debt(fy) : null, equity = nz(liabilities.get("Shareholder's Equity", fy));
        String before = previous(fy);
        boolean opening = nz(liabilities.get("Total Liabilities and Equity", before)) != null;
        Double avgDebt = debt == null ? null : opening ? (Double) ((debt + debt(before)) / 2) : debt;
        Double openEquity = nz(liabilities.get("Shareholder's Equity", before));
        Double avgEquity = equity == null ? null : openEquity != null ? (Double) ((equity + openEquity) / 2) : equity;
        switch (name) {
            case "total_debt": return debt;
            case "debt_to_equity": return avgEquity != null && avgEquity <= 0 ? null : div(avgDebt, avgEquity);
            case "net_debt_ebitda": return debt == null || ebitda == null || ebitda <= 0 ? null : (debt - liquid(fy)) / ebitda;
            case "interest_coverage": return div(ebit, nz(income.get("Interest Expense", fy)));
            case "interest_rate": return avgDebt == null || avgDebt == 0 ? null : div(nz(income.get("Interest Expense", fy)), avgDebt);
            case "roce": return ebit == null || avgDebt == null || avgEquity == null || avgDebt + avgEquity <= 0 ? null : ebit / (avgDebt + avgEquity);
            case "nopat": return nopat(fy, ebit);
            case "roic": {
                Double close = capital(fy), open = capital(before), n = nopat(fy, ebit);
                if (n == null || close == null) return null;
                double avg = open == null ? close : (open + close) / 2;
                return avg <= 0 ? null : n / avg;
            }
            case "capex": return cash == null ? null : nz(-cash.sum("CAPEX (PP&E, right, intangible)", fy));
            case "free_cash_flow": return fcf(fy);
            case "fcf_yield": return div(fcf(fy), mcap);
            case "cash_conversion": return cash == null || ebitda == null || ebitda <= 0 ? null : div(nz(cash.get("Operating Cash Flow", fy)), ebitda);
            case "ev_ebit": return mcap == null || debt == null || ebit == null || ebit <= 0 ? null : (mcap + debt - liquid(fy)) / ebit;
            default: return null;
        }
    }

    private double debt(String fy) {
        return liabilities.sum("Revolver/Borrowings", fy) + liabilities.sum("Lease liabilities", fy) + liabilities.sum("Senior Secured Term Debt", fy);
    }

    private double liquid(String fy) { return assets.sum("Cash", fy) + assets.sum("Investments & Cash Equivalents", fy); }

    /** Total Liabilities and Equity less cash and current investments, like the sheet's own Capital row */
    private Double capital(String fy) {
        Double t = nz(liabilities.get("Total Liabilities and Equity", fy));
        return t == null ? null : t - liquid(fy);
    }

    private Double nopat(String fy, Double ebit) {
        if (ebit == null) return null;
        Double tax = income.get("Tax Rate%", fy);
        return ebit * (1 - (tax == null || tax < 0 || tax > 0.6 ? 0.25 : tax));
    }

    private Double fcf(String fy) {
        if (cash == null) return null;
        Double ocf = nz(cash.get("Operating Cash Flow", fy));
        return ocf == null ? null : ocf + cash.sum("CAPEX (PP&E, right, intangible)", fy);
    }

    private static String previous(String fy) { return String.format("FY%02d", Integer.parseInt(fy.substring(2)) - 1); }
    private static Double nz(Double v) { return v == null || v == 0 ? null : v; }
    private static Double div(Double a, Double b) { return a == null || b == null || b == 0 ? null : (Double) (a / b); }
}

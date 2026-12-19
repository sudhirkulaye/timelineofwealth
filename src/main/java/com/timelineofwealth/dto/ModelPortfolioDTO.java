package com.timelineofwealth.dto;

import java.io.Serializable;
import java.math.BigDecimal;
import java.sql.Date;
import java.util.ArrayList;
import java.util.List;

/** One composite with its model portfolio: the placeholder client's real holdings (e.g. H1 portfolio 2). */
public class ModelPortfolioDTO implements Serializable {
    private long compositeid;
    private String name;
    private String description;
    private long modelMemberid;
    private String modelMoslCode;
    private int modelPortfolioid;
    private Date startDate;
    private BigDecimal marketValue;
    private int activeClientPortfolios;
    private String modelStatus;   // Active, Closed or Missing
    private List<ConsolidatedPortfolioHoldings> holdings = new ArrayList<>();

    public long getCompositeid() { return compositeid; }
    public void setCompositeid(long compositeid) { this.compositeid = compositeid; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public long getModelMemberid() { return modelMemberid; }
    public void setModelMemberid(long modelMemberid) { this.modelMemberid = modelMemberid; }
    public String getModelMoslCode() { return modelMoslCode; }
    public void setModelMoslCode(String modelMoslCode) { this.modelMoslCode = modelMoslCode; }
    public int getModelPortfolioid() { return modelPortfolioid; }
    public void setModelPortfolioid(int modelPortfolioid) { this.modelPortfolioid = modelPortfolioid; }
    public Date getStartDate() { return startDate; }
    public void setStartDate(Date startDate) { this.startDate = startDate; }
    public BigDecimal getMarketValue() { return marketValue; }
    public void setMarketValue(BigDecimal marketValue) { this.marketValue = marketValue; }
    public int getActiveClientPortfolios() { return activeClientPortfolios; }
    public void setActiveClientPortfolios(int activeClientPortfolios) { this.activeClientPortfolios = activeClientPortfolios; }
    public String getModelStatus() { return modelStatus; }
    public void setModelStatus(String modelStatus) { this.modelStatus = modelStatus; }
    public List<ConsolidatedPortfolioHoldings> getHoldings() { return holdings; }
    public void setHoldings(List<ConsolidatedPortfolioHoldings> holdings) { this.holdings = holdings; }
}

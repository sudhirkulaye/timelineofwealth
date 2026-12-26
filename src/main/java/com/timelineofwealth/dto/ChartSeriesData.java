package com.timelineofwealth.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

public class ChartSeriesData {
    private String label;
    private List<Double> values;
    private String chartType;
    /** the company's own name of the row (column AJ of the workbook); label is the generic name used to compare peers */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String ownName;
    /** column AN: "approx..." when the scope differs from the generic name */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String scopeNote;

    public String getOwnName() {
        return ownName;
    }

    public void setOwnName(String ownName) {
        this.ownName = ownName;
    }

    public String getScopeNote() {
        return scopeNote;
    }

    public void setScopeNote(String scopeNote) {
        this.scopeNote = scopeNote;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public List<Double> getValues() {
        return values;
    }

    public void setValues(List<Double> values) {
        this.values = values;
    }

    public String getChartType() {
        return chartType;
    }

    public void setChartType(String chartType) {
        this.chartType = chartType;
    }
}
package com.timelineofwealth.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

public class CustomChartData {
    private String title;
    private List<String> labels;  // X-axis (dates)
    private List<Double> values;  // Y-axis (values)
    private String fieldName;  // <-- New field
    private Integer combinationId;
    private List<ChartSeriesData> series;
    private String chartType;
    private Boolean stacked;
    private Boolean showLegend;
    /** optional, one per label: how a value was derived (shown in the chart tooltip); null entries = from the workbook */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private List<String> notes;

    public List<String> getNotes() {
        return notes;
    }
    public void setNotes(List<String> notes) {
        this.notes = notes;
    }

    // Getter and Setter for title
    public String getTitle() {
        return title;
    }
    public void setTitle(String title) {
        this.title = title;
    }

    // Getter and Setter for labels
    public List<String> getLabels() {
        return labels;
    }
    public void setLabels(List<String> labels) {
        this.labels = labels;
    }

    // Getter and Setter for values
    public List<Double> getValues() {
        return values;
    }
    public void setValues(List<Double> values) {
        this.values = values;
    }

    // Getter and Setter for fieldName
    public String getFieldName() {
        return fieldName;
    }
    public void setFieldName(String fieldName) {
        this.fieldName = fieldName;
    }

    // Getter and Setter for combinationId
    public Integer getCombinationId() {
        return combinationId;
    }
    public void setCombinationId(Integer combinationId) {
        this.combinationId = combinationId;
    }

    public List<ChartSeriesData> getSeries() {
        return series;
    }
    public void setSeries(List<ChartSeriesData> series) {
        this.series = series;
    }

    public String getChartType() {
        return chartType;
    }
    public void setChartType(String chartType) {
        this.chartType = chartType;
    }

    public Boolean getStacked() {
        return stacked;
    }
    public void setStacked(Boolean stacked) {
        this.stacked = stacked;
    }

    public Boolean getShowLegend() {
        return showLegend;
    }
    public void setShowLegend(Boolean showLegend) {
        this.showLegend = showLegend;
    }
}

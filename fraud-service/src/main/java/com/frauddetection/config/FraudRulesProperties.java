package com.frauddetection.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@ConfigurationProperties(prefix = "fraud.rules")
public class FraudRulesProperties {

    private BigDecimal defaultAmountThreshold = new BigDecimal("10000");
    private Map<String, BigDecimal> amountThresholds = new LinkedHashMap<>();
    private List<String> suspiciousAccounts = new ArrayList<>();

    public BigDecimal getDefaultAmountThreshold() {
        return defaultAmountThreshold;
    }

    public void setDefaultAmountThreshold(BigDecimal defaultAmountThreshold) {
        this.defaultAmountThreshold = defaultAmountThreshold;
    }

    public Map<String, BigDecimal> getAmountThresholds() {
        return amountThresholds;
    }

    public void setAmountThresholds(Map<String, BigDecimal> amountThresholds) {
        this.amountThresholds = amountThresholds;
    }

    public List<String> getSuspiciousAccounts() {
        return suspiciousAccounts;
    }

    public void setSuspiciousAccounts(List<String> suspiciousAccounts) {
        this.suspiciousAccounts = suspiciousAccounts;
    }
}

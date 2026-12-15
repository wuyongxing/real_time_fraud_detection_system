package com.frauddetection.config;

import com.frauddetection.domain.rule.AmountThresholdRule;
import com.frauddetection.domain.rule.FraudRule;
import com.frauddetection.domain.rule.RuleEngine;
import com.frauddetection.domain.rule.SuspiciousAccountRule;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.util.HashSet;
import java.util.List;

@Configuration
public class RuleConfiguration {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public FraudRule amountThresholdRule(FraudRulesProperties properties) {
        return new AmountThresholdRule(
                properties.getAmountThresholds(),
                properties.getDefaultAmountThreshold());
    }

    @Bean
    public FraudRule suspiciousAccountRule(FraudRulesProperties properties) {
        return new SuspiciousAccountRule(new HashSet<>(properties.getSuspiciousAccounts()));
    }

    @Bean
    public RuleEngine ruleEngine(List<FraudRule> rules, Clock clock) {
        return new RuleEngine(rules, clock);
    }
}

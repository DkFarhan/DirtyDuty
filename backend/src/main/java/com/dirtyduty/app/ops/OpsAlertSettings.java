package com.dirtyduty.app.ops;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code app.ops.alerts}: who gets the alerts, and from which value. Counts are per hour. */
@ConfigurationProperties("app.ops.alerts")
record OpsAlertSettings(
    @DefaultValue("") String emails,
    @DefaultValue("80") int diskPercent,
    @DefaultValue("90") int diskCriticalPercent,
    @DefaultValue("200") long loginFailures,
    @DefaultValue("100") long loginThrottles,
    @DefaultValue("500") long rateLimited,
    @DefaultValue("500") long accessDenied,
    @DefaultValue("1000") long cspReports,
    @DefaultValue("20") long pushMinimum) {}

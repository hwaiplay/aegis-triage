package io.aegistriage.triage.web;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("aegis.triage.limits")
record TriageInputLimits(
        @DefaultValue("256KB") DataSize bodySize,
        @DefaultValue("64KB") DataSize storedSize,
        @DefaultValue("4096") @Min(1) @Max(4096) int messageLength,
        @DefaultValue("50") @Min(1) @Max(50) int stackFrames,
        @DefaultValue("512") @Min(1) @Max(512) int frameLength,
        @DefaultValue("20") @Min(1) @Max(20) int logCount,
        @DefaultValue("1024") @Min(1) @Max(1024) int logLength,
        @DefaultValue("60s") Duration logWindow,
        @DefaultValue("30d") Duration maxEventAge,
        @DefaultValue("5m") Duration futureTolerance) {

    @ConstructorBinding
    TriageInputLimits {

        if (bodySize == null || bodySize.toBytes() < 1 || bodySize.toBytes() > 262144
                || storedSize == null || storedSize.toBytes() < 1 || storedSize.toBytes() > 65536
                || !within(logWindow, Duration.ofSeconds(60))
                || !within(maxEventAge, Duration.ofDays(30))
                || !within(futureTolerance, Duration.ofMinutes(5))) {
            throw new IllegalStateException("Invalid triage input limit configuration");
        }
    }

    TriageInputLimits() {

        this(DataSize.ofKilobytes(256), DataSize.ofKilobytes(64), 4096, 50, 512, 20, 1024,
                Duration.ofSeconds(60), Duration.ofDays(30), Duration.ofMinutes(5));
    }

    private static boolean within(Duration value, Duration maximum) {

        return value != null && !value.isNegative() && !value.isZero() && value.compareTo(maximum) <= 0;
    }
}

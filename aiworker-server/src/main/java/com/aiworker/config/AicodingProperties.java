package com.aiworker.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "ai-coding")
@Data
public class AicodingProperties {

    private AcpDelegation acpDelegation = new AcpDelegation();

    @Data
    public static class AcpDelegation {
        private long promptTimeoutSecs = 600;    // 10 min per prompt (one-shot process)
        private long handshakeTimeoutSecs = 60;  // initialize + session/new
    }
}

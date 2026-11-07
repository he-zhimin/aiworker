package com.aiworker.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "ai-coding")
@Data
public class AicodingProperties {

    private Srm srm = new Srm();
    private AcpDelegation acpDelegation = new AcpDelegation();

    @Data
    public static class Srm {
        private String gitlabUrl = "http://10.1.3.232";
        private String repoDir = "D:/repos/srm/sdk-project-impl-extend";
        private String baseBranch = "dev";
        private String projectId = ""; // GitLab project numeric ID
        private Mvn mvn = new Mvn();
        private long buildToolTimeoutSecs = 600;

        @Data
        public static class Mvn {
            private String home = "D:/Software Install Package/maven/apache-maven-3.9.8";
            private String jdk8Home = "D:/Software Install Package/Java/jdk1.8.0_77";
        }
    }

    @Data
    public static class AcpDelegation {
        private long sessionTimeoutSecs = 1800; // 30 min per prompt
        private long handshakeTimeoutSecs = 60;  // initialize + session/new
        private long idleTtlSecs = 600; // 10 min idle TTL for session reuse
    }
}
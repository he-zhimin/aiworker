package com.aiworker.codeproject.pr;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitHubPullRequestProviderStatusTest {

    @Test
    void statusParsesMergedPullRequestAndSendsAuthHeader() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> auth = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = ("{\"state\":\"closed\",\"merged\":true,\"merge_commit_sha\":\"abc123\","
                    + "\"html_url\":\"https://github.com/octo/repo/pull/12\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            CodeProjectEntity project = new CodeProjectEntity();
            project.setSlug("repo");
            project.setProvider("github");
            project.setProviderApiBase(base);
            project.setProviderProjectRef("octo/repo");

            PullRequestStatus status = new GitHubPullRequestProvider().status(project, 12, "secret-token");

            assertTrue(status.merged());
            assertNull(status.error());
            assertEquals("closed", status.state());
            assertEquals("abc123", status.mergeCommit());
            assertEquals("/repos/octo/repo/pulls/12", path.get());
            assertEquals("Bearer secret-token", auth.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void statusReportsPlatformErrorWithHttpCode() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = "{\"message\":\"Not Found\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(404, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            CodeProjectEntity project = new CodeProjectEntity();
            project.setSlug("repo");
            project.setProvider("github");
            project.setProviderApiBase("http://127.0.0.1:" + server.getAddress().getPort());
            project.setProviderProjectRef("octo/repo");

            PullRequestStatus status = new GitHubPullRequestProvider().status(project, 99, "t");

            assertTrue(status.error().contains("404"));
            assertTrue(status.error().contains("Not Found"));
        } finally {
            server.stop(0);
        }
    }
}

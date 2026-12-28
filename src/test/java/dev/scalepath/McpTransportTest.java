package dev.scalepath;

import com.fasterxml.jackson.databind.*;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "scalepath.mcp.token=mcp-test-token")
class McpTransportTest {
    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;

    @Test void realMcpClientDiscoversAndInvokesAllSevenTools() throws Exception {
        var transport = HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + port).endpoint("/mcp")
                .customizeRequest(request -> request.header("Authorization", "Bearer mcp-test-token")).build();
        try (var client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(20)).build()) {
            assertThat(client.initialize().serverInfo().name()).isEqualTo("scalepath");
            var tools = client.listTools().tools();
            assertThat(tools).extracting(McpSchema.Tool::name).containsExactlyInAnyOrder("analyze_repository", "get_dependencies", "search_codebase",
                    "identify_bottlenecks", "generate_scaling_plan", "generate_patch", "validate_patch");
            var analysis = call(client, "analyze_repository", Map.of("repository", "demo"));
            String id = analysis.path("analysisId").asText();
            assertThat(id).isNotBlank(); assertThat(analysis.path("expiresAt").asText()).isNotBlank();
            assertThat(call(client, "get_dependencies", Map.of("analysisId", id, "limit", 1)).path("components")).hasSize(1);
            assertThat(call(client, "search_codebase", Map.of("analysisId", id, "query", "products findAll", "limit", 3)).path("hits")).isNotEmpty();
            assertThat(call(client, "identify_bottlenecks", Map.of("analysisId", id)).path("candidates")).isNotEmpty();
            var workload = Map.of("dailyActiveUsers", 1000000, "requestsPerUserPerDay", 20, "peakMultiplier", 5, "latencyTargetMs", 500);
            var plan = call(client, "generate_scaling_plan", Map.of("analysisId", id, "workload", workload));
            assertThat(plan.path("scenarios").get(1).path("estimatedPeakRps").asDouble()).isEqualTo(1157.41);
            var patch = call(client, "generate_patch", Map.of("analysisId", id));
            assertThat(patch.path("patch").asText()).contains("findAll(pageable)");
            var validation = call(client, "validate_patch", Map.of("analysisId", id, "patchId", patch.path("patchId").asText()));
            assertThat(validation.path("status").asText()).isEqualTo("STATIC_CHECKS_PASSED");
            assertThat(validation.path("limitations").toString()).contains("No repository code");
            var invalid = client.callTool(new McpSchema.CallToolRequest("search_codebase", Map.of("analysisId", "missing", "query", "products")));
            assertThat(invalid.isError()).isTrue();
            var invalidWorkload = client.callTool(new McpSchema.CallToolRequest("generate_scaling_plan", Map.of("analysisId", id, "workload",
                    Map.of("dailyActiveUsers", 0, "requestsPerUserPerDay", 20, "peakMultiplier", 5, "latencyTargetMs", 500))));
            assertThat(invalidWorkload.isError()).isTrue();
        }
    }
    @Test void rejectsForeignOriginAndRequiresConfiguredToken() throws Exception {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        var target = URI.create("http://127.0.0.1:" + port + "/mcp");
        var unauthenticated = client.send(HttpRequest.newBuilder(target).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(unauthenticated.statusCode()).isEqualTo(401);
        var encoded = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/%6dcp")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(encoded.statusCode()).isEqualTo(401);
        var foreign = client.send(HttpRequest.newBuilder(target).header("Authorization", "Bearer mcp-test-token").header("Origin", "https://untrusted.example").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(foreign.statusCode()).isEqualTo(403);
    }
    private JsonNode call(McpSyncClient client, String tool, Map<String, Object> arguments) throws Exception {
        var result = client.callTool(new McpSchema.CallToolRequest(tool, arguments));
        assertThat(result.isError()).as(tool).isNotEqualTo(true);
        String json = result.content().stream().filter(McpSchema.TextContent.class::isInstance).map(McpSchema.TextContent.class::cast).map(McpSchema.TextContent::text).findFirst().orElseThrow();
        return mapper.readTree(json);
    }
}

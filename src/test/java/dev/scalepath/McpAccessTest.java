package dev.scalepath;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.*;

class McpAccessTest {
    @Test void checksOriginHostAndLoopbackWithoutAffectingRest() throws Exception {
        var filter = new McpAccessFilter("/mcp", "");
        var local = request("/mcp"); local.addHeader("Origin", "http://localhost:8080");
        assertThat(allowed(filter, local)).isTrue();
        var wrongPort = request("/mcp"); wrongPort.addHeader("Origin", "http://localhost:8081");
        assertThat(allowed(filter, wrongPort)).isFalse();
        var rebinding = request("/mcp"); rebinding.setServerName("untrusted.example");
        assertThat(allowed(filter, rebinding)).isFalse();
        var remote = request("/mcp"); remote.setRemoteAddr("192.0.2.1");
        assertThat(allowed(filter, remote)).isFalse();
        var opaque = request("/mcp"); opaque.addHeader("Origin", "null");
        assertThat(allowed(filter, opaque)).isFalse();
        var rest = request("/api/health"); rest.setRemoteAddr("192.0.2.1");
        assertThat(allowed(filter, rest)).isTrue();
        var tokenFilter = new McpAccessFilter("/mcp", "test-token");
        assertThat(allowed(tokenFilter, request("/%6dcp"))).isFalse();
        assertThat(allowed(tokenFilter, request("/mcp;parameter=value"))).isFalse();
    }
    private MockHttpServletRequest request(String path) {
        var request = new MockHttpServletRequest("POST", path);
        request.setServerName("localhost"); request.setServerPort(8080); request.setLocalPort(8080); request.setRemoteAddr("127.0.0.1");
        return request;
    }
    private boolean allowed(McpAccessFilter filter, MockHttpServletRequest request) throws Exception {
        var called = new AtomicBoolean();
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> called.set(true));
        return called.get();
    }
}

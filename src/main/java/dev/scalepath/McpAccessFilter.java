package dev.scalepath;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Local-only MCP endpoint. Remote hosting requires a separate authenticated deployment design. */
@Component
@Order(-100)
public class McpAccessFilter extends OncePerRequestFilter {
    private static final Set<String> HOSTS = Set.of("localhost", "127.0.0.1", "::1", "[::1]", "0:0:0:0:0:0:0:1", "[0:0:0:0:0:0:0:1]");
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");
    private final String endpoint;
    private final byte[] token;
    public McpAccessFilter(@Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint,
            @Value("${scalepath.mcp.token:}") String token) {
        this.endpoint = endpoint;
        this.token = token.isBlank() ? new byte[0] : ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        // Servlet routing uses decoded paths. Guard the same endpoint even when its URL
        // is percent-encoded or includes path parameters; never compare only the raw URI.
        String path = request.getServletPath();
        if (path.isEmpty()) {
            try { path = URI.create(request.getRequestURI()).getPath().substring(request.getContextPath().length()); }
            catch (IllegalArgumentException | IndexOutOfBoundsException ex) { return false; }
        }
        path = path.replaceAll(";[^/]*", "");
        return !path.equals(endpoint) && !path.equals(endpoint + "/");
    }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws IOException, ServletException {
        response.setHeader("Cache-Control", "no-store");
        if (!LOOPBACK.contains(request.getRemoteAddr()) || !HOSTS.contains(request.getServerName().toLowerCase(Locale.ROOT))) {
            reject(response, 403, "ScalePath MCP accepts local loopback clients only."); return;
        }
        var origins = Collections.list(request.getHeaders("Origin"));
        if (origins.size() > 1 || origins.size() == 1 && !validOrigin(origins.get(0), request)) {
            reject(response, 403, "Origin is not permitted for the local MCP endpoint."); return;
        }
        if (token.length > 0) {
            var supplied = request.getHeader("Authorization");
            if (supplied == null || !MessageDigest.isEqual(token, supplied.getBytes(StandardCharsets.UTF_8))) {
                response.setHeader("WWW-Authenticate", "Bearer"); reject(response, 401, "MCP bearer token required."); return;
            }
        }
        chain.doFilter(request, response);
    }
    private boolean validOrigin(String value, HttpServletRequest request) {
        try {
            var uri = URI.create(value);
            int port = uri.getPort() >= 0 ? uri.getPort() : ("https".equals(uri.getScheme()) ? 443 : 80);
            return request.getScheme().equals(uri.getScheme()) && uri.getHost() != null
                    && HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT)) && port == request.getLocalPort()
                    && uri.getRawUserInfo() == null && (uri.getRawPath() == null || uri.getRawPath().isEmpty())
                    && uri.getRawQuery() == null && uri.getRawFragment() == null;
        } catch (IllegalArgumentException ex) { return false; }
    }
    private void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status); response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"" + message + "\"}");
    }
}

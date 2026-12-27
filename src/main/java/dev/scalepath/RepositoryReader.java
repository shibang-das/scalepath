package dev.scalepath;

import org.springframework.stereotype.Service;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.zip.*;
import static dev.scalepath.Models.*;

@Service
public class RepositoryReader {
    static final int MAX_ARCHIVE = 10 * 1024 * 1024;
    static final int MAX_EXPANDED = 24 * 1024 * 1024;
    static final int MAX_ENTRIES = 4000;
    static final int MAX_SOURCE_FILE = 512 * 1024;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public SourceBundle github(String repository) throws IOException, InterruptedException {
        if (repository == null || !repository.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))
            throw new IllegalArgumentException("Use owner/repository for a public GitHub repository.");
        // Fixed HTTPS origin and no redirects prevent arbitrary URL fetching.
        var request = HttpRequest.newBuilder(URI.create("https://codeload.github.com/" + repository + "/zip/HEAD"))
                .timeout(Duration.ofSeconds(30)).header("User-Agent", "ScalePath/0.1").GET().build();
        // A byte-array handler obeys the request timeout through body completion; the subscriber bounds bytes.
        var response = http.send(request, info -> new BoundedSubscriber(MAX_ARCHIVE));
        if (response.statusCode() != 200) throw new IllegalArgumentException("Public repository could not be downloaded (HTTP " + response.statusCode() + "). Try a ZIP upload.");
        return zip(new ByteArrayInputStream(response.body()), repository);
    }

    public SourceBundle zip(InputStream input, String name) throws IOException {
        var files = new TreeMap<String, String>();
        var warnings = new ArrayList<String>();
        var paths = new HashSet<String>();
        int entries = 0, total = 0;
        try (var zip = new ZipInputStream(input, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > MAX_ENTRIES) throw new IllegalArgumentException("Archive exceeds 4,000 entries.");
                String path = entry.getName().replace('\\', '/');
                if (path.startsWith("/") || path.matches("^[A-Za-z]:.*") || Arrays.asList(path.split("/")).contains(".."))
                    throw new IllegalArgumentException("Archive contains an unsafe path.");
                if (!entry.isDirectory() && !paths.add(path)) throw new IllegalArgumentException("Archive contains duplicate paths.");
                var buffer = !entry.isDirectory() && isAnalyzable(path) ? new ByteArrayOutputStream() : null;
                boolean oversized = false;
                byte[] chunk = new byte[8192];
                int read;
                while ((read = zip.read(chunk)) != -1) {
                    total += read;
                    if (total > MAX_EXPANDED) throw new IllegalArgumentException("Archive expands beyond 24 MB.");
                    // Count every decompressed byte, but retain only supported source files.
                    if (buffer != null) {
                        if (buffer.size() + read <= MAX_SOURCE_FILE) buffer.write(chunk, 0, read);
                        else { oversized = true; buffer = null; }
                    }
                }
                if (oversized) warnings.add("Skipped source file over 512 KB: " + path + ". Architecture coverage may be incomplete.");
                if (buffer != null) {
                    if (files.putIfAbsent(path, buffer.toString(StandardCharsets.UTF_8)) != null)
                        throw new IllegalArgumentException("Archive contains duplicate source paths.");
                    if (files.size() > 1000) throw new IllegalArgumentException("MVP supports up to 1,000 source files.");
                }
            }
        }
        if (files.isEmpty()) throw new IllegalArgumentException(noSourceMessage(paths, warnings));
        // Remove a common archive root, retaining project-relative paths for patches.
        String first = files.firstKey();
        if (first.contains("/")) {
            String prefix = first.substring(0, first.indexOf('/') + 1);
            if (!prefix.equals("src/") && files.keySet().stream().allMatch(p -> p.startsWith(prefix))) {
                var normalized = new TreeMap<String, String>();
                files.forEach((p, s) -> normalized.put(p.substring(prefix.length()), s));
                files = normalized;
                var normalizedPaths = new HashSet<String>();
                for (String path : paths) normalizedPaths.add(path.startsWith(prefix) ? path.substring(prefix.length()) : path);
                paths = normalizedPaths;
            }
        }
        if (files.size() > 1000) throw new IllegalArgumentException("MVP supports up to 1,000 source files.");
        warnings.add("Static analysis only: deployment, production traffic, SQL plans, and external services are unverified.");
        return new SourceBundle(name, Collections.unmodifiableMap(files), warnings, Set.copyOf(paths));
    }

    private boolean isAnalyzable(String path) {
        if (path.contains("/src/test/") || path.startsWith("src/test/")) return false;
        if (Arrays.stream(path.split("/")).anyMatch(Set.of("target", "build", "dist", "node_modules", ".git", "vendor", "coverage", "__tests__")::contains)) return false;
        String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        if (name.endsWith(".test.js") || name.endsWith(".spec.js") || name.endsWith(".test.ts") || name.endsWith(".spec.ts") || name.endsWith(".min.js")) return false;
        return name.equals("pom.xml") || name.equals("package.json") || name.matches(".+\\.(java|js|mjs|cjs|jsx|ts|tsx|html|htm|ejs)");
    }
    private String noSourceMessage(Set<String> paths, List<String> warnings) {
        if (paths.isEmpty()) return "The archive is empty or is not a readable ZIP. Upload a repository source ZIP.";
        if (!warnings.isEmpty()) return "All supported source files exceeded 512 KB. Upload a smaller source subset; analysis supports Java, JavaScript/TypeScript, HTML, and EJS.";
        var detected = new TreeSet<String>();
        for (String path : paths) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".py")) detected.add("Python");
            if (lower.endsWith(".go")) detected.add("Go");
            if (lower.endsWith(".kt")) detected.add("Kotlin");
            if (lower.endsWith(".rs")) detected.add("Rust");
            if (lower.endsWith(".cs")) detected.add("C#");
        }
        return "No supported production source files found" + (detected.isEmpty() ? "." : " (detected: " + String.join(", ", detected) + ").")
                + " Analysis currently supports Java, JavaScript/TypeScript, HTML, and EJS. Upload source code rather than build output.";
    }

    private static final class BoundedSubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final java.util.concurrent.CompletableFuture<byte[]> result = new java.util.concurrent.CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final int limit;
        private java.util.concurrent.Flow.Subscription subscription;
        BoundedSubscriber(int limit) { this.limit = limit; }
        public java.util.concurrent.CompletionStage<byte[]> getBody() { return result; }
        public void onSubscribe(java.util.concurrent.Flow.Subscription subscription) { this.subscription = subscription; subscription.request(1); }
        public void onNext(List<java.nio.ByteBuffer> items) {
            for (var item : items) {
                if ((long) bytes.size() + item.remaining() > limit) {
                    subscription.cancel(); result.completeExceptionally(new IOException("Repository archive exceeds 10 MB.")); return;
                }
                byte[] part = new byte[item.remaining()]; item.get(part); bytes.writeBytes(part);
            }
            subscription.request(1);
        }
        public void onError(Throwable error) { result.completeExceptionally(error); }
        public void onComplete() { result.complete(bytes.toByteArray()); }
    }
}

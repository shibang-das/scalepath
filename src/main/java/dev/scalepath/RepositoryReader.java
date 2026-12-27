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
                if (entry.isDirectory()) continue;
                if (!paths.add(path)) throw new IllegalArgumentException("Archive contains duplicate paths.");
                var buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int read;
                while ((read = zip.read(chunk)) != -1) {
                    total += read;
                    if (total > MAX_EXPANDED) throw new IllegalArgumentException("Archive expands beyond 24 MB.");
                    if (buffer.size() + read <= 512 * 1024) buffer.write(chunk, 0, read);
                    else throw new IllegalArgumentException("An archive file exceeds 512 KB. Remove binaries or upload a source-only ZIP.");
                }
                // Read only production Java and Maven dependency declarations. Never ingest secrets or instructions.
                if (path.contains("/src/test/") || path.startsWith("src/test/") || path.matches(".*(^|/)(target|build|node_modules|\\.git)/.*")) continue;
                if (path.endsWith(".java") || path.equals("pom.xml") || path.endsWith("/pom.xml")) {
                    if (files.putIfAbsent(path, buffer.toString(StandardCharsets.UTF_8)) != null)
                        throw new IllegalArgumentException("Archive contains duplicate source paths.");
                }
            }
        }
        if (files.isEmpty()) throw new IllegalArgumentException("No Java or pom.xml files found. Upload a Spring Maven source repository as ZIP.");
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

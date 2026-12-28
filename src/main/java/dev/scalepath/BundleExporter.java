package dev.scalepath;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.zip.*;
import static dev.scalepath.Models.*;

@Service
public class BundleExporter {
    public record Result(Report report, List<String> changedFiles, List<String> changeNotes, String patch, String bundleBase64) {}
    public record ChangeSet(Map<String, String> files, List<String> notes, String patch) {}
    private final PaginationPatcher patcher;
    private final ObjectMapper mapper;
    public BundleExporter(PaginationPatcher patcher, ObjectMapper mapper) { this.patcher = patcher; this.mapper = mapper; }

    public ChangeSet preview(SourceBundle source, Report report) throws IOException {
        var rewrite = patcher.rewrite(source);
        var changes = new TreeMap<>(rewrite.files());
        String prefix = ".scalepath/";
        var notes = new ArrayList<>(rewrite.notes());
        // Never overwrite existing generated files. A user must remove or reconcile them explicitly.
        var additions = new TreeMap<String, String>();
        additions.put(prefix + "architecture.mmd", report.architecture().mermaid());
        additions.put(prefix + "report.json", mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report).replace("\r\n", "\n") + "\n");
        additions.put(prefix + "PLAN.md", markdown(report, notes, source.files().containsKey("pom.xml")));
        additions.put(prefix + "load-test.js", loadTest(report));
        additions.put(prefix + "source-fingerprints.sha256", fingerprints(source));
        if (source.files().containsKey("pom.xml")) additions.put("src/main/resources/application-scalepath.yml", """
                # Review before use. Activate with --spring.profiles.active=scalepath.
                # This profile does not establish production capacity.
                server:
                  shutdown: graceful
                spring:
                  lifecycle:
                    timeout-per-shutdown-phase: 30s
                  data:
                    web:
                      pageable:
                        default-page-size: 20
                        max-page-size: 100
                """);
        additions.forEach((path, value) -> {
            if (source.paths().contains(path)) notes.add("Skipped existing file: " + path + ". Reconcile it manually; ScalePath does not overwrite existing generated artifacts.");
            else changes.put(path, value);
        });
        var patch = new StringBuilder();
        changes.forEach((path, text) -> patch.append(diff(path, source.files().get(path), text)));
        return new ChangeSet(Collections.unmodifiableMap(changes), List.copyOf(notes), patch.toString());
    }
    public Result export(SourceBundle source, Report report) throws IOException {
        var preview = preview(source, report);
        var changes = preview.files();
        var notes = preview.notes();
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            put(zip, "changes.patch", preview.patch());
            put(zip, "REVIEW.md", "# Review this bundle\n\nRun `git apply --check changes.patch` in the exact analyzed checkout, review the patch, then `git apply changes.patch`. Use a branch and run your own tests. A Spring profile, when included, is optional and requires review. HTTP smoke tests do not validate Socket.IO events or real-time media.\n\n" + String.join("\n\n", notes) + "\n");
            for (var entry : changes.entrySet()) put(zip, "files/" + entry.getKey(), entry.getValue());
        }
        return new Result(report, new ArrayList<>(changes.keySet()), notes, preview.patch(), Base64.getEncoder().encodeToString(bytes.toByteArray()));
    }
    private void put(ZipOutputStream zip, String path, String value) throws IOException {
        var entry = new ZipEntry(path); entry.setTime(0); zip.putNextEntry(entry); zip.write(value.getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
    }
    private String diff(String path, String original, String replacement) {
        var out = new StringBuilder("diff --git a/" + path + " b/" + path + "\n");
        if (original == null) out.append("new file mode 100644\n");
        out.append("--- ").append(original == null ? "/dev/null" : "a/" + path).append("\n+++ b/").append(path).append('\n');
        var oldLines = original == null ? List.<String>of() : patchLines(original);
        var newLines = patchLines(replacement);
        out.append("@@ -").append(oldLines.isEmpty() ? 0 : 1).append(',').append(oldLines.size()).append(" +1,").append(newLines.size()).append(" @@\n");
        oldLines.forEach(line -> out.append('-').append(line).append('\n'));
        if (original != null && !original.endsWith("\n") && !original.isEmpty()) out.append("\\ No newline at end of file\n");
        newLines.forEach(line -> out.append('+').append(line).append('\n'));
        if (!replacement.endsWith("\n") && !replacement.isEmpty()) out.append("\\ No newline at end of file\n");
        return out.toString();
    }
    private List<String> patchLines(String source) {
        if (source.isEmpty()) return List.of();
        // Keep CR bytes: stripping them breaks hunks against CRLF working-tree files.
        var lines = new ArrayList<>(Arrays.asList(source.split("\n", -1)));
        if (source.endsWith("\n")) lines.remove(lines.size() - 1);
        return lines;
    }
    private String fingerprints(SourceBundle source) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            var text = new StringBuilder();
            source.files().forEach((path, value) -> text.append(HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)))).append("  ").append(path).append('\n'));
            return text.toString();
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private String markdown(Report report, List<String> notes, boolean spring) {
        var text = new StringBuilder("# ScalePath assessment\n\nCapacity is unverified. This is a static, rule-guided assessment, not a benchmark.\n\n## Current architecture\n\n```mermaid\n" + report.architecture().mermaid() + "```\n\n## Demand scenarios\n\n");
        report.scenarios().forEach(s -> text.append("- ").append(s.name()).append(": ").append(s.estimatedPeakRps()).append(" estimated peak RPS.\n"));
        text.append("\n## Assumptions\n\n"); report.assumptions().forEach(a -> text.append("- ").append(a).append('\n'));
        text.append("\n## Proposed changes\n\n");
        report.recommendations().forEach(r -> {
            text.append("### ").append(r.title()).append("\n\n").append(r.guidance().recommendation()).append("\n\nTradeoff: ").append(r.guidance().tradeoff()).append("\n\nValidation: ").append(r.guidance().validation()).append("\n\nEvidence:\n\n");
            r.evidence().forEach(e -> text.append("- `").append(e.path()).append(':').append(e.line()).append("`: ").append(e.detail()).append('\n'));
            text.append("\nReference: ").append(r.guidance().source()).append("\n\n");
        });
        text.append("## Generated patch notes\n\n"); notes.forEach(n -> text.append("- ").append(n).append('\n'));
        text.append("\n## Architecture after the patch\n\nThe component topology is unchanged. No additional service or database is implied.\n\n## Review and validate\n\n1. Check fingerprints against the analyzed source.\n2. Run `git apply --check changes.patch`, inspect, and apply on a branch.\n");
        if (spring) text.append("3. Review any Page response change and update clients. If the optional Spring profile is included, activate it after review and verify the page cap, ordering, and authorization.\n");
        else text.append("3. This bundle adds assessment and HTTP validation artifacts; it does not rewrite JavaScript application code or provision services.\n");
        text.append("4. Run repository tests. Use the HTTP smoke script only against a controlled environment. It does not exercise Socket.IO event semantics, messaging, or media calls.\n5. Implement representative protocol-specific tests and measure shared state, provider quotas, and application limits before changing deployment topology.\n");
        return text.toString();
    }
    private String loadTest(Report report) {
        return """
                // Smoke test only. Choose an authorized target; defaults to 1 iteration/sec.
                // Extend with auth, realistic read/write mix, dataset, and operational metrics.
                import http from 'k6/http';
                import { check } from 'k6';
                if (!__ENV.TARGET_URL) throw new Error('Set TARGET_URL to an endpoint you control.');
                const rate = Number(__ENV.RATE || 1);
                if (!Number.isInteger(rate) || rate < 1 || rate > 1000) throw new Error('RATE must be 1..1000.');
                export const options = {
                  scenarios: { smoke: { executor: 'constant-arrival-rate', rate, timeUnit: '1s', duration: '30s', preAllocatedVUs: 2, maxVUs: 20 } },
                  thresholds: {
                    http_req_failed: ['rate<0.01'],
                    http_req_duration: ['p(95)<LATENCY'],
                    checks: ['rate>0.99'],
                    dropped_iterations: ['count==0']
                  }
                };
                export default function () {
                  const response = http.get(__ENV.TARGET_URL);
                  check(response, { 'successful response': r => r.status >= 200 && r.status < 300 });
                }
                """.replace("LATENCY", String.valueOf(report.workload().latencyTargetMs()));
    }
}

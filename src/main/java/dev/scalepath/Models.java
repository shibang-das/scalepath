package dev.scalepath;

import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;

public final class Models {
    private Models() {}
    public record Workload(@Min(1) @Max(100000000) long dailyActiveUsers,
                           @Min(1) @Max(10000) int requestsPerUserPerDay,
                           @DecimalMin("1") @DecimalMax("100") double peakMultiplier,
                           @Min(10) @Max(60000) int latencyTargetMs) {
        public double peakRps() { return dailyActiveUsers * (double) requestsPerUserPerDay / 86400 * peakMultiplier; }
    }
    public record Evidence(String path, int line, String detail) {}
    public record Component(String id, String name, String kind, Evidence evidence) {}
    public record Edge(String from, String to, String relationship) {}
    public record Finding(String ruleId, String title, List<Evidence> evidence) {}
    public record Architecture(List<Component> components, List<Edge> edges, List<Finding> findings,
                               List<String> dependencies, List<String> warnings, String mermaid, int filesAnalyzed) {}
    public record Rule(String id, String title, List<String> tags, String appliesWhen,
                       String recommendation, String tradeoff, String validation, String source) {}
    public record RetrievedRule(Rule rule, double score) {}
    public record Recommendation(String id, String title, String confidence, List<Evidence> evidence,
                                 Rule guidance, List<RetrievedRule> retrievedContext) {}
    public record Scenario(String name, Workload workload, double estimatedPeakRps, String status) {}
    public record Report(String repository, Architecture architecture, List<Scenario> scenarios,
                         Workload workload, List<Recommendation> recommendations, List<String> assumptions,
                         String retrievalMethod) {}
    public record GithubRequest(@NotBlank @Pattern(regexp="[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+") String repository,
                                @jakarta.validation.Valid @NotNull Workload workload) {}
    public record SourceBundle(String name, Map<String, String> files, List<String> warnings, java.util.Set<String> paths) {
        public SourceBundle(String name, Map<String, String> files, List<String> warnings) {
            this(name, files, warnings, java.util.Set.copyOf(files.keySet()));
        }
    }
}

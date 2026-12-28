package dev.scalepath;

import org.springframework.stereotype.Service;
import java.util.*;
import static dev.scalepath.Models.*;

@Service
public class PlanningService {
    private final ArchitectureAnalyzer analyzer;
    private final KnowledgeBase knowledge;
    public PlanningService(ArchitectureAnalyzer analyzer, KnowledgeBase knowledge) { this.analyzer = analyzer; this.knowledge = knowledge; }

    public Report plan(SourceBundle bundle, Workload workload) {
        var architecture = analyzer.analyze(bundle);
        return plan(bundle.name(), architecture, workload);
    }
    public Report plan(String repository, Architecture architecture, Workload workload) {
        var grouped = new LinkedHashMap<String, List<Finding>>();
        architecture.findings().forEach(f -> grouped.computeIfAbsent(f.ruleId(), k -> new ArrayList<>()).add(f));
        var recommendations = new ArrayList<Recommendation>();
        grouped.forEach((id, findings) -> {
            var evidence = findings.stream().flatMap(f -> f.evidence().stream()).distinct().toList();
            String query = id + " " + findings.get(0).title() + " " + evidence.stream().map(Evidence::detail).reduce("", (a, b) -> a + " " + b);
            var context = knowledge.retrieve(query, 4);
            // Only synthesize a rule retrieved for a matching, observed finding. Never invent applicability.
            context.stream().filter(r -> r.rule().id().equals(id)).findFirst().ifPresent(match -> recommendations.add(
                    new Recommendation(id, match.rule().title(), "Candidate — validate at runtime", evidence, match.rule(), context)));
        });
        var scenarios = List.of(scenario("10,000 daily active users", 10000, workload), scenario("1 million daily active users", 1000000, workload),
                new Scenario("Your workload", workload, round(workload.peakRps()), "Estimated demand; capacity unverified"));
        return new Report(repository, architecture, scenarios, workload, recommendations, List.of(
                "Users means daily active users, not registered users or simultaneous connections.",
                "Peak RPS = daily active users × requests per user per day ÷ 86,400 × peak multiplier.",
                "The same request intensity and peak multiplier are used in all scenarios; workload mix and data size are not modeled.",
                "Latency target is a test acceptance criterion, not a measured latency or server-count estimate.",
                "HTTP request scenarios do not estimate concurrent sockets, room state, messaging fan-out, media bandwidth, or participant-minutes; model these separately for real-time applications.",
                "No recommendation certifies capacity. Production telemetry, query plans, infrastructure, costs, and failure behavior require validation.",
                "No microservices, cache, replicas, or sharding are added automatically based on user count."),
                "BM25 over bundled original guidance; deterministic evidence-grounded synthesis; no LLM or embeddings required.");
    }
    private Scenario scenario(String name, long users, Workload original) {
        var w = new Workload(users, original.requestsPerUserPerDay(), original.peakMultiplier(), original.latencyTargetMs());
        return new Scenario(name, w, round(w.peakRps()), "Estimated demand; capacity unverified");
    }
    private double round(double value) { return Math.round(value * 100) / 100.0; }
}

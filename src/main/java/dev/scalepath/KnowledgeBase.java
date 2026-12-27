package dev.scalepath;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.util.*;
import static dev.scalepath.Models.*;

/** Local lexical RAG: BM25 retrieval over curated component guidance, with deterministic synthesis. */
@Service
public class KnowledgeBase {
    private final List<Rule> rules;
    private final List<List<String>> documents;
    private final double averageLength;

    public KnowledgeBase(ObjectMapper mapper) throws IOException {
        try (var input = new ClassPathResource("knowledge/rules.json").getInputStream()) {
            rules = mapper.readValue(input, new TypeReference<List<Rule>>() {});
        }
        documents = rules.stream().map(r -> tokens(r.id() + " " + r.title() + " " + String.join(" ", r.tags()) + " " + r.appliesWhen() + " " + r.recommendation())).toList();
        averageLength = documents.stream().mapToInt(List::size).average().orElse(1);
    }

    public List<RetrievedRule> retrieve(String query, int limit) {
        var terms = new HashSet<>(tokens(query));
        var ranked = new ArrayList<RetrievedRule>();
        for (int i = 0; i < rules.size(); i++) {
            var document = documents.get(i);
            double score = 0;
            for (String term : terms) {
                long frequency = document.stream().filter(term::equals).count();
                if (frequency == 0) continue;
                long df = documents.stream().filter(d -> d.contains(term)).count();
                double idf = Math.log(1 + (documents.size() - df + 0.5) / (df + 0.5));
                score += idf * frequency * 2.2 / (frequency + 1.2 * (0.25 + 0.75 * document.size() / averageLength));
            }
            if (score > 0) ranked.add(new RetrievedRule(rules.get(i), score));
        }
        return ranked.stream().sorted(Comparator.comparingDouble(RetrievedRule::score).reversed()).limit(Math.max(0, limit)).toList();
    }
    public List<Rule> rules() { return rules; }
    private List<String> tokens(String text) { return Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")).filter(t -> t.length() > 1).toList(); }
}

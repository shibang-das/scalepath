package dev.scalepath;

import com.github.javaparser.*;
import com.github.javaparser.ast.body.CallableDeclaration;
import org.springframework.stereotype.Service;
import java.util.*;
import static dev.scalepath.Models.*;

/** BM25 source retrieval with Java AST symbol hints and bounded overlapping line windows. */
@Service
public class CodeSearch {
    static final int MAX_CHUNKS = 6000;
    static final int MAX_SNIPPET = 4000;
    public record Chunk(String path, int startLine, int endLine, String symbols, String text) {}
    public record Hit(String path, int startLine, int endLine, String symbols, double score, String snippet) {}
    public record Result(String method, List<Hit> hits, int indexedChunks, List<String> coverage) {}
    public record Document(Chunk chunk, Map<String, Integer> frequencies, int length) {}
    public record Index(List<Document> documents, Map<String, Integer> documentFrequency, double averageLength,
                        List<String> coverage, long estimatedBytes) {}

    public Index index(SourceBundle source) {
        var documents = new ArrayList<Document>();
        var df = new HashMap<String, Integer>();
        var coverage = new ArrayList<String>();
        coverage.add("BM25 over source windows, with Java AST method/constructor symbols when parsing succeeds. No embeddings or semantic similarity model.");
        var parser = new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE));
        long bytes = 0;
        boolean truncated = false;
        outer: for (var entry : new TreeMap<>(source.files()).entrySet()) {
            var lines = entry.getValue().lines().toList();
            var symbols = new TreeMap<Integer, String>();
            if (entry.getKey().endsWith(".java")) {
                var result = parser.parse(entry.getValue());
                if (result.isSuccessful()) result.getResult().ifPresent(cu -> {
                    for (CallableDeclaration<?> method : cu.findAll(CallableDeclaration.class))
                        symbols.put(method.getBegin().map(p -> p.line).orElse(1), method.getNameAsString());
                });
            }
            for (int start = 0; start < lines.size(); start += 40) {
                if (documents.size() >= MAX_CHUNKS) { truncated = true; break outer; }
                int end = Math.min(start + 50, lines.size());
                String text = String.join("\n", lines.subList(start, end));
                if (text.length() > MAX_SNIPPET) {
                    text = text.substring(0, MAX_SNIPPET);
                    end = start + 1 + (int) text.chars().filter(c -> c == '\n').count();
                    truncated = true;
                }
                String names = String.join(" ", symbols.subMap(start + 1, true, end, true).values());
                var chunk = new Chunk(entry.getKey(), start + 1, end, names, text);
                var tokens = tokens(entry.getKey() + " " + names + " " + text);
                var tf = new HashMap<String, Integer>();
                tokens.forEach(t -> tf.merge(t, 1, Integer::sum));
                tf.keySet().forEach(t -> df.merge(t, 1, Integer::sum));
                documents.add(new Document(chunk, Map.copyOf(tf), tokens.size()));
                bytes += 2L * (text.length() + names.length()) + 64L * tf.size();
                if (end == lines.size()) break;
            }
        }
        if (truncated) coverage.add("Index coverage is partial: at most 6,000 windows, 4,000 characters each. Long windows are truncated; use a smaller source subset for complete retrieval.");
        return new Index(List.copyOf(documents), Map.copyOf(df), documents.stream().mapToInt(Document::length).average().orElse(1), List.copyOf(coverage), bytes);
    }

    public Result search(Index index, String query, int limit) {
        if (query == null || query.isBlank() || query.length() > 512) throw new IllegalArgumentException("Search query must be 1–512 characters.");
        if (limit < 1 || limit > 20) throw new IllegalArgumentException("Search limit must be 1–20.");
        var terms = new HashSet<>(tokens(query));
        var hits = new ArrayList<Hit>();
        for (var document : index.documents()) {
            double score = 0;
            for (String term : terms) {
                int frequency = document.frequencies().getOrDefault(term, 0);
                if (frequency == 0) continue;
                int df = index.documentFrequency().getOrDefault(term, 0);
                double idf = Math.log(1 + (index.documents().size() - df + 0.5) / (df + 0.5));
                score += idf * frequency * 2.2 / (frequency + 1.2 * (0.25 + 0.75 * document.length() / Math.max(1, index.averageLength())));
            }
            if (score > 0) {
                var c = document.chunk();
                hits.add(new Hit(c.path(), c.startLine(), c.endLine(), c.symbols(), score, c.text()));
            }
        }
        return new Result("BM25 lexical code retrieval", hits.stream().sorted(Comparator.comparingDouble(Hit::score).reversed()
                .thenComparing(Hit::path).thenComparingInt(Hit::startLine)).limit(limit).toList(), index.documents().size(), index.coverage());
    }
    private List<String> tokens(String source) {
        return Arrays.stream(source.replaceAll("([a-z0-9])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
                .filter(t -> t.length() > 1).toList();
    }
}

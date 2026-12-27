package dev.scalepath;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.zip.*;
import static dev.scalepath.Models.*;

@RestController
@Validated
@RequestMapping("/api")
public class AnalysisController {
    private final RepositoryReader reader;
    private final PlanningService planner;
    private final BundleExporter exporter;
    private final KnowledgeBase knowledge;
    private final Semaphore slots = new Semaphore(2);
    public AnalysisController(RepositoryReader reader, PlanningService planner, BundleExporter exporter, KnowledgeBase knowledge) {
        this.reader = reader; this.planner = planner; this.exporter = exporter; this.knowledge = knowledge;
    }
    @GetMapping("/health") public Map<String, String> health() { return Map.of("status", "ok", "version", "0.1.0"); }
    @GetMapping("/rules") public List<Rule> rules() { return knowledge.rules(); }

    @PostMapping("/analyze/github")
    public BundleExporter.Result github(@Valid @RequestBody GithubRequest request) throws IOException, InterruptedException {
        acquire();
        try { return analyze(reader.github(request.repository()), request.workload()); }
        finally { slots.release(); }
    }
    @PostMapping(value = "/analyze/zip", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public BundleExporter.Result zip(@RequestParam MultipartFile file,
            @RequestParam(defaultValue = "10000") @Min(1) @Max(100000000) long dailyActiveUsers,
            @RequestParam(defaultValue = "20") @Min(1) @Max(10000) int requestsPerUserPerDay,
            @RequestParam(defaultValue = "5") @DecimalMin("1") @DecimalMax("100") double peakMultiplier,
            @RequestParam(defaultValue = "500") @Min(10) @Max(60000) int latencyTargetMs) throws IOException {
        acquire();
        try {
            if (file.isEmpty() || file.getSize() > RepositoryReader.MAX_ARCHIVE) throw new IllegalArgumentException("Upload a nonempty ZIP up to 10 MB.");
            return analyze(reader.zip(file.getInputStream(), "Uploaded repository"), new Workload(dailyActiveUsers, requestsPerUserPerDay, peakMultiplier, latencyTargetMs));
        } finally { slots.release(); }
    }
    @PostMapping("/analyze/demo") public BundleExporter.Result demo(@Valid @RequestBody Workload workload) throws IOException {
        acquire();
        try { return analyze(demoSource(), workload); } finally { slots.release(); }
    }
    @GetMapping(value = "/demo/source", produces = "application/zip")
    public ResponseEntity<byte[]> demoZip() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var file : demoSource().files().entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey())); zip.write(file.getValue().getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            }
        }
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=sample-catalog.zip").body(bytes.toByteArray());
    }
    SourceBundle demoSource() throws IOException {
        var files = new TreeMap<String, String>();
        for (String path : List.of("pom.xml", "src/main/java/demo/CatalogApplication.java", "src/main/java/demo/Product.java", "src/main/java/demo/ProductRepository.java", "src/main/java/demo/CatalogController.java")) {
            try (var stream = new ClassPathResource("demo/" + path + ".txt").getInputStream()) { files.put(path, new String(stream.readAllBytes(), StandardCharsets.UTF_8)); }
        }
        return new SourceBundle("Built-in sample catalog", files, List.of("Demo source is an intentionally minimal Spring JPA catalog, not production telemetry."));
    }
    private BundleExporter.Result analyze(SourceBundle source, Workload workload) throws IOException { return exporter.export(source, planner.plan(source, workload)); }
    private void acquire() { if (!slots.tryAcquire()) throw new BusyException(); }
    static class BusyException extends RuntimeException {}
}

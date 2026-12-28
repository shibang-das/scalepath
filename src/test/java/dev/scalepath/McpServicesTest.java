package dev.scalepath;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static dev.scalepath.Models.*;
import static org.assertj.core.api.Assertions.*;

class McpServicesTest {
    @Test void sourceSearchReturnsCitedMethodAndRejectsInvalidQueries() throws Exception {
        var source = new DemoRepository().source();
        var search = new CodeSearch(); var index = search.index(source);
        var result = search.search(index, "products findAll list", 3);
        assertThat(result.hits()).anySatisfy(hit -> {
            assertThat(hit.path()).endsWith("CatalogController.java");
            assertThat(hit.snippet()).contains("products.findAll()");
            assertThat(hit.symbols()).contains("list");
            assertThat(hit.startLine()).isEqualTo(1);
        });
        assertThat(search.search(index, "nonexistentuniquexyz", 3).hits()).isEmpty();
        assertThatThrownBy(() -> search.search(index, " ", 5)).hasMessageContaining("query");
        assertThatThrownBy(() -> search.search(index, "products", 21)).hasMessageContaining("limit");
        var longFile = new SourceBundle("large", Map.of("app.js", "x".repeat(10000)), List.of());
        var bounded = search.index(longFile);
        assertThat(bounded.documents().get(0).chunk().text()).hasSize(4000);
        assertThat(bounded.coverage()).anyMatch(message -> message.contains("partial"));
    }
    @Test void snapshotEvictionExpiryAndPatchOwnershipAreEnforced() throws Exception {
        var clock = new TestClock(); var workspace = new McpWorkspace(clock);
        var source = new DemoRepository().source(); var architecture = new ArchitectureAnalyzer().analyze(source);
        var index = new CodeSearch().index(source);
        var first = workspace.add(source, architecture, index);
        var patch = workspace.addPatch(first.id(), new BundleExporter.ChangeSet(Map.of(".scalepath/PLAN.md", "plan"), List.of(), "patch"));
        var second = workspace.add(source, architecture, index);
        assertThatThrownBy(() -> workspace.patch(second.id(), patch.id())).hasMessageContaining("patch ID");
        for (int i = 0; i < 3; i++) workspace.add(source, architecture, index);
        assertThatThrownBy(() -> workspace.get(first.id())).hasMessageContaining("evicted");
        clock.now = clock.now.plus(Duration.ofMinutes(16)); workspace.purge();
        assertThatThrownBy(() -> workspace.get(second.id())).hasMessageContaining("expired");
        workspace.clear();
    }
    @Test void validatesActualPatchAndDetectsTamperingAndUnsafePaths() throws Exception {
        var source = new DemoRepository().source(); var patcher = new PaginationPatcher();
        var changes = changes(source, patcher);
        var patch = new McpWorkspace.Patch("patch", "analysis", changes.patch(), new ArrayList<>(changes.files().keySet()), changes.notes());
        var validator = new PatchValidator(patcher);
        var result = validator.validate(source, patch);
        assertThat(result.status()).isEqualTo("STATIC_CHECKS_PASSED");
        assertThat(result.checkedFiles()).contains("src/main/java/demo/CatalogController.java");
        assertThat(result.limitations()).anyMatch(message -> message.contains("No repository code"));
        var tampered = new McpWorkspace.Patch("patch", "analysis", changes.patch().replace("-package demo;", "-package changed;"), patch.changedFiles(), patch.notes());
        assertThat(validator.validate(source, tampered).applicable()).isFalse();
        var traversal = changes.patch().replace(".scalepath/PLAN.md", "../PLAN.md");
        assertThatThrownBy(() -> validator.apply(source, traversal)).hasMessageContaining("Unsafe");
        var collision = new SourceBundle(source.name(), source.files(), source.warnings(), new HashSet<>(List.of(".scalepath/PLAN.md")));
        assertThatThrownBy(() -> validator.apply(collision, changes.patch())).hasMessageContaining("collision");
    }
    @Test void validationPreservesCrlfAndFinalNewlineMarkers() throws Exception {
        var original = new DemoRepository().source(); var files = new TreeMap<String, String>();
        original.files().forEach((path, text) -> files.put(path, text.stripTrailing().replace("\r\n", "\n").replace("\n", "\r\n")));
        var source = new SourceBundle("windows", files, List.of()); var patcher = new PaginationPatcher();
        var changes = changes(source, patcher);
        assertThat(changes.patch()).contains("\\ No newline at end of file");
        var patched = new PatchValidator(patcher).apply(source, changes.patch());
        assertThat(patched).containsAllEntriesOf(changes.files());
    }
    @Test void webPatchValidationDoesNotClaimJavaChecks() throws Exception {
        var source = new SourceBundle("web", Map.of("app.js", "const client = AgoraRTC.createClient({});"), List.of());
        var patcher = new PaginationPatcher(); var changes = changes(source, patcher);
        var patch = new McpWorkspace.Patch("patch", "analysis", changes.patch(), new ArrayList<>(changes.files().keySet()), changes.notes());
        var result = new PatchValidator(patcher).validate(source, patch);
        assertThat(result.status()).isEqualTo("STATIC_CHECKS_PASSED");
        assertThat(result.javaSyntaxValid()).isNull();
        assertThat(result.checkedFiles()).allMatch(path -> path.startsWith(".scalepath/"));
    }
    private BundleExporter.ChangeSet changes(SourceBundle source, PaginationPatcher patcher) throws Exception {
        var mapper = new ObjectMapper();
        var report = new PlanningService(new ArchitectureAnalyzer(), new KnowledgeBase(mapper)).plan(source, new Workload(10000, 20, 5, 500));
        return new BundleExporter(patcher, mapper).preview(source, report);
    }
    static class TestClock extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}

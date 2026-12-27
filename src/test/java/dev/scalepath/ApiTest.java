package dev.scalepath;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.http.MediaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.assertj.core.api.Assertions.*;
import static dev.scalepath.Models.*;

@SpringBootTest
@AutoConfigureMockMvc
class ApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired AnalysisController controller;
    @Autowired PaginationPatcher patcher;
    @Autowired BundleExporter exporter;
    @Autowired PlanningService planner;
    static final String WORKLOAD = "{\"dailyActiveUsers\":10000,\"requestsPerUserPerDay\":20,\"peakMultiplier\":5,\"latencyTargetMs\":500}";

    @Test void demoProducesEvidenceAndActualPaginationPatch() throws Exception {
        var response = mvc.perform(post("/api/analyze/demo").contentType(MediaType.APPLICATION_JSON).content(WORKLOAD))
                .andExpect(status().isOk()).andExpect(jsonPath("$.report.architecture.components").isArray())
                .andExpect(jsonPath("$.report.scenarios[1].estimatedPeakRps").value(1157.41))
                .andExpect(jsonPath("$.report.recommendations[0].evidence[0].path").exists()).andReturn();
        var json = mapper.readTree(response.getResponse().getContentAsString());
        assertThat(json.get("patch").asText()).contains("Page<", "PageableDefault", "findAll(pageable)", "max-page-size: 100");
        var files = new HashMap<String, String>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(json.get("bundleBase64").asText())))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) files.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertThat(files).containsKeys("changes.patch", "REVIEW.md", "files/.scalepath/PLAN.md", "files/src/main/java/demo/CatalogController.java");
        assertThat(files.get("files/.scalepath/load-test.js")).contains("p(95)<500", "dropped_iterations", "TARGET_URL");
    }
    @Test void rejectsInvalidWorkloadsAndRemoteTargets() throws Exception {
        mvc.perform(post("/api/analyze/demo").contentType(MediaType.APPLICATION_JSON).content(WORKLOAD.replace("10000", "0"))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/analyze/github").contentType(MediaType.APPLICATION_JSON).content("{\"repository\":\"http://localhost/private\",\"workload\":" + WORKLOAD + "}")).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/analyze/zip").file(new MockMultipartFile("file", "repo.zip", "application/zip", RepositoryReaderTest.archive(Map.of("A.java", "class A {}")))).param("dailyActiveUsers", "-1")).andExpect(status().isBadRequest());
    }
    @Test void zipAndHealthWorkWithoutExternalServices() throws Exception {
        mvc.perform(get("/api/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ok"));
        mvc.perform(get("/")).andExpect(status().isOk());
        var file = new MockMultipartFile("file", "catalog.zip", "application/zip", RepositoryReaderTest.archive(controller.demoSource().files()));
        mvc.perform(multipart("/api/analyze/zip").file(file)).andExpect(status().isOk()).andExpect(jsonPath("$.report.repository").value("Uploaded repository"));
    }
    @Test void refusesComplexEndpointsAndExistingArtifactOverwrites() throws Exception {
        var source = controller.demoSource();
        var files = new TreeMap<>(source.files());
        var path = "src/main/java/demo/CatalogController.java";
        files.put(path, files.get(path).replace("return products.findAll();", "System.out.println(\"audit\"); return products.findAll();"));
        assertThat(patcher.rewrite(new SourceBundle("complex", files, List.of())).files()).isEmpty();
        var paths = new HashSet<>(source.paths()); paths.add("src/main/resources/application-scalepath.yml");
        var collision = new SourceBundle("existing", files, List.of(), paths);
        var exported = exporter.export(collision, planner.plan(collision, new Workload(10000, 20, 5, 500)));
        assertThat(exported.changedFiles()).doesNotContain("src/main/resources/application-scalepath.yml");
        assertThat(exported.changeNotes()).anyMatch(n -> n.contains("Skipped existing file"));
    }
    @Test void refusesCustomRepositoryOverridesAndAmbiguousModules() throws Exception {
        var source = controller.demoSource(); var files = new TreeMap<>(source.files());
        var path = "src/main/java/demo/ProductRepository.java";
        files.put(path, files.get(path).replace("{}", "{ java.util.List<Product> findAll(); }"));
        assertThat(patcher.rewrite(new SourceBundle("override", files, List.of())).files()).isEmpty();
        files = new TreeMap<>(source.files()); files.put("module/pom.xml", "<project/>");
        assertThat(patcher.rewrite(new SourceBundle("modules", files, List.of())).files()).isEmpty();
    }
    @Test void preservesCarriageReturnsInPatchHunks() throws Exception {
        var source = controller.demoSource(); var files = new TreeMap<String, String>();
        source.files().forEach((path, text) -> files.put(path, text.replace("\r\n", "\n").replace("\n", "\r\n")));
        var crlf = new SourceBundle("windows", files, List.of());
        var result = exporter.export(crlf, planner.plan(crlf, new Workload(10000, 20, 5, 500)));
        assertThat(result.patch()).contains("-package demo;\r\n", "+package demo;\r\n", "findAll(pageable)");
    }
}

package dev.scalepath;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.scalepath.Models.*;
import static org.assertj.core.api.Assertions.*;

class AnalysisTest {
    static SourceBundle fixture() {
        return new SourceBundle("example/catalog", Map.of(
                "pom.xml", "<project><dependencies><dependency><artifactId>spring-boot-starter-data-jpa</artifactId></dependency></dependencies></project>",
                "src/main/java/demo/CatalogController.java", """
                    package demo;
                    import java.util.List;
                    import org.springframework.web.bind.annotation.*;
                    @RestController
                    public class CatalogController {
                        private final ProductRepository products;
                        public CatalogController(ProductRepository products) { this.products = products; }
                        @GetMapping("/products")
                        public List<Product> list() { return products.findAll(); }
                    }
                    """,
                "src/main/java/demo/ProductRepository.java", "package demo; public interface ProductRepository extends JpaRepository<Product, Long> {}",
                "src/main/java/demo/Product.java", "package demo; @Entity public class Product { @Id private Long id; }"), List.of());
    }

    @Test void mapsComponentsDependenciesAndEvidence() {
        var result = new ArchitectureAnalyzer().analyze(fixture());
        assertThat(result.components()).extracting(Component::kind).contains("controller", "repository", "entity", "database");
        assertThat(result.edges()).anyMatch(e -> e.from().contains("CatalogController") && e.to().contains("ProductRepository"));
        assertThat(result.findings()).filteredOn(f -> f.ruleId().equals("bounded-reads")).singleElement()
                .satisfies(f -> assertThat(f.evidence().get(0).line()).isEqualTo(9));
        assertThat(result.mermaid()).contains("flowchart LR", "CatalogController");
    }

    @Test void retrievesApplicableGuidanceAndCalculatesDemand() throws Exception {
        var kb = new KnowledgeBase(new ObjectMapper());
        assertThat(kb.retrieve("database hikari pool connections replicas budget", 1).get(0).rule().id()).isEqualTo("database-budget");
        assertThat(kb.retrieve("unrelatedxyz", 3)).isEmpty();
        var report = new PlanningService(new ArchitectureAnalyzer(), kb).plan(fixture(), new Workload(10000, 20, 5, 500));
        assertThat(report.scenarios().get(0).estimatedPeakRps()).isEqualTo(11.57);
        assertThat(report.scenarios().get(1).estimatedPeakRps()).isEqualTo(1157.41);
        assertThat(report.recommendations()).extracting(Recommendation::id).contains("bounded-reads", "database-budget", "load-validation");
        assertThat(report.recommendations()).allSatisfy(r -> assertThat(r.evidence()).isNotEmpty());
    }

    @Test void excludesMalformedJavaAndXmlExternalEntities() {
        var bundle = new SourceBundle("bad", Map.of("Broken.java", "class {", "pom.xml", "<!DOCTYPE p [<!ENTITY x SYSTEM 'file:///private'>]><project>&x;</project>"), List.of());
        var result = new ArchitectureAnalyzer().analyze(bundle);
        assertThat(result.components()).isEmpty();
        assertThat(result.dependencies()).isEmpty();
        assertThat(result.warnings()).anyMatch(w -> w.contains("safely parse"));
    }
}

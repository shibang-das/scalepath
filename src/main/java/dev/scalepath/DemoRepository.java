package dev.scalepath;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static dev.scalepath.Models.*;

/** Fixed trusted fixture, shared by the REST workbench and MCP tools. */
@Service
public class DemoRepository {
    public SourceBundle source() throws IOException {
        var files = new TreeMap<String, String>();
        for (String path : List.of("pom.xml", "src/main/java/demo/CatalogApplication.java", "src/main/java/demo/Product.java", "src/main/java/demo/ProductRepository.java", "src/main/java/demo/CatalogController.java")) {
            try (var stream = new ClassPathResource("demo/" + path + ".txt").getInputStream()) {
                files.put(path, new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return new SourceBundle("Built-in sample catalog", files, List.of("Demo source is an intentionally minimal Spring JPA catalog, not production telemetry."));
    }
}

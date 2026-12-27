package dev.scalepath;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.*;
import static org.assertj.core.api.Assertions.*;

class RepositoryReaderTest {
    static byte[] archive(Map<String, String> entries) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey())); zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
    @Test void normalizesGithubRootAndExcludesSecretsAndTests() throws Exception {
        byte[] bytes = archive(Map.of("catalog-main/pom.xml", "<project/>", "catalog-main/src/main/java/A.java", "class A {}", "catalog-main/.env", "SECRET", "catalog-main/src/test/java/B.java", "class B {}"));
        var bundle = new RepositoryReader().zip(new ByteArrayInputStream(bytes), "catalog");
        assertThat(bundle.files()).containsOnlyKeys("pom.xml", "src/main/java/A.java");
    }
    @Test void rejectsTraversalAndOversizedExpandedFile() throws Exception {
        var reader = new RepositoryReader();
        byte[] traversal = archive(Map.of("../A.java", "class A {}"));
        assertThatThrownBy(() -> reader.zip(new ByteArrayInputStream(traversal), "bad")).hasMessageContaining("unsafe path");
        byte[] large = archive(Map.of("A.java", "x".repeat(600000)));
        assertThatThrownBy(() -> reader.zip(new ByteArrayInputStream(large), "bad")).hasMessageContaining("512 KB");
    }
    @Test void doesNotStripSourceDirectoryFromSourceOnlyZip() throws Exception {
        var result = new RepositoryReader().zip(new ByteArrayInputStream(archive(Map.of("src/main/java/A.java", "class A {}"))), "source");
        assertThat(result.files()).containsKey("src/main/java/A.java");
    }
}

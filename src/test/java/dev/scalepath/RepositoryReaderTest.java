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
    @Test void rejectsTraversal() throws Exception {
        var reader = new RepositoryReader();
        byte[] traversal = archive(Map.of("../A.java", "class A {}"));
        assertThatThrownBy(() -> reader.zip(new ByteArrayInputStream(traversal), "bad")).hasMessageContaining("unsafe path");
    }
    @Test void skipsLargeUnrelatedAndExcludedFilesWithoutRejectingRepository() throws Exception {
        byte[] bytes = archive(Map.of("repo/pom.xml", "<project/>", "repo/src/main/java/A.java", "class A {}",
                "repo/docs/image.png", "x".repeat(2000000), "repo/target/Generated.java", "x".repeat(600000),
                "repo/src/test/java/LargeTest.java", "x".repeat(600000), "repo/node_modules/vendor.java", "x".repeat(600000)));
        var bundle = new RepositoryReader().zip(new ByteArrayInputStream(bytes), "catalog");
        assertThat(bundle.files()).containsOnlyKeys("pom.xml", "src/main/java/A.java");
        assertThat(bundle.warnings()).noneMatch(w -> w.contains("Skipped source"));
        assertThat(bundle.paths()).contains("docs/image.png");
    }
    @Test void skipsOversizedSourceWithCoverageWarning() throws Exception {
        byte[] bytes = archive(Map.of("app.js", "const app = 1;", "sdk.js", "x".repeat(600000)));
        var bundle = new RepositoryReader().zip(new ByteArrayInputStream(bytes), "source");
        assertThat(bundle.files()).containsOnlyKeys("app.js");
        assertThat(bundle.warnings()).anyMatch(w -> w.contains("sdk.js") && w.contains("coverage may be incomplete"));
        assertThat(bundle.paths()).contains("sdk.js");
    }
    @Test void stillBoundsExpandedSizeOfIgnoredFiles() throws Exception {
        byte[] bytes = archive(Map.of("pom.xml", "<project/>", "ignored.bin", "x".repeat(RepositoryReader.MAX_EXPANDED + 1)));
        assertThatThrownBy(() -> new RepositoryReader().zip(new ByteArrayInputStream(bytes), "large")).hasMessageContaining("24 MB");
    }
    @Test void acceptsJavascriptAndHtmlWithoutMavenAndExplainsUnsupportedLanguages() throws Exception {
        var reader = new RepositoryReader();
        var bundle = reader.zip(new ByteArrayInputStream(archive(Map.of("site/room.html", "<script src='app.js'></script>", "site/app.js", "AgoraRTC.createClient({});"))), "site");
        assertThat(bundle.files()).containsOnlyKeys("room.html", "app.js");
        assertThatThrownBy(() -> reader.zip(new ByteArrayInputStream(archive(Map.of("app.py", "print('hi')"))), "python"))
                .hasMessageContaining("detected: Python").hasMessageContaining("currently supports");
    }
    @Test void doesNotStripSourceDirectoryFromSourceOnlyZip() throws Exception {
        var result = new RepositoryReader().zip(new ByteArrayInputStream(archive(Map.of("src/main/java/A.java", "class A {}"))), "source");
        assertThat(result.files()).containsKey("src/main/java/A.java");
    }
}

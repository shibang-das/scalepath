package dev.scalepath;

import com.github.javaparser.*;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.regex.Pattern;
import static dev.scalepath.Models.*;

/** Applies ScalePath's full-file unified hunks to an isolated in-memory copy; never executes code. */
@Service
public class PatchValidator {
    public record Result(String status, boolean applicable, Boolean javaSyntaxValid, List<String> checkedFiles,
                         List<String> errors, List<String> checks, List<String> limitations) {}
    private static final Pattern HUNK = Pattern.compile("@@ -(0|1),(\\d+) \\+1,(\\d+) @@");
    private final PaginationPatcher patcher;
    public PatchValidator(PaginationPatcher patcher) { this.patcher = patcher; }

    public Result validate(SourceBundle source, McpWorkspace.Patch patch) {
        var errors = new ArrayList<String>();
        var checked = new ArrayList<String>();
        boolean applicable = true, syntax = true, hasJava = false;
        try {
            var virtualFiles = apply(source, patch.text());
            if (!new TreeSet<>(virtualFiles.keySet()).equals(new TreeSet<>(patch.changedFiles()))) throw new IllegalArgumentException("Patch file list does not match the generated artifact.");
            var allowedRewrites = patcher.rewrite(source).files();
            var parser = new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE));
            for (var entry : virtualFiles.entrySet()) {
                if (source.files().containsKey(entry.getKey()) && !entry.getValue().equals(allowedRewrites.get(entry.getKey())))
                    throw new IllegalArgumentException("Modified application source does not match the supported deterministic rewrite: " + entry.getKey());
                if (entry.getKey().endsWith(".java")) {
                    hasJava = true;
                    if (!parser.parse(entry.getValue()).isSuccessful()) { syntax = false; errors.add("Rewritten Java has syntax errors: " + entry.getKey()); }
                }
                checked.add(entry.getKey());
            }
        } catch (IllegalArgumentException ex) { applicable = false; errors.add(ex.getMessage()); }
        return new Result(applicable && syntax ? "STATIC_CHECKS_PASSED" : "STATIC_CHECKS_FAILED", applicable, hasJava ? syntax && applicable : null,
                List.copyOf(checked), List.copyOf(errors), applicable ? List.of("Full-file patch preimages checked against the retained snapshot, including CRLF and final-newline markers.",
                "Paths and new-file collisions checked against the archive inventory.", "Application-source changes compared with supported deterministic rewrites.", "Changed Java syntax checked when present, in an isolated in-memory workspace.")
                        : List.of("Validation stopped at a patch/applicability constraint failure; inspect errors."),
                List.of("No repository code, build scripts, hooks, or tests were executed; no checkout was modified.",
                        "Compilation, type resolution, application behavior, performance, and production capacity are not validated by this tool.",
                        "Validation targets the retained snapshot, not a live repository checkout. Recheck applicability locally before applying.",
                        "CI separately compiles and behavior-tests the trusted bundled catalog transformation."));
    }

    Map<String, String> apply(SourceBundle source, String patch) {
        if (patch == null || patch.isEmpty()) throw new IllegalArgumentException("Patch is empty.");
        var lines = Arrays.asList(patch.split("\n", -1));
        var changes = new TreeMap<String, String>();
        int i = 0;
        while (i < lines.size() && !lines.get(i).isEmpty()) {
            String header = lines.get(i++);
            if (!header.startsWith("diff --git a/")) throw new IllegalArgumentException("Unsupported patch header.");
            String[] paths = header.substring("diff --git a/".length()).split(" b/", -1);
            if (paths.length != 2 || !paths[0].equals(paths[1]) || !safePath(paths[0])) throw new IllegalArgumentException("Unsafe or mismatched patch paths.");
            String path = paths[0];
            if (changes.containsKey(path)) throw new IllegalArgumentException("Duplicate patch path.");
            if (i < lines.size() && lines.get(i).equals("new file mode 100644")) i++;
            String before = at(lines, i++), after = at(lines, i++);
            boolean added = before.equals("--- /dev/null");
            if ((!added && !before.equals("--- a/" + path)) || !after.equals("+++ b/" + path)) throw new IllegalArgumentException("Unsupported patch file headers.");
            if (added && source.paths().contains(path)) throw new IllegalArgumentException("New-file collision: " + path);
            if (!added && !source.files().containsKey(path)) throw new IllegalArgumentException("Patch source is not present in the analysis: " + path);
            if (added && !Set.of(".scalepath/PLAN.md", ".scalepath/architecture.mmd", ".scalepath/load-test.js", ".scalepath/report.json",
                    ".scalepath/source-fingerprints.sha256", "src/main/resources/application-scalepath.yml").contains(path))
                throw new IllegalArgumentException("Unsupported generated file: " + path);
            var hunk = HUNK.matcher(at(lines, i++));
            if (!hunk.matches()) throw new IllegalArgumentException("Only generated full-file hunks can be validated.");
            int removed = Integer.parseInt(hunk.group(2)), inserted = Integer.parseInt(hunk.group(3));
            if (removed > lines.size() || inserted > lines.size() || (removed == 0) != hunk.group(1).equals("0") || added && removed != 0)
                throw new IllegalArgumentException("Invalid patch line counts.");
            var oldLines = new ArrayList<String>();
            for (int n = 0; n < removed; n++) {
                String line = at(lines, i++);
                if (!line.startsWith("-")) throw new IllegalArgumentException("Invalid removed line.");
                oldLines.add(line.substring(1));
            }
            boolean oldNoNewline = i < lines.size() && lines.get(i).equals("\\ No newline at end of file");
            if (oldNoNewline) i++;
            var newLines = new ArrayList<String>();
            for (int n = 0; n < inserted; n++) {
                String line = at(lines, i++);
                if (!line.startsWith("+")) throw new IllegalArgumentException("Invalid inserted line.");
                newLines.add(line.substring(1));
            }
            boolean newNoNewline = i < lines.size() && lines.get(i).equals("\\ No newline at end of file");
            if (newNoNewline) i++;
            String oldText = join(oldLines, oldNoNewline), newText = join(newLines, newNoNewline);
            if (!added && !oldText.equals(source.files().get(path))) throw new IllegalArgumentException("Patch preimage differs from the analyzed source: " + path);
            changes.put(path, newText);
        }
        if (changes.isEmpty() || i != lines.size() - 1 || !lines.get(i).isEmpty()) throw new IllegalArgumentException("Unexpected or incomplete patch content.");
        return changes;
    }
    private String at(List<String> lines, int index) { if (index >= lines.size()) throw new IllegalArgumentException("Incomplete patch."); return lines.get(index); }
    private String join(List<String> lines, boolean noNewline) { return String.join("\n", lines) + (lines.isEmpty() || noNewline ? "" : "\n"); }
    private boolean safePath(String path) { return path.matches("[A-Za-z0-9_./-]+") && !path.startsWith("/") && Arrays.stream(path.split("/", -1)).noneMatch(p -> p.isEmpty() || p.equals("..") || p.equals(".")); }
}

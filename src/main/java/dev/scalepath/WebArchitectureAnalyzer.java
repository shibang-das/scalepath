package dev.scalepath;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.*;
import static dev.scalepath.Models.*;

/** Source-text heuristics for web modules; intentionally not a JavaScript parser or runtime tracer. */
final class WebArchitectureAnalyzer {
    private static final Pattern IMPORT = Pattern.compile("(?:\\brequire\\s*\\(\\s*|\\bfrom\\s*|\\bimport\\s*)(['\"])([^'\"\\r\\n]+)\\1");
    private static final Pattern SCRIPT = Pattern.compile("<script\\b[^>]*?\\bsrc\\s*=\\s*(['\"])([^'\"]+)\\1", Pattern.CASE_INSENSITIVE);
    private final ObjectMapper mapper = new ObjectMapper();

    void contribute(SourceBundle bundle, List<Component> components, List<Edge> edges, List<Finding> findings,
                    Set<String> dependencies, List<String> warnings) {
        var sources = new TreeMap<String, String>();
        bundle.files().forEach((path, source) -> {
            if (path.matches("(?i).+\\.(js|mjs|cjs|jsx|ts|tsx|html|htm|ejs)")) sources.put(path, source);
            if (path.equals("package.json") || path.endsWith("/package.json")) {
                try {
                    var json = mapper.readTree(source);
                    for (String section : List.of("dependencies", "optionalDependencies", "peerDependencies")) {
                        var node = json.path(section);
                        if (node.isObject()) node.fieldNames().forEachRemaining(dependencies::add);
                    }
                } catch (Exception ignored) { warnings.add("Could not parse package metadata: " + path); }
            }
        });
        if (sources.isEmpty()) return;
        warnings.add("Web analysis uses source-text heuristics, not a JavaScript/TypeScript AST or runtime trace. Imports, script links, and SDK integrations are candidates; dynamic loading and global script dependencies may be missing.");
        var knownIds = new HashSet<String>();
        components.forEach(c -> knownIds.add(c.id()));
        for (var file : sources.entrySet()) {
            String path = file.getKey(), text = withoutComments(file.getValue());
            boolean page = isPage(path);
            boolean express = Pattern.compile("(?:require\\s*\\(\\s*['\"]express['\"]|from\\s*['\"]express['\"])" ).matcher(text).find();
            boolean browser = page || text.contains("document.") || text.contains("window.") || text.contains("AgoraRTC") || text.contains("AgoraRTM");
            String kind = express ? "controller" : browser ? "client" : "service";
            components.add(new Component(id(path), Path.of(path).getFileName().toString(), kind, new Evidence(path, 1,
                    page ? "Web page/template source" : "Web module; role inferred from source markers")));
            knownIds.add(id(path));
            if (express) findings.add(new Finding("load-validation", "Measure HTTP endpoint capacity", List.of(evidence(path, text, text.indexOf("express"), "Express import; endpoint and deployment capacity unverified"))));
        }
        for (var file : sources.entrySet()) {
            String path = file.getKey(), text = withoutComments(file.getValue());
            var imports = IMPORT.matcher(text);
            while (imports.find()) {
                String specifier = imports.group(2);
                if (specifier.startsWith(".")) {
                    String resolved = resolve(path, specifier, sources.keySet());
                    if (resolved != null) edges.add(new Edge(id(path), id(resolved), "local import (heuristic)"));
                } else {
                    String name = specifier.startsWith("@") ? String.join("/", Arrays.stream(specifier.split("/")).limit(2).toList()) : specifier.split("/")[0];
                    library(name, path, text, imports.start(), components, edges, knownIds, dependencies);
                }
            }
            if (isPage(path)) {
                // Remove HTML comments before inspecting script tags.
                var scripts = SCRIPT.matcher(maskHtmlComments(text));
                while (scripts.find()) {
                    String target = scripts.group(2);
                    if (target.contains("socket.io/") || target.startsWith("http:") || target.startsWith("https:") || target.startsWith("//")) {
                        String name = target.toLowerCase(Locale.ROOT).contains("socket.io") ? "socket.io-client" : "External browser script";
                        library(name, path, text, Math.min(scripts.start(), text.length()), components, edges, knownIds, dependencies);
                    } else {
                        String resolved = resolve(path, target, sources.keySet());
                        if (resolved != null) edges.add(new Edge(id(path), id(resolved), "script reference (heuristic)"));
                    }
                }
            }
            var renderedViews = Pattern.compile("\\b(?:res|response)\\.render\\s*\\(\\s*['\"]([^'\"]+)['\"]").matcher(text);
            while (renderedViews.find()) {
                String view = "views/" + renderedViews.group(1) + ".ejs";
                if (sources.containsKey(view)) edges.add(new Edge(id(path), id(view), "renders template (heuristic)"));
            }
            boolean socketServer = Pattern.compile("(?:require\\s*\\(\\s*['\"]socket\\.io['\"]|from\\s*['\"]socket\\.io['\"])" ).matcher(text).find();
            if (socketServer) {
                int position = text.indexOf("socket.io");
                findings.add(new Finding("socketio-scale", "Plan multi-instance Socket.IO delivery", List.of(evidence(path, text, position, "Socket.IO server import; adapter and deployment configuration unverified"))));
                var state = Pattern.compile("(?m)^(?:const|let|var)\\s+\\w+\\s*=\\s*(?:\\{|\\[|new\\s+(?:Map|Set|Chess)\\b)").matcher(text);
                if (state.find()) findings.add(new Finding("realtime-state", "Review module-level state in the real-time server", List.of(evidence(path, text, state.start(), "Module-level state candidate in a Socket.IO server; room isolation and persistence need review"))));
            }
            if (text.contains("AgoraRTC.createClient")) {
                int position = text.indexOf("AgoraRTC.createClient");
                external("agora-rtc", "Agora RTC (inferred)", path, text, position, components, edges, knownIds);
                findings.add(new Finding("media-capacity", "Model media usage independently of HTTP traffic", List.of(evidence(path, text, position, "Agora RTC client creation; provider limits, bitrate, room sizes, and production usage are unknown"))));
            }
            if (text.contains("AgoraRTM.createInstance")) {
                int position = text.indexOf("AgoraRTM.createInstance");
                external("agora-rtm", "Agora RTM (inferred)", path, text, position, components, edges, knownIds);
                findings.add(new Finding("realtime-service", "Validate managed messaging quotas and reconnection", List.of(evidence(path, text, position, "Agora RTM client creation; account quotas and production signaling behavior unverified"))));
            }
        }
    }
    private void library(String name, String path, String text, int position, List<Component> components, List<Edge> edges, Set<String> ids, Set<String> dependencies) {
        if (name.isBlank()) return;
        String key = "library:" + name;
        if (ids.add(key)) components.add(new Component(key, name, "library", evidence(path, text, position, "Imported module/library; not a separate deployed service")));
        dependencies.add(name);
        edges.add(new Edge(id(path), key, "uses library (heuristic)"));
    }
    private void external(String key, String name, String path, String text, int position, List<Component> components, List<Edge> edges, Set<String> ids) {
        key = "external:" + key;
        if (ids.add(key)) components.add(new Component(key, name, "external", evidence(path, text, position, "SDK client marker suggests an external managed service; topology inferred")));
        edges.add(new Edge(id(path), key, "SDK integration (inferred)"));
    }
    private String resolve(String from, String specifier, Set<String> sources) {
        try {
            String clean = specifier.split("[?#]", 2)[0];
            Path parent = Path.of(from).getParent();
            String target = (clean.startsWith("/") ? Path.of(clean.substring(1)) : (parent == null ? Path.of(clean) : parent.resolve(clean))).normalize().toString().replace('\\', '/');
            if (target.startsWith("../") || target.equals("..")) return null;
            for (String suffix : List.of("", ".js", ".mjs", ".cjs", ".ts", ".tsx", ".jsx", "/index.js", "/index.ts")) if (sources.contains(target + suffix)) return target + suffix;
            if (clean.startsWith("/")) for (String folder : List.of("public/", "static/")) if (sources.contains(folder + target)) return folder + target;
        } catch (RuntimeException ignored) { /* Unsupported path syntax remains unresolved. */ }
        return null;
    }
    private boolean isPage(String path) { return path.matches("(?i).+\\.(html|htm|ejs)"); }
    private String id(String path) { return "web:" + path; }
    private Evidence evidence(String path, String source, int position, String detail) {
        return new Evidence(path, 1 + (int) source.substring(0, Math.max(0, position)).chars().filter(c -> c == '\n').count(), detail);
    }
    private String withoutComments(String source) {
        var out = new StringBuilder(source);
        char quote = 0;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (quote != 0) {
                if (c == '\\') { i++; continue; }
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') { quote = c; continue; }
            if (c != '/' || i + 1 == source.length()) continue;
            char next = source.charAt(i + 1);
            if (next == '/') {
                while (i < source.length() && source.charAt(i) != '\n') out.setCharAt(i++, ' ');
            } else if (next == '*') {
                out.setCharAt(i++, ' '); out.setCharAt(i, ' ');
                while (++i < source.length()) {
                    if (source.charAt(i) == '*' && i + 1 < source.length() && source.charAt(i + 1) == '/') { out.setCharAt(i, ' '); out.setCharAt(++i, ' '); break; }
                    if (source.charAt(i) != '\n' && source.charAt(i) != '\r') out.setCharAt(i, ' ');
                }
            }
        }
        return out.toString();
    }
    private String maskHtmlComments(String source) {
        var result = new StringBuilder(source);
        var comments = Pattern.compile("(?s)<!--.*?-->").matcher(source);
        while (comments.find()) for (int i = comments.start(); i < comments.end(); i++) {
            char c = source.charAt(i);
            if (c != '\n' && c != '\r') result.setCharAt(i, ' ');
        }
        return result.toString();
    }
}

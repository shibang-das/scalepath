package dev.scalepath;

import com.github.javaparser.*;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.MethodCallExpr;
import org.springframework.stereotype.Service;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import org.xml.sax.InputSource;
import java.util.*;
import static dev.scalepath.Models.*;

@Service
public class ArchitectureAnalyzer {
    public Architecture analyze(SourceBundle bundle) {
        var components = new ArrayList<Component>();
        var edges = new ArrayList<Edge>();
        var findings = new ArrayList<Finding>();
        var warnings = new ArrayList<>(bundle.warnings());
        var dependencies = new TreeSet<String>();
        var types = new LinkedHashMap<String, List<ClassOrInterfaceDeclaration>>();
        var parser = new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE));
        for (var file : bundle.files().entrySet()) {
            if (file.getKey().endsWith("pom.xml")) {
                readDependencies(file.getValue(), dependencies, warnings, file.getKey());
                continue;
            }
            if (!file.getKey().endsWith(".java")) continue;
            var parsed = parser.parse(file.getValue());
            if (!parsed.isSuccessful()) { warnings.add("Could not fully parse " + file.getKey() + "; excluded from graph."); continue; }
            var declarations = parsed.getResult().orElseThrow().findAll(ClassOrInterfaceDeclaration.class);
            types.put(file.getKey(), declarations);
            for (var type : declarations) {
                String kind = kind(type);
                components.add(new Component(id(file.getKey(), type), type.getNameAsString(), kind,
                        new Evidence(file.getKey(), type.getBegin().map(p -> p.line).orElse(1), kind + " declaration")));
                for (var call : type.findAll(MethodCallExpr.class)) {
                    if (call.getNameAsString().equals("findAll") && call.getArguments().isEmpty())
                        findings.add(new Finding("bounded-reads", "Unbounded findAll() candidate", List.of(new Evidence(file.getKey(), call.getBegin().map(p -> p.line).orElse(1), "findAll() without Pageable; inspect result size and execution path"))));
                }
                for (var field : type.getFields()) {
                    String fieldType = field.getElementType().asString();
                    if (fieldType.endsWith("HttpSession")) findings.add(new Finding("stateless-api", "HTTP session dependency needs deployment review",
                            List.of(new Evidence(file.getKey(), field.getBegin().map(p -> p.line).orElse(1), "HttpSession field"))));
                }
                for (var parameter : type.findAll(com.github.javaparser.ast.body.Parameter.class)) {
                    if (parameter.getType().asString().endsWith("HttpSession")) findings.add(new Finding("stateless-api", "HTTP session usage needs deployment review",
                            List.of(new Evidence(file.getKey(), parameter.getBegin().map(p -> p.line).orElse(1), "HttpSession parameter"))));
                }
            }
        }
        // Name-based field/constructor links are candidates, not a fully resolved call graph.
        var byName = new HashMap<String, List<String>>();
        components.forEach(c -> byName.computeIfAbsent(c.name(), k -> new ArrayList<>()).add(c.id()));
        types.forEach((path, declarations) -> declarations.forEach(type -> {
            var references = new HashSet<String>();
            type.getFields().forEach(f -> references.add(f.getElementType().asString()));
            type.getConstructors().forEach(c -> c.getParameters().forEach(p -> references.add(p.getType().asString())));
            references.forEach(ref -> {
                var targets = byName.getOrDefault(ref, List.of());
                if (targets.size() == 1 && !targets.get(0).equals(id(path, type))) edges.add(new Edge(id(path, type), targets.get(0), "type reference (inferred)"));
            });
        }));
        if (dependencies.stream().anyMatch(d -> d.contains("data-jpa") || d.contains("jdbc"))) {
            var pom = bundle.files().keySet().stream().filter(p -> p.endsWith("pom.xml")).findFirst().orElse("pom.xml");
            var evidence = new Evidence(pom, 1, "Maven data-access dependency; runtime topology unknown");
            components.add(new Component("database", "Datastore (inferred)", "database", evidence));
            components.stream().filter(c -> c.kind().equals("repository")).forEach(c -> edges.add(new Edge(c.id(), "database", "data access (inferred)")));
            findings.add(new Finding("database-budget", "Database connection budget needs measurement", List.of(evidence)));
        }
        if (components.stream().anyMatch(c -> c.kind().equals("controller"))) {
            var evidence = components.stream().filter(c -> c.kind().equals("controller")).findFirst().orElseThrow().evidence();
            findings.add(new Finding("load-validation", "Establish a capacity baseline", List.of(evidence)));
        }
        new WebArchitectureAnalyzer().contribute(bundle, components, edges, findings, dependencies, warnings);
        if (!types.isEmpty()) warnings.add("Java edges use unambiguous simple type names; reflection, runtime wiring, SQL, and cross-repository calls are not resolved.");
        if (components.size() > 80) warnings.add("Diagram is limited to the first 80 components; the JSON graph retains all components.");
        return new Architecture(components, edges, findings, new ArrayList<>(dependencies), warnings, mermaid(components, edges), bundle.files().size());
    }

    private String kind(ClassOrInterfaceDeclaration type) {
        if (type.getAnnotations().stream().anyMatch(a -> Set.of("RestController", "Controller").contains(a.getName().getIdentifier()))) return "controller";
        if (type.getAnnotationByName("Service").isPresent()) return "service";
        if (type.getAnnotationByName("Entity").isPresent()) return "entity";
        if (type.getAnnotationByName("Repository").isPresent() || type.getExtendedTypes().stream().anyMatch(t -> t.getNameAsString().endsWith("Repository"))) return "repository";
        return "component";
    }
    private String id(String path, ClassOrInterfaceDeclaration type) { return path + "#" + type.getNameAsString(); }
    private String mermaid(List<Component> components, List<Edge> edges) {
        var text = new StringBuilder("flowchart LR\n");
        var ids = new LinkedHashMap<String, String>();
        components.stream().limit(80).forEach(c -> { String key = "n" + ids.size(); ids.put(c.id(), key); text.append("  ").append(key).append("[\"").append(c.name().replaceAll("[^A-Za-z0-9 _().-]", "")).append(" · ").append(c.kind()).append("\"]\n"); });
        edges.forEach(e -> { if (ids.containsKey(e.from()) && ids.containsKey(e.to())) text.append("  ").append(ids.get(e.from())).append(" --> ").append(ids.get(e.to())).append('\n'); });
        return text.toString();
    }
    private void readDependencies(String source, Set<String> dependencies, List<String> warnings, String path) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var document = factory.newDocumentBuilder().parse(new InputSource(new StringReader(source)));
            var nodes = document.getElementsByTagName("dependency");
            for (int i = 0; i < nodes.getLength(); i++) {
                var element = (org.w3c.dom.Element) nodes.item(i);
                var scope = element.getElementsByTagName("scope");
                if (scope.getLength() > 0 && scope.item(0).getTextContent().trim().equals("test")) continue;
                var artifact = element.getElementsByTagName("artifactId");
                if (artifact.getLength() > 0) dependencies.add(artifact.item(0).getTextContent().trim());
            }
        } catch (Exception ignored) { warnings.add("Could not safely parse Maven dependencies: " + path); }
    }
}

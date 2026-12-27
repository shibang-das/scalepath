package dev.scalepath;

import com.github.javaparser.*;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter;
import org.springframework.stereotype.Service;
import java.util.*;
import static dev.scalepath.Models.*;

/** Conservative AST rewrite; only a recognized direct controller/JPA/entity trio is eligible. */
@Service
public class PaginationPatcher {
    public record Rewrite(Map<String, String> files, List<String> notes) {}
    public Rewrite rewrite(SourceBundle bundle) {
        if (bundle.files().keySet().stream().noneMatch(path -> path.endsWith(".java")))
            return new Rewrite(Map.of(), List.of("Web analysis exports architecture, scaling guidance, and validation scaffolding. Automatic application-source rewrites currently support Java/JPA pagination only."));
        var units = new LinkedHashMap<String, CompilationUnit>();
        var parser = new JavaParser();
        bundle.files().forEach((path, source) -> {
            if (path.endsWith(".java") && path.matches("[A-Za-z0-9_./-]+")) {
                var result = parser.parse(source);
                if (result.isSuccessful()) result.getResult().ifPresent(cu -> units.put(path, cu));
            }
        });
        var changed = new LinkedHashMap<String, String>();
        var notes = new ArrayList<String>();
        // Maven multi-module layouts and ambiguous types need human review.
        if (bundle.files().keySet().stream().filter(p -> p.endsWith("pom.xml")).count() != 1 || !bundle.files().containsKey("pom.xml"))
            return new Rewrite(changed, List.of("Automatic pagination is limited to single-module Maven repositories with a root pom.xml."));
        for (var entry : units.entrySet()) {
            if (!entry.getKey().startsWith("src/main/java/")) continue;
            var cu = entry.getValue();
            // Exclude custom List imports and custom request mappings.
            if (!imports(cu, "java.util.List")) continue;
            boolean modified = false;
            LexicalPreservingPrinter.setup(cu);
            for (var type : cu.findAll(ClassOrInterfaceDeclaration.class)) {
                if (type.getAnnotationByName("RestController").isEmpty() || !imports(cu, "org.springframework.web.bind.annotation.RestController")) continue;
                for (var method : type.getMethods()) {
                    if (!method.isPublic() || method.isStatic() || !method.getParameters().isEmpty()
                            || method.getAnnotationByName("GetMapping").isEmpty() || !imports(cu, "org.springframework.web.bind.annotation.GetMapping")
                            || !method.getType().isClassOrInterfaceType() || method.getBody().isEmpty()) continue;
                    var returnType = method.getType().asClassOrInterfaceType();
                    if (!returnType.getNameAsString().equals("List") || returnType.getTypeArguments().isEmpty() || returnType.getTypeArguments().get().size() != 1) continue;
                    var statements = method.getBody().get().getStatements();
                    if (statements.size() != 1 || !statements.get(0).isReturnStmt()) continue;
                    var expression = statements.get(0).asReturnStmt().getExpression();
                    if (expression.isEmpty() || !expression.get().isMethodCallExpr()) continue;
                    var call = expression.get().asMethodCallExpr();
                    if (!call.getNameAsString().equals("findAll") || !call.getArguments().isEmpty() || call.getScope().isEmpty() || !call.getScope().get().isNameExpr()) continue;
                    String receiver = call.getScope().get().asNameExpr().getNameAsString();
                    var field = type.getFields().stream().filter(f -> f.getVariables().size() == 1 && f.getVariable(0).getNameAsString().equals(receiver)).findFirst();
                    if (field.isEmpty() || !field.get().getElementType().isClassOrInterfaceType()) continue;
                    String repositoryName = field.get().getElementType().asClassOrInterfaceType().getNameAsString();
                    var repositories = units.values().stream().flatMap(u -> u.findAll(ClassOrInterfaceDeclaration.class).stream()).filter(t -> t.getNameAsString().equals(repositoryName)).toList();
                    if (repositories.size() != 1) continue;
                    var repository = repositories.get(0);
                    var repositoryUnit = repository.findCompilationUnit().orElseThrow();
                    if (!samePackage(cu, repositoryUnit) || !imports(repositoryUnit, "org.springframework.data.jpa.repository.JpaRepository") || !repository.getMethodsByName("findAll").isEmpty()) continue;
                    var jpa = repository.getExtendedTypes().stream().filter(t -> t.getNameAsString().equals("JpaRepository") && t.getTypeArguments().isPresent() && t.getTypeArguments().get().size() == 2).findFirst();
                    if (jpa.isEmpty()) continue;
                    String entityName = returnType.getTypeArguments().get().get(0).asString();
                    if (!jpa.get().getTypeArguments().get().get(0).asString().equals(entityName)) continue;
                    var entities = units.values().stream().filter(u -> samePackage(cu, u)).flatMap(u -> u.findAll(ClassOrInterfaceDeclaration.class).stream()).filter(t -> t.getNameAsString().equals(entityName) && t.getAnnotationByName("Entity").isPresent()).toList();
                    if (entities.size() != 1) continue;
                    var ids = entities.get(0).getFields().stream().filter(f -> f.getAnnotationByName("Id").isPresent() && f.getVariables().size() == 1).toList();
                    if (ids.size() != 1) continue;
                    String id = ids.get(0).getVariable(0).getNameAsString();
                    method.setType("org.springframework.data.domain.Page<" + entityName + ">");
                    var parameter = new Parameter(StaticJavaParser.parseType("org.springframework.data.domain.Pageable"), "pageable");
                    parameter.addAnnotation(StaticJavaParser.parseAnnotation("@org.springframework.data.web.PageableDefault(size = 20, sort = \"" + id + "\")"));
                    method.addParameter(parameter);
                    call.addArgument(new NameExpr("pageable"));
                    notes.add(entry.getKey() + ": " + method.getNameAsString() + " now returns a Page, defaults to 20 records, and sorts by " + id + ". Breaking API contract: update clients and tests. Activate the generated profile for the 100-record cap.");
                    modified = true;
                }
            }
            if (modified) changed.put(entry.getKey(), LexicalPreservingPrinter.print(cu));
        }
        if (changed.isEmpty()) notes.add("No endpoint matched the conservative pagination rewrite. Recommendations remain available; no application source was changed.");
        return new Rewrite(changed, notes);
    }
    private boolean imports(CompilationUnit cu, String type) {
        String pkg = type.substring(0, type.lastIndexOf('.'));
        return cu.getImports().stream().anyMatch(i -> !i.isStatic() && (i.getNameAsString().equals(type) || i.isAsterisk() && i.getNameAsString().equals(pkg)));
    }
    private boolean samePackage(CompilationUnit a, CompilationUnit b) {
        return a.getPackageDeclaration().map(p -> p.getNameAsString()).equals(b.getPackageDeclaration().map(p -> p.getNameAsString()));
    }
}

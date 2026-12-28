# Architecture and design choices

ScalePath is a local Spring Boot monolith. It has no database, hosted AI dependency, frontend package manager, or external browser scripts.

The web workbench and [MCP interface](MCP.md) share the same source reader, analyzers, planner, and patch generator. MCP additionally provides a bounded in-memory snapshot workspace and AST-assisted lexical code retrieval.

```mermaid
flowchart LR
    UI[Browser workbench] --> API[AnalysisController]
    Agent[Local MCP client] --> MCP[Spring AI Streamable HTTP tools]
    MCP --> Workspace[Expiring source / code-index snapshots]
    MCP --> Reader
    Workspace --> Graph
    API --> Reader[Bounded ZIP / public GitHub reader]
    Reader --> Source[Ephemeral source bundle]
    Source --> AST[JavaParser + hardened Maven XML parser]
    AST --> Graph[Components + inferred edges + evidence]
    Graph --> Plan[PlanningService]
    KB[Versioned component rules] --> BM25[BM25 retriever]
    Graph --> BM25
    BM25 --> Plan
    Plan --> Export[BundleExporter]
    Source --> Rewrite[Conservative pagination AST rewrite]
    Rewrite --> Export
    Export --> UI
    UI --> ZIP[Downloadable patch + assessment]
```

## Architecture extraction

The analyzer identifies class/interface declarations and Spring annotations. It connects fields and constructor parameter types when a simple name resolves to exactly one mapped component. A JPA/JDBC Maven dependency can add an explicitly inferred datastore. These are static structural relationships, not proven runtime requests or transactions. All components include path/line evidence. Invalid files are omitted with warnings. Diagram limits do not truncate the underlying JSON graph.

## Retrieval and generation

`KnowledgeBase` tokenizes original engineering guidance and uses BM25 with k1=1.2 and b=0.75 to rank documents. A finding supplies its rule ID, title, and evidence details as the query. `PlanningService` generates a structured recommendation only when the matching applicability rule appears in retrieved context. Context scores, source references, conditions, tradeoffs, and validation steps stay in the response.

This is a small lexical retrieval and deterministic synthesis implementation. It does not use embeddings or an LLM and does not invent narrative about unobserved infrastructure. The corpus covers bounded reads, connection budgets, session state, baseline validation, Socket.IO delivery and room state, media capacity, and managed messaging. Adding rules also requires adding an evidence-producing detector; text similarity alone cannot establish applicability.

## Capacity scenarios

Scenarios estimate demand as `DAU × requests/user/day ÷ 86,400 × peak multiplier`. They do not estimate servers or promise that an architecture supports a user count. Request mix, skew, data volume, deployment topology, measured service time, budget, and availability are inputs for a later capacity study.

## Change generation

Only a single-module Maven source with a root pom is eligible for automatic pagination. The initial rewrite requires a `@RestController`, parameterless public `@GetMapping`, a `List<T>` return, and a body consisting solely of `return repository.findAll()`. The field must resolve to a same-package, uniquely named `JpaRepository<T, ID>` declaration with no `findAll` override. A same-package entity must expose one field annotated `@Id` for stable ordering. Other cases are left for manual review.

The rewrite uses lexical preservation, fully qualified Spring Data types, a default size of 20, and entity-ID sorting. The generated optional profile caps page size at 100. It changes the response contract to a Spring `Page`; that contract and application tests must be reviewed. Existing generated artifacts are skipped. Existing application source changes are exported as a patch and never written back by the server.

The trusted catalog verification script checks `git apply --check`, applies the actual exported patch, compiles the result, and verifies pagination behavior using Spring MVC and H2. It never builds uploaded or remotely submitted repositories.

## Boundaries and deployment

The default bind address is loopback. REST endpoints are unauthenticated, and neither interface has multi-tenant isolation: do not expose this application as a public service as-is. ZIPs are bounded by entry count and total expanded size, including ignored entries. Only supported source files are buffered; files above 512 KB are skipped with coverage warnings. Paths are checked for traversal. Maven XML rejects DTDs and external entities. Public repository fetches use a fixed GitHub codeload origin without redirects and a bounded body subscriber. REST analysis allows two concurrent requests; MCP has a separate two-operation analysis/transformation limit. REST-uploaded source is discarded after the request; responses and exported source patches live in the user's browser/downloads. Multipart handling can temporarily spool uploads under the servlet container's normal behavior.

The preceding request-scoped behavior applies to REST analysis. MCP intentionally retains snapshots for follow-up tool calls: up to four analyses, an estimated 64 MiB source/index budget, 15-minute expiry, and bounded patch artifacts. Expiry is enforced on access and scheduled cleanup; IDs are lost on shutdown. MCP clients share one trusted local workspace. The MCP endpoint checks loopback clients, Host and Origin and can require a bearer token; REST endpoints are still unauthenticated. The interface does not read arbitrary local files or execute input code.

`PatchValidator` applies only ScalePath's generated full-file hunks to an isolated in-memory source copy. It checks exact preimages, traversal, collisions, transformation identity, and Java syntax. This is distinct from the existing CI fixture check that compiles and behavior-tests the trusted sample. MCP never builds a submitted repository.

An internet-facing version needs authentication, tenant isolation, durable asynchronous jobs, quotas, network egress controls, isolated processing workers, a documented retention policy, and deployment monitoring. Running submitted repositories or arbitrary model-generated commands is outside this MVP.

## Web module analysis

A Java-implemented source-text analyzer contributes JavaScript/TypeScript, HTML, and EJS module nodes, literal import and script-reference edges, and explicitly inferred Agora services. Package metadata supplies runtime dependency names. This is heuristic extraction, not a JavaScript parser or deployed topology discovery. Commented integrations are excluded; dynamic imports and cross-script globals may be unresolved.

Socket.IO server imports and module-level state candidates trigger separate scaling rules for connection delivery and state ownership. Agora RTC and RTM client creation trigger media-capacity and managed-messaging rules. Bundles for web-only sources contain guidance and HTTP validation scaffolding, without JPA rewrites or a Spring profile.

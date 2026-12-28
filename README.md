# ScalePath ↗

[![Build and verify generated changes](https://github.com/shibang-das/scalepath/actions/workflows/ci.yml/badge.svg)](https://github.com/shibang-das/scalepath/actions/workflows/ci.yml)

**Understand your repository architecture. Plan the next stage of scale. Review a concrete patch.**

ScalePath is a small Java 17 / Spring Boot product that analyzes Java/Spring, Node.js, and browser JavaScript/TypeScript repositories, maps its components, retrieves relevant engineering guidance, and exports changes you can inspect and apply on a branch. It runs locally without API keys, a vector database, or hosted AI services.

## Run it

Install Java 17 or newer, then:

```sh
git clone https://github.com/shibang-das/scalepath.git
cd scalepath
./mvnw spring-boot:run
```

On Windows PowerShell:

```powershell
.\mvnw.cmd spring-boot:run
```

Open [http://127.0.0.1:8080](http://127.0.0.1:8080) and click **Try the sample catalog**. Or enter a public `owner/repository` / GitHub URL, or upload a source ZIP from the repository root. The first build needs internet access to download Maven and dependencies. Use your normal Maven proxy/settings if your organization requires them.

The same process also exposes **seven MCP tools at `http://127.0.0.1:8080/mcp`** for local AI coding clients. See [MCP setup and tool reference](docs/MCP.md) for client examples, source search, snapshot retention, and validation limits. MCP uses Spring AI 1.1.8 with Streamable HTTP; the web workbench remains available.

## What you get

| View | Output |
|---|---|
| Architecture | Interactive component map, inferred dependency edges, file/line evidence, Mermaid export, coverage warnings |
| Scaling plan | Demand scenarios for 10,000 and 1 million daily active users, your own workload, evidence-backed recommendations with conditions and tradeoffs |
| Review changes | Inspectable unified patch, downloadable bundle, source fingerprints, original engineering references, k6 smoke test, optional Spring profile |
| Supported code rewrite | A conservative direct controller-to-JPA `findAll()` rewrite into a bounded, ID-sorted `Page` endpoint |
| MCP tools | Repository analysis, paginated dependencies/findings, cited code search, scaling plans, patch generation, and isolated static validation |

User counts describe **daily active users**, not registered or concurrent users. Peak requests/second are estimated from explicit assumptions. Capacity, bottleneck severity, server counts, and production readiness remain unverified until measured.

## Apply a generated change

1. Analyze the exact repository checkout you intend to change.
2. Download the review ZIP and extract it outside the target repository. Inspect `REVIEW.md` and `changes.patch`.
3. In a new branch of the target repo, run:

```sh
git apply --check /path/to/changes.patch
git apply /path/to/changes.patch
```

4. Review `.scalepath/PLAN.md`, update API clients and tests for any `Page` response, and run the target repo's test suite.
5. Activate the optional `scalepath` Spring profile after review. Verify page-size caps, ordering, and authorization.
6. Adapt `.scalepath/load-test.js` to a representative workload. Its default is a single iteration per second against an explicitly selected endpoint:

```sh
k6 run -e TARGET_URL=http://127.0.0.1:8081/products -e RATE=1 .scalepath/load-test.js
```

The generated profile enables graceful shutdown and page-size limits. It does not add databases, Redis, queues, Kubernetes, or microservices. Existing generated files are skipped. Unsupported source patterns produce guidance without an application rewrite. This version exports patches; it does not push changes into submitted repositories or create pull requests for them.

## How the RAG works

```text
ZIP / public GitHub → source AST + Maven dependencies → evidence-backed graph
                                  ↓
                     observed component findings
                                  ↓
                 BM25 retrieval of curated engineering rules
                                  ↓
              deterministic scaling assessment + candidate patch
```

The knowledge base is [rules.json](src/main/resources/knowledge/rules.json). Each original rule includes applicability, a recommendation, tradeoffs, validation, and an official reference. Retrieved context and scores are visible in the report. This is **local lexical retrieval plus deterministic synthesis**, without embeddings or an LLM. It is intentionally narrow: the eight rule families cover bounded reads, database connection budgets, HTTP session state, capacity baselines, Socket.IO replication, room state, media capacity, and managed messaging.

See [architecture and design choices](docs/ARCHITECTURE.md) for extraction limits, exact rewrite conditions, and deployment boundaries.

## API

| Method | Endpoint | Purpose |
|---|---|---|
| GET | `/api/health` | Health and version |
| GET | `/api/rules` | Inspect the bundled guidance corpus |
| POST | `/api/analyze/github` | Analyze a public `owner/repository` |
| POST | `/api/analyze/zip` | Multipart `file` plus optional workload fields |
| POST | `/api/analyze/demo` | Analyze the trusted built-in catalog |
| GET | `/api/demo/source` | Download that catalog as a source ZIP |

```sh
curl http://127.0.0.1:8080/api/analyze/github \
  -H 'Content-Type: application/json' \
  -d '{"repository":"spring-projects/spring-petclinic","workload":{"dailyActiveUsers":10000,"requestsPerUserPerDay":20,"peakMultiplier":5,"latencyTargetMs":500}}'
```

An analysis returns `{report, changedFiles, changeNotes, patch, bundleBase64}`. Decode `bundleBase64` as a ZIP. No server-side analysis session or credentials are required.

## Verify it

```sh
./mvnw verify
python scripts/verify_demo.py
```

The second command requires Python 3.10+, Git, and Maven on PATH (or `--maven /path/to/mvn`). It starts the built JAR temporarily, requests the bundled demo, applies the actual exported patch in an isolated directory under `work/`, and tests the changed Spring endpoint against H2. It verifies a default size of 20, a maximum size of 100, stable next-page ordering, and patch applicability with Windows CRLF source. **It only builds the trusted bundled demo.** Verification artifacts remain under ignored `work/` for inspection.

The test suite covers extraction evidence, demand calculations, retrieval relevance, malformed Java, XML external-entity rejection, archive traversal and size limits, input validation, ZIP/API flows, output bundles, and rewrite exclusions. A real MCP Java SDK client also initializes the Streamable HTTP connection, discovers all seven tools, and executes the analysis-to-validation workflow. GitHub Actions runs the suite and generated-patch integration check on Java 17.

## Limits and data handling

- Java class/interface analysis plus heuristic JavaScript/TypeScript, HTML, and EJS module analysis. Web analysis is not a full AST or runtime trace; Gradle dependency extraction, Kotlin, dynamic imports, and infrastructure discovery are not implemented.
- ZIP limit: 10 MB compressed, 24 MB expanded across all entries, 4,000 entries, and 1,000 selected source files. Unrelated files are streamed past without buffering. Supported source files over 512 KB are skipped with coverage warnings. Exclude build output and large assets to stay within the aggregate archive budget.
- Only Java/web source files, Maven dependency declarations, and package.json runtime metadata are analyzed; standard test directories, configuration files, and README instructions are excluded. Submitted code is never executed.
- REST processing is request-scoped, without a database or application-level source persistence. MCP retains bounded, in-memory source/index snapshots for up to 15 minutes, with expiry checks, scheduled cleanup, and earlier eviction under budget pressure. All local MCP clients share that trusted workspace. The servlet container may spool multipart uploads temporarily. Generated patches contain the source of changed files; treat downloads accordingly.
- GitHub URLs point to current `HEAD`, which can move. The bundle includes fingerprints of analyzed source text for review.
- Binds to `127.0.0.1:8080` by default. **The REST workbench remains unauthenticated.** MCP enforces loopback access and Origin/Host checks, with optional `SCALEPATH_MCP_TOKEN` bearer authentication. This is not a multi-user service. Add authentication, isolation, quotas, and worker infrastructure before public hosting. A public source repository is not a publicly deployed service.

## Next steps

Add AST symbol resolution and endpoint/transaction traces; support service-layer pagination; collect query plans and telemetry; expand the curated corpus; introduce optional grounded LLM explanations; and create opt-in target-repository pull requests after validation.

## Web and real-time repositories

Express imports, Node/ES module imports, HTML/EJS script references, and Agora RTC/RTM SDK creation markers produce a heuristic architecture graph with file/line evidence. Socket.IO and Agora findings retrieve protocol-specific scaling guidance. Browser-only apps need no pom.xml or package.json. Bundled SDKs over 512 KB are skipped with visible coverage warnings; images and lockfiles are ignored.

Web exports add assessment and HTTP validation artifacts, without rewriting application code or adding Spring configuration. HTTP RPS does not describe concurrent sockets, room fan-out, video bitrate, or participant-minutes. These require separate workload models and protocol-specific tests. No submitted JavaScript is executed.

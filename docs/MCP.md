# Use ScalePath as an MCP server

ScalePath exposes seven tools over **Streamable HTTP at `http://127.0.0.1:8080/mcp`**, alongside the existing web workbench. The server uses Spring AI 1.1.8 and its MCP Java SDK integration, compatible with the project's Java 17 / Spring Boot 3.5 baseline. It requires no model API key: your MCP client supplies the assistant, while ScalePath supplies analysis and retrieval tools.

## Start and connect

```sh
./mvnw spring-boot:run
```

Windows:

```powershell
.\mvnw.cmd spring-boot:run
```

Keep that process running while using the tools. Stop it with Ctrl+C. You can disable the MCP transport with `SCALEPATH_MCP_ENABLED=false` and continue using the web workbench. This implementation uses Streamable HTTP, not stdio or the old `/sse` endpoint.

### Claude Code

```sh
claude mcp add --transport http scalepath http://127.0.0.1:8080/mcp
```

The equivalent project configuration is [examples/mcp/claude-code.json](../examples/mcp/claude-code.json). Merge it into your client configuration rather than replacing existing servers. This is a local endpoint; a cloud-only assistant cannot reach your computer's loopback address. Other Claude clients need native support for local Streamable HTTP or their own supported local connection mechanism.

### Cursor-compatible clients

Merge [examples/mcp/cursor.json](../examples/mcp/cursor.json) into the project's `.cursor/mcp.json`, then enable the server in the client's MCP settings. No client settings are modified automatically by ScalePath.

### VS Code

Merge [examples/mcp/vscode.json](../examples/mcp/vscode.json) into `.vscode/mcp.json`. Start the server from the MCP configuration UI and allow the relevant tools in your agent session. Client feature names and menus can vary by version.

### Optional local bearer token

Set `SCALEPATH_MCP_TOKEN` before starting ScalePath. Configure your client to send `Authorization: Bearer <the same value>` on its HTTP requests. The committed examples have no credentials; use your client's secret/input mechanism rather than committing a real token. Native CLI clients without an Origin header are supported. Browser clients must use a local same-port HTTP Origin.

The token protects `/mcp` only; it does not turn the web workbench into an authenticated multi-user service. MCP also checks the remote address, Host, and any present Origin. It rejects non-loopback clients even if `SERVER_ADDRESS` is changed. Do not expose this local single-user application through a public tunnel or reverse proxy as-is.

## Tools

| Tool | Inputs | Result |
|---|---|---|
| `analyze_repository` | `repository`: public `owner/repository`, or `demo` | Snapshot ID, expiry, file/component counts, Mermaid diagram, coverage warnings |
| `get_dependencies` | `analysisId`; optional `componentOffset`, `edgeOffset`, `limit` | Components and edges with citations; independent next offsets (`-1` means complete) |
| `search_codebase` | `analysisId`, `query`; optional `limit` | BM25-ranked snippets with file paths, line ranges, Java method/constructor symbol hints, and index coverage |
| `identify_bottlenecks` | `analysisId`; optional `offset`, `limit` | Paginated static candidates, never a claim of measured runtime bottlenecks |
| `generate_scaling_plan` | `analysisId`, `workload` | Demand scenarios, matching retrieved rules, cited recommendations, and assumptions |
| `generate_patch` | `analysisId`; optional `workload` | Inspectable unified patch, patch ID, file list, and change notes; no mutation or execution |
| `validate_patch` | `analysisId`, `patchId` | Isolated static applicability, deterministic-transform, path/collision, and rewritten-Java syntax checks |

The workload object is:

```json
{
  "dailyActiveUsers": 1000000,
  "requestsPerUserPerDay": 20,
  "peakMultiplier": 5,
  "latencyTargetMs": 500
}
```

`generate_patch` defaults to 10,000 DAU, 20 requests/user/day, 5x peak, and 500 ms when workload is omitted. Plans retain the original caveat: HTTP RPS does not model Socket.IO connections, room ownership, message fan-out, media bandwidth, or participant-minutes.

## Example workflow

Ask your assistant:

> Use ScalePath to analyze `demo`. Retrieve the collection endpoint source, identify scaling candidates, and generate a plan for 1 million daily active users at 20 requests per user per day, a peak multiplier of 5, and a 500 ms p95 target. Generate a patch and run its static validation. Explain the supporting evidence, API contract changes, and what still requires testing. Do not apply or execute the patch.

Underneath, the calls are:

```text
analyze_repository(repository="demo") -> analysisId
get_dependencies(analysisId)
search_codebase(analysisId, query="products findAll list")
identify_bottlenecks(analysisId)
generate_scaling_plan(analysisId, workload={...})
generate_patch(analysisId, workload={...}) -> patchId, patch
validate_patch(analysisId, patchId)
```

Replace `demo` with a public repository such as `Shibang-DS/Chess-` or `Shibang-DS/Face2Face-Live-Video-Calling-and-chatting`. Web stacks get architecture and protocol-specific guidance; automatic application rewrites remain limited to supported Java/JPA endpoints. MCP does not accept arbitrary local paths, shell commands, credentials, or private repository tokens. Private source ZIP upload remains a workbench feature; REST analyses do not automatically become MCP snapshots.

## Retention and output bounds

- All MCP clients share one **trusted local single-user workspace**, without tenant isolation. IDs are opaque handles, not a multi-user authorization scheme.
- Up to four analyses are retained, with an estimated 64 MiB source/index budget. New analyses can evict older ones.
- Snapshots expire 15 minutes after creation. Access checks expiry immediately; a scheduled sweep discards expired data within another minute when idle. Shutdown clears the workspace. Restarting loses all IDs.
- Source search indexes up to 6,000 overlapping 50-line windows with a 40-line stride and up to 4,000 snippet characters per window. Partial index coverage is reported. Symbol hints come from Java AST parsing; web source search remains lexical.
- Component/edge and finding pages are bounded to 100 items. Source search returns at most 20 hits. Scaling recommendations show at most 20 evidence locations per rule. Library-name lists show the first 100 entries.
- Generated patches are capped at 256K characters; at most eight are retained, owned by their analysis and expiring with it. Use the web workbench for larger exports.
- Submitted source and comments remain untrusted data. They can contain instructions or hard-coded sensitive values; ScalePath neither follows those instructions nor runs the source. MCP clients should use normal tool permissions and repository trust boundaries.

## What validation means

`STATIC_CHECKS_PASSED` means the generated full-file hunks match the exact retained source, paths stay within the virtual workspace, new files do not collide, application changes match the supported deterministic rewrite, and changed Java parses. It uses an isolated **in-memory copy**, without a subprocess, checkout, network call, compiler, or test runner. `javaSyntaxValid` is null when no Java files changed.

It does **not** establish compilation, type correctness, authorization behavior, client compatibility, load-test results, or production capacity. It does not check a live checkout that may have changed since analysis. Apply `git apply --check` locally before applying a reviewed patch, and run that repository's tests. CI separately compiles and behavior-tests only the fixed trusted catalog fixture through [verify_demo.py](../scripts/verify_demo.py).

## RAG and resume claims

MCP is the standardized tool interface. ScalePath has two lexical retrieval uses: component-rule BM25 for engineering guidance, and code BM25 with Java AST symbol hints for source evidence. This release does not add embeddings, vector similarity, Qdrant, an autonomous model, or arbitrary-repository build execution.

An accurate description is: **Built a Spring Boot MCP server exposing repository architecture analysis, AST-assisted BM25 code retrieval, evidence-backed scaling plans, deterministic patch generation, and isolated static patch validation, with real MCP-client and trusted-fixture CI tests.**

## Verification

```sh
./mvnw verify
python scripts/verify_demo.py
```

The Maven suite uses the official Java SDK client against a temporary random loopback port to initialize the connection, discover all seven tools, and execute the full workflow. It also tests invalid IDs/workloads, origin/token restrictions, snapshot eviction/expiry, traversal, collisions, patch tampering, CRLF, final newlines, and code-search evidence. Test servers stop with the test process; no persistent development server is needed.

References: [Spring AI 1.1 Streamable HTTP starter](https://docs.spring.io/spring-ai/reference/1.1/api/mcp/mcp-streamable-http-server-boot-starter-docs.html), [Spring AI compatibility](https://docs.spring.io/spring-ai/reference/1.1/getting-started.html), [MCP transport requirements](https://modelcontextprotocol.io/specification/2025-06-18/basic/transports), [Claude Code MCP setup](https://code.claude.com/docs/en/mcp), [VS Code MCP setup](https://code.visualstudio.com/docs/agent-customization/mcp-servers).

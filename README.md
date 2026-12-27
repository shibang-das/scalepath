# ScalePath

A Java 17 / Spring Boot workbench that turns a Spring repository into a source-linked architecture map, workload-based scaling plan, and reviewable changes.

Under construction through incremental commits. The first milestone is a runnable Spring Boot service; repository ingestion, analysis, retrieval, exports, UI, and tests follow.

## Development

Requires Java 17+ and Maven 3.6.3+.

```sh
mvn spring-boot:run
```

The application binds to `127.0.0.1:8080` by default. Uploaded repositories are never built or executed.

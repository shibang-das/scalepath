package dev.scalepath;

import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;
import static dev.scalepath.Models.*;

/** Local, single-user MCP workspace. IDs are opaque capabilities, not cross-user authorization. */
@Service
public class McpWorkspace {
    static final Duration TTL = Duration.ofMinutes(15);
    static final int MAX_ANALYSES = 4;
    static final long MAX_ESTIMATED_BYTES = 64L * 1024 * 1024;
    static final int MAX_PATCH_CHARS = 256 * 1024;
    public record Snapshot(String id, SourceBundle source, Architecture architecture, CodeSearch.Index index,
                           Instant expiresAt, long estimatedBytes) {}
    public record Patch(String id, String analysisId, String text, List<String> changedFiles, List<String> notes) {}
    private final LinkedHashMap<String, Snapshot> snapshots = new LinkedHashMap<>();
    private final LinkedHashMap<String, Patch> patches = new LinkedHashMap<>();
    private final Clock clock;
    public McpWorkspace() { this(Clock.systemUTC()); }
    McpWorkspace(Clock clock) { this.clock = clock; }

    public synchronized Snapshot add(SourceBundle source, Architecture architecture, CodeSearch.Index index) {
        purge();
        long bytes = index.estimatedBytes() + source.files().values().stream().mapToLong(text -> 2L * text.length()).sum();
        if (bytes > MAX_ESTIMATED_BYTES) throw new IllegalArgumentException("Repository exceeds the MCP workspace budget. Analyze a smaller source subset in the web workbench.");
        while (!snapshots.isEmpty() && (snapshots.size() >= MAX_ANALYSES || retainedBytes() + bytes > MAX_ESTIMATED_BYTES)) removeOldest();
        var immutable = new SourceBundle(source.name(), Map.copyOf(source.files()), List.copyOf(source.warnings()), Set.copyOf(source.paths()));
        var snapshot = new Snapshot(UUID.randomUUID().toString(), immutable, architecture, index, clock.instant().plus(TTL), bytes);
        snapshots.put(snapshot.id(), snapshot);
        return snapshot;
    }
    public synchronized Snapshot get(String id) {
        purge();
        var snapshot = snapshots.get(id);
        if (snapshot == null) throw new IllegalArgumentException("Unknown, expired, or evicted analysis ID. Call analyze_repository again.");
        return snapshot;
    }
    public synchronized Patch addPatch(String analysisId, BundleExporter.ChangeSet changes) {
        get(analysisId);
        if (changes.patch().length() > MAX_PATCH_CHARS) throw new IllegalArgumentException("Patch exceeds the 256K-character MCP response limit. Use the web workbench export or a smaller source subset.");
        while (patches.size() >= 8) patches.remove(patches.keySet().iterator().next());
        var patch = new Patch(UUID.randomUUID().toString(), analysisId, changes.patch(), List.copyOf(changes.files().keySet()), List.copyOf(changes.notes()));
        patches.put(patch.id(), patch);
        return patch;
    }
    public synchronized Patch patch(String analysisId, String patchId) {
        get(analysisId);
        var patch = patches.get(patchId);
        if (patch == null || !patch.analysisId().equals(analysisId)) throw new IllegalArgumentException("Unknown or evicted patch ID for this analysis. Call generate_patch again.");
        return patch;
    }
    @Scheduled(fixedDelay = 60000)
    public synchronized void purge() {
        snapshots.values().removeIf(snapshot -> !snapshot.expiresAt().isAfter(clock.instant()));
        patches.values().removeIf(patch -> !snapshots.containsKey(patch.analysisId()));
    }
    private long retainedBytes() { return snapshots.values().stream().mapToLong(Snapshot::estimatedBytes).sum(); }
    private void removeOldest() { snapshots.remove(snapshots.keySet().iterator().next()); patches.values().removeIf(p -> !snapshots.containsKey(p.analysisId())); }
    @PreDestroy public synchronized void clear() { snapshots.clear(); patches.clear(); }
}

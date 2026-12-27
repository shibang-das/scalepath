package dev.scalepath;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.scalepath.Models.*;
import static org.assertj.core.api.Assertions.*;

class WebAnalysisTest {
    @Test void mapsExpressSocketRoomsTemplatesAndBrowserScript() throws Exception {
        var source = new SourceBundle("chess-like", Map.of(
                "package.json", "{\"dependencies\":{\"express\":\"4\",\"socket.io\":\"4\"}}",
                "app.js", "const express = require('express');\nconst io = require('socket.io')(server);\nlet players = {};\napp.get('/', (req, res) => res.render('index'));",
                "views/index.ejs", "<script src='/socket.io/socket.io.js'></script><script src='/js/game.js'></script>",
                "public/js/game.js", "const socket = io(); document.querySelector('board');"), List.of());
        var report = plan(source);
        assertThat(report.architecture().components()).extracting(Component::kind).contains("client", "controller", "library");
        assertThat(report.architecture().edges()).anyMatch(e -> e.from().equals("web:app.js") && e.to().equals("web:views/index.ejs"));
        assertThat(report.architecture().edges()).anyMatch(e -> e.from().equals("web:views/index.ejs") && e.to().equals("web:public/js/game.js"));
        assertThat(report.recommendations()).extracting(Recommendation::id).contains("socketio-scale", "realtime-state", "load-validation");
        var bundle = new BundleExporter(new PaginationPatcher(), new ObjectMapper()).export(source, report);
        assertThat(bundle.patch()).doesNotContain("application-scalepath.yml", "Activate `scalepath` profile");
        assertThat(bundle.changedFiles()).allMatch(p -> p.startsWith(".scalepath/"));
    }
    @Test void mapsAgoraRtcAndRtmWithoutPackageOrPom() throws Exception {
        var source = new SourceBundle("video-like", Map.of("room.html", "<script src='js/room.js'></script>",
                "js/room.js", "const client = AgoraRTC.createClient({mode:'rtc'});\nconst rtm = AgoraRTM.createInstance(APP_ID);"), List.of());
        var report = plan(source);
        assertThat(report.architecture().components()).extracting(Component::id).contains("external:agora-rtc", "external:agora-rtm");
        assertThat(report.recommendations()).extracting(Recommendation::id).contains("media-capacity", "realtime-service");
        assertThat(report.recommendations()).filteredOn(r -> r.id().equals("realtime-service")).singleElement()
                .satisfies(r -> assertThat(r.evidence().get(0).line()).isEqualTo(2));
    }
    @Test void ignoresCommentedIntegrationsAndResolvesTypescriptImports() throws Exception {
        var source = new SourceBundle("typed", Map.of("src/app.ts", "// AgoraRTC.createClient({});\n/* require('socket.io') */\nimport { value } from './value';\nconsole.log(value);",
                "src/value.ts", "export const value: number = 1;",
                "index.html", "<!-- <script src='https://example.com/socket.io/sdk.js'></script> --><script src='src/app.ts'></script>"), List.of());
        var result = plan(source).architecture();
        assertThat(result.findings()).isEmpty();
        assertThat(result.components()).noneMatch(c -> c.kind().equals("external") || c.kind().equals("library"));
        assertThat(result.edges()).anyMatch(e -> e.from().equals("web:src/app.ts") && e.to().equals("web:src/value.ts"));
    }
    private Report plan(SourceBundle source) throws Exception {
        return new PlanningService(new ArchitectureAnalyzer(), new KnowledgeBase(new ObjectMapper())).plan(source, new Workload(10000,20,5,500));
    }
}

package com.example.sdlc.stage;

import com.example.sdlc.engine.NodeContext;
import com.example.sdlc.engine.Steps.Fatal;
import com.example.sdlc.model.Artifacts.Release;
import com.example.sdlc.model.Artifacts.Verification;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Promotes the verified tree, boots it, exercises it over HTTP, and restores the previous version on failure. */
final class Releaser {
    private final Path releases;

    Releaser(Path releases) { this.releases = releases.toAbsolutePath().normalize(); }

    Release run(NodeContext ctx) throws Exception {
        String verified = ctx.upstream("verify", Verification.class).treeHash();
        // The approval covers what was tested, so refuse if anything changed in between.
        if (!Workspace.treeHash(ctx.workspace()).equals(verified)) {
            throw new Fatal("Workspace differs from the tree that was verified and approved");
        }
        Path target = releases.resolve(ctx.scenario());
        Path backup = ctx.dir().resolve("rollback");
        boolean existed = Files.exists(target);
        Workspace.delete(backup);
        if (existed) Workspace.copy(target, backup);
        try {
            Workspace.reset(target, ctx.workspace());
            List<String> checks = smoke(ctx, target);
            if (ctx.fault("release") && ctx.invocation() == 1) {
                throw new IOException("Injected fault: post-release verification failed");
            }
            return new Release(target.toString(), verified, existed, checks);
        } catch (Exception e) {
            Workspace.delete(target);
            if (existed) Workspace.copy(backup, target);
            ctx.audit().record("ROLLBACK", ctx.spec().id(), "releaser", Map.of("scope", "release",
                    "to", existed ? "previous version" : "nothing deployed", "cause", String.valueOf(e.getMessage())));
            throw e;
        }
    }

    private static List<String> smoke(NodeContext ctx, Path target) throws Exception {
        Path logs = ctx.dir().resolve("logs");
        var build = ProcessRunner.run(List.of("./gradlew", "bootJar", "--console=plain"), target,
                logs.resolve("release-build-" + ctx.invocation() + ".log"), Duration.ofMinutes(5));
        if (build.exitCode() != 0) throw new IOException("Release build failed");
        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        String key = UUID.randomUUID().toString();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process app = ProcessRunner.start(List.of(java, "-jar", "build/libs/url-shortener.jar"), target,
                logs.resolve("smoke-" + ctx.invocation() + ".log"),
                Map.of("SERVER_PORT", "" + port, "SERVER_ADDRESS", "127.0.0.1", "SHORTENER_API_KEY", key,
                        "SHORTENER_BASE_URL", "http://127.0.0.1:" + port));
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            URI root = URI.create("http://127.0.0.1:" + port);
            List<String> ok = new ArrayList<>();
            awaitHealthy(http, root, app);
            ok.add("health is UP");
            HttpRequest create = HttpRequest.newBuilder(root.resolve("/api/links")).timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json").header("X-Api-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"url\":\"https://example.com/smoke\"}")).build();
            var created = http.send(create, HttpResponse.BodyHandlers.ofString());
            expect(created.statusCode() == 201, "create returned " + created.statusCode());
            ok.add("create returns 201");
            URI location = root.resolve(created.headers().firstValue("Location").orElseThrow());
            var redirect = http.send(HttpRequest.newBuilder(location).timeout(Duration.ofSeconds(5)).build(),
                    HttpResponse.BodyHandlers.discarding());
            expect(redirect.statusCode() == 302 && redirect.headers().firstValue("Location").orElse("")
                    .equals("https://example.com/smoke"), "redirect returned " + redirect.statusCode());
            ok.add("redirect returns 302 to the original URL");
            return ok;
        } finally {
            ProcessRunner.kill(app);
        }
    }

    private static void awaitHealthy(HttpClient http, URI root, Process app) throws Exception {
        for (int i = 0; i < 120; i++) {
            if (!app.isAlive()) throw new IOException("Released service exited during startup");
            try {
                var r = http.send(HttpRequest.newBuilder(root.resolve("/actuator/health")).timeout(Duration.ofSeconds(2)).build(),
                        HttpResponse.BodyHandlers.discarding());
                if (r.statusCode() == 200) return;
            } catch (IOException notUpYet) {
                // Expected until the port opens.
            }
            Thread.sleep(500);
        }
        throw new IOException("Released service never became healthy");
    }

    private static void expect(boolean ok, String message) throws IOException {
        if (!ok) throw new IOException("Smoke test: " + message);
    }
}

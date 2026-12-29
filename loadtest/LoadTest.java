import java.io.File;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Measures redirects with the link cache on and off, and checks that no click is lost under load.
 * Usage: java loadtest/LoadTest.java url-shortener/build/libs/url-shortener.jar
 *
 * <p>Client and server share one machine, so compare the rows with each other rather than with production. It fails
 * on errors or lost clicks, never on speed, because shared CI machines are too noisy for that.
 */
public class LoadTest {
    static final int CLIENTS = 32;
    static final int LINKS = 50;
    static final Duration WARM_UP = Duration.ofSeconds(4);
    static final Duration MEASURE = Duration.ofSeconds(8);
    static final String KEY = "load-test-key";

    record Result(double perSecond, double p50, double p95, double p99, int errors, long served, long counted) {}

    public static void main(String[] args) throws Exception {
        String db = System.getenv().getOrDefault("SHORTENER_DB_URL", "jdbc:h2:mem").split(":")[1];
        System.out.println("| Database | Cache | Redirects/s | p50 ms | p95 ms | p99 ms | Errors | Clicks counted |");
        System.out.println("|---|---|---|---|---|---|---|---|");
        boolean ok = true;
        // Alternating the order keeps a machine that speeds up or slows down from favouring one setting.
        for (String ttl : List.of("30s", "0s", "0s", "30s")) {
            Result r = run(args[0], ttl);
            System.out.printf("| %s | %s | %.0f | %.1f | %.1f | %.1f | %d | %d of %d |%n", db, ttl.equals("0s") ? "off" : "on",
                    r.perSecond, r.p50, r.p95, r.p99, r.errors, r.counted, r.served);
            ok &= r.errors == 0 && r.counted == r.served;
        }
        if (!ok) {
            System.err.println("FAILED: errors or lost clicks");
            System.exit(1);
        }
    }

    static Result run(String jar, String ttl) throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        ProcessBuilder pb = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar", jar)
                .redirectErrorStream(true).redirectOutput(new File("/dev/null"));
        pb.environment().put("SERVER_PORT", "" + port);
        pb.environment().put("SERVER_ADDRESS", "127.0.0.1");
        pb.environment().put("SHORTENER_API_KEY", KEY);
        pb.environment().put("SHORTENER_CACHE_TTL", ttl);
        Process app = pb.start();
        URI root = URI.create("http://127.0.0.1:" + port);
        try (HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            awaitHealthy(http, root, app);
            List<URI> links = new ArrayList<>();
            for (int i = 0; i < LINKS; i++) links.add(create(http, root, i));

            List<long[]> warm = drive(http, links, WARM_UP);
            long start = System.nanoTime();
            List<long[]> measured = drive(http, links, MEASURE);
            double seconds = (System.nanoTime() - start) / 1e9;

            long[] times = measured.stream().flatMapToLong(Arrays::stream).filter(t -> t >= 0).sorted().toArray();
            long served = times.length + warm.stream().flatMapToLong(Arrays::stream).filter(t -> t >= 0).count();
            int errors = (int) (measured.stream().mapToLong(a -> a.length).sum() + warm.stream().mapToLong(a -> a.length).sum() - served);
            long counted = 0;
            for (URI link : links) counted += total(http, root, link);
            return new Result(times.length / seconds, at(times, .50), at(times, .95), at(times, .99), errors, served, counted);
        } finally {
            app.destroy();
            app.waitFor();
        }
    }

    /** Each client sends its next request when the last one finishes. Returns nanoseconds, or -1 for an error. */
    static List<long[]> drive(HttpClient http, List<URI> links, Duration length) throws Exception {
        long end = System.nanoTime() + length.toNanos();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<long[]>> clients = new ArrayList<>();
            for (int c = 0; c < CLIENTS; c++) {
                clients.add(pool.submit(() -> {
                    List<Long> times = new ArrayList<>();
                    while (System.nanoTime() < end) {
                        URI link = links.get(ThreadLocalRandom.current().nextInt(links.size()));
                        long t = System.nanoTime();
                        int status;
                        try {
                            status = http.send(HttpRequest.newBuilder(link).timeout(Duration.ofSeconds(10)).build(), BodyHandlers.discarding()).statusCode();
                        } catch (java.io.IOException e) {
                            status = 0;
                        }
                        times.add(status == 302 ? System.nanoTime() - t : -1);
                    }
                    return times.stream().mapToLong(Long::longValue).toArray();
                }));
            }
            List<long[]> all = new ArrayList<>();
            for (var c : clients) all.add(c.get());
            return all;
        }
    }

    static URI create(HttpClient http, URI root, int i) throws Exception {
        var r = http.send(HttpRequest.newBuilder(root.resolve("/api/links")).header("X-Api-Key", KEY).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"url\":\"https://example.com/" + i + "\"}")).build(), BodyHandlers.ofString());
        if (r.statusCode() != 201) throw new IllegalStateException("create returned " + r.statusCode());
        return root.resolve(URI.create(r.headers().firstValue("Location").orElseThrow()).getPath());
    }

    static long total(HttpClient http, URI root, URI link) throws Exception {
        var r = http.send(HttpRequest.newBuilder(root.resolve("/api/links" + link.getPath() + "/stats")).header("X-Api-Key", KEY).build(), BodyHandlers.ofString());
        Matcher m = Pattern.compile("\"total\\w*\"\\s*:\\s*(\\d+)").matcher(r.body());
        if (!m.find()) throw new IllegalStateException("no total in " + r.body());
        return Long.parseLong(m.group(1));
    }

    static double at(long[] sorted, double q) { return sorted.length == 0 ? 0 : sorted[(int) (q * (sorted.length - 1))] / 1e6; }

    static void awaitHealthy(HttpClient http, URI root, Process app) throws Exception {
        for (int i = 0; i < 120 && app.isAlive(); i++) {
            try {
                if (http.send(HttpRequest.newBuilder(root.resolve("/actuator/health")).build(), BodyHandlers.discarding()).statusCode() == 200) return;
            } catch (java.io.IOException notUpYet) {
                // Expected until the port opens.
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("The service did not start");
    }
}

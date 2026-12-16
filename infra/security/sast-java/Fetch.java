// Download one file, check its pinned SHA-256 and only then keep it (task X6e).
//
// usage: java Fetch.java <sha256> <destination> <url> [<mirror url> ...]
//
// The JDK is the only tool the base image has (no curl, no wget). Every URL is tried in order, up to
// FETCH_ATTEMPTS rounds over the whole list, with a growing pause between rounds. HTTP 429, 5xx, timeouts and
// network errors are retried; so is a 200 with the wrong bytes (a rate-limit page), which fails the digest
// check and moves on to the next mirror. Bytes that do not match the digest are never kept. When nothing
// matches, the error names every URL tried.
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Set;

public class Fetch {
    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: java Fetch.java <sha256> <destination> <url> [<mirror url> ...]");
            System.exit(2);
        }
        String expected = args[0].toLowerCase();
        Path dest = Path.of(args[1]);
        Path part = Path.of(args[1] + ".part");
        int attempts = Integer.parseInt(System.getenv().getOrDefault("FETCH_ATTEMPTS", "4"));
        long pause = Long.parseLong(System.getenv().getOrDefault("FETCH_PAUSE", "5"));
        Set<String> tried = new LinkedHashSet<>();
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(20))
                .build();
        for (int round = 1; round <= attempts; round++) {
            for (int i = 2; i < args.length; i++) {
                String url = args[i];
                tried.add(url);
                try {
                    if (!url.startsWith("https://")) {
                        throw new IllegalArgumentException("not https");
                    }
                    HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(300)).GET().build();
                    HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
                    try (InputStream body = response.body()) {
                        if (response.statusCode() != 200) {
                            throw new IllegalStateException("HTTP " + response.statusCode());
                        }
                        MessageDigest digest = MessageDigest.getInstance("SHA-256");
                        try (var out = Files.newOutputStream(part)) {
                            byte[] buffer = new byte[65536];
                            for (int n; (n = body.read(buffer)) > 0; ) {
                                digest.update(buffer, 0, n);
                                out.write(buffer, 0, n);
                            }
                        }
                        String actual = HexFormat.of().formatHex(digest.digest());
                        if (!actual.equals(expected)) {
                            throw new IllegalStateException("sha256:" + actual + " instead of sha256:" + expected);
                        }
                    }
                    Files.move(part, dest, StandardCopyOption.REPLACE_EXISTING);
                    System.out.println("fetch: " + url + " ok (round " + round + ")");
                    return;
                } catch (Exception e) {
                    System.err.println("fetch: " + url + " failed (round " + round + "): " + e);
                    Files.deleteIfExists(part);
                }
            }
            if (round < attempts) {
                Thread.sleep(pause * round * 1000);
            }
        }
        System.err.println("fetch: FAIL, no URL gave sha256:" + expected + " after " + attempts
                + " rounds. URLs tried: " + String.join(" ", tried));
        System.exit(1);
    }
}

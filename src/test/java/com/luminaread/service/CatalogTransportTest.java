package com.luminaread.service;

import com.luminaread.service.catalog.BookDownloader;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CatalogTransportTest {
    @TempDir Path home;

    @Test void catalogPermissionKeepsItsOrigin() throws Exception {
        var catalogServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var otherServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var otherRequests = new AtomicInteger();
        String catalogUrl = "http://127.0.0.1:" + catalogServer.getAddress().getPort();
        String otherUrl = "http://127.0.0.1:" + otherServer.getAddress().getPort();
        catalogServer.createContext("/feed", exchange -> {
            byte[] body = """
                    <feed xmlns="http://www.w3.org/2005/Atom"><entry>
                    <title>Example</title>
                    <link rel="http://opds-spec.org/acquisition" type="text/plain" href="%s/book.txt" />
                    </entry></feed>
                    """.formatted(otherUrl).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        catalogServer.createContext("/next", exchange -> redirect(exchange, otherUrl + "/book.txt"));
        otherServer.createContext("/book.txt", exchange -> {
            otherRequests.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        catalogServer.start();
        otherServer.start();
        try {
            var catalog = new OnlineCatalogService();
            assertThrows(IllegalStateException.class, () -> catalog.fetchOpdsFeed(catalogUrl + "/feed", "Public"));
            var item = catalog.browseCustomOpds(catalogUrl + "/feed", "").get(0);
            assertTrue(PublicHttp.sameOrigin(URI.create(catalogUrl), item.getLocalOrigin()));
            String bookUrl = item.getDownloadLinks().get("TXT");
            assertEquals(otherUrl + "/book.txt", bookUrl);
            var task = catalog.createLibraryDownload("Example", "TXT", bookUrl, item.getLocalOrigin());
            assertThrows(IOException.class, () -> catalog.downloadBookFileWithTask(task, home, null));
            assertThrows(IllegalStateException.class, () -> catalog.browseCustomOpds(catalogUrl + "/next", ""));
            assertEquals(0, otherRequests.get());
        } finally {
            catalogServer.stop(0);
            otherServer.stop(0);
        }
    }

    @Test void secureRedirectChainStopsBeforeAPlainHttpHop() throws Exception {
        SSLContext tls = localTls();
        var bind = new InetSocketAddress("127.0.0.1", 0);
        var https = HttpsServer.create(bind, 0);
        var http = HttpServer.create(bind, 0);
        var secureHops = new AtomicInteger();
        var plainRequests = new AtomicInteger();
        https.setHttpsConfigurator(new HttpsConfigurator(tls));
        https.createContext("/start", exchange -> redirect(exchange, "/next"));
        https.createContext("/next", exchange -> {
            secureHops.incrementAndGet();
            redirect(exchange, "http://127.0.0.1:" + http.getAddress().getPort() + "/end");
        });
        http.createContext("/end", exchange -> {
            plainRequests.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        var client = HttpClient.newBuilder().sslContext(tls).followRedirects(HttpClient.Redirect.NORMAL).build();
        var catalog = new OnlineCatalogService(null, null, client);
        var downloads = new BookDownloader(client, null);
        https.start();
        http.start();
        try {
            String url = "https://127.0.0.1:" + https.getAddress().getPort() + "/start";
            var feed = assertThrows(IllegalStateException.class, () -> catalog.browseCustomOpds(url, ""));
            assertTrue(feed.getCause().getMessage().contains("302"));
            var book = assertThrows(IllegalStateException.class,
                    () -> downloads.downloadBookFile(url, "example", "TXT", home, null));
            assertTrue(book.getMessage().contains("302"));
            assertEquals(2, secureHops.get());
            assertEquals(0, plainRequests.get());
        } finally {
            https.stop(0);
            http.stop(0);
        }
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().set("Location", location);
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    private SSLContext localTls() throws Exception {
        Path keys = home.resolve("loopback.p12");
        String password = java.util.UUID.randomUUID().toString();
        var keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "loopback", "-keyalg", "EC", "-dname", "CN=localhost",
                "-ext", "SAN=ip:127.0.0.1", "-keystore", keys.toString(), "-storetype", "PKCS12",
                "-storepass", password, "-validity", "2").redirectErrorStream(true).start();
        try {
            assertTrue(keytool.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, keytool.exitValue(), new String(keytool.getInputStream().readAllBytes()));
        } finally {
            keytool.destroyForcibly();
        }
        var store = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(keys)) { store.load(in, password.toCharArray()); }
        var keyManager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManager.init(store, password.toCharArray());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(keyManager.getKeyManagers(), trust.getTrustManagers(), null);
        return tls;
    }
}

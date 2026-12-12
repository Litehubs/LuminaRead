package com.luminaread.service;

import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SchemePortResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.DefaultHttpClientConnectionOperator;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.client5.http.io.HttpClientConnectionOperator;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.Timeout;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Performs direct GET requests, validating and pinning the destination of every hop. */
public final class PublicHttp {
    private static final Duration DEFAULT_DEADLINE = Duration.ofSeconds(30);
    private static final int MAX_REDIRECTS = 4;
    private static final int MAX_CONNECTIONS = 12;
    private static final Set<String> REQUEST_HEADERS = Set.of("accept", "accept-encoding", "accept-language", "user-agent");
    private static final CloseableHttpClient CLIENT = directClient();
    private static final java.util.concurrent.ExecutorService REQUESTS =
            Executors.newFixedThreadPool(MAX_CONNECTIONS, task -> {
                var thread = new Thread(task, "LuminaRead-ProtectedRequest");
                thread.setDaemon(true);
                return thread;
            });

    private final ImageUrlPolicy addresses;

    public PublicHttp() {
        this(InetAddress::getAllByName);
    }

    PublicHttp(ImageUrlPolicy.Resolver resolver) {
        this.addresses = new ImageUrlPolicy(resolver, false);
    }

    /** Returns the origin of a URL explicitly pointing to a local destination, or null. */
    public static URI localOrigin(URI address) {
        return ImageUrlPolicy.localOrigin(address);
    }

    public static boolean sameOrigin(URI first, URI second) {
        return ImageUrlPolicy.sameOrigin(first, second);
    }

    /**
     * The request deadline covers address resolution, redirects and response headers.
     * Callers own the streaming response and can cancel the body when their transfer limit is reached.
     */
    public Response get(HttpRequest request, URI localOrigin) throws IOException, InterruptedException {
        if (!"GET".equals(request.method()) || request.bodyPublisher().isPresent()) {
            throw new IllegalArgumentException("Поддерживаются только GET-запросы без тела");
        }
        if (Thread.interrupted()) throw new InterruptedException("Запрос прерван");
        URI allowed = localOrigin(localOrigin);
        var exchange = new Exchange();
        long timeoutMillis = Math.max(1, request.timeout().orElse(DEFAULT_DEADLINE).toMillis());
        var pending = REQUESTS.submit(() -> follow(request.uri(), allowed, request.headers(), exchange));
        try {
            return pending.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            exchange.cancel();
            pending.cancel(true);
            throw ex;
        } catch (TimeoutException ex) {
            exchange.cancel();
            pending.cancel(true);
            throw new HttpTimeoutException("Сервер не завершил запрос вовремя.");
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof IOException error) throw error;
            if (ex.getCause() instanceof InterruptedException interrupted) throw interrupted;
            throw new IOException("Не удалось получить ответ сервера.", ex.getCause());
        }
    }

    private Response follow(URI address, URI localOrigin, HttpHeaders headers, Exchange exchange)
            throws IOException, InterruptedException {
        for (int redirects = 0; ; redirects++) {
            if (!sameOrigin(address, localOrigin)) localOrigin = null;
            var approved = addresses.check(address, localOrigin, false);
            var response = connect(address, approved, headers, exchange);
            if (!isRedirect(response.statusCode())) return response;

            try (response) {
                if (redirects == MAX_REDIRECTS) throw new IOException("Слишком много перенаправлений.");
                address = ImageUrlPolicy.redirect(address, response.headers().firstValue("location").orElse(null));
            }
        }
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static Response connect(URI address, InetAddress[] approved, HttpHeaders headers, Exchange exchange)
            throws IOException, InterruptedException {
        for (int i = 0; i < approved.length; i++) {
            var request = new HttpGet(address.toASCIIString());
            headers.map().forEach((name, values) -> {
                String lower = name.toLowerCase(Locale.ROOT);
                if (REQUEST_HEADERS.contains(lower)) {
                    values.forEach(value -> request.addHeader(name, value));
                }
            });
            exchange.activate(request);
            // The address is pinned while the URI hostname remains the Host and TLS identity.
            var pinned = new HttpHost(address.getScheme(), approved[i], address.getHost(), address.getPort());
            CloseableHttpResponse response;
            try {
                response = CloseableHttpResponse.adapt(CLIENT.executeOpen(pinned, request, null));
            } catch (ConnectException | ConnectTimeoutException ex) {
                if (i == approved.length - 1) throw ex;
                continue;
            }
            try {
                return new Response(address, request, response);
            } catch (IOException | RuntimeException ex) {
                request.cancel();
                response.close(CloseMode.IMMEDIATE);
                throw ex;
            }
        }
        throw new IOException("Не удалось подключиться к серверу.");
    }

    private static CloseableHttpClient directClient() {
        var connections = new PoolingHttpClientConnectionManagerBuilder() {
            @Override
            protected HttpClientConnectionOperator createConnectionOperator(SchemePortResolver ports,
                                                                            DnsResolver dns, TlsSocketStrategy tls) {
                // Channel sockets bypass the JVM's SOCKS proxy and unblock on thread interruption.
                return new DefaultHttpClientConnectionOperator(proxy -> SocketChannel.open().socket(),
                        ports, dns, scheme -> "https".equals(scheme) ? tls : null);
            }
        };
        return HttpClients.custom()
                .setRoutePlanner(new DefaultRoutePlanner(null))
                .setConnectionManager(connections
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(Timeout.ofSeconds(8))
                                .setSocketTimeout(Timeout.ofSeconds(30))
                                .build())
                        .setMaxConnTotal(MAX_CONNECTIONS)
                        .build())
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectionRequestTimeout(Timeout.ofSeconds(8))
                        .setAuthenticationEnabled(false)
                        .setProtocolUpgradeEnabled(false)
                        .build())
                .disableRedirectHandling()
                .disableCookieManagement()
                .disableAutomaticRetries()
                .disableContentCompression()
                .build();
    }

    private static final class Exchange {
        private volatile boolean cancelled;
        private volatile HttpGet current;

        void activate(HttpGet request) throws InterruptedException {
            current = request;
            if (cancelled) {
                request.cancel();
                throw new InterruptedException("Запрос прерван");
            }
        }

        void cancel() {
            cancelled = true;
            var request = current;
            if (request != null) request.cancel();
        }
    }

    public static final class Response implements AutoCloseable {
        private final URI uri;
        private final HttpGet request;
        private final CloseableHttpResponse response;
        private final HttpHeaders headers;
        private final InputStream body;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Response(URI uri, HttpGet request, CloseableHttpResponse response) throws IOException {
            this.uri = uri;
            this.request = request;
            this.response = response;
            var values = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
            for (var header : response.getHeaders()) {
                values.computeIfAbsent(header.getName(), name -> new ArrayList<>()).add(header.getValue());
            }
            headers = HttpHeaders.of(values, (name, value) -> true);
            var entity = response.getEntity();
            body = new FilterInputStream(entity == null ? InputStream.nullInputStream() : entity.getContent()) {
                @Override public void close() throws IOException {
                    Response.this.close();
                }
            };
        }

        public int statusCode() { return response.getCode(); }
        public URI uri() { return uri; }
        public HttpHeaders headers() { return headers; }
        public InputStream body() { return body; }

        public void cancel() {
            request.cancel();
        }

        @Override public void close() {
            if (closed.compareAndSet(false, true)) {
                // Closing gracefully can drain an unread entity.
                cancel();
                response.close(CloseMode.IMMEDIATE);
            }
        }
    }
}

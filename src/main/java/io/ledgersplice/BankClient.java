package io.ledgersplice;

import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.Flow.Subscription;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class BankClient implements AutoCloseable {
    static final class Failure extends RuntimeException {
        final boolean retry;
        final Duration retryAfter;
        final boolean throttle;
        Failure(String reason, boolean retry, Duration delay) {
            this(reason,retry,delay,false);
        }
        Failure(String reason, boolean retry, Duration delay, boolean throttle) {
            super(reason);
            this.throttle = throttle;
            this.retry = retry;
            this.retryAfter = delay;
        }
    }
    private final URI base;
    private final String token;
    private final Duration timeout;
    private final HttpClient http;
    private final MeterRegistry metrics;

    BankClient(@Value("${bank.base-url:}") String url, @Value("${bank.token:}") String token,
               @Value("${bank.timeout-seconds:10}") int seconds, MeterRegistry metrics) {
        this.base = url.isBlank() ? null : URI.create(url.endsWith("/") ? url : url + "/");
        if (base != null) {
            boolean local = "http".equals(base.getScheme()) && List.of("localhost","127.0.0.1","[::1]").contains(base.getHost() == null ? "" : base.getHost()) && token.isEmpty();
            if ((!local && !"https".equals(base.getScheme())) || base.getHost() == null || base.getUserInfo() != null
                    || base.getRawQuery() != null || base.getFragment() != null) throw new IllegalArgumentException("Invalid bank origin");
        }
        this.token = token;
        this.metrics = metrics;
        this.timeout = Duration.ofSeconds(seconds);
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }
    boolean enabled() { return base != null; }

    byte[] fetch(String id, int limit) throws InterruptedException {
        if (!Manifest.IDENTIFIER.matcher(id).matches()) throw new IllegalArgumentException("Invalid delivery ID");
        var request = HttpRequest.newBuilder(base.resolve("statements/" + id + "/bank.csv")).GET().timeout(timeout);
        if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
        var start = io.micrometer.core.instrument.Timer.start(metrics);
        var pending = http.sendAsync(request.build(), info -> new BoundedBody(limit));
        String outcome = "error";
        try {
            var reply = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            int status = reply.statusCode();
            if (status == 200) {
                outcome = "success";
                return reply.body();
            }
            boolean retry = status == 404 || status == 408 || status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
            throw new Failure("Bank HTTP " + status, retry, delay(reply.headers().firstValue("Retry-After").orElse("")),status == 429);
        } catch (TimeoutException timeoutError) {
            throw new Failure("Bank request timed out", true, Duration.ZERO);
        } catch (ExecutionException error) {
            for (Throwable t = error; t != null; t = t.getCause()) {
                if (t instanceof Failure bounded) throw bounded;
            }
            throw new Failure("Bank transport failure", true, Duration.ZERO);
        } finally {
            pending.cancel(true);
            start.stop(metrics.timer("ledger.bank.request", "outcome", outcome));
        }
    }

    static Duration delay(String value) {
        try {
            long seconds = Long.parseLong(value);
            return Duration.ofSeconds(Math.max(0, seconds));
        } catch (NumberFormatException ignored) {
            try {
                Instant date = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                return Duration.ofSeconds(Math.max(0, date.getEpochSecond() - Instant.now().getEpochSecond()));
            } catch (DateTimeException invalid) { return Duration.ZERO; }
        }
    }
    @Override public void close() { http.shutdownNow(); }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private long remaining;
        private Subscription subscription;
        BoundedBody(int limit) { remaining = limit; }
        public CompletionStage<byte[]> getBody() { return delegate.getBody(); }
        public void onSubscribe(Subscription s) { subscription = s; delegate.onSubscribe(s); }
        public void onNext(List<ByteBuffer> chunks) {
            for (ByteBuffer chunk : chunks) remaining -= chunk.remaining();
            if (remaining < 0) {
                subscription.cancel();
                delegate.onError(new Failure("Bank statement exceeds size limit", false, Duration.ZERO));
            } else delegate.onNext(chunks);
        }
        public void onError(Throwable t) { delegate.onError(t); }
        public void onComplete() { delegate.onComplete(); }
    }
}

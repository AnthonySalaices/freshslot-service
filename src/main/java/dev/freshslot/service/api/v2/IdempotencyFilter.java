package dev.freshslot.service.api.v2;

import dev.freshslot.service.application.v2.IdempotencyService;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.ErrorCode;
import dev.freshslot.service.time.RequestClock;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The Idempotency-Key wrapper around the four keyed POSTs of R-12e — a
 * servlet filter, so the stored response is the EXACT bytes the first
 * execution produced and a replay never re-serializes anything (byte
 * fidelity survives any mapper change). Order per §4.9: key-format 400
 * before anything → G16 claim in its own transaction → execute →
 * COMPLETE (2xx/4xx) or DELETE (5xx, never stored). Without the header the
 * request passes through untouched.
 *
 * <p>Runs at the lowest filter precedence — after Boot's
 * {@code RequestContextFilter} — so {@link RequestClock} sees the request's
 * {@code X-Test-Clock} header for the TTL instants.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";

    /** R-12e: POST /v2/reservations, /v2/holds, /v2/holds/{id}/confirm, /v2/waitlist. */
    private static final Set<String> KEYED_PATHS = Set.of(
            "/v2/reservations", "/v2/holds", "/v2/waitlist");
    private static final Pattern CONFIRM_PATH = Pattern.compile("/v2/holds/[^/]+/confirm");

    private final IdempotencyService idempotency;
    private final RequestClock clock;

    public IdempotencyFilter(IdempotencyService idempotency, RequestClock clock) {
        this.idempotency = idempotency;
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI();
        return !KEYED_PATHS.contains(path) && !CONFIRM_PATH.matcher(path).matches();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String key = request.getHeader(HEADER);
        if (key == null) {
            chain.doFilter(request, response); // no header: POSTs behave as today
            return;
        }
        if (!IdempotencyService.validKey(key)) {
            writeError(response, ErrorCode.VALIDATION_ERROR,
                    HEADER + " must match [A-Za-z0-9_-]{1,64}");
            return;
        }
        Instant now;
        try {
            now = clock.now();
        } catch (DomainException badTestClock) {
            writeError(response, badTestClock.code(), badTestClock.getMessage());
            return;
        }

        // The body is consumed here for the hash, then replayed downstream.
        byte[] body = request.getInputStream().readAllBytes();
        String route = request.getRequestURI(); // DR-5: the CONCRETE path is the scope

        IdempotencyService.Outcome outcome =
                idempotency.claim(route, key, IdempotencyService.bodyHash(body), now);
        if (outcome instanceof IdempotencyService.Outcome.Replay replay) {
            response.setStatus(replay.statusCode());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getOutputStream().write(replay.body()); // verbatim, zero side effects
            return;
        }
        if (outcome instanceof IdempotencyService.Outcome.Conflict) {
            writeError(response, ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Idempotency key is in flight or was used with a different request");
            return;
        }

        ContentCachingResponseWrapper captured = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(new ReplayableBodyRequest(request, body), captured);
        } catch (Exception executionFailed) {
            idempotency.abandon(route, key); // 5xx-shaped: never stored
            throw executionFailed;
        }
        int status = captured.getStatus();
        if (status >= 200 && status < 500) {
            idempotency.complete(route, key, status, captured.getContentAsByteArray());
        } else {
            idempotency.abandon(route, key);
        }
        captured.copyBodyToResponse();
    }

    /** The house error envelope, written by hand — filters run outside the advice chain. */
    private static void writeError(HttpServletResponse response, ErrorCode code, String message)
            throws IOException {
        response.setStatus(code.httpStatus());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":{\"code\":\"" + code.name()
                + "\",\"message\":\"" + message.replace("\"", "\\\"") + "\"}}");
    }

    /** Hands the already-read body bytes back to the MVC stack. */
    private static final class ReplayableBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        private ReplayableBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream bytes = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return bytes.read();
                }

                @Override
                public boolean isFinished() {
                    return bytes.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("Synchronous replay only");
                }
            };
        }
    }
}

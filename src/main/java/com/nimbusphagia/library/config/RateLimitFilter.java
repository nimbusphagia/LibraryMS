package com.nimbusphagia.library.config;

import com.nimbusphagia.library.exception.ErrorCodes;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Caps each client address per minute: every request, the writes among them and the demo
 * sign-ins, which each open a session. The counts live in memory and start over every minute.
 */
class RateLimitFilter extends OncePerRequestFilter {
  private static final long WINDOW_MILLIS = 60_000;

  private final Clock clock;
  private final int requestsPerMinute;
  private final int writesPerMinute;
  private final int demoEntriesPerMinute;

  private final Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();
  private volatile long window = -1;

  RateLimitFilter(
      Clock clock, int requestsPerMinute, int writesPerMinute, int demoEntriesPerMinute) {
    this.clock = clock;
    this.requestsPerMinute = requestsPerMinute;
    this.writesPerMinute = writesPerMinute;
    this.demoEntriesPerMinute = demoEntriesPerMinute;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    long now = clock.millis();
    startWindow(now / WINDOW_MILLIS);

    // Behind the proxies the real address comes from X-Forwarded-For (forward-headers-strategy)
    String client = request.getRemoteAddr();
    String method = request.getMethod();
    boolean write = !method.equals("GET") && !method.equals("HEAD") && !method.equals("OPTIONS");
    boolean demoEntry =
        method.equals("POST") && request.getRequestURI().equals("/api/auth/demo");

    if (exceeds(client, "all", requestsPerMinute)
        || (write && exceeds(client, "write", writesPerMinute))
        || (demoEntry && exceeds(client, "demo", demoEntriesPerMinute))) {
      long retryAfter = (WINDOW_MILLIS - now % WINDOW_MILLIS + 999) / 1000;
      response.setHeader("Retry-After", String.valueOf(retryAfter));
      SecurityConfig.writeProblem(
          request,
          response,
          HttpStatus.TOO_MANY_REQUESTS,
          ErrorCodes.RATE_LIMITED,
          "Too many requests, try again in a moment");
      return;
    }
    chain.doFilter(request, response);
  }

  private void startWindow(long current) {
    if (current != window) {
      synchronized (this) {
        if (current != window) {
          counts.clear();
          window = current;
        }
      }
    }
  }

  private boolean exceeds(String client, String bucket, int limit) {
    return counts.computeIfAbsent(client + " " + bucket, k -> new AtomicInteger()).incrementAndGet()
        > limit;
  }
}

package com.nimbusphagia.library.config;

import com.nimbusphagia.library.exception.ErrorCodes;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * In the public demo every visitor shares one account, so what would lock the others out or leave
 * the demo without its data is refused: signing in, accounts, institutions and libraries.
 */
class DemoModeFilter extends OncePerRequestFilter {
  private static final Set<String> WRITES = Set.of("POST", "PUT", "PATCH", "DELETE");
  private static final List<String> BLOCKED =
      List.of(
          "POST /api/auth/login",
          "POST /api/auth/register",
          "POST /api/auth/password",
          "WRITE /api/accounts/**",
          // The institutions themselves; their catalog and visitors live under the same path
          "POST /api/institutions",
          "PUT /api/institutions/*",
          "PATCH /api/institutions/*/deactivate",
          "PATCH /api/institutions/*/activate",
          "POST /api/institutions/*/libraries",
          "PATCH /api/libraries/*/deactivate",
          "PATCH /api/libraries/*/activate");

  private final AntPathMatcher matcher = new AntPathMatcher();

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (isBlocked(request.getMethod(), request.getRequestURI())) {
      SecurityConfig.writeProblem(
          request,
          response,
          HttpStatus.FORBIDDEN,
          ErrorCodes.DEMO_RESTRICTED,
          "Not available in the demo");
      return;
    }
    chain.doFilter(request, response);
  }

  private boolean isBlocked(String method, String path) {
    for (String rule : BLOCKED) {
      String[] parts = rule.split(" ", 2);
      boolean methodMatches =
          parts[0].equals("WRITE") ? WRITES.contains(method) : parts[0].equals(method);
      if (methodMatches && matcher.match(parts[1], path)) {
        return true;
      }
    }
    return false;
  }
}

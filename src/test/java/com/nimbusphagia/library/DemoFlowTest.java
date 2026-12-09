package com.nimbusphagia.library;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import jakarta.servlet.http.Cookie;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

// Real XSRF-TOKEN cookies instead of csrf(), for the same reason as AuthFlowTest
@TestPropertySource(
    properties = {
      "app.demo.enabled=true",
      "app.demo.username=librarian",
      "app.demo.rate-limit.entries=3"
    })
class DemoFlowTest extends IntegrationTestBase {

  // The rate limit counts per address, so each test comes from its own
  private static final AtomicInteger ADDRESSES = new AtomicInteger();
  private String address;

  @BeforeEach
  void newAddress() {
    address = "10.0.0." + ADDRESSES.incrementAndGet();
  }

  private RequestPostProcessor fromClient() {
    return (MockHttpServletRequest request) -> {
      request.setRemoteAddr(address);
      return request;
    };
  }

  private String anonymousCsrfToken() throws Exception {
    return mockMvc
        .perform(get("/api/auth/me").with(fromClient()))
        .andReturn()
        .getResponse()
        .getCookie("XSRF-TOKEN")
        .getValue();
  }

  private MockHttpServletRequestBuilder withToken(MockHttpServletRequestBuilder request)
      throws Exception {
    String token = anonymousCsrfToken();
    return request
        .with(fromClient())
        .cookie(new Cookie("XSRF-TOKEN", token))
        .header("X-XSRF-TOKEN", token);
  }

  @Test
  void demoEntrySignsInAsTheDemoAccount() throws Exception {
    Cookie session =
        mockMvc
            .perform(withToken(post("/api/auth/demo")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.username").value("librarian"))
            .andExpect(jsonPath("$.demo").value(true))
            .andReturn()
            .getResponse()
            .getCookie("SESSION");

    mockMvc
        .perform(get("/api/auth/me").with(fromClient()).cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.username").value("librarian"))
        .andExpect(jsonPath("$.demo").value(true));
  }

  @Test
  void demoEntryIsUnavailableWhileTheDemoAccountIsMissingOrInactive() throws Exception {
    jdbc.update("UPDATE account SET active = false WHERE username = 'librarian'");
    mockMvc
        .perform(withToken(post("/api/auth/demo")))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("DEMO_UNAVAILABLE"));

    jdbc.update("DELETE FROM account WHERE username = 'librarian'");
    mockMvc
        .perform(withToken(post("/api/auth/demo")))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("DEMO_UNAVAILABLE"));
  }

  @ParameterizedTest
  @CsvSource({
    "POST, /api/auth/login",
    "POST, /api/auth/register",
    "POST, /api/auth/password",
    "POST, /api/accounts",
    "PUT, /api/accounts/1",
    "PATCH, /api/accounts/1/deactivate",
    "POST, /api/accounts/1/password-reset",
    "POST, /api/institutions",
    "PUT, /api/institutions/1",
    "PATCH, /api/institutions/1/deactivate",
    "POST, /api/institutions/1/libraries",
    "PATCH, /api/libraries/1/deactivate",
    "PATCH, /api/libraries/1/activate"
  })
  void actionsThatWouldBreakTheDemoAreRefused(String method, String path) throws Exception {
    mockMvc
        .perform(
            withToken(request(HttpMethod.valueOf(method), path))
                .with(as("librarian"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("DEMO_RESTRICTED"));
  }

  @Test
  void theRestOfTheAppStillWorks() throws Exception {
    mockMvc
        .perform(get("/api/accounts").with(fromClient()).with(as("librarian")))
        .andExpect(status().isOk());
    mockMvc
        .perform(
            withToken(post("/api/institutions/" + institutionId + "/authors"))
                .with(as("librarian"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"firstName\":\"Gabriel\"}"))
        .andExpect(status().isCreated());
  }

  @Test
  void demoEntriesAreLimitedPerAddress() throws Exception {
    for (int i = 0; i < 3; i++) {
      mockMvc.perform(withToken(post("/api/auth/demo"))).andExpect(status().isOk());
    }
    mockMvc
        .perform(withToken(post("/api/auth/demo")))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists("Retry-After"))
        .andExpect(jsonPath("$.code").value("RATE_LIMITED"));

    // Another client is not affected
    address = "10.0.1.1";
    mockMvc.perform(withToken(post("/api/auth/demo"))).andExpect(status().isOk());
  }
}

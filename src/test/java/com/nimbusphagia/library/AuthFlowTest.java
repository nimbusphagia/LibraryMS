package com.nimbusphagia.library;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.nimbusphagia.library.account.internal.entity.AccountRole;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.annotation.DirtiesContext.ClassMode;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

// csrf() from spring-security-test swaps the shared CsrfFilter repository for a session one, which
// breaks the real XSRF-TOKEN cookie this class checks. A fresh context keeps the real one.
@DirtiesContext(classMode = ClassMode.BEFORE_CLASS)
class AuthFlowTest extends IntegrationTestBase {

  private String anonymousCsrfToken() throws Exception {
    MvcResult result =
        mockMvc.perform(get("/api/auth/me")).andExpect(cookie().exists("XSRF-TOKEN")).andReturn();
    return result.getResponse().getCookie("XSRF-TOKEN").getValue();
  }

  private ResultActions login(String username, String password) throws Exception {
    String token = anonymousCsrfToken();
    return mockMvc.perform(
        post("/api/auth/login")
            .cookie(new Cookie("XSRF-TOKEN", token))
            .header("X-XSRF-TOKEN", token)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, password)));
  }

  @Test
  void loginSucceedsAndSetsCookies() throws Exception {
    login("admin", PASSWORD)
        .andExpect(status().isOk())
        // HttpOnly/SameSite aren't checked: MockMvc skips Tomcat, which sets them in the real app
        .andExpect(cookie().exists("SESSION"))
        .andExpect(jsonPath("$.username").value("admin"))
        .andExpect(jsonPath("$.role").value("ADMIN"))
        .andExpect(jsonPath("$.password").doesNotExist())
        .andExpect(jsonPath("$.passwordHash").doesNotExist());
  }

  @ParameterizedTest
  @CsvSource({"admin,wrong-password", "ghost,whatever", "inactive-user,Test-pass-123"})
  void loginFailsWith401(String username, String password) throws Exception {
    createAccount("inactive-user", AccountRole.STAFF, false);

    login(username, password).andExpect(status().isUnauthorized());
  }

  @Test
  void requestsWithoutASessionAre401() throws Exception {
    String token = anonymousCsrfToken();

    mockMvc.perform(get("/api/books")).andExpect(status().isUnauthorized());
    mockMvc
        .perform(
            post("/api/authors")
                .cookie(new Cookie("XSRF-TOKEN", token))
                .header("X-XSRF-TOKEN", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"firstName\":\"Gabriel\"}"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void healthIsOpenWithoutASession() throws Exception {
    mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
  }

  @Test
  void loginWithoutCsrfIsForbidden() throws Exception {
    mockMvc
        .perform(
            post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"password\":\"" + PASSWORD + "\"}"))
        .andExpect(status().isForbidden());
  }

  @Test
  void changingThePasswordSignsOutTheOtherSessions() throws Exception {
    Cookie session = login("admin", PASSWORD).andReturn().getResponse().getCookie("SESSION");
    Cookie other = login("admin", PASSWORD).andReturn().getResponse().getCookie("SESSION");
    // Login rotates the token; the next request issues the new one
    String token =
        mockMvc
            .perform(get("/api/auth/me").cookie(session))
            .andReturn()
            .getResponse()
            .getCookie("XSRF-TOKEN")
            .getValue();

    mockMvc
        .perform(
            post("/api/auth/password")
                .cookie(session, new Cookie("XSRF-TOKEN", token))
                .header("X-XSRF-TOKEN", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"currentPassword\":\"%s\",\"newPassword\":\"Another-pass-456\"}"
                        .formatted(PASSWORD)))
        .andExpect(status().isOk());

    mockMvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isOk());
    mockMvc.perform(get("/api/auth/me").cookie(other)).andExpect(status().isUnauthorized());
  }

  @Test
  void demoEntryIsNotFoundOutsideTheDemo() throws Exception {
    String token = anonymousCsrfToken();

    mockMvc
        .perform(
            post("/api/auth/demo")
                .cookie(new Cookie("XSRF-TOKEN", token))
                .header("X-XSRF-TOKEN", token))
        .andExpect(status().isNotFound());
    login("admin", PASSWORD).andExpect(status().isOk()).andExpect(jsonPath("$.demo").value(false));
  }

  @Test
  void usernameIsCaseInsensitive() throws Exception {
    login("ADMIN", PASSWORD)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.username").value("admin"));
  }
}

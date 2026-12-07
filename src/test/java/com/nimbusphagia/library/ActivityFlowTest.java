package com.nimbusphagia.library;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

class ActivityFlowTest extends IntegrationTestBase {

  private long library;

  private ResultActions doPost(String url, RequestPostProcessor who, String body) throws Exception {
    return mockMvc.perform(
        post(url).with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  private long created(ResultActions result) throws Exception {
    String body =
        result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return ((Number) JsonPath.read(body, "$.id")).longValue();
  }

  private long book() {
    return jdbc.queryForObject(
        "INSERT INTO book (organization_id, title) VALUES (?, 'Book') RETURNING id",
        Long.class,
        organizationId);
  }

  private long copy() {
    return jdbc.queryForObject(
        """
        INSERT INTO copy (library_id, book_id, shelf_id, iteration)
        SELECT ?, ?, id, 1 FROM shelf WHERE library_id = ? AND is_default
        RETURNING id""",
        Long.class,
        library,
        book(),
        library);
  }

  private long visitor() throws Exception {
    long role =
        created(
            doPost(
                "/api/institutions/" + institutionId + "/visitor-roles",
                as("admin"),
                """
                {"name":"Reader","requiresGrade":false,"maxDays":7,"maxActiveLoans":5,
                 "overdueBlockThreshold":1,"graceDays":0}"""));
    return created(
        doPost(
            "/api/institutions/" + institutionId + "/visitors",
            as("staff"),
            "{\"name\":\"Ana\",\"roleId\":" + role + "}"));
  }

  private ResultActions activity(String query) throws Exception {
    return mockMvc.perform(
        get("/api/libraries/" + library + "/activity" + query).with(as("staff")));
  }

  @BeforeEach
  void createLibrary() throws Exception {
    library =
        created(
            doPost(
                "/api/institutions/" + institutionId + "/libraries",
                as("admin"),
                "{\"name\":\"Main\"}"));
  }

  @Test
  void eachDayCountsLoansReturnedCopiesAndHandSignedStockMovements() throws Exception {
    String base = "/api/libraries/" + library;
    long lent = copy();
    long lost = copy();
    long discarded = copy();
    long loan =
        created(
            doPost(
                base + "/loans",
                as("staff"),
                "{\"visitorId\":%d,\"copyIds\":[%d,%d]}".formatted(visitor(), lent, lost)));
    String lines =
        String.join(
            ",",
            jdbc.queryForList(
                    "SELECT id FROM loan_movement_line WHERE loan_movement_id = ?", Long.class, loan)
                .stream()
                .map(id -> "{\"lineId\":" + id + ",\"outcome\":\"LOST\"}")
                .toList());
    doPost(base + "/loans/" + loan + "/resolutions", as("librarian"), "{\"lines\":[" + lines + "]}")
        .andExpect(status().isOk());
    doPost(
            base + "/stock-exits",
            as("librarian"),
            "{\"reason\":\"DISCARD\",\"copyIds\":[" + discarded + "]}")
        .andExpect(status().isCreated());
    doPost(
            base + "/stock-entries",
            as("staff"),
            "{\"reason\":\"DONATION\",\"items\":[{\"bookId\":%d,\"quantity\":1}]}"
                .formatted(book()))
        .andExpect(status().isCreated());
    jdbc.update(
        "UPDATE loan_movement SET created_at = now() - interval '3 days' WHERE id = ?", loan);

    // The losses' own exits count as returns, not as exits
    activity("")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].loans").value(1))
        .andExpect(jsonPath("$[0].returns").value(0))
        .andExpect(jsonPath("$[0].entries").value(0))
        .andExpect(jsonPath("$[0].exits").value(0))
        .andExpect(jsonPath("$[1].loans").value(0))
        .andExpect(jsonPath("$[1].returns").value(2))
        .andExpect(jsonPath("$[1].entries").value(1))
        .andExpect(jsonPath("$[1].exits").value(1));

    activity("?from=2000-01-01&to=2000-12-31")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(0));
  }

  @Test
  void theRangeIsOrderedAndSpansAtMostFiftyThreeWeeks() throws Exception {
    activity("?from=2026-02-01&to=2026-01-01").andExpect(status().isBadRequest());
    activity("?from=2025-01-01&to=2026-01-07").andExpect(status().isBadRequest());
    activity("?from=2025-01-01&to=2026-01-06").andExpect(status().isOk());
  }
}

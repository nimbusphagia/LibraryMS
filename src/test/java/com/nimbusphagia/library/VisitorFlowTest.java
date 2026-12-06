package com.nimbusphagia.library;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

class VisitorFlowTest extends IntegrationTestBase {

  private static final String ROLE =
      """
      {"name":"%s","requiresGrade":false,"maxDays":7,"maxActiveLoans":5,
       "overdueBlockThreshold":1,"graceDays":0}""";

  private ResultActions doPost(String url, RequestPostProcessor who, String body) throws Exception {
    return mockMvc.perform(
        post(url).with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  private long created(ResultActions result) throws Exception {
    String body =
        result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return ((Number) JsonPath.read(body, "$.id")).longValue();
  }

  private long role(Long institution) throws Exception {
    return created(
        doPost(
            "/api/institutions/" + institution + "/visitor-roles",
            as("admin"),
            ROLE.formatted("Reader")));
  }

  private long visitor(Long institution, long role) throws Exception {
    return created(
        doPost(
            "/api/institutions/" + institution + "/visitors",
            as("staff"),
            "{\"name\":\"Ana\",\"roleId\":" + role + "}"));
  }

  private long library(Long institution) throws Exception {
    return library(institution, "Main");
  }

  private long library(Long institution, String name) throws Exception {
    return created(
        doPost(
            "/api/institutions/" + institution + "/libraries",
            as("admin"),
            "{\"name\":\"" + name + "\"}"));
  }

  private long copy(long library) {
    Long book =
        jdbc.queryForObject(
            "INSERT INTO book (organization_id, title) VALUES (?, 'Book') RETURNING id",
            Long.class,
            organizationId);
    return jdbc.queryForObject(
        """
        INSERT INTO copy (library_id, book_id, shelf_id, iteration)
        SELECT ?, ?, id, 1 FROM shelf WHERE library_id = ? AND is_default
        RETURNING id""",
        Long.class,
        library,
        book,
        library);
  }

  private ResultActions lend(long library, long visitor, long copy, String who) throws Exception {
    return doPost(
        "/api/libraries/" + library + "/loans",
        as(who),
        "{\"visitorId\":" + visitor + ",\"copyIds\":[" + copy + "]}");
  }

  private long lendAll(long library, long visitor, long... copies) throws Exception {
    String ids = String.join(",", Arrays.stream(copies).mapToObj(String::valueOf).toList());
    return created(
        doPost(
            "/api/libraries/" + library + "/loans",
            as("staff"),
            "{\"visitorId\":" + visitor + ",\"copyIds\":[" + ids + "]}"));
  }

  private ResultActions resolveAll(long library, long loan, String outcome) throws Exception {
    String lines =
        String.join(
            ",",
            jdbc.queryForList(
                    "SELECT id FROM loan_movement_line WHERE loan_movement_id = ?", Long.class, loan)
                .stream()
                .map(id -> "{\"lineId\":" + id + ",\"outcome\":\"" + outcome + "\"}")
                .toList());
    return doPost(
        "/api/libraries/" + library + "/loans/" + loan + "/resolutions",
        as("librarian"),
        "{\"lines\":[" + lines + "]}");
  }

  private ResultActions reputation(long visitor) throws Exception {
    return mockMvc.perform(
        get("/api/institutions/" + institutionId + "/visitors/" + visitor).with(as("staff")));
  }

  @Test
  void lateReturnsAreCountedInDaysAndLowerTheReputation() throws Exception {
    long visitor = visitor(institutionId, role(institutionId));
    long library = library(institutionId);
    long loan = lendAll(library, visitor, copy(library), copy(library), copy(library));
    reputation(visitor).andExpect(jsonPath("$.reputation").value("NEW"));

    jdbc.update(
        "UPDATE loan_movement SET created_at = now() - interval '30 days',"
            + " expires_by = now() - interval '2 days'");
    resolveAll(library, loan, "RETURNED")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.lines[0].daysLate").value(2));

    reputation(visitor).andExpect(jsonPath("$.reputation").value("REGULAR"));
  }

  @Test
  void recoveringALostCopyTurnsTheLossIntoALateReturn() throws Exception {
    long visitor = visitor(institutionId, role(institutionId));
    long library = library(institutionId);
    long first = copy(library);
    long second = copy(library);
    long loan = lendAll(library, visitor, first, second, copy(library));
    resolveAll(library, loan, "LOST").andExpect(status().isOk());
    reputation(visitor).andExpect(jsonPath("$.reputation").value("AT_RISK"));

    doPost(
            "/api/libraries/" + library + "/stock-recoveries",
            as("staff"),
            "{\"copyIds\":[" + first + "," + second + "]}")
        .andExpect(status().isCreated());
    reputation(visitor).andExpect(jsonPath("$.reputation").value("REGULAR"));
  }

  @Test
  void incidentsWeighOnTheReputationAndSeriousOnesCanPutItAtRisk() throws Exception {
    long visitor = visitor(institutionId, role(institutionId));
    long library = library(institutionId);
    long loan = lendAll(library, visitor, copy(library), copy(library), copy(library));
    resolveAll(library, loan, "RETURNED").andExpect(status().isOk());
    reputation(visitor).andExpect(jsonPath("$.reputation").value("RELIABLE"));

    String types = "/api/institutions/" + institutionId + "/incident-types";
    String type = "{\"name\":\"%s\",\"weight\":%d,\"serious\":%b}";
    doPost(types, as("staff"), type.formatted("Noise", 2, false))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("REQUIRES_LIBRARIAN"));
    long noise = created(doPost(types, as("librarian"), type.formatted("Noise", 2, false)));
    long vandalism = created(doPost(types, as("librarian"), type.formatted("Vandalism", 1, true)));

    String incidents = "/api/institutions/" + institutionId + "/visitors/" + visitor + "/incidents";
    doPost(incidents, as("staff"), "{\"typeId\":" + noise + "}")
        .andExpect(status().isForbidden());
    created(doPost(incidents, as("librarian"), "{\"typeId\":" + noise + "}"));
    reputation(visitor).andExpect(jsonPath("$.reputation").value("REGULAR"));

    long last = 0;
    for (int i = 0; i < 3; i++) {
      last = created(doPost(incidents, as("librarian"), "{\"typeId\":" + vandalism + "}"));
    }
    reputation(visitor).andExpect(jsonPath("$.reputation").value("AT_RISK"));
    mockMvc
        .perform(get(incidents).with(as("staff")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(4));

    mockMvc
        .perform(delete(incidents + "/" + last).with(as("staff")).with(csrf()))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(delete(incidents + "/" + last).with(as("librarian")).with(csrf()))
        .andExpect(status().isNoContent());
    reputation(visitor).andExpect(jsonPath("$.reputation").value("REGULAR"));
  }

  @Test
  void institutionsStartWithTheTemplatesAndOnlyLibrariansAdjustThem() throws Exception {
    doPost("/api/templates/visitor-roles", as("librarian"), ROLE.formatted("Reader"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("REQUIRES_ADMIN"));
    created(doPost("/api/templates/visitor-roles", as("admin"), ROLE.formatted("Reader")));
    created(
        doPost(
            "/api/templates/school-grades", as("admin"), "{\"level\":\"PRIMARY\",\"grade\":1}"));

    long school =
        created(
            doPost(
                "/api/institutions",
                as("admin"),
                "{\"name\":\"New school\",\"timeZone\":\"America/Lima\"}"));
    mockMvc
        .perform(get("/api/institutions/" + school + "/visitor-roles").with(as("admin")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].name").value("Reader"));
    mockMvc
        .perform(get("/api/institutions/" + school + "/school-grades").with(as("admin")))
        .andExpect(jsonPath("$.length()").value(1));

    String ownRoles = "/api/institutions/" + institutionId + "/visitor-roles";
    doPost(ownRoles, as("staff"), ROLE.formatted("Guest"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("REQUIRES_LIBRARIAN"));
    created(doPost(ownRoles, as("librarian"), ROLE.formatted("Guest")));
  }

  @Test
  void visitorsStayInsideTheirInstitution() throws Exception {
    long role = role(institutionId);
    long visitor = visitor(institutionId, role);
    long other = createInstitution(organizationId, "Other school");

    mockMvc
        .perform(get("/api/institutions/" + other + "/visitors").with(as("staff")))
        .andExpect(status().isNotFound());
    doPost(
            "/api/institutions/" + other + "/visitors",
            as("admin"),
            "{\"name\":\"Bea\",\"roleId\":" + role + "}")
        .andExpect(status().isNotFound());

    long otherLibrary = library(other);
    lend(otherLibrary, visitor, copy(otherLibrary), "admin")
        .andExpect(status().isNotFound());
  }

  @Test
  void overdueLoansInAnyLibraryBlockNewOnesAndOpenLoansBlockDeactivation() throws Exception {
    long role =
        created(
            doPost(
                "/api/institutions/" + institutionId + "/visitor-roles",
                as("admin"),
                ROLE.formatted("Reader").replace("\"graceDays\":0", "\"graceDays\":2")));
    long visitor = visitor(institutionId, role);
    long library = library(institutionId);
    lend(library, visitor, copy(library), "staff").andExpect(status().isCreated());

    mockMvc
        .perform(
            patch("/api/institutions/" + institutionId + "/visitors/" + visitor + "/deactivate")
                .with(as("staff"))
                .with(csrf()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("VISITOR_HAS_OPEN_LOANS"));

    // Overdue as soon as the due date passes, but within the grace days it does not block yet
    jdbc.update(
        "UPDATE loan_movement SET created_at = now() - interval '30 days',"
            + " expires_by = now() - interval '1 day'");
    mockMvc
        .perform(
            get("/api/institutions/" + institutionId + "/visitors/" + visitor).with(as("staff")))
        .andExpect(jsonPath("$.openLoans[0].overdue").value(1))
        .andExpect(jsonPath("$.openLoans[0].blocking").value(0));
    lend(library, visitor, copy(library), "staff").andExpect(status().isCreated());

    jdbc.update(
        "UPDATE loan_movement SET created_at = now() - interval '30 days',"
            + " expires_by = now() - interval '3 days'");
    lend(library, visitor, copy(library), "staff")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("OVERDUE_LOANS"));

    // The block covers the institution and says where the copies are
    long annex = library(institutionId, "Annex");
    lend(annex, visitor, copy(annex), "staff")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("OVERDUE_LOANS"))
        .andExpect(jsonPath("$.openLoans[0].library.id").value(library))
        .andExpect(jsonPath("$.openLoans[0].overdue").value(2))
        .andExpect(jsonPath("$.openLoans[0].blocking").value(2));
  }

  @Test
  void theLoanLimitCountsTheCopiesOutInEveryLibrary() throws Exception {
    long visitor = visitor(institutionId, role(institutionId));
    long main = library(institutionId);
    long annex = library(institutionId, "Annex");
    lendAll(main, visitor, copy(main), copy(main), copy(main));

    doPost(
            "/api/libraries/" + annex + "/loans",
            as("staff"),
            "{\"visitorId\":" + visitor + ",\"copyIds\":[" + copy(annex) + "," + copy(annex) + ","
                + copy(annex) + "]}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("LOAN_LIMIT_EXCEEDED"))
        .andExpect(jsonPath("$.openLoans[0].library.id").value(main))
        .andExpect(jsonPath("$.openLoans[0].open").value(3));
    lendAll(annex, visitor, copy(annex), copy(annex));
  }

  @Test
  void reputationSpansTheLibrariesAndTellsWhereEachInfractionHappened() throws Exception {
    long role = role(institutionId);
    String visitors = "/api/institutions/" + institutionId + "/visitors";
    long ana = visitor(institutionId, role);
    long bea = created(doPost(visitors, as("staff"), "{\"name\":\"Bea\",\"roleId\":" + role + "}"));
    long cris =
        created(doPost(visitors, as("staff"), "{\"name\":\"Cris\",\"roleId\":" + role + "}"));
    mockMvc
        .perform(patch(visitors + "/" + cris + "/deactivate").with(as("staff")).with(csrf()))
        .andExpect(status().isOk());
    long main = library(institutionId);
    long annex = library(institutionId, "Annex");

    long loan = lendAll(main, ana, copy(main), copy(main), copy(main));
    jdbc.update(
        "UPDATE loan_movement SET created_at = now() - interval '30 days',"
            + " expires_by = now() - interval '2 days'");
    resolveAll(main, loan, "RETURNED").andExpect(status().isOk());
    long noise =
        created(
            doPost(
                "/api/institutions/" + institutionId + "/incident-types",
                as("librarian"),
                "{\"name\":\"Noise\",\"weight\":2,\"serious\":false}"));
    String incidents = visitors + "/" + ana + "/incidents";
    created(
        doPost(
            incidents, as("librarian"), "{\"typeId\":" + noise + ",\"libraryId\":" + annex + "}"));
    // An incident on a loan stays in the loan's library, and only the institution's libraries count
    long line =
        jdbc.queryForObject(
            "SELECT id FROM loan_movement_line WHERE loan_movement_id = ? LIMIT 1", Long.class, loan);
    doPost(
            incidents,
            as("librarian"),
            "{\"typeId\":" + noise + ",\"loanLineId\":" + line + ",\"libraryId\":" + annex + "}")
        .andExpect(status().isBadRequest());
    long elsewhere = library(createInstitution(organizationId, "Other school"));
    doPost(incidents, as("librarian"), "{\"typeId\":" + noise + ",\"libraryId\":" + elsewhere + "}")
        .andExpect(status().isNotFound());
    lend(annex, ana, copy(annex), "staff").andExpect(status().isCreated());

    mockMvc
        .perform(get(visitors + "/" + ana).with(as("staff")))
        .andExpect(jsonPath("$.reputation").value("REGULAR"))
        .andExpect(jsonPath("$.reputationBreakdown.length()").value(2))
        .andExpect(jsonPath("$.reputationBreakdown[0].library.name").value("Annex"))
        .andExpect(jsonPath("$.reputationBreakdown[0].incidentPoints").value(2))
        .andExpect(jsonPath("$.reputationBreakdown[1].library.name").value("Main"))
        .andExpect(jsonPath("$.reputationBreakdown[1].late").value(3))
        .andExpect(jsonPath("$.openLoans.length()").value(1))
        .andExpect(jsonPath("$.openLoans[0].library.id").value(annex))
        .andExpect(jsonPath("$.openLoans[0].open").value(1));
    mockMvc
        .perform(get(visitors + "/" + ana + "/incidents").with(as("staff")))
        .andExpect(jsonPath("$[0].library.id").value(annex));

    // Inactive visitors stay out unless asked for
    mockMvc
        .perform(get(visitors).param("reputation", "NEW").with(as("staff")))
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].id").value(bea));
    mockMvc
        .perform(get(visitors).param("reputation", "REGULAR", "AT_RISK").with(as("staff")))
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].id").value(ana));
    mockMvc
        .perform(get(visitors).param("active", "false").with(as("staff")))
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].id").value(cris));

    mockMvc
        .perform(get(visitors + "/summary").with(as("staff")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(2))
        .andExpect(jsonPath("$.reputation.NEW").value(1))
        .andExpect(jsonPath("$.reputation.REGULAR").value(1))
        .andExpect(jsonPath("$.reputation.AT_RISK").value(0))
        .andExpect(jsonPath("$.withIncidents").value(1))
        .andExpect(jsonPath("$.withOverdueLoans").value(0));
  }

  @Test
  void theLoanListingTellsWhoLentEachLoanItsDelayAndItsCopies() throws Exception {
    long visitor = visitor(institutionId, role(institutionId));
    long library = library(institutionId);
    String loans = "/api/libraries/" + library + "/loans";
    long closed = lendAll(library, visitor, copy(library));
    jdbc.update(
        "UPDATE loan_movement SET created_at = now() - interval '40 days',"
            + " expires_by = now() - interval '2 days'");
    resolveAll(library, closed, "RETURNED").andExpect(status().isOk());
    // The delay of a closed loan no longer grows
    jdbc.update("UPDATE loan_movement SET expires_by = now() - interval '9 days'");

    long overdue = lendAll(library, visitor, copy(library), copy(library));
    jdbc.update(
        "UPDATE loan_movement SET created_at = now() - interval '30 days',"
            + " expires_by = now() - interval '3 days' WHERE id = ?",
        overdue);
    long other =
        created(
            doPost(
                "/api/institutions/" + institutionId + "/visitors",
                as("staff"),
                "{\"name\":\"Bárbara\",\"roleId\":"
                    + jdbc.queryForObject("SELECT id FROM visitor_role", Long.class)
                    + "}"));
    lend(library, other, copy(library), "librarian").andExpect(status().isCreated());

    mockMvc
        .perform(get(loans).param("visitorId", String.valueOf(visitor)).with(as("staff")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(2))
        .andExpect(jsonPath("$.content[0].id").value(overdue))
        .andExpect(jsonPath("$.content[0].loanedByRole").value("STAFF"))
        .andExpect(jsonPath("$.content[0].daysLate").value(3))
        .andExpect(jsonPath("$.content[0].openLineCount").value(2))
        .andExpect(jsonPath("$.content[0].lines.length()").value(2))
        .andExpect(jsonPath("$.content[0].lines[0].bookTitle").value("Book"))
        .andExpect(jsonPath("$.content[1].status").value("CLOSED"))
        .andExpect(jsonPath("$.content[1].daysLate").value(2));
    mockMvc
        .perform(get(loans).param("visitorId", String.valueOf(other)).with(as("staff")))
        .andExpect(jsonPath("$.content[0].loanedByRole").value("LIBRARIAN"))
        .andExpect(jsonPath("$.content[0].daysLate").value(0));
    // Names are searched ignoring case and accents
    mockMvc
        .perform(get(loans).param("visitorName", "barbara").with(as("staff")))
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].visitorId").value(other));
    mockMvc
        .perform(
            get("/api/institutions/" + institutionId + "/visitors")
                .param("search", "BARBARA")
                .with(as("staff")))
        .andExpect(jsonPath("$.content.length()").value(1));

    // Several statuses add up
    mockMvc
        .perform(get(loans).param("status", "OVERDUE").with(as("staff")))
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].id").value(overdue));
    mockMvc
        .perform(get(loans).param("status", "OPEN", "OVERDUE").with(as("staff")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(2))
        .andExpect(jsonPath("$.content[0].status").value("OPEN"))
        .andExpect(jsonPath("$.content[1].status").value("OVERDUE"));
    mockMvc
        .perform(get(loans).param("status", "OPEN", "OVERDUE", "CLOSED").with(as("staff")))
        .andExpect(jsonPath("$.content.length()").value(3));

    mockMvc
        .perform(get(loans + "/summary").with(as("staff")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.open").value(1))
        .andExpect(jsonPath("$.overdue").value(1))
        .andExpect(jsonPath("$.closed").value(1));
  }

  @Test
  void theListingCountsTheCopiesEverLentInTheAskedLibrary() throws Exception {
    long role = role(institutionId);
    String visitors = "/api/institutions/" + institutionId + "/visitors";
    long ana = visitor(institutionId, role);
    created(doPost(visitors, as("staff"), "{\"name\":\"Bea\",\"roleId\":" + role + "}"));
    long main = library(institutionId);
    long annex = library(institutionId, "Annex");
    long loan = lendAll(main, ana, copy(main), copy(main));
    resolveAll(main, loan, "RETURNED").andExpect(status().isOk());
    lendAll(main, ana, copy(main));
    lendAll(annex, ana, copy(annex));

    // Returned or not, only the asked library's; without loans there, none
    mockMvc
        .perform(get(visitors).param("loansLibraryId", String.valueOf(main)).with(as("staff")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].name").value("Ana"))
        .andExpect(jsonPath("$.content[0].loanedCopies").value(3))
        .andExpect(jsonPath("$.content[1].loanedCopies").value(0));
    // Without a library, no count
    mockMvc
        .perform(get(visitors).with(as("staff")))
        .andExpect(jsonPath("$.content[0].loanedCopies").doesNotExist());
  }
}

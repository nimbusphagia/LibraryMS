package com.nimbusphagia.library;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import com.nimbusphagia.library.account.internal.entity.AccountRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

class CatalogScopeFlowTest extends IntegrationTestBase {

  private Long otherInstitution;

  @BeforeEach
  void createOtherInstitution() {
    otherInstitution = createInstitution(organizationId, "Other school");
    createAccount("other-librarian", AccountRole.LIBRARIAN, true, organizationId, otherInstitution);
  }

  private ResultActions doGet(String url, RequestPostProcessor who) throws Exception {
    return mockMvc.perform(get(url).with(who));
  }

  private ResultActions doPost(String url, RequestPostProcessor who, String body) throws Exception {
    return mockMvc.perform(
        post(url).with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  private ResultActions doPut(String url, RequestPostProcessor who, String body) throws Exception {
    return mockMvc.perform(
        put(url).with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  private long created(ResultActions result) throws Exception {
    String body =
        result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return ((Number) JsonPath.read(body, "$.id")).longValue();
  }

  private long copyOf(ResultActions entry) throws Exception {
    String body =
        entry.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return ((Number) JsonPath.read(body, "$.copies[0].copyId")).longValue();
  }

  private String own(String path) {
    return "/api/institutions/" + institutionId + path;
  }

  private String other(String path) {
    return "/api/institutions/" + otherInstitution + path;
  }

  @Test
  void exclusiveCatalogIsWrittenByStaffAndHiddenFromOtherInstitutions() throws Exception {
    created(
        doPost("/api/authors", as("admin"), "{\"firstName\":\"Gabriel\",\"lastName\":\"García\"}"));
    doPost("/api/authors", as("librarian"), "{\"firstName\":\"Isabel\"}")
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("REQUIRES_ADMIN"));

    long allende =
        created(
            doPost(
                    own("/authors"),
                    as("staff"),
                    "{\"firstName\":\"Isabel\",\"lastName\":\"Allende\"}")
                .andExpect(jsonPath("$.institutionId").value(institutionId)));
    // An exclusive row may not repeat a shared one
    doPost(own("/authors"), as("staff"), "{\"firstName\":\"GABRIEL\",\"lastName\":\"garcía\"}")
        .andExpect(status().isConflict());

    doGet("/api/authors", as("staff")).andExpect(jsonPath("$.content", hasSize(1)));
    doGet(own("/authors?scope=EXCLUSIVE"), as("staff"))
        .andExpect(jsonPath("$.content", hasSize(1)))
        .andExpect(jsonPath("$.content[0].id").value(allende));
    doGet(own("/authors"), as("staff")).andExpect(jsonPath("$.content", hasSize(2)));
    doGet(own("/authors?search=garcia"), as("staff")).andExpect(jsonPath("$.content", hasSize(1)));

    doGet(own("/authors"), as("other-librarian")).andExpect(status().isNotFound());
    doGet(other("/authors"), as("other-librarian")).andExpect(jsonPath("$.content", hasSize(1)));

    String byAllende = "{\"title\":\"Paula\",\"writerIds\":[" + allende + "]}";
    long paula = created(doPost(own("/books"), as("staff"), byAllende));
    doPost(other("/books"), as("other-librarian"), byAllende).andExpect(status().isNotFound());
    doPost("/api/books", as("admin"), byAllende).andExpect(status().isNotFound());

    doGet(own("/books/" + paula), as("staff")).andExpect(status().isOk());
    doGet(other("/books/" + paula), as("other-librarian")).andExpect(status().isNotFound());
    doGet("/api/books/" + paula, as("staff")).andExpect(status().isNotFound());
  }

  @Test
  void otherOrganizationsSeeNoneOfTheCatalog() throws Exception {
    long book =
        created(
            doPost("/api/books", as("admin"), "{\"title\":\"Libro\",\"isbn\":\"9780306406157\"}"));
    Long foreignOrg =
        jdbc.queryForObject(
            "INSERT INTO organization (name) VALUES ('Foreign') RETURNING id", Long.class);
    createAccount("foreign-admin", AccountRole.ADMIN, true, foreignOrg, null);

    doGet("/api/books/" + book, as("foreign-admin")).andExpect(status().isNotFound());
    doGet("/api/books", as("foreign-admin")).andExpect(jsonPath("$.content", hasSize(0)));
    created(
        doPost(
            "/api/books", as("foreign-admin"), "{\"title\":\"Otro\",\"isbn\":\"9780306406157\"}"));
  }

  @Test
  void labelDataOfAnExclusiveBookLocksOnlyOncePlacedAndOnlyWhereDerived() throws Exception {
    long library = created(doPost(own("/libraries"), as("admin"), "{\"name\":\"Main\"}"));
    long category =
        created(doPost(own("/categories"), as("staff"), "{\"name\":\"Cuentos\",\"code\":\"CU\"}"));
    String titled = "{\"title\":\"%s\",\"categoryId\":" + category + "}";
    long book = created(doPost(own("/books"), as("staff"), titled.formatted("Cuentos")));
    long manual = created(doPost(own("/books"), as("staff"), titled.formatted("Quijote")));
    long foreignBook =
        created(doPost(other("/books"), as("other-librarian"), "{\"title\":\"Ajeno\"}"));

    String entry =
        """
        {"reason":"PURCHASE","items":[{"bookId":%d,"quantity":1%s}]}""";
    String entries = "/api/libraries/" + library + "/stock-entries";
    doPost(entries, as("staff"), entry.formatted(foreignBook, ",\"labelParts\":{}"))
        .andExpect(status().isNotFound());
    long copy =
        copyOf(doPost(entries, as("staff"), entry.formatted(book, ",\"labelParts\":{}")));
    long manualCopy = copyOf(doPost(entries, as("staff"), entry.formatted(manual, "")));
    doPost(
            "/api/libraries/" + library + "/books/" + manual + "/label",
            as("librarian"),
            "{\"parts\":{\"TITLE\":\"CER\"}}")
        .andExpect(status().isCreated());

    // Nothing stuck yet, so nothing is locked
    doPut(own("/categories/" + category), as("staff"), "{\"name\":\"Cuentos\",\"code\":\"CX\"}")
        .andExpect(status().isOk());
    placeLabel(library, copy);
    placeLabel(library, manualCopy);

    // Its title is MANUAL on the label, so it can change
    doPut(own("/books/" + manual), as("librarian"), titled.formatted("Don Quijote"))
        .andExpect(status().isOk());

    String retitled = "{\"title\":\"Otro titulo\",\"categoryId\":%d}".formatted(category);
    doPut(own("/books/" + book), as("librarian"), retitled)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("LABEL_DATA_LOCKED"));
    doPut(
            own("/books/" + book),
            as("staff"),
            "{\"title\":\"Cuentos\",\"categoryId\":%d,\"description\":\"Nueva\"}"
                .formatted(category))
        .andExpect(status().isOk());

    doPut(own("/categories/" + category), as("staff"), "{\"name\":\"Cuentos\",\"code\":\"CC\"}")
        .andExpect(jsonPath("$.code").value("LABEL_DATA_LOCKED"));
    doPut(own("/categories/" + category), as("staff"), "{\"name\":\"Relatos\",\"code\":\"CX\"}")
        .andExpect(status().isOk());

    doPut(own("/books/" + book), as("admin"), retitled).andExpect(status().isOk());
  }

  @Test
  void institutionCatalogMixesSharedAndOwnAndFiltersByStock() throws Exception {
    long main = created(doPost(own("/libraries"), as("admin"), "{\"name\":\"Main\"}"));
    long annex = created(doPost(own("/libraries"), as("admin"), "{\"name\":\"Annex\"}"));
    long shared = created(doPost("/api/books", as("admin"), "{\"title\":\"Compartido\"}"));
    long exclusive = created(doPost(own("/books"), as("staff"), "{\"title\":\"Propio\"}"));
    created(doPost("/api/books", as("admin"), "{\"title\":\"Sin ejemplares\"}"));

    String entry =
        """
        {"reason":"PURCHASE","items":[{"bookId":%d,"quantity":1,"labelParts":{}}]}""";
    doPost("/api/libraries/" + main + "/stock-entries", as("staff"), entry.formatted(shared))
        .andExpect(status().isCreated());
    doPost("/api/libraries/" + annex + "/stock-entries", as("staff"), entry.formatted(exclusive))
        .andExpect(status().isCreated());

    doGet(own("/books"), as("staff")).andExpect(jsonPath("$.content", hasSize(3)));
    doGet(own("/books?stocked=true"), as("staff")).andExpect(jsonPath("$.content", hasSize(2)));
    doGet(own("/books?stocked=true&libraryId=" + main), as("staff"))
        .andExpect(jsonPath("$.content", hasSize(1)))
        .andExpect(jsonPath("$.content[0].id").value(shared));
    // A library alone only scopes the counts: books without copies there stay listed
    doGet(own("/books?libraryId=" + main), as("staff"))
        .andExpect(jsonPath("$.content", hasSize(3)));
    // Copies of another institution don't count
    doGet(other("/books?stocked=true"), as("other-librarian"))
        .andExpect(jsonPath("$.content", hasSize(0)));
    doGet("/api/books?stocked=true", as("admin")).andExpect(status().isBadRequest());
  }

  @Test
  void institutionCatalogCountsCopiesAndTheirCondition() throws Exception {
    long main = created(doPost(own("/libraries"), as("admin"), "{\"name\":\"Main\"}"));
    long annex = created(doPost(own("/libraries"), as("admin"), "{\"name\":\"Annex\"}"));
    long book = created(doPost("/api/books", as("admin"), "{\"title\":\"Contado\"}"));
    String entry =
        """
        {"reason":"PURCHASE","items":[{"bookId":%d,"quantity":%d,"labelParts":{}}]}""";
    doPost("/api/libraries/" + main + "/stock-entries", as("staff"), entry.formatted(book, 3))
        .andExpect(status().isCreated());
    doPost("/api/libraries/" + annex + "/stock-entries", as("staff"), entry.formatted(book, 1))
        .andExpect(status().isCreated());
    Long[] copies =
        jdbc.queryForList(
                "SELECT id FROM copy WHERE library_id = ? ORDER BY id", Long.class, main)
            .toArray(Long[]::new);
    doPost(
            "/api/libraries/" + main + "/copies/" + copies[0] + "/damage",
            as("librarian"),
            "{\"reason\":\"Roto\"}")
        .andExpect(status().isOk());
    // A label printed before the pattern changed
    jdbc.update(
        "UPDATE copy SET placed_text = 'OLD / c.1', placed_at = now(),"
            + " placed_by_id = (SELECT MIN(id) FROM account) WHERE id = ?",
        copies[1]);

    doGet(own("/books"), as("staff"))
        .andExpect(jsonPath("$.content[0].copies.total").value(4))
        .andExpect(jsonPath("$.content[0].copies.available").value(3))
        .andExpect(jsonPath("$.content[0].copies.damaged").value(1))
        .andExpect(jsonPath("$.content[0].copies.outdatedLabels").value(1));
    doGet(own("/books?libraryId=" + annex), as("staff"))
        .andExpect(jsonPath("$.content[0].copies.total").value(1))
        .andExpect(jsonPath("$.content[0].copies.damaged").value(0));
    doGet("/api/books", as("admin")).andExpect(jsonPath("$.content[0].copies").isEmpty());

    // One book's stock in one library, for its page
    doGet("/api/libraries/" + main + "/books/" + book + "/stock", as("staff"))
        .andExpect(jsonPath("$.total").value(3))
        .andExpect(jsonPath("$.available").value(2))
        .andExpect(jsonPath("$.damaged").value(1))
        .andExpect(jsonPath("$.outdatedLabels").value(1));
    doGet("/api/libraries/" + annex + "/books/" + book + "/stock", as("staff"))
        .andExpect(jsonPath("$.total").value(1))
        .andExpect(jsonPath("$.damaged").value(0));

    // The stock counts the whole catalog, not the page
    long other = created(doPost("/api/books", as("admin"), "{\"title\":\"Otro\"}"));
    doPost("/api/libraries/" + annex + "/stock-entries", as("staff"), entry.formatted(other, 2))
        .andExpect(status().isCreated());
    doGet(own("/books/stock"), as("staff"))
        .andExpect(jsonPath("$.books").value(2))
        .andExpect(jsonPath("$.copies.total").value(6))
        .andExpect(jsonPath("$.copies.damaged").value(1))
        .andExpect(jsonPath("$.copies.outdatedLabels").value(1));
    doGet(own("/books/stock?libraryId=" + annex), as("staff"))
        .andExpect(jsonPath("$.books").value(2))
        .andExpect(jsonPath("$.copies.total").value(3))
        .andExpect(jsonPath("$.copies.damaged").value(0));
    doGet("/api/books/stock", as("admin")).andExpect(status().isBadRequest());
  }
}

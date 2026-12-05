package com.nimbusphagia.library;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

class CatalogFlowTest extends IntegrationTestBase {

  private static final long MISSING = 999_999L;

  private RequestPostProcessor admin() {
    return as("admin");
  }

  private static String json(Object... kv) {
    StringBuilder sb = new StringBuilder("{");
    for (int i = 0; i < kv.length; i += 2) {
      Object v = kv[i + 1];
      if (v == null) continue;
      if (sb.length() > 1) sb.append(',');
      sb.append('"')
          .append(kv[i])
          .append("\":")
          .append(v instanceof String s ? "\"" + s + "\"" : v);
    }
    return sb.append('}').toString();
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

  private ResultActions doPatch(String url, RequestPostProcessor who) throws Exception {
    return mockMvc.perform(patch(url).with(who).with(csrf()));
  }

  private ResultActions doDelete(String url, RequestPostProcessor who) throws Exception {
    return mockMvc.perform(delete(url).with(who).with(csrf()));
  }

  private long idOf(ResultActions result) throws Exception {
    String body = result.andReturn().getResponse().getContentAsString();
    return ((Number) JsonPath.read(body, "$.id")).longValue();
  }

  private long created(String url, String body) throws Exception {
    return idOf(doPost(url, admin(), body).andExpect(status().isCreated()));
  }

  private long author(String first, String last) throws Exception {
    return created("/api/authors", json("firstName", first, "lastName", last));
  }

  private long publisher(String name) throws Exception {
    return created("/api/publishers", json("name", name));
  }

  private long collection(long publisherId, String name) throws Exception {
    return collection(publisherId, name, null);
  }

  private long collection(long publisherId, String name, String code) throws Exception {
    return created(
        "/api/publishers/" + publisherId + "/collections", json("name", name, "code", code));
  }

  private long series(long authorId, String name) throws Exception {
    return created("/api/authors/" + authorId + "/series", json("name", name));
  }

  private long category(String name, String code) throws Exception {
    return created("/api/categories", json("name", name, "code", code));
  }

  private long tag(String name) throws Exception {
    return created("/api/tags", json("name", name));
  }

  private long dewey(String code) {
    return jdbc.queryForObject("SELECT id FROM dewey_tag WHERE code = ?", Long.class, code);
  }

  private long book(String title, String isbn, Long writerId, List<Long> tagIds) throws Exception {
    List<Long> writerIds = writerId == null ? List.of() : List.of(writerId);
    return created(
        "/api/books", json("title", title, "isbn", isbn, "writerIds", writerIds, "tagIds", tagIds));
  }

  // Author

  @Test
  void anAuthorKeepsItsOwnNameOnEditButCannotTakeAnother() throws Exception {
    long garcia = author("Gabriel", "Garcia");
    long allende = author("Isabel", "Allende");

    doPut("/api/authors/" + garcia, admin(), json("firstName", "Gabriel", "lastName", "Garcia"))
        .andExpect(status().isOk());
    doPut("/api/authors/" + allende, admin(), json("firstName", "GABRIEL", "lastName", "GARCIA"))
        .andExpect(status().isConflict());
  }

  @Test
  void deletingASharedAuthorNeedsAnAdminAndNoBooks() throws Exception {
    long id = author("Gabriel", "Garcia");
    long withBooks = author("Isabel", "Allende");
    book("Paula", "9780306406157", withBooks, null);

    doDelete("/api/authors/" + id, as("staff"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("REQUIRES_LIBRARIAN"));
    doDelete("/api/authors/" + id, as("librarian"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("REQUIRES_ADMIN"));
    doDelete("/api/authors/" + id, admin()).andExpect(status().isNoContent());
    doDelete("/api/authors/" + withBooks, admin()).andExpect(status().isConflict());
  }

  // Collections

  @Test
  void collectionsAreScopedToTheirPublisher() throws Exception {
    long alfaguara = publisher("Alfaguara");
    long planeta = publisher("Planeta");
    String url = "/api/publishers/%d/collections";

    doPost(url.formatted(alfaguara), admin(), json("name", "Clasicos"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.name").value("Clasicos"));

    doPost(url.formatted(alfaguara), admin(), json("name", "CLASICOS"))
        .andExpect(status().isConflict());

    doPost(url.formatted(planeta), admin(), json("name", "Clasicos"))
        .andExpect(status().isCreated());

    doGet(url.formatted(alfaguara), admin())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content", hasSize(1)));

    doPost(url.formatted(alfaguara), admin(), json("name", "Austral", "code", "AUS"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.code").value("AUS"));

    doPost(url.formatted(alfaguara), admin(), json("name", "Otra", "code", "aus"))
        .andExpect(status().isConflict());

    doPost(url.formatted(planeta), admin(), json("name", "Austral", "code", "AUS"))
        .andExpect(status().isCreated());

    doPost(url.formatted(MISSING), admin(), json("name", "Clasicos"))
        .andExpect(status().isNotFound());
  }

  // Categories

  @Test
  void categoryLifecycle() throws Exception {
    long peruana = category("Literatura peruana", "LP");
    long poesia = category("Poesia", "PO");

    doPost("/api/categories", admin(), json("name", "LITERATURA PERUANA", "code", "XX"))
        .andExpect(status().isConflict());
    doPost("/api/categories", admin(), json("name", "Otra", "code", "lp"))
        .andExpect(status().isConflict());

    mockMvc
        .perform(get("/api/categories").with(admin()).param("search", "peru"))
        .andExpect(jsonPath("$.content", hasSize(1)));
    mockMvc
        .perform(get("/api/categories").with(admin()).param("search", "LP"))
        .andExpect(jsonPath("$.content", hasSize(1)));

    doPut("/api/categories/" + peruana, admin(), json("name", "Literatura peruana", "code", "LPE"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("LPE"));
    doPut("/api/categories/" + peruana, admin(), json("name", "Literatura peruana", "code", "po"))
        .andExpect(status().isConflict());

    long bookId = created("/api/books", json("title", "Libro", "categoryId", peruana));
    doDelete("/api/categories/" + peruana, admin()).andExpect(status().isConflict());

    doPut("/api/books/" + bookId, admin(), json("title", "Libro")).andExpect(status().isOk());
    doDelete("/api/categories/" + peruana, admin()).andExpect(status().isNoContent());
    doDelete("/api/categories/" + poesia, admin()).andExpect(status().isNoContent());
  }

  @Test
  void aBookSubcategoryMustBelongToItsCategory() throws Exception {
    long novela = category("Novela", "NOV");
    long poesia = category("Poesia", "POE");
    long aventura =
        created(
            "/api/categories/" + novela + "/subcategories", json("name", "Aventura", "code", "AVE"));
    long id =
        created(
            "/api/books", json("title", "Libro", "categoryId", novela, "subcategoryId", aventura));

    doPut(
            "/api/books/" + id,
            admin(),
            json("title", "Libro", "categoryId", poesia, "subcategoryId", aventura))
        .andExpect(status().isBadRequest());
    doDelete("/api/categories/" + novela, admin()).andExpect(status().isConflict());
  }

  // Series

  @Test
  void seriesAreScopedToTheirAuthor() throws Exception {
    long rowling = author("J. K.", "Rowling");
    long tolkien = author("J. R. R.", "Tolkien");
    String url = "/api/authors/%d/series";

    long potter = series(rowling, "Harry Potter");
    doPost(url.formatted(rowling), admin(), json("name", "HARRY POTTER"))
        .andExpect(status().isConflict());
    long homonym = series(tolkien, "Harry Potter");

    doGet(url.formatted(rowling), admin())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content", hasSize(1)));

    created(
        "/api/books", json("title", "Libro", "writerIds", List.of(rowling), "seriesId", potter));
    doDelete(url.formatted(rowling) + "/" + potter, admin()).andExpect(status().isConflict());

    doDelete("/api/authors/" + tolkien, admin()).andExpect(status().isConflict());
    doDelete(url.formatted(tolkien) + "/" + homonym, admin()).andExpect(status().isNoContent());
    doDelete("/api/authors/" + tolkien, admin()).andExpect(status().isNoContent());
  }

  @Test
  void seriesAndVolumeRulesAre400() throws Exception {
    long rowling = author("J. K.", "Rowling");
    long tolkien = author("J. R. R.", "Tolkien");
    long potter = series(rowling, "Harry Potter");
    long alfaguara = publisher("Alfaguara");

    doPost(
            "/api/books",
            admin(),
            json("title", "Libro", "writerIds", List.of(tolkien), "seriesId", potter))
        .andExpect(status().isBadRequest());
    // The series belongs to the first writer only
    doPost(
            "/api/books",
            admin(),
            json("title", "Libro", "writerIds", List.of(tolkien, rowling), "seriesId", potter))
        .andExpect(status().isBadRequest());
    doPost(
            "/api/books",
            admin(),
            json("title", "Libro", "writerIds", List.of(rowling, tolkien), "seriesId", potter))
        .andExpect(status().isCreated());
    doPost("/api/books", admin(), json("title", "Libro", "seriesId", potter))
        .andExpect(status().isBadRequest());
    doPost("/api/books", admin(), json("title", "Libro", "seriesVolume", 1))
        .andExpect(status().isBadRequest());
    doPost(
            "/api/books",
            admin(),
            json("title", "Libro", "publisherId", alfaguara, "collectionVolume", 1))
        .andExpect(status().isBadRequest());

    long id =
        created(
            "/api/books",
            json(
                "title",
                "Libro",
                "writerIds",
                List.of(rowling),
                "seriesId",
                potter,
                "seriesVolume",
                1));
    doPut(
            "/api/books/" + id,
            admin(),
            json(
                "title",
                "Libro",
                "writerIds",
                List.of(tolkien),
                "seriesId",
                potter,
                "seriesVolume",
                1))
        .andExpect(status().isBadRequest());
  }

  // Book - write

  @Test
  void aBookShowsItsFullDetailWhenCreatedReadAndListed() throws Exception {
    long author = author("Gabriel", "Garcia");
    long coauthor = author("Mercedes", "Barcha");
    long illustrator = author("Ana", "Lopez");
    long translator = author("Luis", "Perez");
    long series = series(coauthor, "Saga");
    long publisher = publisher("Alfaguara");
    long collection = collection(publisher, "Clasicos", "CLA");
    long category = category("Literatura juvenil", "LJ");
    long tag = tag("novela");

    long id =
        idOf(
            doPost(
                    "/api/books",
                    admin(),
                    json(
                        "title", "Cien anos de soledad",
                        "description", "Realismo magico",
                        "writerIds", List.of(coauthor, author),
                        "illustratorIds", List.of(illustrator),
                        "translatorIds", List.of(translator),
                        "editorIds", List.of(coauthor),
                        "publisherId", publisher,
                        "collectionId", collection,
                        "collectionVolume", 3,
                        "seriesId", series,
                        "seriesVolume", 1,
                        "categoryId", category,
                        "country", "CO",
                        "publicationYear", 1967,
                        "pageCount", 471,
                        "isbn", "9780306406157",
                        "deweyNumber", "863.64",
                        "tagIds", List.of(tag)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.writers[*].firstName").value(contains("Mercedes", "Gabriel")))
                .andExpect(jsonPath("$.series.name").value("Saga"))
                .andExpect(jsonPath("$.collection.code").value("CLA"))
                .andExpect(jsonPath("$.category.code").value("LJ")));

    doGet("/api/books/" + id, admin())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").value("Cien anos de soledad"))
        .andExpect(jsonPath("$.writers[*].firstName").value(contains("Mercedes", "Gabriel")))
        .andExpect(jsonPath("$.illustrators[*].firstName").value(contains("Ana")))
        .andExpect(jsonPath("$.translators[*].firstName").value(contains("Luis")))
        .andExpect(jsonPath("$.editors[*].firstName").value(contains("Mercedes")))
        .andExpect(jsonPath("$.publisher.name").value("Alfaguara"))
        .andExpect(jsonPath("$.collection.name").value("Clasicos"))
        .andExpect(jsonPath("$.collectionVolume").value(3))
        .andExpect(jsonPath("$.series.name").value("Saga"))
        .andExpect(jsonPath("$.seriesVolume").value(1))
        .andExpect(jsonPath("$.category.name").value("Literatura juvenil"))
        .andExpect(jsonPath("$.deweyNumber").value("863.64"))
        .andExpect(jsonPath("$.tags", hasSize(1)))
        .andExpect(jsonPath("$.tags[0].name").value("novela"))
        .andExpect(jsonPath("$.country").value("CO"))
        .andExpect(jsonPath("$.isbn").value("9780306406157"))
        .andExpect(jsonPath("$.active").value(true));

    doGet("/api/books", admin())
        .andExpect(jsonPath("$.content[0].writers[*].firstName").value(contains("Mercedes", "Gabriel")))
        .andExpect(jsonPath("$.content[0].illustrators[0].firstName").value("Ana"))
        .andExpect(jsonPath("$.content[0].tags[0].name").value("novela"));
  }

  @Test
  void isbnIsUniqueButABookKeepsItsOwn() throws Exception {
    long uno = book("Uno", "9780306406157", null, null);
    long dos = book("Dos", "9780306406164", null, null);

    doPost("/api/books", admin(), json("title", "Tres", "isbn", "9780306406157"))
        .andExpect(status().isConflict());
    doPut("/api/books/" + dos, admin(), json("title", "Dos", "isbn", "9780306406157"))
        .andExpect(status().isConflict());

    doPut(
            "/api/books/" + uno,
            admin(),
            json("title", "Uno nuevo", "isbn", "9780306406157", "pageCount", 200))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.pageCount").value(200));
    doGet("/api/books/" + uno, admin()).andExpect(jsonPath("$.title").value("Uno nuevo"));
  }

  @Test
  void aCollectionMustBelongToTheBooksPublisher() throws Exception {
    long alfaguara = publisher("Alfaguara");
    long planeta = publisher("Planeta");
    long clasicos = collection(alfaguara, "Clasicos");

    doPost(
            "/api/books",
            admin(),
            json("title", "Libro", "publisherId", planeta, "collectionId", clasicos))
        .andExpect(status().isBadRequest());

    long id =
        created(
            "/api/books",
            json("title", "Libro", "publisherId", alfaguara, "collectionId", clasicos));
    doPut(
            "/api/books/" + id,
            admin(),
            json("title", "Libro", "publisherId", planeta, "collectionId", clasicos))
        .andExpect(status().isBadRequest());
    doPut("/api/books/" + id, admin(), json("title", "Libro", "collectionId", clasicos))
        .andExpect(status().isBadRequest());
  }

  @Test
  void unknownReferencesReturn404() throws Exception {
    long id = book("Libro", "9780306406157", null, null);

    doPost("/api/books", admin(), json("title", "Libro", "writerIds", List.of(MISSING)))
        .andExpect(status().isNotFound());
    doPost("/api/books", admin(), json("title", "Libro", "publisherId", MISSING))
        .andExpect(status().isNotFound());
    doPut("/api/books/" + id, admin(), json("title", "Libro", "writerIds", List.of(MISSING)))
        .andExpect(status().isNotFound());
    doGet("/api/books/" + MISSING, admin()).andExpect(status().isNotFound());
    doPut("/api/books/" + MISSING, admin(), json("title", "Libro"))
        .andExpect(status().isNotFound());
  }

  @Test
  void invalidBodyIs400() throws Exception {
    doPost("/api/books", admin(), json("title", ""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors.title").exists());

    doPost("/api/books", admin(), json("title", "Libro", "isbn", "12345"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors.isbn").exists());

    doPost("/api/books", admin(), json("title", "Libro", "deweyNumber", "86"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void editingABookReplacesEverythingItHad() throws Exception {
    long author = author("Gabriel", "Garcia");
    long illustrator = author("Luis", "Perez");
    long publisher = publisher("Alfaguara");
    long collection = collection(publisher, "Clasicos");
    long series = series(author, "Saga");
    long category = category("Novela", "NO");
    long historia = tag("historia");
    long id =
        created(
            "/api/books",
            json(
                "title", "Libro",
                "writerIds", List.of(author),
                "illustratorIds", List.of(illustrator),
                "publisherId", publisher,
                "collectionId", collection,
                "collectionVolume", 2,
                "seriesId", series,
                "seriesVolume", 1,
                "categoryId", category,
                "deweyNumber", "800",
                "tagIds", List.of(tag("novela"), tag("clasico"))));

    doPut("/api/books/" + id, admin(), json("title", "Libro", "tagIds", List.of(historia)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.writers", hasSize(0)))
        .andExpect(jsonPath("$.illustrators", hasSize(0)))
        .andExpect(jsonPath("$.publisher").value(nullValue()))
        .andExpect(jsonPath("$.collection").value(nullValue()))
        .andExpect(jsonPath("$.collectionVolume").value(nullValue()))
        .andExpect(jsonPath("$.series").value(nullValue()))
        .andExpect(jsonPath("$.seriesVolume").value(nullValue()))
        .andExpect(jsonPath("$.category").value(nullValue()))
        .andExpect(jsonPath("$.deweyNumber").value(nullValue()));

    doGet("/api/books/" + id, admin())
        .andExpect(jsonPath("$.illustrators", hasSize(0)))
        .andExpect(jsonPath("$.tags[*].name").value(contains("historia")));
  }

  @Test
  void deactivatedBookShowsAsInactive() throws Exception {
    long id = book("Libro viejo", "9780306406157", null, null);
    book("Libro vigente", "9780306406164", null, null);

    doPatch("/api/books/" + id + "/deactivate", admin())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.active").value(false));

    doGet("/api/books?active=false", admin())
        .andExpect(jsonPath("$.content", hasSize(1)))
        .andExpect(jsonPath("$.content[0].title").value("Libro viejo"))
        .andExpect(jsonPath("$.content[0].active").value(false));

    doGet("/api/books?active=true", admin())
        .andExpect(jsonPath("$.content", hasSize(1)))
        .andExpect(jsonPath("$.content[0].title").value("Libro vigente"));

    doPatch("/api/books/" + id + "/activate", admin()).andExpect(jsonPath("$.active").value(true));
  }

  // Book - Read

  @Test
  void booksFilterByContributorRoleAllTagsAndDeweyPrefix() throws Exception {
    long garcia = author("Gabriel", "Garcia");
    long allende = author("Isabel", "Allende");
    long novela = tag("novela");
    long clasico = tag("clasico");
    created(
        "/api/books",
        json(
            "title", "Cien anos de soledad",
            "writerIds", List.of(garcia),
            "deweyNumber", "863.64",
            "tagIds", List.of(novela)));
    created(
        "/api/books",
        json(
            "title", "Libro traducido",
            "writerIds", List.of(allende),
            "translatorIds", List.of(garcia),
            "deweyNumber", "822.33",
            "tagIds", List.of(novela, clasico)));

    mockMvc
        .perform(get("/api/books").with(admin()).param("contributorId", String.valueOf(garcia)))
        .andExpect(jsonPath("$.content", hasSize(2)));
    mockMvc
        .perform(
            get("/api/books")
                .with(admin())
                .param("contributorId", String.valueOf(garcia))
                .param("role", "TRANSLATOR"))
        .andExpect(jsonPath("$.content[*].title").value(contains("Libro traducido")));
    mockMvc
        .perform(
            get("/api/books")
                .with(admin())
                .param("tagIds", String.valueOf(novela), String.valueOf(clasico)))
        .andExpect(jsonPath("$.content[*].title").value(contains("Libro traducido")));
    doGet("/api/books?dewey=86", admin())
        .andExpect(jsonPath("$.content[*].title").value(contains("Cien anos de soledad")));
    doGet("/api/books?search=soledad", admin())
        .andExpect(jsonPath("$.content[*].title").value(contains("Cien anos de soledad")));
  }

  // The client reads the page metadata from this shape
  @Test
  void listBooksIsPaginated() throws Exception {
    book("Libro A", "9780306406157", null, null);
    book("Libro B", "9780306406164", null, null);
    book("Libro C", "9780306406171", null, null);

    doGet("/api/books?size=2&page=0&sort=title,asc", admin())
        .andExpect(jsonPath("$.content", hasSize(2)))
        .andExpect(jsonPath("$.content[0].title").value("Libro A"))
        .andExpect(jsonPath("$.page.totalElements").value(3))
        .andExpect(jsonPath("$.page.totalPages").value(2));

    doGet("/api/books?size=2&page=1&sort=title,asc", admin())
        .andExpect(jsonPath("$.content", hasSize(1)))
        .andExpect(jsonPath("$.content[0].title").value("Libro C"));
  }

  // Dewey

  @Test
  void deweyIsReadOnlyEvenForAdmins() throws Exception {
    long id = dewey("800");

    doGet("/api/dewey-tags/" + id, as("staff")).andExpect(jsonPath("$.code").value("800"));
    doPut("/api/dewey-tags/" + id, as("owner"), json("name", "Otro nombre"))
        .andExpect(status().isMethodNotAllowed());
  }

  // Spring MVC error

  @Test
  void malformedRequestsComeAsProblemsWithACode() throws Exception {
    for (ResultActions result :
        List.of(
            doGet("/api/books/abc", admin()),
            doGet("/api/books?sort=noExiste,asc", admin()),
            doPost("/api/books", admin(), "{\"title\":\"Libro\",\"writerIds\":[\"abc\"]}"))) {
      result
          .andExpect(status().isBadRequest())
          .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
          .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
    }
  }
}

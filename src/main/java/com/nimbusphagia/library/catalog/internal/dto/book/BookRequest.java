package com.nimbusphagia.library.catalog.internal.dto.book;

import com.nimbusphagia.library.catalog.internal.entity.ContributorRole;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.validator.constraints.ISBN;

public record BookRequest(
    @NotBlank(message = "Book title is missing") @Size(max = 255) String title,
    String description,
    // In display order; the first writer is the book's author
    List<Long> writerIds,
    List<Long> illustratorIds,
    List<Long> translatorIds,
    List<Long> editorIds,
    Long publisherId,
    Long collectionId,
    @Positive Integer collectionVolume,
    Long seriesId,
    @Positive Integer seriesVolume,
    Long categoryId,
    Long subcategoryId,
    @Pattern(regexp = "^[A-Z]{2}$", message = "Country must be an ISO 3166 alpha-2 code")
        String country,
    @Min(1) @Max(2100) Integer publicationYear,
    @Positive Integer pageCount,
    @ISBN(type = ISBN.Type.ANY) String isbn,
    @Pattern(regexp = "^[0-9]{3}([.][0-9]+)?$", message = "Dewey number must look like 863.64")
        String deweyNumber,
    Set<Long> tagIds) {

  public BookRequest {
    title = title == null ? null : title.strip();
    description = blankToNull(description);
    country = country == null || country.isBlank() ? null : country.strip().toUpperCase();
    deweyNumber = blankToNull(deweyNumber);
    isbn = isbn == null || isbn.isBlank() ? null : isbn.replaceAll("[\\s-]", "").toUpperCase();
    writerIds = distinct(writerIds);
    illustratorIds = distinct(illustratorIds);
    translatorIds = distinct(translatorIds);
    editorIds = distinct(editorIds);
    tagIds = tagIds == null ? Set.of() : Set.copyOf(tagIds);
  }

  public Long authorId() {
    return writerIds.isEmpty() ? null : writerIds.getFirst();
  }

  public Map<ContributorRole, List<Long>> contributorIds() {
    return Map.of(
        ContributorRole.WRITER, writerIds,
        ContributorRole.ILLUSTRATOR, illustratorIds,
        ContributorRole.TRANSLATOR, translatorIds,
        ContributorRole.EDITOR, editorIds);
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  private static List<Long> distinct(List<Long> ids) {
    return ids == null ? List.of() : List.copyOf(new LinkedHashSet<>(ids));
  }
}

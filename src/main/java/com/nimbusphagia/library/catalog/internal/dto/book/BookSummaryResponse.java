package com.nimbusphagia.library.catalog.internal.dto.book;

import com.nimbusphagia.library.catalog.CopyCount;
import com.nimbusphagia.library.catalog.internal.entity.Book;
import com.nimbusphagia.library.catalog.internal.entity.BookContributor;
import com.nimbusphagia.library.catalog.internal.entity.ContributorRole;
import java.util.List;

public record BookSummaryResponse(
    Long id,
    Long institutionId,
    String title,
    List<Contributor> contributors,
    int contributorCount,
    String publisherName,
    Volume collection,
    Volume series,
    Classification category,
    Classification subcategory,
    String isbn,
    CopyCount copies, // null outside an institution's catalog
    boolean active) {

  private static final int SHOWN_CONTRIBUTORS = 3;

  public record Contributor(Long id, String name, ContributorRole role) {
    static Contributor of(BookContributor c) {
      String lastName = c.getAuthor().getLastName();
      String name =
          (c.getAuthor().getFirstName() + " " + (lastName == null ? "" : lastName)).strip();
      return new Contributor(c.getAuthor().getId(), name, c.getRole());
    }
  }

  public record Volume(Long id, String name, Integer volume) {}

  public record Classification(Long id, String name, String code) {}

  public static BookSummaryResponse fromEntity(Book book, CopyCount copies) {
    List<BookContributor> contributors = book.getContributors();
    return new BookSummaryResponse(
        book.getId(),
        book.getInstitutionId(),
        book.getTitle(),
        contributors.stream().limit(SHOWN_CONTRIBUTORS).map(Contributor::of).toList(),
        contributors.size(),
        book.getPublisher() == null ? null : book.getPublisher().getName(),
        book.getCollection() == null
            ? null
            : new Volume(
                book.getCollection().getId(),
                book.getCollection().getName(),
                book.getCollectionVolume()),
        book.getSeries() == null
            ? null
            : new Volume(
                book.getSeries().getId(), book.getSeries().getName(), book.getSeriesVolume()),
        book.getCategory() == null
            ? null
            : new Classification(
                book.getCategory().getId(),
                book.getCategory().getName(),
                book.getCategory().getCode()),
        book.getSubcategory() == null
            ? null
            : new Classification(
                book.getSubcategory().getId(),
                book.getSubcategory().getName(),
                book.getSubcategory().getCode()),
        book.getIsbn(),
        copies,
        book.isActive());
  }
}

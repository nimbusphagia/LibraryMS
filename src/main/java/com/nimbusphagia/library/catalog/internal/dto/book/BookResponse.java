package com.nimbusphagia.library.catalog.internal.dto.book;

import com.nimbusphagia.library.catalog.CopyCount;
import com.nimbusphagia.library.catalog.internal.dto.author.AuthorResponse;
import com.nimbusphagia.library.catalog.internal.dto.category.CategoryResponse;
import com.nimbusphagia.library.catalog.internal.dto.collection.CollectionResponse;
import com.nimbusphagia.library.catalog.internal.dto.publisher.PublisherResponse;
import com.nimbusphagia.library.catalog.internal.dto.series.SeriesResponse;
import com.nimbusphagia.library.catalog.internal.dto.subcategory.SubcategoryResponse;
import com.nimbusphagia.library.catalog.internal.dto.tag.TagResponse;
import com.nimbusphagia.library.catalog.internal.entity.Book;
import com.nimbusphagia.library.catalog.internal.entity.ContributorRole;
import java.util.List;

public record BookResponse(
    Long id,
    Long institutionId,
    String title,
    String description,
    List<AuthorResponse> writers,
    List<AuthorResponse> illustrators,
    List<AuthorResponse> translators,
    List<AuthorResponse> editors,
    PublisherResponse publisher,
    CollectionResponse collection,
    Integer collectionVolume,
    SeriesResponse series,
    Integer seriesVolume,
    CategoryResponse category,
    SubcategoryResponse subcategory,
    String country,
    Integer publicationYear,
    Integer pageCount,
    String isbn,
    String deweyNumber,
    List<TagResponse> tags,
    CopyCount copies, // only in an institution's book listing
    boolean active) {

  public static BookResponse fromEntity(Book book) {
    return fromEntity(book, null);
  }

  public static BookResponse fromEntity(Book book, CopyCount copies) {
    return new BookResponse(
        book.getId(),
        book.getInstitutionId(),
        book.getTitle(),
        book.getDescription(),
        contributors(book, ContributorRole.WRITER),
        contributors(book, ContributorRole.ILLUSTRATOR),
        contributors(book, ContributorRole.TRANSLATOR),
        contributors(book, ContributorRole.EDITOR),
        book.getPublisher() == null ? null : PublisherResponse.fromEntity(book.getPublisher()),
        book.getCollection() == null ? null : CollectionResponse.fromEntity(book.getCollection()),
        book.getCollectionVolume(),
        book.getSeries() == null ? null : SeriesResponse.fromEntity(book.getSeries()),
        book.getSeriesVolume(),
        book.getCategory() == null ? null : CategoryResponse.fromEntity(book.getCategory()),
        book.getSubcategory() == null
            ? null
            : SubcategoryResponse.fromEntity(book.getSubcategory()),
        book.getCountry(),
        book.getPublicationYear(),
        book.getPageCount(),
        book.getIsbn(),
        book.getDeweyNumber(),
        book.getTags().stream().map(TagResponse::fromEntity).toList(),
        copies,
        book.isActive());
  }

  private static List<AuthorResponse> contributors(Book book, ContributorRole role) {
    return book.getContributors().stream()
        .filter(c -> c.getRole() == role)
        .map(c -> AuthorResponse.fromEntity(c.getAuthor()))
        .toList();
  }
}

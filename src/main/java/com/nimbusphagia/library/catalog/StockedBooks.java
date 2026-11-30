package com.nimbusphagia.library.catalog;

import com.nimbusphagia.library.catalog.internal.entity.Book;
import java.util.Map;
import java.util.Set;
import org.springframework.data.jpa.domain.Specification;

/**
 * Narrows a book listing to the books with copies on an institution's shelves, and counts them.
 * Implemented by inventory, which owns copies and depends on the catalog.
 */
public interface StockedBooks {

  // A null library means any library of the institution
  Specification<Book> stockedIn(Long institutionId, Long libraryId);

  // Copies on the shelves by book; books without copies are left out
  Map<Long, CopyCount> countCopies(Long institutionId, Long libraryId, Set<Long> bookIds);

  // Every copy on the shelves, whichever book
  StockSummary summarize(Long institutionId, Long libraryId);
}

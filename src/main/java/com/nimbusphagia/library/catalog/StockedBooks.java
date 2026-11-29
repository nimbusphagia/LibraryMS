package com.nimbusphagia.library.catalog;

import com.nimbusphagia.library.catalog.internal.entity.Book;
import org.springframework.data.jpa.domain.Specification;

/**
 * Narrows a book listing to the books with copies on an institution's shelves. Implemented by
 * inventory, which owns copies and depends on the catalog.
 */
public interface StockedBooks {

  // A null library means any library of the institution
  Specification<Book> stockedIn(Long institutionId, Long libraryId);
}

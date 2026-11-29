package com.nimbusphagia.library.inventory.internal.service;

import com.nimbusphagia.library.catalog.StockedBooks;
import com.nimbusphagia.library.catalog.internal.entity.Book;
import com.nimbusphagia.library.inventory.internal.entity.Copy;
import com.nimbusphagia.library.inventory.internal.entity.CopyStatus;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

@Service
class StockedBooksImpl implements StockedBooks {

  @Override
  public Specification<Book> stockedIn(Long institutionId, Long libraryId) {
    return (root, query, cb) -> {
      Subquery<Long> sub = query.subquery(Long.class);
      Root<Copy> copy = sub.from(Copy.class);
      Join<Object, Object> library = copy.join("library");
      sub.select(copy.get("id"))
          .where(
              cb.equal(copy.get("book"), root),
              copy.get("status").in(CopyStatus.numberHolding()),
              cb.equal(library.get("institutionId"), institutionId),
              libraryId == null ? cb.conjunction() : cb.equal(library.get("id"), libraryId));
      return cb.exists(sub);
    };
  }
}

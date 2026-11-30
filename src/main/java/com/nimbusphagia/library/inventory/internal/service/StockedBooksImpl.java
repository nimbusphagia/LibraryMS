package com.nimbusphagia.library.inventory.internal.service;

import com.nimbusphagia.library.catalog.CopyCount;
import com.nimbusphagia.library.catalog.StockSummary;
import com.nimbusphagia.library.catalog.StockedBooks;
import com.nimbusphagia.library.catalog.internal.entity.Book;
import com.nimbusphagia.library.inventory.internal.dto.label.CopyLabelResponse;
import com.nimbusphagia.library.inventory.internal.dto.label.LabelState;
import com.nimbusphagia.library.inventory.internal.entity.Copy;
import com.nimbusphagia.library.inventory.internal.entity.CopyStatus;
import com.nimbusphagia.library.inventory.internal.repository.CopyRepository;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class StockedBooksImpl implements StockedBooks {
  private final CopyRepository copyRepository;
  private final LabelService labelService;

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

  @Override
  @Transactional(readOnly = true)
  public Map<Long, CopyCount> countCopies(Long institutionId, Long libraryId, Set<Long> bookIds) {
    if (bookIds.isEmpty()) return Map.of();
    List<Copy> copies =
        copyRepository.findInInstitution(
            institutionId, libraryId, bookIds, CopyStatus.numberHolding());
    Map<Long, CopyLabelResponse> labels = labelService.labelsOf(copies);
    return copies.stream()
        .collect(
            Collectors.groupingBy(
                c -> c.getBook().getId(),
                Collectors.collectingAndThen(Collectors.toList(), ofBook -> count(ofBook, labels))));
  }

  @Override
  @Transactional(readOnly = true)
  public StockSummary summarize(Long institutionId, Long libraryId) {
    List<Copy> copies =
        copyRepository.findAllInInstitution(institutionId, libraryId, CopyStatus.numberHolding());
    long books = copies.stream().map(c -> c.getBook().getId()).distinct().count();
    return new StockSummary(books, count(copies, labelService.labelsOf(copies)));
  }

  private static CopyCount count(List<Copy> copies, Map<Long, CopyLabelResponse> labels) {
    long lendable = 0, damaged = 0, outdated = 0;
    for (Copy c : copies) {
      if (c.getStatus() == CopyStatus.AVAILABLE) {
        if (c.isDamaged()) damaged++;
        else lendable++;
      }
      if (labels.get(c.getId()).state() == LabelState.OUTDATED) outdated++;
    }
    return new CopyCount(copies.size(), lendable, damaged, outdated);
  }
}

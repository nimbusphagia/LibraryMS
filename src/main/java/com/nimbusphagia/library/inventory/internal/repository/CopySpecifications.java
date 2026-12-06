package com.nimbusphagia.library.inventory.internal.repository;

import com.nimbusphagia.library.inventory.internal.dto.copy.CopyFilter;
import com.nimbusphagia.library.inventory.internal.dto.label.LabelState;
import com.nimbusphagia.library.inventory.internal.entity.BookLabel;
import com.nimbusphagia.library.inventory.internal.entity.Copy;
import com.nimbusphagia.library.inventory.internal.util.LabelTextComposer;
import com.nimbusphagia.library.shared.persistence.TextSearch;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.springframework.data.jpa.domain.Specification;

public final class CopySpecifications {
  private CopySpecifications() {}

  public static Specification<Copy> from(Long libraryId, CopyFilter f) {
    return (root, query, cb) -> {
      List<Predicate> predicates = new ArrayList<>();
      predicates.add(cb.equal(root.get("library").get("id"), libraryId));
      if (f.bookId() != null) predicates.add(cb.equal(root.get("book").get("id"), f.bookId()));
      if (f.shelfId() != null) predicates.add(cb.equal(root.get("shelf").get("id"), f.shelfId()));
      predicates.add(root.get("status").in(f.status()));

      if (f.q() != null) {
        String pattern = TextSearch.pattern(f.q());
        predicates.add(
            cb.or(
                TextSearch.contains(cb, root.get("book").get("title"), pattern),
                TextSearch.contains(cb, root.get("placedText"), pattern)));
      }
      if (!f.labelState().isEmpty()) {
        predicates.add(labelState(root, query, cb, f.labelState()));
      }
      return cb.and(predicates.toArray(Predicate[]::new));
    };
  }

  // Derived like CopyLabelResponse: the stuck text against the book's pattern for the copy's
  // number, which its template gives by replacing the mark
  private static Predicate labelState(
      Root<Copy> copy, CriteriaQuery<?> query, CriteriaBuilder cb, Set<LabelState> states) {
    List<Predicate> any = new ArrayList<>();
    if (states.contains(LabelState.NO_PATTERN)) {
      any.add(cb.not(hasPattern(copy, query, cb, pattern -> cb.conjunction())));
    }
    if (states.contains(LabelState.UNLABELLED)) {
      any.add(
          cb.and(
              cb.isNull(copy.get("placedText")),
              hasPattern(copy, query, cb, pattern -> cb.conjunction())));
    }
    if (states.contains(LabelState.LABELLED)) {
      any.add(
          hasPattern(
              copy,
              query,
              cb,
              pattern -> cb.equal(copy.get("placedText"), text(copy, pattern, cb))));
    }
    if (states.contains(LabelState.OUTDATED)) {
      any.add(
          hasPattern(
              copy,
              query,
              cb,
              pattern -> cb.notEqual(copy.get("placedText"), text(copy, pattern, cb))));
    }
    return cb.or(any.toArray(Predicate[]::new));
  }

  // The copy's book has a pattern in its library that meets the condition
  private static Predicate hasPattern(
      Root<Copy> copy,
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      Function<Root<BookLabel>, Predicate> condition) {
    Subquery<Long> sub = query.subquery(Long.class);
    Root<BookLabel> pattern = sub.from(BookLabel.class);
    sub.select(pattern.get("id"))
        .where(
            cb.equal(pattern.get("library").get("id"), copy.get("library").get("id")),
            cb.equal(pattern.get("book").get("id"), copy.get("book").get("id")),
            condition.apply(pattern));
    return cb.exists(sub);
  }

  // What the copy should show: its pattern's template with its number for the mark
  private static Expression<String> text(
      Root<Copy> copy, Root<BookLabel> pattern, CriteriaBuilder cb) {
    return cb.function(
        "replace",
        String.class,
        pattern.get("textTemplate"),
        cb.literal(LabelTextComposer.COPY_NUMBER_MARK),
        cb.function("str", String.class, copy.get("iteration")));
  }
}

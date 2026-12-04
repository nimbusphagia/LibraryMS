package com.nimbusphagia.library.loan.internal.repository;

import com.nimbusphagia.library.loan.internal.dto.visitor.VisitorFilter;
import com.nimbusphagia.library.loan.internal.entity.Reputation;
import com.nimbusphagia.library.loan.internal.entity.Visitor;
import com.nimbusphagia.library.loan.internal.entity.VisitorStats;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.data.jpa.domain.Specification;

public final class VisitorSpecifications {
  private VisitorSpecifications() {}

  public static Specification<Visitor> from(Long institutionId, VisitorFilter f) {
    Specification<Visitor> base =
        (root, query, cb) -> {
          List<Predicate> predicates = new ArrayList<>();
          predicates.add(cb.equal(root.get("institutionId"), institutionId));

          if (f.search() != null) {
            String pattern = "%" + escapeLike(f.search().toLowerCase()) + "%";
            predicates.add(cb.like(cb.lower(root.get("name")), pattern, '\\'));
          }
          if (f.roleId() != null) {
            predicates.add(cb.equal(root.get("role").get("id"), f.roleId()));
          }
          if (f.gradeId() != null) {
            predicates.add(cb.equal(root.get("grade").get("id"), f.gradeId()));
          }
          if (f.active() != null) {
            predicates.add(cb.equal(root.get("active"), f.active()));
          }
          return cb.and(predicates.toArray(Predicate[]::new));
        };
    return base.and(stats(institutionId, f.reputation(), f.hasIncidents(), f.hasOverdueLoans()));
  }

  // Null or empty arguments don't filter
  public static Specification<Visitor> stats(
      Long institutionId, Set<Reputation> reputation, Boolean hasIncidents, Boolean hasOverdue) {
    return (root, query, cb) -> {
      if (reputation.isEmpty() && hasIncidents == null && hasOverdue == null) return null;

      Subquery<Long> matching = query.subquery(Long.class);
      Root<VisitorStats> stats = matching.from(VisitorStats.class);
      List<Predicate> predicates = new ArrayList<>();
      // A constant institution lets the view's filter reach its aggregates
      predicates.add(cb.equal(stats.get("institutionId"), institutionId));
      if (!reputation.isEmpty()) {
        predicates.add(stats.get("reputation").in(reputation));
      }
      if (hasIncidents != null) {
        predicates.add(
            hasIncidents
                ? cb.gt(stats.get("incidentPoints"), 0)
                : cb.equal(stats.get("incidentPoints"), 0));
      }
      if (hasOverdue != null) {
        predicates.add(
            hasOverdue
                ? cb.gt(stats.get("overdueLoans"), 0)
                : cb.equal(stats.get("overdueLoans"), 0));
      }
      matching.select(stats.get("visitorId")).where(predicates.toArray(Predicate[]::new));
      return root.get("id").in(matching);
    };
  }

  private static String escapeLike(String s) {
    return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }
}

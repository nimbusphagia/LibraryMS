package com.nimbusphagia.library.shared.persistence;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;

public final class TextSearch {
  private TextSearch() {}

  public static String pattern(String search) {
    return "%" + escapeLike(search.strip()) + "%";
  }

  // Case- and accent-insensitive LIKE against a pattern built by pattern()
  public static Predicate contains(CriteriaBuilder cb, Expression<String> expr, String pattern) {
    return cb.like(cb.lower(unaccent(cb, expr)), cb.lower(unaccent(cb, cb.literal(pattern))), '\\');
  }

  public static String escapeLike(String s) {
    return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }

  private static Expression<String> unaccent(CriteriaBuilder cb, Expression<String> expr) {
    return cb.function("unaccent", String.class, expr);
  }
}

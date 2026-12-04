package com.nimbusphagia.library.loan.internal.dto.visitor;

import com.nimbusphagia.library.loan.internal.entity.Reputation;
import java.util.Set;

public record VisitorFilter(
    String search,
    Long roleId,
    Long gradeId,
    // Active only unless asked otherwise
    Boolean active,
    // Any of them; empty for all
    Set<Reputation> reputation,
    // Incidents in the reputation's 12 months
    Boolean hasIncidents,
    Boolean hasOverdueLoans) {

  public VisitorFilter {
    search = search == null || search.isBlank() ? null : search.strip();
    active = active == null ? Boolean.TRUE : active;
    reputation = reputation == null ? Set.of() : Set.copyOf(reputation);
  }
}

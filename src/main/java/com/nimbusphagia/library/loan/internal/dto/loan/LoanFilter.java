package com.nimbusphagia.library.loan.internal.dto.loan;

import com.nimbusphagia.library.loan.internal.entity.LoanStatus;
import java.time.LocalDate;
import java.util.Set;
import org.springframework.format.annotation.DateTimeFormat;

public record LoanFilter(
    Long visitorId,
    String visitorName,
    // Any of them; empty for all
    Set<LoanStatus> status,
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate createdFrom,
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate createdTo) {

  public LoanFilter {
    visitorName = visitorName == null || visitorName.isBlank() ? null : visitorName.strip();
    status = status == null ? Set.of() : Set.copyOf(status);
  }
}

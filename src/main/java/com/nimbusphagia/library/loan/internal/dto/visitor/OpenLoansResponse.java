package com.nimbusphagia.library.loan.internal.dto.visitor;

import com.nimbusphagia.library.loan.internal.dto.LibraryRef;
import com.nimbusphagia.library.loan.internal.repository.VisitorStatsRepository.LibraryOpenLoans;

// Copies on loan; overdue ones are past their due date, blocking ones past the role's grace days
// too, which is what the loan block counts
public record OpenLoansResponse(LibraryRef library, long open, long overdue, long blocking) {

  public static OpenLoansResponse of(LibraryOpenLoans o) {
    return new OpenLoansResponse(
        LibraryRef.of(o.getLibraryId(), o.getLibraryName()),
        o.getOpen(),
        o.getOverdue(),
        o.getBlocking());
  }
}

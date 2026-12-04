package com.nimbusphagia.library.loan.internal.dto.visitor;

import com.nimbusphagia.library.loan.internal.dto.LibraryRef;
import com.nimbusphagia.library.loan.internal.repository.VisitorStatsRepository.LibraryOpenLoans;

// Copies on loan; overdue counts the role's grace days, as the loan block does
public record OpenLoansResponse(LibraryRef library, long open, long overdue) {

  public static OpenLoansResponse of(LibraryOpenLoans o) {
    return new OpenLoansResponse(
        LibraryRef.of(o.getLibraryId(), o.getLibraryName()), o.getOpen(), o.getOverdue());
  }
}

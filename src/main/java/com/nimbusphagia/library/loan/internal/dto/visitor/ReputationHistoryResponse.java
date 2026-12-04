package com.nimbusphagia.library.loan.internal.dto.visitor;

import com.nimbusphagia.library.loan.internal.dto.LibraryRef;
import com.nimbusphagia.library.loan.internal.repository.VisitorStatsRepository.LibraryHistory;

// A null library holds the incidents recorded for the whole institution
public record ReputationHistoryResponse(
    LibraryRef library, long resolved, long late, long damaged, long lost, long incidentPoints) {

  public static ReputationHistoryResponse of(LibraryHistory h) {
    return new ReputationHistoryResponse(
        LibraryRef.of(h.getLibraryId(), h.getLibraryName()),
        h.getResolved(),
        h.getLate(),
        h.getDamaged(),
        h.getLost(),
        h.getIncidentPoints());
  }
}

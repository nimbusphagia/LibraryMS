package com.nimbusphagia.library.loan.internal.dto.loan;

import com.nimbusphagia.library.account.internal.entity.AccountRole;
import com.nimbusphagia.library.loan.internal.entity.LoanMovement;
import com.nimbusphagia.library.loan.internal.entity.LoanStatus;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

// daysLate runs until today while a copy is out, then stays at the latest return's
public record LoanSummaryResponse(
    Long id,
    Long libraryId,
    Long visitorId,
    String visitorName,
    Long loanedById,
    String loanedByName,
    AccountRole loanedByRole,
    Instant createdAt,
    Instant expiresBy,
    LoanStatus status,
    int daysLate,
    long lineCount,
    long openLineCount,
    String notes,
    List<LoanLineDetailResponse> lines) {

  public static LoanSummaryResponse fromEntity(
      LoanMovement m, List<LoanLineDetailResponse> lines, Instant now, ZoneId zone) {
    long openLineCount = lines.stream().filter(l -> l.resolvedAt() == null).count();
    int daysLate =
        openLineCount > 0
            ? m.daysLateAt(now, zone)
            : lines.stream()
                .map(LoanLineDetailResponse::daysLate)
                .filter(Objects::nonNull)
                .mapToInt(Integer::intValue)
                .max()
                .orElse(0);
    return new LoanSummaryResponse(
        m.getId(),
        m.getLibrary().getId(),
        m.getLoanedTo().getId(),
        m.getLoanedTo().getName(),
        m.getLoanedBy().getId(),
        m.getLoanedBy().getFullName(),
        m.getLoanedBy().getRole(),
        m.getCreatedAt(),
        m.getExpiresBy(),
        LoanStatus.of(openLineCount, m.getExpiresBy(), now),
        daysLate,
        lines.size(),
        openLineCount,
        m.getNotes(),
        lines);
  }
}

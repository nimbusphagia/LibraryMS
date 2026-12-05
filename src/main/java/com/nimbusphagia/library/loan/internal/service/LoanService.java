package com.nimbusphagia.library.loan.internal.service;

import com.nimbusphagia.library.account.internal.entity.Account;
import com.nimbusphagia.library.exception.ErrorCodes;
import com.nimbusphagia.library.exception.custom.BadRequestException;
import com.nimbusphagia.library.exception.custom.ConflictException;
import com.nimbusphagia.library.exception.custom.ResourceNotFoundException;
import com.nimbusphagia.library.inventory.InventoryApi;
import com.nimbusphagia.library.inventory.internal.entity.Copy;
import com.nimbusphagia.library.inventory.internal.entity.Library;
import com.nimbusphagia.library.loan.internal.dto.loan.LoanRequest;
import com.nimbusphagia.library.loan.internal.dto.loan.LoanResponse;
import com.nimbusphagia.library.loan.internal.dto.visitor.OpenLoansResponse;
import com.nimbusphagia.library.loan.internal.entity.LoanMovement;
import com.nimbusphagia.library.loan.internal.entity.LoanMovementLine;
import com.nimbusphagia.library.loan.internal.entity.Visitor;
import com.nimbusphagia.library.loan.internal.entity.VisitorRole;
import com.nimbusphagia.library.loan.internal.repository.LoanMovementLineRepository;
import com.nimbusphagia.library.loan.internal.repository.LoanMovementRepository;
import com.nimbusphagia.library.loan.internal.repository.VisitorRepository;
import com.nimbusphagia.library.loan.internal.repository.VisitorStatsRepository;
import com.nimbusphagia.library.organization.AccessGuard;
import com.nimbusphagia.library.organization.OrganizationApi;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class LoanService {

  private final VisitorRepository visitorRepository;
  private final LoanMovementRepository movementRepository;
  private final LoanMovementLineRepository lineRepository;
  private final VisitorStatsRepository statsRepository;
  private final InventoryApi inventoryApi;
  private final EntityManager entityManager;
  private final OrganizationApi organizationApi;
  private final AccessGuard accessGuard;
  private final Clock clock;

  @Transactional
  public LoanResponse create(Long libraryId, LoanRequest request, Long actorId) {
    Set<Long> copyIds = new LinkedHashSet<>(request.copyIds());
    if (copyIds.size() != request.copyIds().size()) {
      throw new BadRequestException("The same copy appears more than once in the request");
    }

    Long institutionId = entityManager.find(Library.class, libraryId).getInstitutionId();
    Visitor visitor =
        visitorRepository
            .findByIdAndInstitutionIdForUpdate(request.visitorId(), institutionId)
            .orElseThrow(() -> new ResourceNotFoundException("Visitor not found"));

    if (!Boolean.TRUE.equals(visitor.getActive())) {
      throw new BadRequestException("This visitor is inactive");
    }
    // Counted across the institution's libraries, like the reputation; the errors list them so
    // the front can point to the library holding the copies
    VisitorRole role = visitor.getRole();
    List<OpenLoansResponse> openLoans =
        statsRepository.findOpenLoansByLibrary(visitor.getId()).stream()
            .map(OpenLoansResponse::of)
            .toList();
    long blocking = openLoans.stream().mapToLong(OpenLoansResponse::blocking).sum();
    if (blocking >= role.getOverdueBlockThreshold()) {
      throw new ConflictException(
          ErrorCodes.OVERDUE_LOANS,
          "The visitor has "
              + blocking
              + " copy(ies) overdue beyond the role's "
              + role.getGraceDays()
              + " grace day(s) ("
              + byLibrary(openLoans, OpenLoansResponse::blocking)
              + "); return them first",
          Map.of("openLoans", openLoans));
    }
    long open = openLoans.stream().mapToLong(OpenLoansResponse::open).sum();
    if (open + copyIds.size() > role.getMaxActiveLoans()) {
      throw new ConflictException(
          ErrorCodes.LOAN_LIMIT_EXCEEDED,
          "Loan limit exceeded: the visitor has "
              + open
              + " open loan(s) ("
              + byLibrary(openLoans, OpenLoansResponse::open)
              + ") and the maximum is "
              + role.getMaxActiveLoans(),
          Map.of("openLoans", openLoans));
    }

    Instant expiresBy = endOfDay(role.getMaxDays(), organizationApi.zoneOfLibrary(libraryId));

    inventoryApi.reserveForLoan(libraryId, copyIds, accessGuard.hasRole("LIBRARIAN"));

    LoanMovement movement =
        movementRepository.save(
            LoanMovement.builder()
                .library(entityManager.getReference(Library.class, libraryId))
                .loanedBy(entityManager.getReference(Account.class, actorId))
                .loanedTo(visitor)
                .expiresBy(expiresBy)
                .notes(request.notes())
                .build());

    List<LoanMovementLine> lines =
        lineRepository.saveAll(
            copyIds.stream()
                .map(
                    id ->
                        LoanMovementLine.builder()
                            .movement(movement)
                            .copy(entityManager.getReference(Copy.class, id))
                            .build())
                .toList());

    return LoanResponse.fromEntity(movement, lines);
  }

  // Helpers
  private Instant endOfDay(int maxDays, ZoneId zone) {
    LocalDate lastDay = LocalDate.now(clock.withZone(zone)).plusDays(maxDays);
    return lastDay.plusDays(1).atStartOfDay(zone).toInstant().minus(1, ChronoUnit.MICROS);
  }

  // "2 in Annex, 1 in Main"
  private static String byLibrary(
      List<OpenLoansResponse> openLoans, ToLongFunction<OpenLoansResponse> count) {
    return openLoans.stream()
        .filter(o -> count.applyAsLong(o) > 0)
        .map(o -> count.applyAsLong(o) + " in " + o.library().name())
        .collect(Collectors.joining(", "));
  }
}

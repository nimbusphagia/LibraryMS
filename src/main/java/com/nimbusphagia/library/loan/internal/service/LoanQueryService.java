package com.nimbusphagia.library.loan.internal.service;

import com.nimbusphagia.library.catalog.BookLabelData;
import com.nimbusphagia.library.catalog.CatalogApi;
import com.nimbusphagia.library.exception.custom.BadRequestException;
import com.nimbusphagia.library.exception.custom.ResourceNotFoundException;
import com.nimbusphagia.library.inventory.InventoryApi;
import com.nimbusphagia.library.inventory.internal.entity.Copy;
import com.nimbusphagia.library.loan.internal.dto.loan.LoanCountResponse;
import com.nimbusphagia.library.loan.internal.dto.loan.LoanDetailResponse;
import com.nimbusphagia.library.loan.internal.dto.loan.LoanFilter;
import com.nimbusphagia.library.loan.internal.dto.loan.LoanLineDetailResponse;
import com.nimbusphagia.library.loan.internal.dto.loan.LoanSummaryResponse;
import com.nimbusphagia.library.loan.internal.dto.visitor.VisitorResponse;
import com.nimbusphagia.library.loan.internal.entity.LoanMovement;
import com.nimbusphagia.library.loan.internal.entity.LoanMovementLine;
import com.nimbusphagia.library.loan.internal.entity.LoanStatus;
import com.nimbusphagia.library.loan.internal.repository.LoanMovementLineRepository;
import com.nimbusphagia.library.loan.internal.repository.LoanMovementRepository;
import com.nimbusphagia.library.loan.internal.repository.LoanSpecifications;
import com.nimbusphagia.library.organization.OrganizationApi;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class LoanQueryService {
  private final LoanMovementRepository movementRepository;
  private final LoanMovementLineRepository lineRepository;
  private final CatalogApi catalogApi;
  private final InventoryApi inventoryApi;
  private final OrganizationApi organizationApi;
  private final VisitorService visitorService;
  private final Clock clock;

  @Transactional(readOnly = true)
  public Page<LoanSummaryResponse> findAll(Long libraryId, LoanFilter filter, Pageable pageable) {
    if (filter.createdFrom() != null
        && filter.createdTo() != null
        && filter.createdFrom().isAfter(filter.createdTo())) {
      throw new BadRequestException("createdFrom must not be after createdTo");
    }
    Instant now = clock.instant();
    ZoneId zone = organizationApi.zoneOfLibrary(libraryId);

    Page<LoanMovement> page =
        movementRepository.findAll(LoanSpecifications.from(libraryId, filter, now, zone), pageable);
    Map<Long, List<LoanLineDetailResponse>> lines =
        linesOf(page.getContent().stream().map(LoanMovement::getId).toList());

    return page.map(
        m ->
            LoanSummaryResponse.fromEntity(
                m, lines.getOrDefault(m.getId(), List.of()), now, zone));
  }

  @Transactional(readOnly = true)
  public LoanCountResponse summarize(Long libraryId) {
    Instant now = clock.instant();
    ZoneId zone = organizationApi.zoneOfLibrary(libraryId);
    return new LoanCountResponse(
        count(libraryId, LoanStatus.OPEN, now, zone),
        count(libraryId, LoanStatus.OVERDUE, now, zone),
        count(libraryId, LoanStatus.CLOSED, now, zone));
  }

  @Transactional(readOnly = true)
  public LoanDetailResponse findOne(Long libraryId, Long loanId) {
    LoanMovement movement =
        movementRepository
            .findDetailedById(loanId)
            .filter(m -> m.getLibrary().getId().equals(libraryId))
            .orElseThrow(() -> new ResourceNotFoundException("Loan not found in this library"));

    List<LoanLineDetailResponse> lines = linesOf(List.of(loanId)).getOrDefault(loanId, List.of());
    long openLines = lines.stream().filter(l -> l.resolvedAt() == null).count();

    return new LoanDetailResponse(
        movement.getId(),
        libraryId,
        VisitorResponse.fromEntity(
            movement.getLoanedTo(), visitorService.reputationOf(movement.getLoanedTo().getId())),
        movement.getLoanedBy().getId(),
        movement.getLoanedBy().getFullName(),
        movement.getCreatedAt(),
        movement.getExpiresBy(),
        LoanStatus.of(openLines, movement.getExpiresBy(), clock.instant()),
        movement.getNotes(),
        lines);
  }

  // Helpers

  private long count(Long libraryId, LoanStatus status, Instant now, ZoneId zone) {
    LoanFilter filter = new LoanFilter(null, null, Set.of(status), null, null);
    return movementRepository.count(LoanSpecifications.from(libraryId, filter, now, zone));
  }

  // By loan id
  private Map<Long, List<LoanLineDetailResponse>> linesOf(List<Long> loanIds) {
    if (loanIds.isEmpty()) return Map.of();
    List<LoanMovementLine> lines = lineRepository.findByMovementIdInOrderByIdAsc(loanIds);
    Map<Long, BookLabelData> books =
        catalogApi.getBookLabelData(
            lines.stream().map(l -> l.getCopy().getBook().getId()).collect(Collectors.toSet()));
    Map<Long, String> labels =
        inventoryApi.getLabelTexts(
            lines.stream().map(l -> l.getCopy().getId()).collect(Collectors.toSet()));
    return lines.stream()
        .collect(
            Collectors.groupingBy(
                l -> l.getMovement().getId(),
                Collectors.mapping(l -> toResponse(l, books, labels), Collectors.toList())));
  }

  private static LoanLineDetailResponse toResponse(
      LoanMovementLine line, Map<Long, BookLabelData> books, Map<Long, String> labels) {
    Copy copy = line.getCopy();
    Long bookId = copy.getBook().getId();
    BookLabelData book = books.get(bookId);
    return new LoanLineDetailResponse(
        line.getId(),
        copy.getId(),
        bookId,
        book == null ? null : book.title(),
        copy.getIteration(),
        labels.get(copy.getId()),
        copy.isDamaged(),
        line.getResolvedAt(),
        line.getResolvedBy() == null ? null : line.getResolvedBy().getId(),
        line.getResolvedBy() == null ? null : line.getResolvedBy().getFullName(),
        line.getOutcome(),
        line.getDaysLate());
  }
}

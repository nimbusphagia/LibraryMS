package com.nimbusphagia.library.loan.internal.service;

import com.nimbusphagia.library.exception.custom.BadRequestException;
import com.nimbusphagia.library.inventory.DailyStockMovements;
import com.nimbusphagia.library.inventory.InventoryApi;
import com.nimbusphagia.library.loan.internal.dto.activity.ActivityDayResponse;
import com.nimbusphagia.library.loan.internal.repository.DailyCount;
import com.nimbusphagia.library.loan.internal.repository.LoanMovementLineRepository;
import com.nimbusphagia.library.loan.internal.repository.LoanMovementRepository;
import com.nimbusphagia.library.organization.OrganizationApi;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ActivityService {
  // A year drawn by weeks, as a calendar heatmap does
  static final int MAX_DAYS = 53 * 7;

  private final LoanMovementRepository movementRepository;
  private final LoanMovementLineRepository lineRepository;
  private final InventoryApi inventoryApi;
  private final OrganizationApi organizationApi;
  private final Clock clock;

  // Days are the library's; to defaults to today and from to a year before it. Days without
  // activity are left out
  @Transactional(readOnly = true)
  public List<ActivityDayResponse> findByDay(Long libraryId, LocalDate from, LocalDate to) {
    ZoneId zone = organizationApi.zoneOfLibrary(libraryId);
    LocalDate last = to != null ? to : LocalDate.now(clock.withZone(zone));
    LocalDate first = from != null ? from : last.minusYears(1).plusDays(1);
    if (first.isAfter(last)) {
      throw new BadRequestException("from must not be after to");
    }
    if (ChronoUnit.DAYS.between(first, last) >= MAX_DAYS) {
      throw new BadRequestException("The range spans at most " + MAX_DAYS + " days");
    }

    Instant start = first.atStartOfDay(zone).toInstant();
    Instant end = last.plusDays(1).atStartOfDay(zone).toInstant();
    Map<LocalDate, long[]> days = new TreeMap<>();
    for (DailyCount d : movementRepository.countByDay(libraryId, start, end, zone.getId())) {
      days.computeIfAbsent(d.getDay(), k -> new long[4])[0] = d.getCount();
    }
    for (DailyCount d : lineRepository.countResolvedByDay(libraryId, start, end, zone.getId())) {
      days.computeIfAbsent(d.getDay(), k -> new long[4])[1] = d.getCount();
    }
    for (DailyStockMovements d : inventoryApi.countMovementsByDay(libraryId, start, end, zone)) {
      long[] counts = days.computeIfAbsent(d.day(), k -> new long[4]);
      counts[2] = d.entries();
      counts[3] = d.exits();
    }

    return days.entrySet().stream()
        .map(
            e -> {
              long[] c = e.getValue();
              return new ActivityDayResponse(e.getKey(), c[0], c[1], c[2], c[3]);
            })
        .toList();
  }
}

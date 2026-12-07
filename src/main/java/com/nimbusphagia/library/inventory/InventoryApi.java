package com.nimbusphagia.library.inventory;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

public interface InventoryApi {

  // By copy id: the label stuck on the copy or, without one, the one it should show. Copies
  // without either are left out
  Map<Long, String> getLabelTexts(Set<Long> copyIds);

  // Damaged copies are only lent when allowDamaged is set
  void reserveForLoan(Long libraryId, Set<Long> copyIds, boolean allowDamaged);

  // Damaged returns are marked damaged, with the notes as the reason
  void releaseFromLoan(
      Long libraryId, Set<Long> copyIds, boolean damaged, Long actorId, String notes);

  // Keys are copy ids, values the loan lines that lost or discarded them
  void registerLoanLoss(Long libraryId, Map<Long, Long> loanLineByCopy, Long actorId, String notes);

  void registerLoanDiscard(
      Long libraryId, Map<Long, Long> loanLineByCopy, Long actorId, String notes);

  // Days in the zone with any movement signed in [from, to), in order
  List<DailyStockMovements> countMovementsByDay(
      Long libraryId, Instant from, Instant to, ZoneId zone);
}

package com.nimbusphagia.library.inventory.internal.service;

import com.nimbusphagia.library.exception.ErrorCodes;
import com.nimbusphagia.library.exception.custom.BadRequestException;
import com.nimbusphagia.library.exception.custom.ForbiddenException;
import com.nimbusphagia.library.inventory.DailyStockMovements;
import com.nimbusphagia.library.inventory.InventoryApi;
import com.nimbusphagia.library.inventory.internal.dto.label.CopyLabelResponse;
import com.nimbusphagia.library.inventory.internal.entity.Copy;
import com.nimbusphagia.library.inventory.internal.entity.CopyStatus;
import com.nimbusphagia.library.inventory.internal.entity.MovementReason;
import com.nimbusphagia.library.inventory.internal.repository.CopyRepository;
import com.nimbusphagia.library.inventory.internal.repository.StockMovementRepository;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class InventoryApiImpl implements InventoryApi {
  private final LibraryService libraryService;
  private final CopyRepository copyRepository;
  private final StockMovementRepository stockMovementRepository;
  private final StockMovementService stockMovementService;
  private final CopyService copyService;
  private final LabelService labelService;

  @Override
  @Transactional(readOnly = true)
  public Map<Long, String> getLabelTexts(Set<Long> copyIds) {
    Map<Long, String> texts = new HashMap<>();
    for (CopyLabelResponse label :
        labelService.labelsOf(copyRepository.findAllById(copyIds)).values()) {
      String text = label.placedText() != null ? label.placedText() : label.text();
      if (text != null) {
        texts.put(label.copyId(), text);
      }
    }
    return texts;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void reserveForLoan(Long libraryId, Set<Long> copyIds, boolean allowDamaged) {
    if (copyIds.isEmpty()) {
      return;
    }
    libraryService.findActive(libraryId);

    List<Copy> copies = copyService.lockInLibrary(libraryId, copyIds);
    for (Copy copy : copies) {
      if (copy.getStatus() != CopyStatus.AVAILABLE) {
        throw new BadRequestException(
            "Copy " + copy.getId() + " is " + copy.getStatus() + " and cannot be loaned");
      }
      if (copy.isDamaged() && !allowDamaged) {
        throw new ForbiddenException(
            ErrorCodes.REQUIRES_LIBRARIAN,
            "Copy " + copy.getId() + " is damaged; ask a librarian to lend it");
      }
    }

    for (Copy copy : copies) {
      copy.setStatus(CopyStatus.ON_LOAN);
    }
    copyRepository.saveAllAndFlush(copies);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void releaseFromLoan(
      Long libraryId, Set<Long> copyIds, boolean damaged, Long actorId, String notes) {
    if (copyIds.isEmpty()) {
      return;
    }

    List<Copy> copies = copyService.lockInLibrary(libraryId, copyIds);
    for (Copy copy : copies) {
      if (copy.getStatus() != CopyStatus.ON_LOAN) {
        throw new BadRequestException(
            "Copy " + copy.getId() + " is " + copy.getStatus() + " and is not on loan");
      }
    }

    for (Copy copy : copies) {
      copy.setStatus(CopyStatus.AVAILABLE);
    }
    copyRepository.saveAllAndFlush(copies);
    if (damaged) {
      for (Copy copy : copies) {
        if (!copy.isDamaged()) {
          copyService.markDamaged(copy, actorId, notes);
        }
      }
    }
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void registerLoanLoss(
      Long libraryId, Map<Long, Long> loanLineByCopy, Long actorId, String notes) {
    if (!loanLineByCopy.isEmpty()) {
      stockMovementService.registerLoanExit(
          libraryId, MovementReason.LOSS, loanLineByCopy, notes, actorId);
    }
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void registerLoanDiscard(
      Long libraryId, Map<Long, Long> loanLineByCopy, Long actorId, String notes) {
    if (!loanLineByCopy.isEmpty()) {
      stockMovementService.registerLoanExit(
          libraryId, MovementReason.DAMAGE, loanLineByCopy, notes, actorId);
    }
  }

  @Override
  @Transactional(readOnly = true)
  public List<DailyStockMovements> countMovementsByDay(
      Long libraryId, Instant from, Instant to, ZoneId zone) {
    return stockMovementRepository.countByDay(libraryId, from, to, zone.getId()).stream()
        .map(d -> new DailyStockMovements(d.getDay(), d.getEntries(), d.getExits()))
        .toList();
  }
}

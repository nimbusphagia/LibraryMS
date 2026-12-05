package com.nimbusphagia.library.inventory.internal.dto.copy;

import com.nimbusphagia.library.inventory.internal.entity.CopyStatus;
import java.util.Set;

// status takes any of several; without one, the copies still in the inventory, like a shelf's
public record CopyFilter(Long bookId, Long shelfId, Set<CopyStatus> status, Boolean unlabeled) {

  public CopyFilter {
    status = status == null || status.isEmpty() ? CopyStatus.numberHolding() : Set.copyOf(status);
  }
}

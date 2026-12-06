package com.nimbusphagia.library.inventory.internal.dto.copy;

import com.nimbusphagia.library.inventory.internal.dto.label.LabelState;
import com.nimbusphagia.library.inventory.internal.entity.CopyStatus;
import java.util.Set;

// status takes any of several; without one, the copies still in the inventory, like a shelf's.
// labelState takes any of several too; without one, any state.
public record CopyFilter(
    Long bookId, Long shelfId, Set<CopyStatus> status, Set<LabelState> labelState) {

  public CopyFilter {
    status = status == null || status.isEmpty() ? CopyStatus.numberHolding() : Set.copyOf(status);
    labelState = labelState == null ? Set.of() : Set.copyOf(labelState);
  }
}

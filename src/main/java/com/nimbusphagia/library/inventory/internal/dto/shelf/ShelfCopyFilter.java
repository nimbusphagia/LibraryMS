package com.nimbusphagia.library.inventory.internal.dto.shelf;

import com.nimbusphagia.library.inventory.internal.entity.CopyStatus;
import java.util.Set;

// q matches the title or the stuck label; status defaults to the copies on the shelf
public record ShelfCopyFilter(String q, Boolean damaged, Set<CopyStatus> status) {

  public ShelfCopyFilter {
    q = q == null || q.isBlank() ? null : q.strip();
    status = status == null || status.isEmpty() ? CopyStatus.numberHolding() : Set.copyOf(status);
  }
}

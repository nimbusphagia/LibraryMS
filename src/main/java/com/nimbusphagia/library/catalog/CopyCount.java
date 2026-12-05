package com.nimbusphagia.library.catalog;

// available counts the copies that can be lent; damaged, the ones on the shelves to repair
public record CopyCount(long total, long available, long damaged, long outdatedLabels) {
  public static final CopyCount NONE = new CopyCount(0, 0, 0, 0);
}

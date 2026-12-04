package com.nimbusphagia.library.loan.internal.dto;

import com.nimbusphagia.library.inventory.internal.entity.Library;

public record LibraryRef(Long id, String name) {

  public static LibraryRef fromEntity(Library library) {
    return library == null ? null : new LibraryRef(library.getId(), library.getName());
  }

  public static LibraryRef of(Long id, String name) {
    return id == null ? null : new LibraryRef(id, name);
  }
}

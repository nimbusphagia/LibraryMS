package com.nimbusphagia.library.inventory.internal.dto.shelf;

import com.nimbusphagia.library.catalog.CopyCount;
import com.nimbusphagia.library.inventory.internal.entity.Shelf;

// copies counts the ones on the shelf: available or on loan
public record ShelfResponse(
    Long id,
    Long libraryId,
    String name,
    String description,
    boolean defaultShelf,
    CopyCount copies) {

  public static ShelfResponse of(Shelf shelf, CopyCount copies) {
    return new ShelfResponse(
        shelf.getId(),
        shelf.getLibrary().getId(),
        shelf.getName(),
        shelf.getDescription(),
        shelf.isDefaultShelf(),
        copies);
  }
}

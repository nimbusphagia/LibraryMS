package com.nimbusphagia.library.inventory.internal.controller;

import com.nimbusphagia.library.catalog.CopyCount;
import com.nimbusphagia.library.inventory.internal.service.CopyService;
import com.nimbusphagia.library.shared.security.StaffOnly;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

// A book's stock in one library; a book without copies there counts zero
@RestController
@StaffOnly
@RequiredArgsConstructor
class BookStockController {
  private final CopyService copyService;

  @GetMapping("/api/libraries/{libraryId}/books/{bookId}/stock")
  CopyCount count(@PathVariable Long libraryId, @PathVariable Long bookId) {
    return copyService.countBook(libraryId, bookId);
  }
}

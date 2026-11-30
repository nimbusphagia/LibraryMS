package com.nimbusphagia.library.catalog;

// books counts the titles with copies on the shelves; copies, every copy among them
public record StockSummary(long books, CopyCount copies) {}

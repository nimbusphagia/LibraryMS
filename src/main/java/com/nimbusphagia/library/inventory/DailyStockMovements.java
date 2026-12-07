package com.nimbusphagia.library.inventory;

import java.time.LocalDate;

// Movements signed on a day; exits caused by a loan's outcome are left out
public record DailyStockMovements(LocalDate day, long entries, long exits) {}

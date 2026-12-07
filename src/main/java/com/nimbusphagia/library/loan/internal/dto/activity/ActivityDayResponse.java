package com.nimbusphagia.library.loan.internal.dto.activity;

import java.time.LocalDate;

// returns counts copies, whatever their outcome; entries and exits, stock movements signed by hand
public record ActivityDayResponse(
    LocalDate date, long loans, long returns, long entries, long exits) {}

package com.nimbusphagia.library.loan.internal.dto.loan;

// Loans by status; open leaves out the overdue ones
public record LoanCountResponse(long open, long overdue, long closed) {}

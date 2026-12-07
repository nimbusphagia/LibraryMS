package com.nimbusphagia.library.loan.internal.repository;

import java.time.LocalDate;

public interface DailyCount {
  LocalDate getDay();

  long getCount();
}

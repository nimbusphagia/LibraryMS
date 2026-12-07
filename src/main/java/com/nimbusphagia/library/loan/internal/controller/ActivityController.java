package com.nimbusphagia.library.loan.internal.controller;

import com.nimbusphagia.library.loan.internal.dto.activity.ActivityDayResponse;
import com.nimbusphagia.library.loan.internal.service.ActivityService;
import com.nimbusphagia.library.shared.security.StaffOnly;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// Loans, returns and stock movements by day, for a calendar heatmap
@RestController
@RequestMapping("/api/libraries/{libraryId}/activity")
@StaffOnly
@RequiredArgsConstructor
class ActivityController {
  private final ActivityService activityService;

  @GetMapping
  List<ActivityDayResponse> findByDay(
      @PathVariable Long libraryId,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate to) {
    return activityService.findByDay(libraryId, from, to);
  }
}

package com.nimbusphagia.library.loan.internal.repository;

import com.nimbusphagia.library.loan.internal.entity.VisitorStats;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface VisitorStatsRepository extends JpaRepository<VisitorStats, Long> {

  interface LibraryHistory {
    Long getLibraryId();

    String getLibraryName();

    long getResolved();

    long getLate();

    long getDamaged();

    long getLost();

    long getIncidentPoints();
  }

  interface LibraryOpenLoans {
    Long getLibraryId();

    String getLibraryName();

    long getOpen();

    long getOverdue();

    long getBlocking();
  }

  // The institution keeps the view from aggregating every other institution's visitors
  List<VisitorStats> findByInstitutionIdAndVisitorIdIn(
      Long institutionId, Collection<Long> visitorIds);

  // Incidents without a library come last, with a null library
  @Query(
      nativeQuery = true,
      value =
          """
          SELECT h.library_id AS libraryId, lib.name AS libraryName, h.resolved, h.late,
                 h.damaged, h.lost, h.incident_points AS incidentPoints
          FROM visitor_history_by_library h
          LEFT JOIN library lib ON lib.id = h.library_id
          WHERE h.visitor_id = :visitorId
          ORDER BY lib.name NULLS LAST
          """)
  List<LibraryHistory> findHistoryByLibrary(@Param("visitorId") Long visitorId);

  @Query(
      nativeQuery = true,
      value =
          """
          SELECT o.library_id AS libraryId, lib.name AS libraryName, o.open, o.overdue,
                 o.blocking
          FROM visitor_open_loans_by_library o
          JOIN library lib ON lib.id = o.library_id
          WHERE o.visitor_id = :visitorId
          ORDER BY lib.name
          """)
  List<LibraryOpenLoans> findOpenLoansByLibrary(@Param("visitorId") Long visitorId);
}

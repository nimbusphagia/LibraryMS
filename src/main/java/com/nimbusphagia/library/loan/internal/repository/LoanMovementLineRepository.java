package com.nimbusphagia.library.loan.internal.repository;

import com.nimbusphagia.library.loan.internal.entity.LoanMovementLine;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LoanMovementLineRepository extends JpaRepository<LoanMovementLine, Long> {

  @EntityGraph(attributePaths = {"copy", "resolvedBy"})
  List<LoanMovementLine> findByMovementIdInOrderByIdAsc(Collection<Long> movementIds);

  boolean existsByMovementLoanedToIdAndResolvedAtIsNull(Long visitorId);

  interface VisitorCopies {
    Long getVisitorId();

    long getCopies();
  }

  // Every copy ever lent to each of them in the library, resolved or not; those without any are left out
  @Query(
      """
      SELECT l.movement.loanedTo.id AS visitorId, COUNT(l) AS copies
      FROM LoanMovementLine l
      WHERE l.movement.library.id = :libraryId AND l.movement.loanedTo.id IN :visitorIds
      GROUP BY l.movement.loanedTo.id
      """)
  List<VisitorCopies> countByVisitorInLibrary(
      @Param("libraryId") Long libraryId, @Param("visitorIds") Collection<Long> visitorIds);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      """
      SELECT l FROM LoanMovementLine l
      WHERE l.movement.id = :loanId AND l.id IN :ids
      ORDER BY l.id
      """)
  List<LoanMovementLine> findByMovementIdAndIdInForUpdate(
      @Param("loanId") Long loanId, @Param("ids") Set<Long> ids);

  // Copies resolved each day in the zone, within [from, to), whatever the outcome
  @Query(
      nativeQuery = true,
      value =
          """
          SELECT CAST(l.resolved_at AT TIME ZONE :zone AS date) AS day, COUNT(*) AS count
          FROM loan_movement_line l
          JOIN loan_movement m ON m.id = l.loan_movement_id
          WHERE m.library_id = :libraryId AND l.resolved_at >= :from AND l.resolved_at < :to
          GROUP BY day
          """)
  List<DailyCount> countResolvedByDay(
      @Param("libraryId") Long libraryId,
      @Param("from") Instant from,
      @Param("to") Instant to,
      @Param("zone") String zone);
}

package com.nimbusphagia.library.loan.internal.repository;

import com.nimbusphagia.library.loan.internal.entity.LoanMovementLine;
import jakarta.persistence.LockModeType;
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
}

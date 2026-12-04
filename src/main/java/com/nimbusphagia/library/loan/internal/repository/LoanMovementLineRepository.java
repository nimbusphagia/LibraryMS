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

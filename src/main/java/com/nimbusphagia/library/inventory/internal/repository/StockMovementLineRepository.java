package com.nimbusphagia.library.inventory.internal.repository;

import com.nimbusphagia.library.inventory.internal.entity.MovementReason;
import com.nimbusphagia.library.inventory.internal.entity.StockMovementLine;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StockMovementLineRepository extends JpaRepository<StockMovementLine, Long> {

  interface LineCount {
    Long getMovementId();

    Long getTotal();
  }

  @Query(
      """
      SELECT l.movement.id AS movementId, COUNT(l) AS total
      FROM StockMovementLine l
      WHERE l.movement.id IN :ids
      GROUP BY l.movement.id
      """)
  List<LineCount> countByMovementIds(@Param("ids") Collection<Long> ids);

  interface ReasonCount {
    MovementReason getReason();

    Long getTotal();
  }

  // Copies the library moved, by reason; a loss a recovery undid no longer counts
  @Query(
      """
      SELECT m.reason AS reason, COUNT(l) AS total
      FROM StockMovementLine l JOIN l.movement m
      WHERE m.library.id = :libraryId
        AND NOT EXISTS (SELECT r FROM StockMovementLine r WHERE r.recoveredLine = l)
      GROUP BY m.reason
      """)
  List<ReasonCount> countByReason(@Param("libraryId") Long libraryId);

  @EntityGraph(attributePaths = {"copy", "copy.shelf"})
  List<StockMovementLine> findByMovementIdOrderByCopyBookIdAscCopyIterationAsc(Long movementId);

  Optional<StockMovementLine> findFirstByCopyIdAndMovementReasonOrderByIdDesc(
      Long copyId, MovementReason reason);
}

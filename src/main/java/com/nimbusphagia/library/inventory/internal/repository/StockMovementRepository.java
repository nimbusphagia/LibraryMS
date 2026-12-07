package com.nimbusphagia.library.inventory.internal.repository;

import com.nimbusphagia.library.inventory.internal.entity.StockMovement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StockMovementRepository
    extends JpaRepository<StockMovement, Long>, JpaSpecificationExecutor<StockMovement> {

  interface DailyCounts {
    LocalDate getDay();

    long getEntries();

    long getExits();
  }

  @Override
  @EntityGraph(attributePaths = {"signedBy"})
  Page<StockMovement> findAll(Specification<StockMovement> spec, Pageable pageable);

  @EntityGraph(attributePaths = {"signedBy"})
  Optional<StockMovement> findDetailedById(Long id);

  // Exits a loan's outcome caused are left out: the loan counts them as returns
  @Query(
      nativeQuery = true,
      value =
          """
          SELECT CAST(m.created_at AT TIME ZONE :zone AS date) AS day,
                 COUNT(*) FILTER (WHERE m.type = 'ENTRY') AS entries,
                 COUNT(*) FILTER (WHERE m.type = 'EXIT') AS exits
          FROM stock_movement m
          WHERE m.library_id = :libraryId
            AND m.created_at >= :from AND m.created_at < :to
            AND NOT EXISTS (
              SELECT 1 FROM stock_movement_line l
              WHERE l.movement_id = m.id AND l.loan_line_id IS NOT NULL)
          GROUP BY day
          ORDER BY day
          """)
  List<DailyCounts> countByDay(
      @Param("libraryId") Long libraryId,
      @Param("from") Instant from,
      @Param("to") Instant to,
      @Param("zone") String zone);
}

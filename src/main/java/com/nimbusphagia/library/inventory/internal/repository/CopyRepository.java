package com.nimbusphagia.library.inventory.internal.repository;

import com.nimbusphagia.library.inventory.internal.entity.Copy;
import com.nimbusphagia.library.inventory.internal.entity.CopyStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CopyRepository extends JpaRepository<Copy, Long>, JpaSpecificationExecutor<Copy> {

  @EntityGraph(attributePaths = {"library", "book", "shelf"})
  @Query("SELECT c FROM Copy c WHERE c.id = :id")
  Optional<Copy> findDetailedById(@Param("id") Long id);

  @Override
  @EntityGraph(attributePaths = {"shelf"})
  Page<Copy> findAll(Specification<Copy> spec, Pageable pageable);

  @Query(
      """
      SELECT COALESCE(MAX(c.iteration), 0) FROM Copy c
      WHERE c.library.id = :libraryId
        AND c.book.id = :bookId
        AND c.status IN :statuses
      """)
  int findMaxHeldIteration(
      @Param("libraryId") Long libraryId,
      @Param("bookId") Long bookId,
      @Param("statuses") Set<CopyStatus> statuses);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @EntityGraph(attributePaths = {"shelf"})
  @Query("SELECT c FROM Copy c WHERE c.id IN :ids ORDER BY c.id")
  List<Copy> findAllByIdInForUpdate(@Param("ids") Set<Long> ids);

  boolean existsByLibraryIdAndBookIdAndIterationAndStatusIn(
      Long libraryId, Long bookId, Integer iteration, Set<CopyStatus> statuses);

  boolean existsByShelfId(Long shelfId);

  @EntityGraph(attributePaths = {"book", "placedBy"})
  List<Copy> findByLibraryIdAndStatusInOrderById(Long libraryId, Set<CopyStatus> statuses);

  @EntityGraph(attributePaths = {"placedBy"})
  List<Copy> findByLibraryIdAndStatusIn(Long libraryId, Set<CopyStatus> statuses);

  @EntityGraph(attributePaths = {"placedBy"})
  List<Copy> findByShelfIdAndStatusIn(Long shelfId, Set<CopyStatus> statuses);

  // In label order, as they stand on the shelf; copies of books without a pattern go last
  @EntityGraph(attributePaths = {"shelf", "placedBy"})
  @Query(
      value =
          """
          SELECT c FROM Copy c
          LEFT JOIN BookLabel bl ON bl.library = c.library AND bl.book = c.book
          WHERE c.shelf.id = :shelfId
            AND c.status IN :statuses
            AND (:damaged = FALSE OR c.damagedAt IS NOT NULL)
            AND (LOWER(FUNCTION('unaccent', c.book.title))
                   LIKE LOWER(FUNCTION('unaccent', :pattern)) ESCAPE '\\'
              OR LOWER(FUNCTION('unaccent', c.placedText))
                   LIKE LOWER(FUNCTION('unaccent', :pattern)) ESCAPE '\\')
          ORDER BY bl.code ASC NULLS LAST, c.book.title, c.iteration
          """,
      countQuery =
          """
          SELECT COUNT(c) FROM Copy c
          WHERE c.shelf.id = :shelfId
            AND c.status IN :statuses
            AND (:damaged = FALSE OR c.damagedAt IS NOT NULL)
            AND (LOWER(FUNCTION('unaccent', c.book.title))
                   LIKE LOWER(FUNCTION('unaccent', :pattern)) ESCAPE '\\'
              OR LOWER(FUNCTION('unaccent', c.placedText))
                   LIKE LOWER(FUNCTION('unaccent', :pattern)) ESCAPE '\\')
          """)
  Page<Copy> findOnShelf(
      @Param("shelfId") Long shelfId,
      @Param("statuses") Set<CopyStatus> statuses,
      @Param("damaged") boolean damaged,
      @Param("pattern") String pattern,
      Pageable pageable);

  List<Copy> findByLibraryIdAndBookIdAndStatusIn(
      Long libraryId, Long bookId, Set<CopyStatus> statuses);

  List<Copy> findByBookIdInAndStatusIn(Collection<Long> bookIds, Set<CopyStatus> statuses);

  boolean existsByLibraryIdAndPlacedTextIgnoreCaseAndStatusIn(
      Long libraryId, String placedText, Set<CopyStatus> statuses);

  // A copy of another book on the shelves shows one of the texts, given in lower case
  @Query(
      """
      SELECT COUNT(c) > 0 FROM Copy c
      WHERE c.library.id = :libraryId
        AND LOWER(c.placedText) IN :texts
        AND c.status IN :statuses
        AND c.book.id <> :bookId
      """)
  boolean isPlacedOnOtherBook(
      @Param("libraryId") Long libraryId,
      @Param("texts") Collection<String> texts,
      @Param("bookId") Long bookId,
      @Param("statuses") Set<CopyStatus> statuses);

  @EntityGraph(attributePaths = {"placedBy"})
  @Query(
      """
      SELECT c FROM Copy c
      WHERE c.book.id IN :bookIds
        AND c.library.institutionId = :institutionId
        AND (:libraryId IS NULL OR c.library.id = :libraryId)
        AND c.status IN :statuses
      """)
  List<Copy> findInInstitution(
      @Param("institutionId") Long institutionId,
      @Param("libraryId") Long libraryId,
      @Param("bookIds") Set<Long> bookIds,
      @Param("statuses") Set<CopyStatus> statuses);

  @EntityGraph(attributePaths = {"placedBy"})
  @Query(
      """
      SELECT c FROM Copy c
      WHERE c.library.institutionId = :institutionId
        AND (:libraryId IS NULL OR c.library.id = :libraryId)
        AND c.status IN :statuses
      """)
  List<Copy> findAllInInstitution(
      @Param("institutionId") Long institutionId,
      @Param("libraryId") Long libraryId,
      @Param("statuses") Set<CopyStatus> statuses);
}

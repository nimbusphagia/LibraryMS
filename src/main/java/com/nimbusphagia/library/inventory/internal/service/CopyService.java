package com.nimbusphagia.library.inventory.internal.service;

import com.nimbusphagia.library.account.internal.entity.Account;
import com.nimbusphagia.library.catalog.BookLabelData;
import com.nimbusphagia.library.catalog.CatalogApi;
import com.nimbusphagia.library.catalog.CopyCount;
import com.nimbusphagia.library.exception.custom.BadRequestException;
import com.nimbusphagia.library.exception.custom.ConflictException;
import com.nimbusphagia.library.exception.custom.ResourceNotFoundException;
import com.nimbusphagia.library.inventory.internal.dto.copy.CopyConditionEventResponse;
import com.nimbusphagia.library.inventory.internal.dto.copy.CopyFilter;
import com.nimbusphagia.library.inventory.internal.dto.copy.CopyMoveRequest;
import com.nimbusphagia.library.inventory.internal.dto.copy.CopyResponse;
import com.nimbusphagia.library.inventory.internal.dto.label.CopyLabelResponse;
import com.nimbusphagia.library.inventory.internal.dto.label.LabelCountResponse;
import com.nimbusphagia.library.inventory.internal.dto.label.LabelState;
import com.nimbusphagia.library.inventory.internal.entity.Copy;
import com.nimbusphagia.library.inventory.internal.entity.CopyConditionEvent;
import com.nimbusphagia.library.inventory.internal.entity.CopyConditionEventType;
import com.nimbusphagia.library.inventory.internal.entity.CopyStatus;
import com.nimbusphagia.library.inventory.internal.entity.Shelf;
import com.nimbusphagia.library.inventory.internal.repository.CopyConditionEventRepository;
import com.nimbusphagia.library.inventory.internal.repository.CopyRepository;
import com.nimbusphagia.library.inventory.internal.repository.CopySpecifications;
import com.nimbusphagia.library.inventory.internal.repository.ShelfRepository;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CopyService {
  private final ShelfRepository shelfRepository;
  private final CopyRepository copyRepository;
  private final LabelService labelService;
  private final CatalogApi catalogApi;
  private final CopyConditionEventRepository conditionEventRepository;
  private final EntityManager entityManager;
  private final Clock clock;

  @Transactional(readOnly = true)
  public Page<CopyResponse> findAll(Long libraryId, CopyFilter filter, Pageable pageable) {
    Page<Copy> page = copyRepository.findAll(CopySpecifications.from(libraryId, filter), pageable);
    return new PageImpl<>(toResponses(page.getContent()), pageable, page.getTotalElements());
  }

  // The whole library's copies by label state, each counted like the list filtered by it
  @Transactional(readOnly = true)
  public LabelCountResponse summarizeLabels(Long libraryId) {
    return new LabelCountResponse(
        countIn(libraryId, LabelState.NO_PATTERN),
        countIn(libraryId, LabelState.UNLABELLED),
        countIn(libraryId, LabelState.LABELLED),
        countIn(libraryId, LabelState.OUTDATED));
  }

  private long countIn(Long libraryId, LabelState state) {
    CopyFilter filter = new CopyFilter(null, null, null, Set.of(state), null);
    return copyRepository.count(CopySpecifications.from(libraryId, filter));
  }

  @Transactional(readOnly = true)
  public CopyResponse findOne(Long libraryId, Long copyId) {
    Copy copy =
        copyRepository
            .findDetailedById(copyId)
            .filter(c -> c.getLibrary().getId().equals(libraryId))
            .orElseThrow(() -> new ResourceNotFoundException("Copy not found in this library"));
    return toResponses(List.of(copy)).get(0);
  }

  // A book's copies in this library, counted like the catalog and the shelves
  @Transactional(readOnly = true)
  public CopyCount countBook(Long libraryId, Long bookId) {
    List<Copy> copies =
        copyRepository.findByLibraryIdAndBookIdAndStatusIn(
            libraryId, bookId, CopyStatus.numberHolding());
    return StockedBooksImpl.count(copies, labelService.labelsOf(copies));
  }

  @Transactional
  public List<CopyResponse> move(Long libraryId, CopyMoveRequest request) {
    Shelf shelf =
        shelfRepository
            .findByIdAndLibraryId(request.shelfId(), libraryId)
            .orElseThrow(() -> new ResourceNotFoundException("Shelf not found in this library"));

    List<Copy> copies = lockInLibrary(libraryId, request.copyIds());
    for (Copy copy : copies) {
      if (copy.getStatus() != CopyStatus.AVAILABLE) {
        throw new BadRequestException(
            "Copy "
                + copy.getId()
                + " is "
                + copy.getStatus()
                + "; only available copies can be moved");
      }
    }

    for (Copy copy : copies) {
      if (!copy.getShelf().getId().equals(shelf.getId())) {
        copy.setShelf(shelf);
      }
    }
    copyRepository.saveAllAndFlush(copies);

    return toResponses(copies);
  }

  @Transactional
  public CopyResponse damage(Long libraryId, Long copyId, String reason, Long actorId) {
    Copy copy = lockAvailable(libraryId, copyId);
    if (copy.isDamaged()) {
      throw new ConflictException("This copy is already damaged");
    }
    markDamaged(copy, actorId, reason);
    return toResponses(List.of(copy)).get(0);
  }

  @Transactional
  public CopyResponse repair(Long libraryId, Long copyId, String reason, Long actorId) {
    Copy copy = lockAvailable(libraryId, copyId);
    if (!copy.isDamaged()) {
      throw new ConflictException("This copy is not damaged");
    }
    copy.setDamagedAt(null);
    copy.setDamagedBy(null);
    copyRepository.saveAndFlush(copy);
    recordEvent(copy, CopyConditionEventType.REPAIRED, actorId, reason);
    return toResponses(List.of(copy)).get(0);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void markDamaged(Copy copy, Long actorId, String reason) {
    copy.setDamagedAt(clock.instant());
    copy.setDamagedBy(entityManager.getReference(Account.class, actorId));
    copyRepository.saveAndFlush(copy);
    recordEvent(copy, CopyConditionEventType.DAMAGED, actorId, reason);
  }

  @Transactional(readOnly = true)
  public List<CopyConditionEventResponse> conditionHistory(Long libraryId, Long copyId) {
    findOne(libraryId, copyId);
    return conditionEventRepository.findByCopyIdOrderByIdDesc(copyId).stream()
        .map(CopyConditionEventResponse::fromEntity)
        .toList();
  }

  // Helpers
  private Copy lockAvailable(Long libraryId, Long copyId) {
    Copy copy = lockInLibrary(libraryId, List.of(copyId)).get(0);
    if (copy.getStatus() != CopyStatus.AVAILABLE) {
      throw new BadRequestException(
          "Copy " + copyId + " is " + copy.getStatus() + "; only available copies can change");
    }
    return copy;
  }

  // Copies in request order, locked for update
  List<Copy> lockInLibrary(Long libraryId, Collection<Long> copyIds) {
    Set<Long> ids = new HashSet<>();
    for (Long id : copyIds) {
      if (!ids.add(id)) {
        throw new BadRequestException("Copy " + id + " appears more than once");
      }
    }

    Map<Long, Copy> byId = new HashMap<>();
    for (Copy copy : copyRepository.findAllByIdInForUpdate(ids)) {
      byId.put(copy.getId(), copy);
    }

    List<Copy> copies = new ArrayList<>();
    for (Long id : copyIds) {
      Copy copy = byId.get(id);
      if (copy == null || !copy.getLibrary().getId().equals(libraryId)) {
        throw new ResourceNotFoundException("Copy " + id + " not found in this library");
      }
      copies.add(copy);
    }
    return copies;
  }

  private void recordEvent(
      Copy copy, CopyConditionEventType type, Long actorId, String reason) {
    conditionEventRepository.save(
        CopyConditionEvent.builder()
            .copy(copy)
            .type(type)
            .actor(entityManager.getReference(Account.class, actorId))
            .reason(reason)
            .build());
  }

  List<CopyResponse> toResponses(List<Copy> copies) {
    if (copies.isEmpty()) return List.of();

    Set<Long> bookIds = copies.stream().map(c -> c.getBook().getId()).collect(Collectors.toSet());

    Map<Long, BookLabelData> books = catalogApi.getBookLabelData(bookIds);
    Map<Long, CopyLabelResponse> labels = labelService.labelsOf(copies);

    return copies.stream()
        .map(c -> CopyResponse.of(c, books.get(c.getBook().getId()), labels.get(c.getId())))
        .toList();
  }
}

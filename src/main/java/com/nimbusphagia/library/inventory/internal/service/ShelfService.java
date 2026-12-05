package com.nimbusphagia.library.inventory.internal.service;

import com.nimbusphagia.library.catalog.CopyCount;
import com.nimbusphagia.library.catalog.internal.repository.CatalogSpecifications;
import com.nimbusphagia.library.exception.custom.BadRequestException;
import com.nimbusphagia.library.exception.custom.ConflictException;
import com.nimbusphagia.library.exception.custom.ResourceNotFoundException;
import com.nimbusphagia.library.inventory.internal.dto.copy.CopyResponse;
import com.nimbusphagia.library.inventory.internal.dto.shelf.ShelfCopyFilter;
import com.nimbusphagia.library.inventory.internal.dto.shelf.ShelfRequest;
import com.nimbusphagia.library.inventory.internal.dto.shelf.ShelfResponse;
import com.nimbusphagia.library.inventory.internal.entity.Copy;
import com.nimbusphagia.library.inventory.internal.entity.CopyStatus;
import com.nimbusphagia.library.inventory.internal.entity.Library;
import com.nimbusphagia.library.inventory.internal.entity.Shelf;
import com.nimbusphagia.library.inventory.internal.repository.CopyRepository;
import com.nimbusphagia.library.inventory.internal.repository.LibraryRepository;
import com.nimbusphagia.library.inventory.internal.repository.ShelfRepository;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ShelfService {
  private final LibraryRepository libraryRepository;
  private final ShelfRepository shelfRepository;
  private final CopyRepository copyRepository;
  private final CopyService copyService;
  private final LabelService labelService;

  private static final CopyCount NO_COPIES = new CopyCount(0, 0, 0, 0);

  @Transactional
  public ShelfResponse create(Long libraryId, ShelfRequest request) {
    Library library =
        libraryRepository
            .findById(libraryId)
            .orElseThrow(() -> new ResourceNotFoundException("Library not found"));
    if (!library.isActive()) {
      throw new BadRequestException("This library is inactive");
    }
    if (shelfRepository.existsByLibraryIdAndNameIgnoreCase(libraryId, request.name())) {
      throw new ConflictException("Shelf name already exists in this library");
    }
    return ShelfResponse.of(shelfRepository.save(request.toEntity(library)), NO_COPIES);
  }

  @Transactional
  public ShelfResponse edit(Long libraryId, Long shelfId, ShelfRequest request) {
    Shelf shelf = find(libraryId, shelfId);
    if (shelfRepository.existsByLibraryIdAndNameIgnoreCaseAndIdNot(
        libraryId, request.name(), shelfId)) {
      throw new ConflictException("Shelf name already exists in this library");
    }
    request.replace(shelf);
    return toResponse(shelf);
  }

  @Transactional(readOnly = true)
  public List<ShelfResponse> findAll(Long libraryId) {
    if (!libraryRepository.existsById(libraryId)) {
      throw new ResourceNotFoundException("Library not found");
    }
    List<Copy> copies =
        copyRepository.findByLibraryIdAndStatusIn(libraryId, CopyStatus.numberHolding());
    Map<Long, CopyCount> counts =
        StockedBooksImpl.countBy(copies, labelService.labelsOf(copies), c -> c.getShelf().getId());
    return shelfRepository.findByLibraryIdOrderByDefaultShelfDescNameAsc(libraryId).stream()
        .map(s -> ShelfResponse.of(s, counts.getOrDefault(s.getId(), NO_COPIES)))
        .toList();
  }

  @Transactional(readOnly = true)
  public ShelfResponse findOne(Long libraryId, Long shelfId) {
    return toResponse(find(libraryId, shelfId));
  }

  @Transactional
  public ShelfResponse makeDefault(Long libraryId, Long shelfId) {
    Shelf shelf = find(libraryId, shelfId);
    if (shelf.isDefaultShelf()) {
      return toResponse(shelf);
    }

    shelfRepository
        .findByLibraryIdAndDefaultShelfTrue(libraryId)
        .ifPresent(
            current -> {
              current.setDefaultShelf(false);
              shelfRepository.saveAndFlush(current);
            });

    shelf.setDefaultShelf(true);
    shelfRepository.saveAndFlush(shelf);
    return toResponse(shelf);
  }

  @Transactional
  public void delete(Long libraryId, Long shelfId) {
    Shelf shelf = find(libraryId, shelfId);
    if (shelf.isDefaultShelf()) {
      throw new ConflictException("The default shelf cannot be deleted; set another default first");
    }
    if (copyRepository.existsByShelfId(shelfId)) {
      throw new ConflictException("Shelf has copies and cannot be deleted");
    }
    shelfRepository.delete(shelf);
  }

  @Transactional(readOnly = true)
  public Page<CopyResponse> findCopies(
      Long libraryId, Long shelfId, ShelfCopyFilter filter, Pageable pageable) {
    find(libraryId, shelfId);
    String pattern = filter.q() == null ? "%" : CatalogSpecifications.pattern(filter.q());
    // The query sets the order
    Pageable unsorted = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());
    Page<Copy> page =
        copyRepository.findOnShelf(
            shelfId, filter.status(), Boolean.TRUE.equals(filter.damaged()), pattern, unsorted);
    return new PageImpl<>(
        copyService.toResponses(page.getContent()), unsorted, page.getTotalElements());
  }

  // Helpers
  private ShelfResponse toResponse(Shelf shelf) {
    List<Copy> copies =
        copyRepository.findByShelfIdAndStatusIn(shelf.getId(), CopyStatus.numberHolding());
    return ShelfResponse.of(shelf, StockedBooksImpl.count(copies, labelService.labelsOf(copies)));
  }

  private Shelf find(Long libraryId, Long shelfId) {
    return shelfRepository
        .findByIdAndLibraryId(shelfId, libraryId)
        .orElseThrow(() -> new ResourceNotFoundException("Shelf not found in this library"));
  }
}

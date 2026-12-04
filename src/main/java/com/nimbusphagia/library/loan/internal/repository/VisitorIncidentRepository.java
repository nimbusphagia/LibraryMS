package com.nimbusphagia.library.loan.internal.repository;

import com.nimbusphagia.library.loan.internal.entity.VisitorIncident;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VisitorIncidentRepository extends JpaRepository<VisitorIncident, Long> {

  @EntityGraph(attributePaths = {"type", "recordedBy", "library"})
  List<VisitorIncident> findByVisitorIdOrderByCreatedAtDesc(Long visitorId);

  Optional<VisitorIncident> findByIdAndVisitorIdAndInstitutionId(
      Long id, Long visitorId, Long institutionId);
}

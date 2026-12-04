package com.nimbusphagia.library.loan.internal.dto.incident;

import jakarta.validation.constraints.NotNull;

public record IncidentRequest(
    @NotNull(message = "Incident type is missing") Long typeId,
    Long loanLineId,
    // Where it happened; taken from the loan when there is one, or the whole institution if null
    Long libraryId,
    String notes) {

  public IncidentRequest {
    notes = notes == null || notes.isBlank() ? null : notes.strip();
  }
}

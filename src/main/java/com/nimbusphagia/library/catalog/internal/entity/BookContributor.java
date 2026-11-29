package com.nimbusphagia.library.catalog.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Embeddable
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class BookContributor {
  @ManyToOne(optional = false)
  @JoinColumn(name = "author_id")
  private Author author;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private ContributorRole role;
}

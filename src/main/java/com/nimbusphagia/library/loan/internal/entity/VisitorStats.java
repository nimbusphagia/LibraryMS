package com.nimbusphagia.library.loan.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.Synchronize;

// A view; the synchronized tables make Hibernate flush pending changes to them before reading it
@Entity
@Table(name = "visitor_stats")
@Immutable
@Synchronize({
  "visitor",
  "visitor_role",
  "loan_movement",
  "loan_movement_line",
  "stock_movement_line",
  "visitor_incident",
  "visitor_incident_type"
})
@Getter
public class VisitorStats {
  @Id
  @Column(name = "visitor_id")
  private Long visitorId;

  @Column(name = "institution_id")
  private Long institutionId;

  @Enumerated(EnumType.STRING)
  private Reputation reputation;

  // Over the reputation's 12 months
  @Column(name = "incident_points")
  private long incidentPoints;

  @Column(name = "overdue_loans")
  private long overdueLoans;
}

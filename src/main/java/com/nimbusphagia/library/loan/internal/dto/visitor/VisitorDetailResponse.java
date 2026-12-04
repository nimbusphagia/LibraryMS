package com.nimbusphagia.library.loan.internal.dto.visitor;

import com.nimbusphagia.library.loan.internal.dto.schoolGrade.SchoolGradeResponse;
import com.nimbusphagia.library.loan.internal.dto.visitorRole.VisitorRoleResponse;
import com.nimbusphagia.library.loan.internal.entity.Reputation;
import com.nimbusphagia.library.loan.internal.entity.Visitor;
import java.util.List;

// Reputation and loans span the institution's libraries, broken down by library
public record VisitorDetailResponse(
    Long id,
    String name,
    VisitorRoleResponse role,
    SchoolGradeResponse grade,
    boolean active,
    Reputation reputation,
    List<ReputationHistoryResponse> reputationBreakdown,
    List<OpenLoansResponse> openLoans) {

  public static VisitorDetailResponse fromEntity(
      Visitor visitor,
      Reputation reputation,
      List<ReputationHistoryResponse> reputationBreakdown,
      List<OpenLoansResponse> openLoans) {
    return new VisitorDetailResponse(
        visitor.getId(),
        visitor.getName(),
        VisitorRoleResponse.fromEntity(visitor.getRole()),
        visitor.getGrade() == null ? null : SchoolGradeResponse.fromEntity(visitor.getGrade()),
        Boolean.TRUE.equals(visitor.getActive()),
        reputation,
        reputationBreakdown,
        openLoans);
  }
}

package com.nimbusphagia.library.account.internal.dto;

import com.nimbusphagia.library.account.AccountPrincipal;

// demo: the app runs as the public demo, so the client hides what that mode blocks
public record AccountMeResponse(
    Long id,
    String username,
    String fullName,
    String role,
    Long organizationId,
    Long institutionId,
    boolean mustChangePassword,
    boolean demo) {
  public static AccountMeResponse from(AccountPrincipal p, boolean demo) {
    return new AccountMeResponse(
        p.getId(),
        p.getUsername(),
        p.getFullName(),
        p.getRole(),
        p.getOrganizationId(),
        p.getInstitutionId(),
        p.isMustChangePassword(),
        demo);
  }
}

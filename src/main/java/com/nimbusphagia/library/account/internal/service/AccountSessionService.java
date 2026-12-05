package com.nimbusphagia.library.account.internal.service;

import lombok.RequiredArgsConstructor;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class AccountSessionService {
  private final FindByIndexNameSessionRepository<? extends Session> sessions;

  void invalidateAll(String username) {
    invalidateAllExcept(username, null);
  }

  void invalidateAllExcept(String username, String keptSessionId) {
    sessions.findByPrincipalName(username).keySet().stream()
        .filter(id -> !id.equals(keptSessionId))
        .forEach(sessions::deleteById);
  }
}

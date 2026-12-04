package com.nimbusphagia.library.loan.internal.dto.visitor;

import com.nimbusphagia.library.loan.internal.entity.Reputation;
import java.util.Map;

public record VisitorCountResponse(
    long total, Map<Reputation, Long> reputation, long withIncidents, long withOverdueLoans) {}

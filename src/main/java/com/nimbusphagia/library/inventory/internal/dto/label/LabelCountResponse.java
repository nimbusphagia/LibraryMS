package com.nimbusphagia.library.inventory.internal.dto.label;

// The library's copies by the state their labels show, counted like the list filtered by it
public record LabelCountResponse(long noPattern, long unlabelled, long labelled, long outdated) {}

package com.bidder.application.controllers.dtos.request.admin;

/** Changes one environment's flag; a field left out (null) keeps its current value. */
public record UpdateFeatureFlagRequest(Boolean enabled, Boolean active) {}

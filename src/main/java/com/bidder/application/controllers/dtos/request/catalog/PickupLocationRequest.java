package com.bidder.application.controllers.dtos.request.catalog;

import jakarta.validation.constraints.NotNull;
import org.hibernate.validator.constraints.Length;

public record PickupLocationRequest(
    Long unit,
    @NotNull String street,
    @NotNull String city,
    @NotNull String postalCode,
    @NotNull String state,
    @NotNull String country,
    @Length(max = 512) String instructions) {}

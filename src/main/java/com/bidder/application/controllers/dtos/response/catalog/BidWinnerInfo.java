package com.bidder.application.controllers.dtos.response.catalog;

import com.bidder.application.models.entities.catalog.PickupLocation;
import models.ContactType;

public record BidWinnerInfo(
    ContactType preferredContactType, String contactInfo, PickupLocation pickupLocation) {}

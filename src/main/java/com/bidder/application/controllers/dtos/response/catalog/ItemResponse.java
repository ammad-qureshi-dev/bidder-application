package com.bidder.application.controllers.dtos.response.catalog;

import com.bidder.application.models.enums.ItemStatus;
import java.math.BigDecimal;
import java.util.UUID;

public record ItemResponse(
    UUID id,
    String title,
    String description,
    BigDecimal minimumPrice,
    BigDecimal priceSoldAt,
    UUID highestBidId,
    BigDecimal highestBidAmount,
    ItemStatus itemStatus,
    long viewCount,
    BigDecimal incrementAmount,
    int maxBidIncrements) {}

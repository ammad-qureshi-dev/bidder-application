package com.bidder.application.controllers.dtos.response;

import java.math.BigDecimal;

public record NextBidRange(
    BigDecimal nextBidMin,
    BigDecimal nextBidMax,
    // step between valid amounts, so the client can match the seller's increment
    BigDecimal incrementAmount) {}

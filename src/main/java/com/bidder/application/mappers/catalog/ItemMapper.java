/* (C) 2026
bidder.app */
package com.bidder.application.mappers.catalog;

import com.bidder.application.controllers.dtos.request.catalog.BiddingItemRequest;
import com.bidder.application.controllers.dtos.response.catalog.ItemResponse;
import com.bidder.application.controllers.dtos.response.catalog.ItemSummaryResponse;
import com.bidder.application.models.entities.catalog.Item;
import com.bidder.application.models.entities.catalog.ItemMetadata;
import java.math.BigDecimal;

public class ItemMapper {

  public static Item requestToEntity(BiddingItemRequest request) {
    return Item.builder()
        .title(request.title())
        .description(request.description())
        .minimumPrice(request.minimumPrice())
        .itemMetadata(getMetaData(request.maxBidIncrements(), request.incrementAmount()))
        .build();
  }

  public static ItemResponse entityToResponse(Item entity) {

    if (entity == null) {
      return null;
    }

    return new ItemResponse(
        entity.getId(),
        entity.getTitle(),
        entity.getDescription(),
        entity.getMinimumPrice(),
        entity.getPriceSoldAt(),
        entity.getHighestBidId(),
        entity.getHighestBidAmount(),
        entity.getItemStatus(),
        entity.getItemMetadata() != null ? entity.getItemMetadata().getViewCount() : 0,
        ItemMetadata.incrementAmountOf(entity.getItemMetadata()),
        ItemMetadata.maxBidIncrementsOf(entity.getItemMetadata()));
  }

  public static ItemSummaryResponse entityToSummary(Item i) {
    if (i == null) {
      return null;
    }

    var sold = i.getPriceSoldAt() != null;
    return new ItemSummaryResponse(
        i.getId(),
        i.getAuction().getId(),
        i.getTitle(),
        i.getDescription(),
        i.getMinimumPrice(),
        sold,
        i.getItemStatus());
  }

  private static ItemMetadata getMetaData(Integer maxBidIncrements, BigDecimal incrementAmount) {
    return ItemMetadata.builder()
        .incrementAmount(
            incrementAmount == null ? ItemMetadata.DEFAULT_INCREMENT_AMOUNT : incrementAmount)
        .maxBidIncrements(
            maxBidIncrements == null ? ItemMetadata.DEFAULT_MAX_BID_INCREMENTS : maxBidIncrements)
        .build();
  }
}

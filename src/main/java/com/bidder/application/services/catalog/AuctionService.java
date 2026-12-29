/* (C) 2026
bidder.app */
package com.bidder.application.services.catalog;

import static com.bidder.application.utils.Constants.AUCTION_URL;

import com.bidder.application.configs.kafka.EventTopics;
import com.bidder.application.controllers.dtos.request.catalog.AuctionRequest;
import com.bidder.application.controllers.dtos.request.catalog.BiddingItemRequest;
import com.bidder.application.controllers.dtos.request.catalog.PickupLocationRequest;
import com.bidder.application.controllers.dtos.response.bids.BidSummaryResponse;
import com.bidder.application.controllers.dtos.response.catalog.AuctionResponse;
import com.bidder.application.controllers.dtos.response.catalog.AuctionSummaryResponse;
import com.bidder.application.controllers.dtos.response.catalog.ItemSummaryResponse;
import com.bidder.application.controllers.dtos.response.catalog.PageResponse;
import com.bidder.application.mappers.catalog.AuctionMapper;
import com.bidder.application.mappers.catalog.ItemMapper;
import com.bidder.application.mappers.catalog.PickupLocationMapper;
import com.bidder.application.models.entities.catalog.Auction;
import com.bidder.application.models.entities.catalog.Item;
import com.bidder.application.models.entities.catalog.ItemMetadata;
import com.bidder.application.models.enums.ItemStatus;
import com.bidder.application.models.enums.bids.BidStatus;
import com.bidder.application.models.enums.catalog.AuctionStatus;
import com.bidder.application.repositories.catalog.AuctionRepository;
import com.bidder.application.repositories.catalog.ItemRepository;
import com.bidder.application.services.admin.AppConfigurationService;
import com.bidder.application.services.auth.AppUserService;
import com.bidder.application.services.bids.BidService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import models.TemplateName;
import models.dtos.request.NotifyRequest;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Pageable;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuctionService {

  private final AppConfigurationService appConfigurationService;

  private final AuctionRepository auctionRepository;
  // lazy: BidService also depends on AuctionService
  @Lazy private final BidService bidService;
  private final ItemRepository itemRepository;
  private final KafkaTemplate<String, Object> kafkaTemplate;
  private final AppUserService appUserService;

  public UUID createAuction(AuctionRequest request, UUID appUserId) {
    var isFutureDated = isFutureDated(request.startTime());

    validationAuctionRequest(request);

    final var auction = AuctionMapper.requestToEntity(request);
    auction.setOwnerId(appUserId);
    auction.getItems().forEach(i -> i.setAuction(auction));

    auction.setAuctionStatus(isFutureDated ? AuctionStatus.UPCOMING : AuctionStatus.LIVE);

    // items are persisted via cascade
    auctionRepository.save(auction);

    return auction.getId();
  }

  @Transactional
  public UUID updateAuction(UUID auctionId, AuctionRequest request, UUID appUserId) {
    final var auction = auctionRepository.findById(auctionId).orElseThrow();
    if (!auction.getOwnerId().equals(appUserId)) {
      throw new IllegalStateException("Only the auction owner can edit this auction");
    }

    validationAuctionRequest(request);

    auction.setTitle(request.title());
    auction.setStartTime(request.startTime());
    auction.setEndTime(request.endTime());
    auction.setCategories(request.categories());
    auction.setPickupLocation(PickupLocationMapper.requestToEntity(request.pickupLocation()));

    updateBidIncrements(auction, request.biddingItems());

    final var newItems =
        request.biddingItems().stream().filter(e -> e.id() == null).toList().stream()
            .map(ItemMapper::requestToEntity)
            .toList();

    newItems.forEach(i -> i.setAuction(auction));

    auction.getItems().addAll(newItems);

    auctionRepository.save(auction);

    return auction.getId();
  }

  /**
   * Applies changed bid increments to the auction's existing items; their other fields can't be
   * edited. Unchanged items aren't touched, so their version isn't bumped under in-flight bids.
   */
  private static void updateBidIncrements(Auction auction, List<BiddingItemRequest> requests) {
    var requestsById =
        requests.stream()
            .filter(r -> r.id() != null)
            .collect(Collectors.toMap(BiddingItemRequest::id, r -> r, (a, b) -> b));

    for (var item : auction.getItems()) {
      var request = requestsById.get(item.getId());
      if (request == null) {
        continue;
      }

      var current = item.getItemMetadata();
      var currentIncrement = ItemMetadata.incrementAmountOf(current);
      var currentMax = ItemMetadata.maxBidIncrementsOf(current);
      // a missing value means "leave as is"
      var increment =
          request.incrementAmount() != null ? request.incrementAmount() : currentIncrement;
      var max = request.maxBidIncrements() != null ? request.maxBidIncrements() : currentMax;

      if (increment.compareTo(currentIncrement) == 0 && max == currentMax) {
        continue;
      }

      item.setItemMetadata(
          ItemMetadata.builder()
              .viewCount(current == null ? 0 : current.getViewCount())
              .shareCount(current == null ? 0 : current.getShareCount())
              .favoriteCount(current == null ? 0 : current.getFavoriteCount())
              .incrementAmount(increment)
              .maxBidIncrements(max)
              .build());
    }
  }

  public Auction getAuctionById(UUID id) {
    return auctionRepository
        .findById(id)
        .orElseThrow(() -> new IllegalStateException("Auction not found"));
  }

  /** Returns the auction without recording a view. */
  public AuctionResponse getAuctionResponse(UUID auctionId) {
    return AuctionMapper.entityToResponse(getAuctionById(auctionId));
  }

  /**
   * Returns the auction and records a view, unless the viewer is the auction owner. Anonymous
   * viewers (viewerId == null) are counted.
   */
  @Transactional
  public AuctionResponse viewAuction(UUID auctionId, UUID viewerId) {
    var auction = getAuctionById(auctionId);

    if (!auction.getOwnerId().equals(viewerId)) {
      auctionRepository.incrementViewCount(auctionId);
      // re-read so the response includes this view
      auction = getAuctionById(auctionId);
    }

    return AuctionMapper.entityToResponse(auction);
  }

  public PageResponse<AuctionSummaryResponse> searchAuctions(
      String title,
      AuctionStatus status,
      Instant startAfter,
      Instant endBefore,
      Pageable pageable) {
    var auctions =
        auctionRepository
            .search(title, status, startAfter, endBefore, pageable)
            .map(AuctionMapper::entityToSummary);
    return PageResponse.from(auctions);
  }

  private static boolean isAuctionOpen(final Auction auction) {
    final var currStatus = auction.getAuctionStatus();
    return !(AuctionStatus.CLOSED.equals(currStatus)
        || Instant.now().isAfter(auction.getEndTime()));
  }

  @Transactional
  public void updateAuctionStatus(UUID auctionId, AuctionStatus status) {
    final var auction = getAuctionById(auctionId);
    final var currStatus = auction.getAuctionStatus();

    if (currStatus.equals(status)) {
      return;
    }

    if (status.equals(AuctionStatus.LIVE) || status.equals(AuctionStatus.PAUSED)) {
      if (!isAuctionOpen(auction)) {
        throw new IllegalStateException(
            "Auction is " + AuctionStatus.CLOSED + ", cannot perform update");
      }

      if (status.equals(AuctionStatus.LIVE)) {
        auction.setStartTime(Instant.now());
      }

      auction.setAuctionStatus(status);
      auctionRepository.save(auction);
    } else if (status.equals(AuctionStatus.CLOSED)) {
      if (!isAuctionOpen(auction)) {
        // no need to throw exception
        return;
      }

      auction.setAuctionStatus(status);
      auction.setAuctionClosedOn(Instant.now());
      auctionRepository.save(auction);
      processCloseAuction(auction);

      // processCloseAuction already told the owner if no item had a bid
      if (auction.getItems().stream().allMatch(i -> i.getHighestBidId() == null)) {
        return;
      }
    }

    notifyAuctionStatusToOwner(auction);
  }

  public PageResponse<AuctionSummaryResponse> getMyAuctions(UUID appUserId, Pageable pageable) {
    var auctions =
        auctionRepository.findMyAuctions(appUserId, pageable).map(AuctionMapper::entityToSummary);
    return PageResponse.from(auctions);
  }

  public List<ItemSummaryResponse> getItemsInAuction(UUID auctionId) {
    var auction = getAuctionById(auctionId);
    var items = auction.getItems();

    if (items == null || items.isEmpty()) {
      return List.of();
    }

    return items.stream().map(ItemMapper::entityToSummary).toList();
  }

  public void processCloseAuction(Auction auction) {
    // set auction to CLOSED
    auction.setAuctionStatus(AuctionStatus.CLOSED);
    auctionRepository.save(auction);

    markItemsWithoutBidsUnsold(auction.getItems());

    // items with no bids have a null highestBidId
    var itemsWithBids =
        auction.getItems().stream().filter(i -> i.getHighestBidId() != null).toList();
    if (itemsWithBids.isEmpty()) {
      notifyAuctionStatusToOwner(auction);
      return;
    }

    var bids =
        bidService.getBids(itemsWithBids.stream().map(Item::getHighestBidId).toList()).getData();

    // id <-> bid
    var bidsByBidId =
        bids.stream().collect(Collectors.toMap(BidSummaryResponse::id, b -> b, (a, b) -> a));

    bidService.internalBulkUpdateBidsStatuses(
        bidsByBidId.keySet().stream().toList(), BidStatus.WINNER);

    var fullNames =
        appUserService.getFullNames(
            bidsByBidId.values().stream()
                .map(BidSummaryResponse::bidderId)
                .collect(Collectors.toSet()));

    // close items
    closeItemsWithBids(bidsByBidId, itemsWithBids);

    // per bidder Id send message
    for (var item : itemsWithBids) {
      var bid = bidsByBidId.get(item.getHighestBidId());
      if (bid == null) {
        log.warn("Bid {} for item {} not found", item.getHighestBidId(), item.getId());
        continue;
      }

      kafkaTemplate.send(
          EventTopics.NOTIFICATION.getTopic(),
          new NotifyRequest(
              bid.bidderId(),
              TemplateName.BID_REQUEST_ACCEPTED,
              appUserService.getPreferredContactType(bid.bidderId()),
              Map.of(
                  "fullName",
                  fullNames.getOrDefault(bid.bidderId(), ""),
                  "itemName",
                  item.getTitle(),
                  "bidAmount",
                  bid.amount(),
                  AUCTION_URL,
                  generateAuctionUrl(item.getAuction().getId()))));
    }
  }

  private void markItemsWithoutBidsUnsold(List<Item> items) {
    var unsoldItems = items.stream().filter(i -> i.getHighestBidId() == null).toList();
    unsoldItems.forEach(i -> i.setItemStatus(ItemStatus.UNSOLD));
    itemRepository.saveAll(unsoldItems);
  }

  private void closeItemsWithBids(Map<UUID, BidSummaryResponse> bidsByBidId, List<Item> items) {
    if (items == null || items.isEmpty()) {
      log.info("no items provided; no items to close");
      return;
    }

    for (var item : items) {
      var bid = bidsByBidId.getOrDefault(item.getHighestBidId(), null);

      if (bid == null) {
        log.error("bid not found for item = {}", item.getId());
        continue;
      }

      setClosingBidDataOnItem(item, bid);
    }

    itemRepository.saveAll(items);
  }

  private void setClosingBidDataOnItem(Item item, BidSummaryResponse bid) {
    item.setItemStatus(ItemStatus.NOT_ACCEPTING_BIDS);
    item.setHighestBidAmount(bid.amount());
    item.setHighestBidId(bid.id());
    item.setPriceSoldAt(bid.amount());
  }

  public void notifyAuctionStatusToOwner(Auction auction) {
    var templateData = new HashMap<String, Object>();
    TemplateName templateName = null;

    var currStatus = auction.getAuctionStatus();
    var auctionUrl = generateAuctionUrl(auction.getId());

    switch (currStatus) {
      case AuctionStatus.CLOSED -> {
        templateName = TemplateName.AUCTION_CLOSED;
        templateData =
            new HashMap<>(
                Map.of(
                    AUCTION_URL,
                    auctionUrl,
                    "items",
                    auction.getItems().stream().map(ItemMapper::entityToResponse).toList()));
      }

      case AuctionStatus.LIVE -> {
        templateName = TemplateName.AUCTION_LIVE;
        templateData = new HashMap<>(Map.of(AUCTION_URL, auctionUrl, "title", auction.getTitle()));
      }

      case AuctionStatus.PAUSED -> {
        templateName = TemplateName.AUCTION_PAUSED;
        templateData = new HashMap<>(Map.of(AUCTION_URL, auctionUrl, "title", auction.getTitle()));
      }
    }

    templateData.put("fullName", appUserService.getFullName(auction.getOwnerId()));

    var notifyRequest =
        new NotifyRequest(
            auction.getOwnerId(),
            templateName,
            appUserService.getPreferredContactType(auction.getOwnerId()),
            templateData);

    kafkaTemplate.send(EventTopics.NOTIFICATION.getTopic(), notifyRequest);
  }

  private static void validationAuctionRequest(AuctionRequest request) {
    if (!validateAuctionRequestTime(request)) {
      throw new RuntimeException("Auction timings are invalid");
    }

    if (request.biddingItems() == null || request.biddingItems().isEmpty()) {
      throw new RuntimeException("Auction should have at least one bidding item");
    }

    if (!isValidPickupLocation(request.pickupLocation())) {
      throw new RuntimeException("Auction should have a pickup location with all fields provided");
    }

    for (var item : request.biddingItems()) {
      if (item.incrementAmount() != null && item.incrementAmount().signum() <= 0) {
        throw new IllegalStateException("Bid increment must be greater than 0");
      }
      if (item.maxBidIncrements() != null && item.maxBidIncrements() < 1) {
        throw new IllegalStateException("Max increments per bid must be at least 1");
      }
    }
  }

  private static boolean isValidPickupLocation(PickupLocationRequest location) {
    return location != null
        && location.unit() != null
        && isNotBlank(location.street())
        && isNotBlank(location.city())
        && isNotBlank(location.postalCode())
        && isNotBlank(location.state())
        && isNotBlank(location.country());
  }

  private static boolean isNotBlank(String value) {
    return value != null && !value.isBlank();
  }

  private static boolean validateAuctionRequestTime(AuctionRequest request) {
    if (!request.startTime().isBefore(request.endTime())) {
      return false;
    }

    if (isFutureDated(request.startTime())) {
      return isOnQuarterHour(request.endTime());
    }

    return isOnQuarterHour(request.startTime()) && isOnQuarterHour(request.endTime());
  }

  private static boolean isOnQuarterHour(Instant dateTime) {
    return dateTime.equals(dateTime.truncatedTo(ChronoUnit.MINUTES))
        && dateTime.getEpochSecond() % 900 == 0;
  }

  private static boolean isFutureDated(Instant auctionStartTime) {
    return auctionStartTime.isAfter(Instant.now());
  }

  private String generateAuctionUrl(UUID auctionId) {
    return appConfigurationService.getClientUrl() + "/auctions/" + auctionId;
  }
}

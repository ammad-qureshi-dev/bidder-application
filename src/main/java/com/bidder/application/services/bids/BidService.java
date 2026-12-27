/* (C) 2026
bidder.app */
package com.bidder.application.services.bids;

import com.bidder.application.configs.kafka.EventTopics;
import com.bidder.application.controllers.dtos.request.bids.BidRejectRequest;
import com.bidder.application.controllers.dtos.request.bids.BidRequest;
import com.bidder.application.controllers.dtos.request.catalog.UpdatedBidRequest;
import com.bidder.application.controllers.dtos.response.bids.BidSummaryResponse;
import com.bidder.application.controllers.dtos.response.catalog.ItemResponse;
import com.bidder.application.controllers.message.ApiMessage;
import com.bidder.application.controllers.message.ApiResponse;
import com.bidder.application.controllers.message.ResponseType;
import com.bidder.application.mappers.bids.BidMapper;
import com.bidder.application.models.entities.bids.Bid;
import com.bidder.application.models.enums.ItemStatus;
import com.bidder.application.models.enums.bids.BidStatus;
import com.bidder.application.repositories.bids.BidRepository;
import com.bidder.application.services.admin.AppConfigurationService;
import com.bidder.application.services.auth.AppUserService;
import com.bidder.application.services.catalog.AuctionService;
import com.bidder.application.services.catalog.ItemService;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import models.TemplateName;
import models.dtos.request.NotifyRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class BidService {

  private final AppConfigurationService appConfigurationService;

  private final BidRepository bidRepository;
  private final ItemService itemService;
  private final AuctionService auctionService;
  private final KafkaTemplate<String, Object> kafkaTemplate;
  private final BidValidation bidValidation;
  private final AppUserService appUserService;

  @Transactional
  public UUID createBid(BidRequest request, UUID bidderId) throws IllegalAccessException {
    var bidId = createBidHelper(request, bidderId);

    if (isActiveBid(bidId)) {
      kafkaTemplate.send(
          EventTopics.NOTIFICATION.getTopic(),
          new NotifyRequest(
              bidderId,
              TemplateName.BID_REQUEST_SENT,
              appUserService.getPreferredContactType(bidderId),
              Map.of(
                  "fullName",
                  appUserService.getFullName(bidderId),
                  "bidAmount",
                  request.amount(),
                  "itemName",
                  request.itemName(),
                  "auctionUrl",
                  generateAuctionUrl(request.auctionId(), request.itemId()))));
    }

    return bidId;
  }

  @Transactional
  public UUID updateBid(UUID bidId, BidRequest request, UUID bidderId)
      throws IllegalAccessException {
    var previousBid = getBidById(bidId);

    if (!isOriginalBidder(previousBid, bidderId)) {
      throw new IllegalStateException("The original bidder can only place this bid");
    }

    var newBidId = createBidHelper(request, bidderId);

    if (isActiveBid(newBidId)) {
      kafkaTemplate.send(
          EventTopics.NOTIFICATION.getTopic(),
          new NotifyRequest(
              bidderId,
              TemplateName.BID_REQUEST_SENT,
              appUserService.getPreferredContactType(bidderId),
              Map.of("fullName", appUserService.getFullName(bidderId))));
    }

    return newBidId;
  }

  public Bid getBidById(UUID id) {
    return bidRepository
        .findById(id)
        .orElseThrow(() -> new IllegalStateException("Bid cannot be found"));
  }

  @Transactional
  public void rejectBid(UUID bidId, UUID ownerId, BidRejectRequest request)
      throws IllegalAccessException {
    final var bid = getBidById(bidId);
    bidValidation.rejectBidValidation(bid, ownerId);
    rejectBidHelper(bid, request);
  }

  @Transactional
  public void rejectBid(UUID bidId, BidRejectRequest request) {
    final var bid = getBidById(bidId);
    rejectBidHelper(bid, request);
  }

  public Optional<Bid> findNextHighestUnexpiredBidForItem(UUID itemId) {
    var activeBids = bidRepository.findMaxValidBidByStatus(itemId);

    if (activeBids == null || activeBids.isEmpty()) {
      return Optional.empty();
    }

    return Optional.of(activeBids.getFirst());
  }

  public void acceptBid(UUID bidId, UUID ownerId) throws IllegalAccessException {
    final var bid = getBidById(bidId);
    final var itemResponse = itemService.findItem(bid.getItemId());
    if (itemResponse.isEmpty()) {
      log.error("Item {} not found for bid {}", bid.getItemId(), bidId);
      throw new NoSuchElementException("Item not found. Cannot accept bid");
    }

    if (bid.getBidderId().equals(ownerId)) {
      throw new IllegalAccessException("Owner cannot accept their own bid");
    }

    final var auction = auctionService.getAuctionById(bid.getAuctionId());
    if (!auction.getOwnerId().equals(ownerId)) {
      throw new IllegalAccessException("Cannot accept this bid as you don't own this bid");
    }

    final var acceptedBid = getBidById(bidId);

    if (bidRepository.existsByItemIdAndStatus(acceptedBid.getItemId(), BidStatus.WINNER)) {
      throw new IllegalStateException(
          "Cannot accept anymore bids, a bid for this item has been selected");
    }

    if (!BidStatus.ACTIVE.equals(acceptedBid.getStatus())) {
      throw new IllegalStateException("This bid cannot be accepted, it is not the highest bid");
    }

    acceptedBid.setStatus(BidStatus.WINNER);
    bidRepository.save(acceptedBid);

    final var item = itemResponse.get();

    kafkaTemplate.send(
        EventTopics.NOTIFICATION.getTopic(),
        new NotifyRequest(
            bid.getBidderId(),
            TemplateName.BID_REQUEST_ACCEPTED,
            appUserService.getPreferredContactType(bid.getBidderId()),
            Map.of(
                "fullName",
                appUserService.getFullName(bid.getBidderId()),
                "title",
                item.title(),
                "auctionUrl",
                generateAuctionHomeUrl())));

    itemService.updateItemStatus(item.id(), ItemStatus.NOT_ACCEPTING_BIDS);
  }

  public boolean isBidOwner(UUID bidId, UUID userId) {
    final var bid = getBidById(bidId);
    return bid.getBidderId().equals(userId);
  }

  @Deprecated(forRemoval = true)
  public BidSummaryResponse getBid(UUID bidId) {
    return BidMapper.entityToSummary(getBidById(bidId));
  }

  public ApiResponse<List<BidSummaryResponse>> getBids(List<UUID> bidIds) {
    if (bidIds == null || bidIds.isEmpty()) {
      return ApiResponse.<List<BidSummaryResponse>>builder().data(Collections.emptyList()).build();
    }

    var bids = getBidsById(bidIds);

    var foundIds = bids.stream().map(BidSummaryResponse::id).collect(Collectors.toSet());

    var missingIds = bidIds.stream().filter(id -> !foundIds.contains(id)).toList();

    var response = ApiResponse.<List<BidSummaryResponse>>builder().data(bids).build();

    if (!missingIds.isEmpty()) {
      var errorMessages =
          missingIds.stream()
              .map(
                  e ->
                      ApiMessage.builder()
                          .type(ResponseType.WARNING)
                          .content("Some bids not found")
                          .build())
              .toList();
      response.setMessages(errorMessages);
    }

    return response;
  }

  public List<BidSummaryResponse> getMyBids(UUID appUserId) {
    var myBids = bidRepository.findBidsByBidderId(appUserId);
    return myBids.stream().map(BidMapper::entityToSummary).toList();
  }

  public List<BidSummaryResponse> getBidsForItem(UUID itemId) {
    return bidRepository.findByItemId(itemId).stream().map(BidMapper::entityToSummary).toList();
  }

  public List<BidSummaryResponse> getTopTenBidsForItem(UUID itemId) {
    return bidRepository.findTopTenBids(itemId).stream().map(BidMapper::entityToSummary).toList();
  }

  public void internalBulkUpdateBidsStatuses(List<UUID> bidIds, BidStatus status) {
    if (bidIds == null || bidIds.isEmpty()) {
      log.info("No bids were provided to bulk update status");
      return;
    }

    var bids = bidRepository.findAllById(bidIds);
    bids.forEach(e -> e.setStatus(status));
    bidRepository.saveAll(bids);
  }

  public int processExpiredBids() {
    var expiredBids = bidRepository.findItemIdsWithExpiredBids();
    if (expiredBids.isEmpty()) {
      log.info("No items found with expired bids @ {}", Instant.now());
      return 0;
    }

    // processExpiredBid is called on `this`, so its @Transactional doesn't apply; catch per bid
    // so one failure doesn't stop the rest of the run
    var processed = 0;
    for (var bid : expiredBids) {
      try {
        processExpiredBid(bid);
        processed++;
      } catch (Exception e) {
        log.error("processExpiredBids - failed to expire bid {}", bid.getId(), e);
      }
    }
    return processed;
  }

  @Transactional
  public void processExpiredBid(final Bid bid) {
    final var wasLeading = BidStatus.ACTIVE.equals(bid.getStatus());
    bid.setStatus(BidStatus.EXPIRED);

    var item = itemService.findItem(bid.getItemId());

    // If the item doesn't exist, we can skip promoting bids to avoid unnecessary
    // updates
    if (item.isEmpty()) {
      log.error("processExpiredBid - item {} not found", bid.getItemId());
      bid.setStatusDescription("Bid was expired -- item not found");
      bidRepository.save(bid);
      return;
    }

    bid.setStatusDescription("Bid was expired");
    bidRepository.save(bid);

    kafkaTemplate.send(
        EventTopics.NOTIFICATION.getTopic(),
        new NotifyRequest(
            bid.getBidderId(),
            TemplateName.EXPIRED_BID,
            appUserService.getPreferredContactType(bid.getBidderId()),
            Map.of(
                "fullName",
                appUserService.getFullName(bid.getBidderId()),
                "amount",
                bid.getAmount(),
                "auctionUrl",
                generateAuctionHomeUrl())));

    // an expired bid that was already outbid doesn't change who is leading
    if (wasLeading) {
      promoteBid(bid, item.get().title());
    }
  }

  // a bid that failed validation is still saved, as REJECTED, so having an id isn't enough
  private boolean isActiveBid(UUID bidId) {
    return BidStatus.ACTIVE.equals(getBidById(bidId).getStatus());
  }

  private static boolean isOriginalBidder(Bid bid, UUID bidderId) {
    return bid.getBidderId().equals(bidderId);
  }

  private void rejectBidHelper(Bid bid, BidRejectRequest request) {
    bid.setStatus(BidStatus.REJECTED);
    bid.setStatusDescription(request.rejectReason());
    bidRepository.save(bid);

    kafkaTemplate.send(
        EventTopics.NOTIFICATION.getTopic(),
        new NotifyRequest(
            bid.getBidderId(),
            TemplateName.BID_REQUEST_REJECTED,
            appUserService.getPreferredContactType(bid.getBidderId()),
            Map.of(
                "fullName",
                appUserService.getFullName(bid.getBidderId()),
                "itemName",
                request.itemName(),
                "bidAmount",
                bid.getAmount(),
                "appUrl",
                generateAuctionHomeUrl())));

    promoteBid(bid, request.itemName());
  }

  private void promoteBid(Bid bid, String title) {
    // If the bid that got rejected was the active bid, promote the next highest
    var nextBid = findNextHighestUnexpiredBidForItem(bid.getItemId());

    if (nextBid.isEmpty()) {
      itemService.syncHighestBid(bid.getItemId(), null, null);
      return;
    }

    // The promoted bid is lower than the one it replaces, so sync catalog without the
    // "must be higher" checks that updateHighestBidForItem applies to new bids
    var nextHighestBid = nextBid.get();
    nextHighestBid.setStatus(BidStatus.ACTIVE);
    bidRepository.save(nextHighestBid);
    itemService.syncHighestBid(
        nextHighestBid.getItemId(), nextHighestBid.getId(), nextHighestBid.getAmount());

    var leaderId = nextHighestBid.getBidderId();
    kafkaTemplate.send(
        EventTopics.NOTIFICATION.getTopic(),
        new NotifyRequest(
            leaderId,
            TemplateName.LEADING_BID,
            appUserService.getPreferredContactType(leaderId),
            Map.of(
                "fullName",
                appUserService.getFullName(leaderId),
                "title",
                title,
                "auctionUrl",
                generateAuctionHomeUrl())));
  }

  private UUID createBidHelper(BidRequest request, UUID bidderId) throws IllegalAccessException {
    ItemResponse item;
    var itemResponse = itemService.findItem(request.itemId());
    if (itemResponse.isEmpty()) {
      throw new IllegalAccessException("Item does not exist. Cannot place bid");
    }

    item = itemResponse.get();

    if (!ItemStatus.ACCEPTING_BIDS.equals(item.itemStatus())) {
      throw new IllegalStateException(
          "Item cannot accept anymore bids. A winner has been chosen already. Feel free to browse other items");
    }

    // Convert request to object
    var bid = BidMapper.requestToEntity(request);
    bid.setBidderId(bidderId);

    // Set bid to PENDING_VALIDATION
    bid.setStatus(BidStatus.PENDING_VALIDATION);
    bidRepository.save(bid);

    // Validate bid and set current bid as the highest bid for item
    var updateBidRequest =
        new UpdatedBidRequest(
            request.auctionId(), request.itemId(), bidderId, bid.getId(), request.amount());
    var previousActiveBid = updateHighestBid(updateBidRequest, bid);

    // Deactivate the previous highest bid
    if (previousActiveBid.isPresent()) {
      var prev = getBidById(previousActiveBid.get());
      prev.setStatus(BidStatus.OUTBID);
      bidRepository.save(prev);
    }

    return bid.getId();
  }

  private List<BidSummaryResponse> getBidsById(List<UUID> bidIds) {
    if (bidIds == null || bidIds.isEmpty()) {
      return Collections.emptyList();
    }

    var bids = bidRepository.findAllById(bidIds);
    return bids.stream().map(BidMapper::entityToSummary).toList();
  }

  private String generateAuctionUrl(UUID auctionId, UUID itemId) {
    return appConfigurationService.getClientUrl() + "/auctions/" + auctionId + "/items/" + itemId;
  }

  private String generateAuctionHomeUrl() {
    return appConfigurationService.getClientUrl() + "/auctions";
  }

  private Optional<UUID> updateHighestBid(UpdatedBidRequest request, Bid bid) {
    Optional<UUID> previousHighestBidId = Optional.empty();

    try {
      var previousBid = itemService.updateHighestBidForItem(request.itemId(), request);

      // catalog returns null both for the first bid on an item (no previous highest
      // bid) and when the item isn't accepting bids, so confirm which one it was
      if (previousBid != null || isHighestBidForItem(bid)) {
        previousHighestBidId = Optional.ofNullable(previousBid);
        bid.setStatus(BidStatus.ACTIVE);
      } else {
        bid.setStatus(BidStatus.REJECTED);
        bid.setStatusDescription("Item not accepting bids");
      }

    } catch (Exception e) {
      log.error("Error on updateHighestBid -- request: {}", request, e);
      bid.setStatus(BidStatus.REJECTED);
      bid.setStatusDescription(e.getMessage());
    } finally {
      bidRepository.save(bid);
    }

    return previousHighestBidId;
  }

  private boolean isHighestBidForItem(Bid bid) {
    return itemService
        .findItem(bid.getItemId())
        .map(item -> bid.getId().equals(item.highestBidId()))
        .orElse(false);
  }
}

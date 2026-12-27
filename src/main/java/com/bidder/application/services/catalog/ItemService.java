/* (C) 2026
bidder.app */
package com.bidder.application.services.catalog;

import com.bidder.application.controllers.dtos.request.catalog.UpdatedBidRequest;
import com.bidder.application.controllers.dtos.response.NextBidRange;
import com.bidder.application.controllers.dtos.response.catalog.BidWinnerInfo;
import com.bidder.application.controllers.dtos.response.catalog.ItemResponse;
import com.bidder.application.mappers.catalog.ItemMapper;
import com.bidder.application.models.entities.catalog.Auction;
import com.bidder.application.models.entities.catalog.Item;
import com.bidder.application.models.entities.catalog.ItemMetadata;
import com.bidder.application.models.enums.ItemStatus;
import com.bidder.application.models.enums.bids.BidStatus;
import com.bidder.application.models.enums.catalog.AuctionStatus;
import com.bidder.application.repositories.catalog.AuctionRepository;
import com.bidder.application.repositories.catalog.ItemRepository;
import com.bidder.application.services.auth.AppUserService;
import com.bidder.application.services.bids.BidService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ItemService {

  private final ItemRepository itemRepository;
  private final AuctionRepository auctionRepository;

  // lazy: BidService also depends on ItemService
  @Lazy private final BidService bidService;

  private final AppUserService appUserService;

  /**
   * Returns the item and records a view, unless the viewer is the auction owner. Anonymous viewers
   * (viewerId == null) are counted.
   */
  @Transactional
  public ItemResponse viewItem(UUID itemId, UUID viewerId) {
    var item = getItemById(itemId);

    if (!item.getAuction().getOwnerId().equals(viewerId)) {
      itemRepository.incrementViewCount(itemId);
      // re-read so the response includes this view
      item = getItemById(itemId);
    }

    return ItemMapper.entityToResponse(item);
  }

  public Optional<ItemResponse> findItem(UUID id) {
    return itemRepository.findById(id).map(ItemMapper::entityToResponse);
  }

  public Item getItemById(UUID id) {
    return itemRepository
        .findById(id)
        .orElseThrow(() -> new NoSuchElementException("Item not found"));
  }

  public void updateItemStatus(UUID itemId, ItemStatus status) {
    var item = getItemById(itemId);
    item.setItemStatus(status);
    itemRepository.save(item);
  }

  /**
   * Validates a new bid and makes it the item's highest. Returns the outbid bid's id. Not exposed
   * over HTTP: bids must go through bidding so there's always a real bid behind the amount.
   */
  public UUID updateHighestBidForItem(UUID itemId, UpdatedBidRequest request) {
    var item = getItemById(itemId);

    if (!ItemStatus.ACCEPTING_BIDS.equals(item.getItemStatus())) {
      return null;
    }

    var oldBidId = item.getHighestBidId();

    validateBidRequest(request, item);
    validateAuctionRequest(item.getAuction(), request);

    // ToDo: set to most recent amount, bug where the new amount is still an invalid
    // amount of the prev rejected amount
    setHighestBidData(item, request.bidId(), request.amount());
    itemRepository.save(item);

    return oldBidId;
  }

  /**
   * The inclusive range the next bid must fall within: n allowed increments, where n is the item's
   * maxBidIncrements. With a highest bid that's highest + inc .. highest + n*inc; for the first bid
   * it starts at the reserve (or one increment if there's none, or it's zero): floor .. floor +
   * (n-1)*inc.
   */
  public NextBidRange getNextBidRange(UUID itemId) {
    return nextBidRangeOf(getItemById(itemId));
  }

  /**
   * The winning bidder's contact details. Null unless the viewer owns the auction and a bid has
   * won, so a leading bidder's details aren't exposed while bidding is still open.
   */
  public BidWinnerInfo viewItemWinner(UUID itemId, UUID viewerId) {
    var item = getItemById(itemId);
    if (!item.getAuction().getOwnerId().equals(viewerId) || item.getHighestBidId() == null) {
      return null;
    }

    var bid = bidService.getBidById(item.getHighestBidId());
    if (!BidStatus.WINNER.equals(bid.getStatus())) {
      return null;
    }

    var bidderInfo = appUserService.getAppUserById(bid.getBidderId());
    var contactInfo = appUserService.getPreferredContactMethod(bid.getBidderId());

    return new BidWinnerInfo(
        contactInfo.type(), contactInfo.value(), bidderInfo.getDeliveryAddress());
  }

  private static NextBidRange nextBidRangeOf(Item item) {
    var inc = ItemMetadata.incrementAmountOf(item.getItemMetadata());
    var steps = ItemMetadata.maxBidIncrementsOf(item.getItemMetadata());

    if (item.getHighestBidId() != null && item.getHighestBidAmount() != null) {
      var highest = item.getHighestBidAmount();
      return new NextBidRange(
          highest.add(inc), highest.add(inc.multiply(BigDecimal.valueOf(steps))), inc);
    }

    var reserve = item.getMinimumPrice();
    var floor = reserve != null && reserve.signum() > 0 ? reserve : inc;
    return new NextBidRange(floor, floor.add(inc.multiply(BigDecimal.valueOf(steps - 1L))), inc);
  }

  /**
   * Sets the item's highest bid without the "must be higher than the current bid" checks. For
   * bidding to call when a lower bid takes the lead after the leading bid is rejected or expires. A
   * null bidId clears it.
   */
  public void syncHighestBid(UUID itemId, UUID bidId, BigDecimal amount) {
    var item = getItemById(itemId);
    setHighestBidData(item, bidId, bidId == null ? BigDecimal.ZERO : amount);
    itemRepository.save(item);
  }

  private static void validateAuctionRequest(Auction auction, UpdatedBidRequest request) {
    if (request.bidderId().equals(auction.getOwnerId())) {
      throw new IllegalStateException("Auction owner cannot place bid on their own auction");
    }

    if (!auction.getAuctionStatus().equals(AuctionStatus.LIVE)) {
      throw new IllegalStateException(
          "Cannot place bid, the auction is " + auction.getAuctionStatus());
    }

    var now = Instant.now();
    if (now.isBefore(auction.getStartTime()) || now.isAfter(auction.getEndTime())) {
      throw new IllegalStateException(
          "Cannot place bid, the bid is placed out of the range of the auction timing");
    }
  }

  private static void validateBidRequest(UpdatedBidRequest request, Item item) {
    if (request.amount() == null) {
      throw new IllegalStateException("Bid amount is required");
    } else if (!isHighestBid(request, item)) {
      throw new IllegalStateException("Bid amount must be higher than the current highest bid");
    } else if (!isAboveMinimumPrice(request, item)) {
      throw new IllegalStateException(
          "Bid amount must be higher than the minimum price on the item");
    } else if (!request.itemId().equals(item.getId())) {
      throw new IllegalStateException("Bid request item does not match item");
    }

    validateBidInRange(request.amount(), nextBidRangeOf(item));
  }

  // Stops huge bids placed by accident or to price other bidders out
  private static void validateBidInRange(BigDecimal amount, NextBidRange range) {
    var min = range.nextBidMin();
    var max = range.nextBidMax();

    if (amount.compareTo(min) < 0 || amount.compareTo(max) > 0) {
      throw new IllegalStateException(
          min.compareTo(max) == 0
              ? "Bid amount must be exactly $" + min.toPlainString()
              : "Bid amount must be between $"
                  + min.toPlainString()
                  + " and $"
                  + max.toPlainString());
    }

    if (amount.subtract(min).remainder(range.incrementAmount()).signum() != 0) {
      throw new IllegalStateException(
          "Bid amount must go up from $"
              + min.toPlainString()
              + " in steps of $"
              + range.incrementAmount().toPlainString());
    }
  }

  private static boolean isHighestBid(UpdatedBidRequest request, Item item) {
    if (item.getHighestBidId() == null || item.getHighestBidAmount() == null) {
      return true;
    }

    return item.getHighestBidAmount().compareTo(request.amount()) < 0;
  }

  private static boolean isAboveMinimumPrice(UpdatedBidRequest request, Item item) {
    if (item.getMinimumPrice() == null) {
      return true;
    }

    return request.amount().compareTo(item.getMinimumPrice()) > -1;
  }

  private void setHighestBidData(Item item, UUID highestBidId, BigDecimal highestBidAmount) {
    item.setHighestBidId(highestBidId);
    item.setHighestBidAmount(highestBidAmount);
  }
}

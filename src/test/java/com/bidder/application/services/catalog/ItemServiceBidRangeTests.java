/* (C) 2026
bidder.app */
package com.bidder.application.services.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bidder.application.controllers.dtos.request.catalog.UpdatedBidRequest;
import com.bidder.application.models.entities.catalog.Auction;
import com.bidder.application.models.entities.catalog.Item;
import com.bidder.application.models.entities.catalog.ItemMetadata;
import com.bidder.application.models.enums.ItemStatus;
import com.bidder.application.models.enums.catalog.AuctionStatus;
import com.bidder.application.repositories.catalog.AuctionRepository;
import com.bidder.application.repositories.catalog.ItemRepository;
import com.bidder.application.services.auth.AppUserService;
import com.bidder.application.services.bids.BidService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class ItemServiceBidRangeTests {

  private final ItemRepository itemRepository = mock(ItemRepository.class);
  private final ItemService itemService =
      new ItemService(
          itemRepository,
          mock(AuctionRepository.class),
          mock(BidService.class),
          mock(AppUserService.class));

  @ParameterizedTest
  @ValueSource(strings = {"110", "120.00", "150"})
  void acceptsAmountsOnAStepWithinTheRange(String amount) {
    var item = item("100", null, "10", 5);

    bid(item, amount);

    assertThat(item.getHighestBidAmount()).isEqualByComparingTo(amount);
  }

  @ParameterizedTest
  @ValueSource(strings = {"105", "160", "1000000"})
  void rejectsAmountsOutsideTheRange(String amount) {
    assertRejected(item("100", null, "10", 5), amount, "between $110 and $150");
  }

  @Test
  void rejectsAmountsBetweenSteps() {
    assertRejected(item("100", null, "10", 5), "113.50", "steps of $10");
  }

  @Test
  void singleIncrementAllowsExactlyOneAmount() {
    assertRejected(item("100", null, "10", 1), "120", "exactly $110");
  }

  @Test
  void handlesFractionalIncrements() {
    var item = item("0.10", null, "0.10", 3);

    bid(item, "0.30");

    assertThat(item.getHighestBidAmount()).isEqualByComparingTo("0.30");
  }

  @Test
  void firstBidStartsAtTheReserve() {
    assertRejected(item(null, "500", "10", 1), "510", "exactly $500");

    var item = item(null, "500", "10", 1);
    bid(item, "500");
    assertThat(item.getHighestBidAmount()).isEqualByComparingTo("500");
  }

  @Test
  void zeroReserveStartsAtOneIncrement() {
    assertRejected(item(null, "0", "10", 1), "0", "exactly $10");
  }

  @Test
  void itemsWithoutMetadataUseTheDefaults() {
    var item = item("100", null, "10", 1);
    item.setItemMetadata(null);

    assertRejected(item, "1000", "exactly $110");
  }

  @Test
  void rejectsMissingAmount() {
    assertRejected(item("100", null, "10", 1), null, "required");
  }

  @ParameterizedTest
  @EnumSource(value = ItemStatus.class, names = "ACCEPTING_BIDS", mode = EnumSource.Mode.EXCLUDE)
  void onlyTakesBidsWhileAcceptingBids(ItemStatus status) {
    var item = item("100", null, "10", 5);
    item.setItemStatus(status);

    bid(item, "110");

    assertThat(item.getHighestBidAmount()).isEqualByComparingTo("100");
    verify(itemRepository, never()).save(any());
  }

  private void assertRejected(Item item, String amount, String message) {
    assertThatThrownBy(() -> bid(item, amount))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(message);
    verify(itemRepository, never()).save(any());
  }

  private void bid(Item item, String amount) {
    when(itemRepository.findById(item.getId())).thenReturn(Optional.of(item));
    itemService.updateHighestBidForItem(
        item.getId(),
        new UpdatedBidRequest(
            UUID.randomUUID(),
            item.getId(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            amount == null ? null : new BigDecimal(amount)));
  }

  private static Item item(String highest, String reserve, String increment, int maxIncrements) {
    var auction = new Auction();
    auction.setOwnerId(UUID.randomUUID());
    auction.setAuctionStatus(AuctionStatus.LIVE);
    auction.setStartTime(Instant.now().minusSeconds(3600));
    auction.setEndTime(Instant.now().plusSeconds(3600));

    return Item.builder()
        .id(UUID.randomUUID())
        .auction(auction)
        .minimumPrice(reserve == null ? null : new BigDecimal(reserve))
        .highestBidId(highest == null ? null : UUID.randomUUID())
        .highestBidAmount(highest == null ? null : new BigDecimal(highest))
        .itemMetadata(
            ItemMetadata.builder()
                .incrementAmount(new BigDecimal(increment))
                .maxBidIncrements(maxIncrements)
                .build())
        .build();
  }
}

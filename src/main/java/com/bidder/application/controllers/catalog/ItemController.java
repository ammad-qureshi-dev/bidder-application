/* (C) 2026
bidder.app */
package com.bidder.application.controllers.catalog;

import com.bidder.application.controllers.dtos.response.NextBidRange;
import com.bidder.application.controllers.dtos.response.catalog.BidWinnerInfo;
import com.bidder.application.controllers.dtos.response.catalog.ItemResponse;
import com.bidder.application.controllers.message.ApiResponse;
import com.bidder.application.models.entities.auth.AppUser;
import com.bidder.application.services.catalog.ItemService;
import java.util.NoSuchElementException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/item")
@RequiredArgsConstructor
public class ItemController {

  private final ItemService itemService;

  @GetMapping("/view/{itemId}")
  public ResponseEntity<ApiResponse<ItemResponse>> getItem(
      @PathVariable UUID itemId, @AuthenticationPrincipal AppUser appUser) {
    // public endpoint: appUser is null when the viewer isn't logged in
    var viewerId = appUser != null ? appUser.getId() : null;
    var item = itemService.viewItem(itemId, viewerId);
    return ResponseEntity.ok().body(ApiResponse.<ItemResponse>builder().data(item).build());
  }

  @GetMapping("/view/{itemId}/winner")
  public ResponseEntity<ApiResponse<BidWinnerInfo>> getItemWinner(
      @PathVariable UUID itemId, @AuthenticationPrincipal AppUser appUser) {
    // public path: appUser is null when the viewer isn't logged in
    var viewerId = appUser != null ? appUser.getId() : null;
    var winner = itemService.viewItemWinner(itemId, viewerId);
    return ResponseEntity.ok().body(ApiResponse.<BidWinnerInfo>builder().data(winner).build());
  }

  // same data as /view/{itemId} without counting a view: for lookups that aren't someone opening
  // the item page (e.g. titles on My Bids, refreshing after a bid)
  @GetMapping("/{itemId}/details")
  public ResponseEntity<ApiResponse<ItemResponse>> getItemDetails(@PathVariable UUID itemId) {
    var item =
        itemService
            .findItem(itemId)
            .orElseThrow(() -> new NoSuchElementException("Item not found"));
    return ResponseEntity.ok().body(ApiResponse.<ItemResponse>builder().data(item).build());
  }

  @GetMapping("/{itemId}/next-bid-range")
  public ResponseEntity<ApiResponse<NextBidRange>> getItemNextBidRange(@PathVariable UUID itemId) {
    var range = itemService.getNextBidRange(itemId);
    return ResponseEntity.ok().body(ApiResponse.<NextBidRange>builder().data(range).build());
  }
}

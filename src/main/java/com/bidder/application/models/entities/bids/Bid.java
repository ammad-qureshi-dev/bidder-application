/* (C) 2026
bidder.app */
package com.bidder.application.models.entities.bids;

import com.bidder.application.models.entities.BaseEntity;
import com.bidder.application.models.enums.bids.BidStatus;
import jakarta.persistence.*;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.*;

@Setter
@Getter
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(schema = "bidding_service", name = "bid")
@EqualsAndHashCode(callSuper = true)
public class Bid extends BaseEntity {
  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  private UUID id;

  // References AppUser.id owned by identity-auth-service; no cross-service JPA relation
  @NotNull
  @Column(name = "bidder_id")
  private UUID bidderId;

  // References Item.id and Auction.id owned by catalog-service; no cross-service JPA relation
  @NotNull
  @Column(name = "item_id")
  private UUID itemId;

  @NotNull
  @Column(name = "auction_id")
  private UUID auctionId;

  @NotNull
  @DecimalMin("0.0")
  private BigDecimal amount;

  @Enumerated(EnumType.STRING)
  private BidStatus status;

  private String statusDescription;

  @Builder.Default private Instant placedAt = Instant.now();

  // Null means the bid never expires
  private Instant expiresAt;
}

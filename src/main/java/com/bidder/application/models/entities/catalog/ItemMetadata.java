package com.bidder.application.models.entities.catalog;

import java.math.BigDecimal;
import lombok.*;
import lombok.experimental.SuperBuilder;

@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@Data
public class ItemMetadata extends Metadata {

  public static final int DEFAULT_MAX_BID_INCREMENTS = 1;
  public static final BigDecimal DEFAULT_INCREMENT_AMOUNT = BigDecimal.valueOf(10L);

  // Handles the range of the next bid for this item. Avoids huge bids placed by accident or to
  // unfairly price bidders out
  @Builder.Default private int maxBidIncrements = DEFAULT_MAX_BID_INCREMENTS;
  @Builder.Default private BigDecimal incrementAmount = DEFAULT_INCREMENT_AMOUNT;

  // Items created before increments existed may have no metadata, or JSON without these fields.
  public static BigDecimal incrementAmountOf(ItemMetadata metadata) {
    var inc = metadata == null ? null : metadata.getIncrementAmount();
    return inc != null && inc.signum() > 0 ? inc : DEFAULT_INCREMENT_AMOUNT;
  }

  public static int maxBidIncrementsOf(ItemMetadata metadata) {
    var steps = metadata == null ? 0 : metadata.getMaxBidIncrements();
    return steps >= 1 ? steps : DEFAULT_MAX_BID_INCREMENTS;
  }
}

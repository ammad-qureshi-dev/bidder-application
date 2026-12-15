/* (C) 2026
bidder.app */
package com.bidder.application.scheduler.bids;

import com.bidder.application.configs.admin.FeatureFlag;
import com.bidder.application.services.admin.AppConfigurationService;
import com.bidder.application.services.bids.BidService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class BidScheduler {

  private final BidService bidService;
  private final AppConfigurationService appConfigurationService;

  @Scheduled(fixedRate = 60000)
  public void replaceExpiredBid() {
    var flag = FeatureFlag.REPLACE_EXPIRED_BID.getValue();
    if (!appConfigurationService.isFeatureFlagEnabled(flag)) {
      log.info("{} feature flag is off, skipping", flag);
      return;
    }

    log.info("BidScheduler: starting {} job...", flag);
    var processed = bidService.processExpiredBids();
    log.info("BidScheduler: {} job completed, {} bids processed", flag, processed);
  }
}

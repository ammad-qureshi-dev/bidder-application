package com.bidder.application.configs.admin;

import lombok.Getter;

@Getter
public enum FeatureFlag {
  REPLACE_EXPIRED_BID("replace-expired-bid"),
  SEND_NOTIFICATIONS("send-notifications");

  public final String value;

  FeatureFlag(String s) {
    this.value = s;
  }
}

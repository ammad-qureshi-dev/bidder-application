package com.bidder.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bidder.application.models.entities.auth.AppUser;
import com.bidder.application.models.entities.bids.Bid;
import com.bidder.application.models.enums.bids.BidStatus;
import com.bidder.application.repositories.auth.AppUserRepository;
import com.bidder.application.repositories.bids.BidRepository;
import com.bidder.application.repositories.catalog.ItemRepository;
import com.bidder.application.services.auth.JwtService;
import com.bidder.application.services.bids.BidService;
import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import models.ContactType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Exercises the request path: JWT security + path prefixes, the notification proxy, and the bidding
 * <-> catalog calls that used to go over HTTP.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"local", "test"})
@Import(TestcontainersConfiguration.class)
class MonolithIntegrationTests {

  @Autowired private MockMvc mockMvc;

  @Autowired private JwtService jwtService;

  @Autowired private ItemRepository itemRepository;

  @Autowired private AppUserRepository appUserRepository;

  @Autowired private BidRepository bidRepository;

  @Autowired private BidService bidService;

  @MockitoBean private KafkaTemplate<String, Object> kafkaTemplate;

  // stands in for notification-service; records the X-App-User-Id it receives
  private static final AtomicReference<String> notificationUserIdHeader = new AtomicReference<>();

  private static final HttpServer notificationService = startNotificationStub();

  @DynamicPropertySource
  static void notificationRoute(DynamicPropertyRegistry registry) {
    registry.add(
        "routes.notification",
        () -> "http://localhost:" + notificationService.getAddress().getPort());
  }

  @AfterAll
  static void stopNotificationStub() {
    notificationService.stop(0);
  }

  @Test
  void healthEndpointIsPublic() throws Exception {
    mockMvc.perform(get("/api/v1/actuator/health")).andExpect(status().isOk());
  }

  @Test
  void whitelistedServiceEndpointIsReachableWithoutAuth() throws Exception {
    mockMvc
        .perform(get("/catalog/api/v1/auction/search"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.content").isArray());
  }

  @Test
  void protectedEndpointRequiresJwtCookie() throws Exception {
    mockMvc.perform(get("/bidding/api/v1/bid/search/my-bids")).andExpect(status().isUnauthorized());
  }

  @Test
  void controllersAreOnlyServedUnderGatewayPrefix() throws Exception {
    // /api/v1/item/** was the service-internal path; publicly it was only /catalog/api/v1/item/**
    mockMvc.perform(get("/api/v1/item/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
  }

  @Test
  void authenticatedEndpointReadsUserFromJwt() throws Exception {
    mockMvc
        .perform(get("/bidding/api/v1/bid/search/my-bids").cookie(tokenFor(UUID.randomUUID())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data").isArray());
  }

  @Test
  void accountVerificationEndpointsRequireLogin() throws Exception {
    mockMvc
        .perform(get("/identity-and-auth/api/v1/auth/account-verification/is-verified"))
        .andExpect(status().isUnauthorized());
    mockMvc
        .perform(post("/identity-and-auth/api/v1/auth/account-verification/send-link"))
        .andExpect(status().isUnauthorized());
    // the rest of /auth/** stays public
    mockMvc.perform(post("/identity-and-auth/api/v1/auth/logout")).andExpect(status().isOk());
  }

  @Test
  void notificationProxyForwardsUserIdFromJwt() throws Exception {
    var appUserId = UUID.randomUUID();

    mockMvc
        .perform(get("/notification/api/v1/notification/inbox"))
        .andExpect(status().isUnauthorized());

    mockMvc
        .perform(
            get("/notification/api/v1/notification/inbox")
                .cookie(tokenFor(appUserId))
                .header("X-App-User-Id", UUID.randomUUID().toString()))
        .andExpect(status().isOk());
    assertThat(notificationUserIdHeader.get()).isEqualTo(appUserId.toString());
  }

  @Test
  void placingBidUpdatesCatalogItemInProcess() throws Exception {
    // real users: notifications look up their name and contact method
    var ownerId = saveUser("Olive Owner");
    var bidderId = saveUser("Ben Bidder");
    var start = Instant.now().truncatedTo(ChronoUnit.HOURS);
    var end = start.plus(1, ChronoUnit.DAYS);

    var auctionJson =
        """
				{
				  "title": "Monolith test auction",
				  "startTime": "%s",
				  "endTime": "%s",
				  "biddingItems": [{"title": "Lamp", "description": "desk lamp", "minimumPrice": 10},
				                   {"title": "Vase", "description": "gets no bids"}],
				  "categories": ["OTHER"],
				  "pickupLocation": {"unit": 1, "street": "1 Main St", "city": "Toronto", "postalCode": "M1M1M1",
				                     "state": "ON", "country": "CA"}
				}
				"""
            .formatted(start, end);

    var createAuction =
        mockMvc
            .perform(
                post("/catalog/api/v1/auction")
                    .cookie(tokenFor(ownerId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(auctionJson))
            .andExpect(status().isCreated())
            .andReturn();
    String auctionId = JsonPath.read(createAuction.getResponse().getContentAsString(), "$.data");

    var viewAuction =
        mockMvc
            .perform(get("/catalog/api/v1/auction/view/" + auctionId))
            .andExpect(status().isOk())
            .andReturn();
    List<String> lampIds =
        JsonPath.read(
            viewAuction.getResponse().getContentAsString(),
            "$.data.items[?(@.title == 'Lamp')].id");
    var itemId = lampIds.getFirst();

    // a bid far above the allowed range is saved as rejected and doesn't take the lead
    var hugeBidJson =
        """
				{"auctionId": "%s", "itemId": "%s", "amount": 1000000, "itemName": "Lamp"}
				"""
            .formatted(auctionId, itemId);
    var createHugeBid =
        mockMvc
            .perform(
                post("/bidding/api/v1/bid")
                    .cookie(tokenFor(UUID.randomUUID()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(hugeBidJson))
            .andExpect(status().isCreated())
            .andReturn();
    String hugeBidId = JsonPath.read(createHugeBid.getResponse().getContentAsString(), "$.data");
    mockMvc
        .perform(get("/bidding/api/v1/bid/search").param("bidIds", hugeBidId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data[0].status").value("REJECTED"));
    // no "bid placed" notification for a rejected bid
    verify(kafkaTemplate, never()).send(eq("notification"), any());

    // the first bid must match the reserve, as the item uses the default of one increment per bid
    var bidJson =
        """
				{"auctionId": "%s", "itemId": "%s", "amount": 10, "itemName": "Lamp"}
				"""
            .formatted(auctionId, itemId);

    var createBid =
        mockMvc
            .perform(
                post("/bidding/api/v1/bid")
                    .cookie(tokenFor(bidderId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(bidJson))
            .andExpect(status().isCreated())
            .andReturn();
    String bidId = JsonPath.read(createBid.getResponse().getContentAsString(), "$.data");

    // bidding-service -> catalog-service (in-process) set the item's highest bid
    mockMvc
        .perform(get("/catalog/api/v1/item/view/" + itemId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.highestBidId").value(bidId))
        .andExpect(jsonPath("$.data.highestBidAmount").value(10))
        .andExpect(jsonPath("$.data.itemStatus").value("ACCEPTING_BIDS"));

    var bids =
        mockMvc
            .perform(get("/bidding/api/v1/bid/search").param("bidIds", bidId))
            .andExpect(status().isOk())
            .andReturn();
    String bidStatus = JsonPath.read(bids.getResponse().getContentAsString(), "$.data[0].status");
    assertThat(bidStatus).isEqualTo("ACTIVE");

    // the caller comes from the JWT; a spoofed X-App-User-Id header is ignored
    mockMvc
        .perform(
            get("/bidding/api/v1/bid/search/my-bids")
                .cookie(tokenFor(UUID.randomUUID()))
                .header("X-App-User-Id", bidderId.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data").isEmpty());
    mockMvc
        .perform(get("/bidding/api/v1/bid/search/my-bids").cookie(tokenFor(bidderId)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data[0].id").value(bidId));

    // events still go to the notification topic consumed by notification-service
    verify(kafkaTemplate, atLeastOnce()).send(eq("notification"), any());

    // a leading bidder's contact details stay private until their bid wins, even from the owner
    var winnerUrl = "/catalog/api/v1/item/view/" + itemId + "/winner";
    mockMvc
        .perform(get(winnerUrl).cookie(tokenFor(ownerId)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data").isEmpty());

    // closing the auction marks the highest bid as the winner
    mockMvc
        .perform(
            put("/catalog/api/v1/auction/" + auctionId + "/status/CLOSED")
                .cookie(tokenFor(ownerId)))
        .andExpect(status().isOk());

    var closedBids =
        mockMvc
            .perform(get("/bidding/api/v1/bid/search").param("bidIds", bidId))
            .andExpect(status().isOk())
            .andReturn();
    String closedBidStatus =
        JsonPath.read(closedBids.getResponse().getContentAsString(), "$.data[0].status");
    assertThat(closedBidStatus).isEqualTo("WINNER");

    // and marks the item as sold, and the one without bids as unsold
    mockMvc
        .perform(get("/catalog/api/v1/item/view/" + itemId))
        .andExpect(jsonPath("$.data.itemStatus").value("NOT_ACCEPTING_BIDS"))
        .andExpect(jsonPath("$.data.highestBidId").value(bidId))
        .andExpect(jsonPath("$.data.priceSoldAt").value(10));
    mockMvc
        .perform(get("/catalog/api/v1/auction/" + auctionId + "/items"))
        .andExpect(jsonPath("$.data[?(@.title == 'Lamp')].itemStatus").value("NOT_ACCEPTING_BIDS"))
        .andExpect(jsonPath("$.data[?(@.title == 'Lamp')].sold").value(true))
        .andExpect(jsonPath("$.data[?(@.title == 'Vase')].itemStatus").value("UNSOLD"))
        .andExpect(jsonPath("$.data[?(@.title == 'Vase')].sold").value(false));

    // only the owner can see who won
    var bidderEmail = appUserRepository.findById(bidderId).orElseThrow().getEmail();
    mockMvc
        .perform(get(winnerUrl).cookie(tokenFor(ownerId)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.preferredContactType").value("EMAIL"))
        .andExpect(jsonPath("$.data.contactInfo").value(bidderEmail));
    mockMvc
        .perform(get(winnerUrl).cookie(tokenFor(bidderId)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data").isEmpty());
    mockMvc
        .perform(get(winnerUrl))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data").isEmpty());
  }

  @Test
  void closingAnAuctionWithoutBidsMarksItemsUnsoldAndEmailsTheOwnerOnce() throws Exception {
    var ownerId = saveUser("Una Unsold");
    var ids = createAuctionWithItem(ownerId);

    mockMvc
        .perform(
            put("/catalog/api/v1/auction/" + ids[0] + "/status/CLOSED").cookie(tokenFor(ownerId)))
        .andExpect(status().isOk());

    mockMvc
        .perform(get("/catalog/api/v1/item/view/" + ids[1]))
        .andExpect(jsonPath("$.data.itemStatus").value("UNSOLD"));
    mockMvc
        .perform(get("/catalog/api/v1/item/view/" + ids[1] + "/winner").cookie(tokenFor(ownerId)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data").isEmpty());
    verify(kafkaTemplate, times(1)).send(eq("notification"), any());
  }

  @Test
  void onlyTheOwnerCanEditBidIncrements() throws Exception {
    var ownerId = UUID.randomUUID();
    var ids = createAuctionWithItem(ownerId); // reserve 5, default increments
    var auctionUrl = "/catalog/api/v1/auction/" + ids[0];
    var rangeUrl = "/catalog/api/v1/item/" + ids[1] + "/next-bid-range";
    var rangeRequest = get(rangeUrl).cookie(tokenFor(ownerId));
    mockMvc.perform(get("/catalog/api/v1/item/view/" + ids[1])).andExpect(status().isOk());

    mockMvc
        .perform(updateIncrements(auctionUrl, ids[1], UUID.randomUUID(), "20", 1000))
        .andExpect(status().isBadRequest());
    mockMvc
        .perform(updateIncrements(auctionUrl, ids[1], ownerId, "0", 3))
        .andExpect(status().isBadRequest());
    mockMvc
        .perform(updateIncrements(auctionUrl, ids[1], ownerId, "20", 0))
        .andExpect(status().isBadRequest());
    mockMvc.perform(rangeRequest).andExpect(jsonPath("$.data.nextBidMax").value(5));

    mockMvc
        .perform(updateIncrements(auctionUrl, ids[1], ownerId, "20", 3))
        .andExpect(status().isOk());
    mockMvc
        .perform(rangeRequest)
        .andExpect(jsonPath("$.data.nextBidMin").value(5))
        .andExpect(jsonPath("$.data.nextBidMax").value(45))
        .andExpect(jsonPath("$.data.incrementAmount").value(20));
    mockMvc
        .perform(get(auctionUrl + "/details"))
        .andExpect(jsonPath("$.data.items.length()").value(1))
        .andExpect(jsonPath("$.data.items[0].incrementAmount").value(20))
        .andExpect(jsonPath("$.data.items[0].maxBidIncrements").value(3))
        .andExpect(jsonPath("$.data.items[0].viewCount").value(1)); // kept

    // omitted values are left as they are
    mockMvc
        .perform(updateIncrements(auctionUrl, ids[1], ownerId, null, null))
        .andExpect(status().isOk());
    mockMvc.perform(rangeRequest).andExpect(jsonPath("$.data.nextBidMax").value(45));
  }

  private MockHttpServletRequestBuilder updateIncrements(
      String auctionUrl, String itemId, UUID callerId, String increment, Integer maxIncrements) {
    var start = Instant.now().truncatedTo(ChronoUnit.HOURS);
    return put(auctionUrl)
        .cookie(tokenFor(callerId))
        .contentType(MediaType.APPLICATION_JSON)
        .content(
            """
				{
				  "title": "View count auction",
				  "startTime": "%s",
				  "endTime": "%s",
				  "biddingItems": [{"id": "%s", "title": "Chair", "incrementAmount": %s, "maxBidIncrements": %s}],
				  "pickupLocation": {"unit": 1, "street": "1 Main St", "city": "Toronto", "postalCode": "M1M1M1",
				                     "state": "ON", "country": "CA"}
				}
				"""
                .formatted(
                    start, start.plus(1, ChronoUnit.DAYS), itemId, increment, maxIncrements));
  }

  @Test
  void rejectingTheLeadingBidPromotesTheNextBidWithoutAnExpiry() throws Exception {
    var ownerId = saveUser("Olive Owner");
    var ids = createAuctionWithItem(ownerId); // reserve 5, default increments
    var firstBid = placeBid(ids, saveUser("Ann First"), 5);
    var leadingBid = placeBid(ids, saveUser("Ben Second"), 15);
    assertThat(bidRepository.findById(firstBid).orElseThrow().getExpiresAt()).isNull();

    mockMvc
        .perform(
            post("/bidding/api/v1/bid/reject/" + leadingBid)
                .cookie(tokenFor(ownerId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"rejectReason\": \"No funds\", \"itemName\": \"Chair\"}"))
        .andExpect(status().isOk());

    assertStatus(leadingBid, BidStatus.REJECTED);
    assertStatus(firstBid, BidStatus.ACTIVE);
    assertHighestBid(ids[1], firstBid);
  }

  @Test
  void expiredLeadingBidIsReplacedByTheNextBid() throws Exception {
    var ids = createAuctionWithItem(saveUser("Olive Owner"));
    var next = saveBid(ids, 5, BidStatus.OUTBID, null);
    var leading = saveBid(ids, 15, BidStatus.ACTIVE, Instant.now().minusSeconds(60));
    setHighestBid(ids[1], leading, 15);

    bidService.processExpiredBids();

    assertStatus(leading, BidStatus.EXPIRED);
    assertStatus(next, BidStatus.ACTIVE);
    assertHighestBid(ids[1], next);
  }

  @Test
  void expiryJobDoesNotUndoAWin() throws Exception {
    var ids = createAuctionWithItem(saveUser("Olive Owner"));
    var past = Instant.now().minusSeconds(60);
    var neverExpires = saveBid(ids, 5, BidStatus.OUTBID, null);
    var expiredLoser = saveBid(ids, 15, BidStatus.OUTBID, past);
    var rejected = saveBid(ids, 25, BidStatus.REJECTED, past);
    var winner = saveBid(ids, 35, BidStatus.WINNER, past);
    setHighestBid(ids[1], winner, 35);

    bidService.processExpiredBids();

    assertStatus(winner, BidStatus.WINNER);
    assertStatus(rejected, BidStatus.REJECTED);
    assertStatus(expiredLoser, BidStatus.EXPIRED);
    // an expired bid that wasn't leading must not promote anyone
    assertStatus(neverExpires, BidStatus.OUTBID);
    assertHighestBid(ids[1], winner);
  }

  private UUID placeBid(String[] ids, UUID bidderId, int amount) throws Exception {
    var created =
        mockMvc
            .perform(
                post("/bidding/api/v1/bid")
                    .cookie(tokenFor(bidderId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
				{"auctionId": "%s", "itemId": "%s", "amount": %d, "itemName": "Chair"}
				"""
                            .formatted(ids[0], ids[1], amount)))
            .andExpect(status().isCreated())
            .andReturn();
    var bidId =
        UUID.fromString(JsonPath.read(created.getResponse().getContentAsString(), "$.data"));
    assertStatus(bidId, BidStatus.ACTIVE);
    return bidId;
  }

  private UUID saveBid(String[] ids, int amount, BidStatus status, Instant expiresAt) {
    return bidRepository
        .save(
            Bid.builder()
                .auctionId(UUID.fromString(ids[0]))
                .itemId(UUID.fromString(ids[1]))
                .bidderId(saveUser("Bea Bidder"))
                .amount(BigDecimal.valueOf(amount))
                .status(status)
                .expiresAt(expiresAt)
                .build())
        .getId();
  }

  private void setHighestBid(String itemId, UUID bidId, int amount) {
    var item = itemRepository.findById(UUID.fromString(itemId)).orElseThrow();
    item.setHighestBidId(bidId);
    item.setHighestBidAmount(BigDecimal.valueOf(amount));
    itemRepository.save(item);
  }

  private void assertStatus(UUID bidId, BidStatus expected) {
    assertThat(bidRepository.findById(bidId).orElseThrow().getStatus()).isEqualTo(expected);
  }

  private void assertHighestBid(String itemId, UUID bidId) {
    assertThat(itemRepository.findById(UUID.fromString(itemId)).orElseThrow().getHighestBidId())
        .isEqualTo(bidId);
  }

  @Test
  void itemViewsAreCountedExceptForTheOwner() throws Exception {
    var ownerId = UUID.randomUUID();
    var itemId = createAuctionWithItem(ownerId)[1];
    var viewUrl = "/catalog/api/v1/item/view/" + itemId;

    // the response count includes the current view
    mockMvc.perform(get(viewUrl)).andExpect(jsonPath("$.data.viewCount").value(1)); // anonymous
    mockMvc
        .perform(get(viewUrl).cookie(tokenFor(UUID.randomUUID())))
        .andExpect(jsonPath("$.data.viewCount").value(2)); // other user
    mockMvc
        .perform(get(viewUrl).cookie(new Cookie("token", "not-a-jwt")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.viewCount").value(3)); // bad cookie = anonymous
    mockMvc
        .perform(get(viewUrl).cookie(tokenFor(ownerId)))
        .andExpect(jsonPath("$.data.viewCount").value(3)); // owner
    mockMvc
        .perform(get(viewUrl).cookie(tokenFor(ownerId)))
        .andExpect(jsonPath("$.data.viewCount").value(3)); // owner

    var item = itemRepository.findById(UUID.fromString(itemId)).orElseThrow();
    assertThat(item.getItemMetadata().getViewCount()).isEqualTo(3);
    assertThat(item.getVersion())
        .isZero(); // view counting must not bump the optimistic lock version
  }

  @Test
  void auctionViewsAreCountedExceptForTheOwner() throws Exception {
    var ownerId = UUID.randomUUID();
    var ids = createAuctionWithItem(ownerId); // its anonymous GET of the auction is view #1
    var viewUrl = "/catalog/api/v1/auction/view/" + ids[0];

    mockMvc
        .perform(get(viewUrl).cookie(tokenFor(ownerId)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.viewCount").value(1)); // owner, not counted
    mockMvc
        .perform(get(viewUrl).cookie(tokenFor(UUID.randomUUID())))
        .andExpect(jsonPath("$.data.viewCount").value(2)); // other user
    mockMvc
        .perform(get(viewUrl))
        .andExpect(jsonPath("$.data.viewCount").value(3)) // anonymous
        // viewing the auction doesn't count as viewing its items
        .andExpect(jsonPath("$.data.items[0].viewCount").value(0));
  }

  @Test
  void detailsEndpointsArePublicAndDontCountViews() throws Exception {
    var ids =
        createAuctionWithItem(UUID.randomUUID()); // its anonymous GET of the auction is view #1
    var auctionDetails = "/catalog/api/v1/auction/" + ids[0] + "/details";
    var itemDetails = "/catalog/api/v1/item/" + ids[1] + "/details";

    for (int i = 0; i < 2; i++) {
      mockMvc
          .perform(get(auctionDetails))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.id").value(ids[0]))
          .andExpect(jsonPath("$.data.viewCount").value(1));
      mockMvc
          .perform(get(itemDetails).cookie(tokenFor(UUID.randomUUID())))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.id").value(ids[1]))
          .andExpect(jsonPath("$.data.viewCount").value(0));
    }

    mockMvc
        .perform(get("/catalog/api/v1/item/" + UUID.randomUUID() + "/details"))
        .andExpect(status().isNotFound());
  }

  /**
   * @return {auctionId, itemId}
   */
  private String[] createAuctionWithItem(UUID ownerId) throws Exception {
    var start = Instant.now().truncatedTo(ChronoUnit.HOURS);
    var auctionJson =
        """
				{
				  "title": "View count auction",
				  "startTime": "%s",
				  "endTime": "%s",
				  "biddingItems": [{"title": "Chair", "minimumPrice": 5}],
				  "pickupLocation": {"unit": 1, "street": "1 Main St", "city": "Toronto", "postalCode": "M1M1M1",
				                     "state": "ON", "country": "CA"}
				}
				"""
            .formatted(start, start.plus(1, ChronoUnit.DAYS));

    var created =
        mockMvc
            .perform(
                post("/catalog/api/v1/auction")
                    .cookie(tokenFor(ownerId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(auctionJson))
            .andExpect(status().isCreated())
            .andReturn();
    String auctionId = JsonPath.read(created.getResponse().getContentAsString(), "$.data");

    var auction =
        mockMvc
            .perform(get("/catalog/api/v1/auction/view/" + auctionId))
            .andExpect(status().isOk())
            .andReturn();
    String itemId = JsonPath.read(auction.getResponse().getContentAsString(), "$.data.items[0].id");
    return new String[] {auctionId, itemId};
  }

  private static HttpServer startNotificationStub() {
    try {
      var server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      server.createContext(
          "/api/v1/notification",
          exchange -> {
            notificationUserIdHeader.set(exchange.getRequestHeaders().getFirst("X-App-User-Id"));
            var body = "{\"data\":[]}".getBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
          });
      server.start();
      return server;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private UUID saveUser(String fullName) {
    return appUserRepository
        .save(
            AppUser.builder()
                .fullName(fullName)
                .password("unused")
                .email(UUID.randomUUID() + "@test.bidder.app")
                .preferredContactMethod(ContactType.EMAIL)
                .build())
        .getId();
  }

  private Cookie tokenFor(UUID appUserId) {
    var token =
        jwtService.generateToken(
            new AppUser(appUserId, appUserId + "@test.bidder.app", null, null));
    return new Cookie("token", token);
  }
}

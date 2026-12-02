package app.kinnect.live;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class GardenModelsTest {
  @Test public void localizesNewCropsSeedsAndAllPotGrades() {
    String[][] crops = {
        {"wheat", "Lúa mì"}, {"tomato", "Cà chua"}, {"strawberry", "Dâu tây"},
        {"pumpkin", "Bí ngô"}, {"watermelon", "Dưa hấu"}, {"sunflower", "Hoa hướng dương"},
        {"rose", "Hoa hồng mây"}, {"lavender", "Hoa oải hương"}, {"lotus", "Hoa sen ngọc"},
        {"starflower", "Hoa sao đêm"}
    };
    for (String[] crop : crops) {
      assertEquals(crop[1], GardenModels.itemName("crop:" + crop[0]));
      assertEquals("Hạt giống · " + crop[1], GardenModels.itemName("seed:" + crop[0]));
    }
    String[] grades = {"terracotta", "ceramic", "silver_cloud", "jade", "golden_paradise"};
    String[] names = {"Đất nung", "Gốm", "Bạc mây", "Ngọc bích", "Vàng Địa Đàng"};
    for (int i = 0; i < grades.length; i++) {
      String grade = grades[i];
      assertEquals(names[i], GardenModels.itemName("pot:" + grade));
      assertEquals(names[i], new GardenModels.Pot(new JSONObject().put("quality", grade)).qualityLabel);
      assertEquals(i, GardenCanvasView.potStyle(grade));
    }
    assertEquals(0, GardenCanvasView.potStyle("future_grade"));
  }

  @Test public void parsesSixFarmBedsEightCropsAndFiveOrders() throws Exception {
    JSONObject data = new JSONObject().put("gameId", "farm").put("revision", 1)
        .put("serverNowMs", 1000);
    JSONArray slots = new JSONArray();
    JSONArray seeds = new JSONArray();
    JSONArray orders = new JSONArray();
    for (int id = 1; id <= 6; id++) slots.put(new JSONObject().put("slotId", id));
    String[] cropIds = {"radish", "carrot", "corn", "wheat", "tomato", "strawberry",
        "pumpkin", "watermelon"};
    for (String crop : cropIds) seeds.put(new JSONObject().put("cropId", crop).put("priceGold", 4));
    for (int id = 1; id <= 5; id++) {
      orders.put(new JSONObject().put("orderId", "npc-" + id).put("canFulfill", true));
    }
    data.put("slots", slots).put("seedShop", seeds).put("orders", orders)
        .put("stations", new JSONObject().put("animal", new JSONObject().put("slotId", 101))
            .put("craft", new JSONObject().put("slotId", 102)));

    GardenModels.Snapshot farm = new GardenModels.Snapshot(data);
    assertEquals(6, farm.slots.size());
    assertEquals(8, farm.boardSlots.size());
    assertEquals(8, farm.seedShop.size());
    assertEquals("Dưa hấu", farm.seedShop.get(7).name);
    assertEquals(5, farm.orders.size());
    assertEquals(5, GardenActivity.deliverableOrderCount(farm, null));
  }

  @Test public void parsesFourCloudTiersWithFourPotsEach() throws Exception {
    JSONObject data = new JSONObject().put("gameId", "sky-garden").put("revision", 1)
        .put("serverNowMs", 1000);
    JSONArray tiers = new JSONArray();
    JSONArray pots = new JSONArray();
    JSONArray seeds = new JSONArray();
    String[] grades = {"terracotta", "ceramic", "silver_cloud", "jade", "golden_paradise"};
    String[] cropIds = {"cloudberry", "sunflower", "rose", "lavender", "lotus", "starflower"};
    for (String crop : cropIds) seeds.put(new JSONObject().put("cropId", crop).put("priceGold", 4));
    for (int tier = 1; tier <= 4; tier++) {
      tiers.put(new JSONObject().put("tier", tier).put("unlocked", true));
      for (int column = 0; column < 4; column++) {
        int index = (tier - 1) * 4 + column;
        pots.put(new JSONObject().put("slotId", index + 1).put("tier", tier)
            .put("pot", new JSONObject().put("quality", grades[index % grades.length])));
      }
    }
    data.put("slots", pots).put("tiers", tiers).put("seedShop", seeds);

    GardenModels.Snapshot sky = new GardenModels.Snapshot(data);
    assertEquals(4, sky.cloudTiers.size());
    assertEquals(16, sky.slots.size());
    assertEquals(6, sky.seedShop.size());
    for (int tier = 1; tier <= 4; tier++) {
      assertEquals(tier, sky.cloudTiers.get(tier - 1).number);
      assertTrue(sky.cloudTiers.get(tier - 1).unlocked);
      for (int column = 0; column < 4; column++) {
        int index = (tier - 1) * 4 + column;
        GardenModels.Slot slot = sky.slots.get(index);
        assertEquals(index + 1, slot.id);
        assertEquals(tier, slot.tier);
        assertEquals(grades[index % grades.length], slot.pot.quality);
      }
    }
    assertNull(GardenCanvasView.firstLockedTier(sky.cloudTiers));
    assertEquals("sky_tier_2", sky.milestones().get(1).id);

    for (int index = 1; index < tiers.length(); index++) {
      tiers.getJSONObject(index).put("unlocked", false);
    }
    GardenModels.Snapshot lockedSky = new GardenModels.Snapshot(data);
    GardenModels.CloudTier locked = GardenCanvasView.firstLockedTier(lockedSky.cloudTiers);
    assertEquals(2, locked.number);
    assertEquals(1, lockedSky.milestones().size());
    JSONObject unlock = new GardenApiClient.Command("unlock_tier", "tier", locked.number).payload();
    assertEquals("unlock_tier", unlock.getString("action"));
    assertEquals(Integer.valueOf(2), unlock.get("tier"));
  }

  @Test public void parsesFarmWithOrdersAndBothStations() throws Exception {
    GardenModels.Snapshot farm = snapshot("{"
        + "\"gameId\":\"farm\",\"version\":7,\"revision\":8,\"serverNowMs\":1000,"
        + "\"slots\":[{\"slotId\":1,\"job\":null},{\"slotId\":2,\"job\":{"
        + "\"jobId\":\"plant-1\",\"cropId\":\"radish\",\"plantedAtMs\":500,"
        + "\"readyAtMs\":60500,\"wateredAtMs\":800}}],"
        + "\"inventory\":[{\"itemId\":\"crop:corn\",\"quantity\":2}],"
        + "\"seedShop\":[{\"cropId\":\"corn\",\"priceGold\":4}],"
        + "\"orders\":[{\"orderId\":\"market_radish\",\"items\":[{\"cropId\":\"radish\",\"quantity\":1}],"
        + "\"rewardGold\":9,\"canFulfill\":true}],"
        + "\"stations\":{\"animal\":{\"slotId\":101,\"name\":\"Chuồng gà\","
        + "\"inputs\":[{\"itemId\":\"crop:corn\",\"quantity\":1}],\"job\":{"
        + "\"jobId\":\"feed-1\",\"cropId\":\"hen\",\"kind\":\"animal\",\"plantedAtMs\":500,"
        + "\"readyAtMs\":3600500,\"wateredAtMs\":null}},"
        + "\"craft\":{\"slotId\":102,\"job\":null}}}");
    assertEquals(8, farm.revision);
    assertEquals(1000, farm.serverNowMs);
    assertEquals(2, farm.slots.size());
    assertNull(farm.slots.get(0).job);
    assertEquals(Long.valueOf(800), farm.slots.get(1).job.wateredAtMs);
    assertEquals(60500, farm.slots.get(1).job.readyAtMs);
    assertEquals(2, farm.quantity("crop:corn"));
    assertEquals(4, farm.seedShop.get(0).priceGold);
    assertEquals("crop:radish", farm.orders.get(0).items.get(0).itemId);
    assertTrue(farm.orders.get(0).canFulfill);
    assertEquals(4, farm.boardSlots.size());
    GardenModels.Slot animal = farm.boardSlots.get(2);
    assertEquals(101, animal.id);
    assertEquals("feed-1", animal.job.id);
    assertTrue(farm.hasInputs(animal.inputs));
    assertFalse(animal.isCrop());
    assertEquals("craft", farm.boardSlots.get(3).kind);
  }

  @Test public void parsesSkyGardenWithPotsBugsAndLockedTier() throws Exception {
    GardenModels.Snapshot sky = snapshot("{"
        + "\"gameId\":\"sky-garden\",\"revision\":12,\"serverNowMs\":1500,"
        + "\"tiers\":[{\"tier\":1,\"unlocked\":true},{\"tier\":2,\"costGold\":14,\"canUnlock\":true}],"
        + "\"slots\":[{\"slotId\":1,\"tier\":1,\"pot\":{\"quality\":\"ceramic\","
        + "\"qualityLabel\":\"Gốm\",\"effectLabel\":\"Giảm 15% thời gian lớn\"},"
        + "\"job\":{\"jobId\":\"sky-1\",\"cropId\":\"cloudberry\",\"plantedAtMs\":1500,"
        + "\"readyAtMs\":78000,\"wateredAtMs\":null,\"hasBug\":true}},"
        + "{\"slotId\":2,\"tier\":1,\"pot\":{\"quality\":\"terracotta\","
        + "\"canUpgrade\":true,\"upgradeCostGold\":7},\"job\":null}]}");
    assertEquals(GardenModels.SKY, sky.gameId);
    assertEquals(12, sky.revision);
    assertEquals(1, sky.slots.get(0).tier);
    assertEquals("Gốm", sky.slots.get(0).pot.qualityLabel);
    assertEquals("Giảm 15% thời gian lớn", sky.slots.get(0).pot.effectLabel);
    assertTrue(sky.slots.get(0).job.hasBug);
    assertNull(sky.slots.get(0).job.wateredAtMs);
    assertTrue(sky.slots.get(1).pot.canUpgrade);
    assertEquals(7, sky.slots.get(1).pot.upgradeCostGold);
    assertTrue(sky.cloudTiers.get(0).unlocked);
    assertTrue(sky.cloudTiers.get(1).canUnlock);
    assertEquals(14, sky.cloudTiers.get(1).costGold);
  }

  @Test public void parsesPhaseZeroFriendSnapshot() throws Exception {
    GardenModels.Snapshot friend = snapshot("{\"gameId\":\"sky-garden\",\"userId\":\"friend-7\","
        + "\"visited\":true,\"version\":3,\"serverNowMs\":42,"
        + "\"slots\":[{\"slotId\":2,\"job\":null}]}");
    assertEquals(3, friend.revision);
    assertEquals("friend-7", friend.userId);
    assertTrue(friend.visited);
    assertTrue(friend.inventory.isEmpty());
    assertEquals(2, friend.slots.get(0).tier);
    assertNull(friend.slots.get(0).pot);
  }

  @Test public void rankingPrefersDisplayNameThenUsernameThenUserId() throws Exception {
    List<GardenModels.Ranking> rankings = GardenModels.rankings(new JSONObject("{\"entries\":["
        + "{\"rank\":1,\"score\":25,\"userId\":\"pal\",\"name\":\"Mai Anh\",\"username\":\"maianh\",\"isMe\":true},"
        + "{\"rank\":2,\"score\":15,\"userId\":\"self\",\"name\":null,\"username\":\"tuan\"},"
        + "{\"rank\":3,\"score\":10,\"userId\":\"legacy\"},"
        + "{\"rank\":4,\"score\":5,\"userId\":\"blank\",\"name\":\"  \",\"username\":null}]}"));
    assertEquals("Mai Anh", rankings.get(0).name);
    assertEquals("Mai Anh (Bạn)", rankings.get(0).label(null));
    assertEquals("tuan", rankings.get(1).name);
    assertEquals("tuan (Bạn)", rankings.get(1).label("self"));
    assertEquals("legacy", rankings.get(2).label("self"));
    assertEquals("blank", rankings.get(3).name);
  }

  @Test public void mapsDisabledGardenResponseToMaintenanceMessage() throws Exception {
    JSONObject disabled = new JSONObject("{\"code\":\"GARDEN_DISABLED\",\"error\":\"Flag off\"}");
    assertEquals("Trò chơi hiện đang tạm đóng bảo trì, vui lòng quay lại sau.",
        GardenApiClient.responseError(disabled, disabled.getString("error"), 404));
    JSONObject missing = new JSONObject("{\"code\":\"GARDEN_FRIEND_NOT_FOUND\",\"error\":\"Missing garden\"}");
    assertEquals("Missing garden", GardenApiClient.responseError(missing, missing.getString("error"), 404));
    assertEquals("Missing endpoint", GardenApiClient.responseError(null, "Missing endpoint", 404));
  }

  @Test public void readsPrivacyQuotaAndMilestonesFromOwnSnapshot() throws Exception {
    GardenModels.Snapshot own = snapshot("{\"gameId\":\"farm\",\"revision\":4,\"serverNowMs\":1500,\"slots\":[],"
        + "\"privacy\":{\"allowFriendVisit\":false,\"allowFriendHelpHarvest\":true,\"gardenPushEnabled\":false},"
        + "\"assistance\":{\"points\":10,\"todayPoints\":3,\"dailyLimit\":5},"
        + "\"orders\":[{\"orderId\":\"market_radish\",\"fulfilled\":true}]}");
    assertFalse(own.privacy.allowFriendVisit);
    assertTrue(own.privacy.allowFriendHelpHarvest);
    assertEquals(Boolean.FALSE, own.privacy.gardenPushEnabled);
    assertEquals(10, own.assistance.points);
    assertEquals(2, own.assistance.remaining());
    assertEquals(5, own.assistance.dailyCap);
    assertEquals("first_harvest", own.milestones().get(0).id);
    assertEquals("first_help", own.milestones().get(1).id);
    assertEquals("first_order", own.milestones().get(2).id);

    GardenModels.Snapshot sky = snapshot("{\"gameId\":\"sky-garden\",\"revision\":5,\"serverNowMs\":1500,\"slots\":[{\"slotId\":3,\"job\":null}],"
        + "\"privacy\":{\"allowFriendVisit\":true,\"allowFriendHelpHarvest\":false},"
        + "\"assistance\":{\"points\":0,\"todayPoints\":6,\"dailyCap\":5}}");
    assertNull(sky.privacy.gardenPushEnabled);
    assertEquals(0, sky.assistance.remaining());
    assertEquals("sky_tier_2", sky.milestones().get(1).id);
  }

  @Test public void friendHelpAndPrivacyCommandsMatchSocialContract() throws Exception {
    GardenModels.Snapshot friend = snapshot("{\"gameId\":\"sky-garden\",\"userId\":\"pal\",\"revision\":4,\"serverNowMs\":1500,"
        + "\"allowFriendHelpHarvest\":true,\"slots\":[{\"slotId\":3,\"job\":{"
        + "\"jobId\":\"pal-crop\",\"cropId\":\"cloudberry\",\"plantedAtMs\":1000,\"readyAtMs\":1500,"
        + "\"wateredAtMs\":1100,\"hasBug\":true}}]}");
    assertTrue(friend.allowFriendHelpHarvest);
    assertNull(friend.assistance);
    GardenModels.Slot slot = friend.slots.get(0);
    for (String action : new String[]{"water_friend", "catch_bug_friend", "harvest_friend"}) {
      GardenApiClient.Command help = GardenApiClient.Command.help(action, friend.userId, slot);
      JSONObject payload = help.payload();
      assertEquals(5, payload.length());
      assertEquals(action, payload.getString("action"));
      assertEquals(3, payload.getInt("slotId"));
      assertEquals("pal-crop", payload.getString("jobId"));
      assertEquals("pal", payload.getString("targetUserId"));
      assertEquals(payload.getString("requestId"), help.payload().getString("requestId"));
    }
    JSONObject minimal = GardenApiClient.Command.privacy(false, true, null).payload();
    assertEquals("update_privacy", minimal.getString("action"));
    assertFalse(minimal.getBoolean("allowFriendVisit"));
    assertTrue(minimal.getBoolean("allowFriendHelpHarvest"));
    assertFalse(minimal.has("gardenPushEnabled"));
    assertFalse(GardenApiClient.Command.privacy(true, true, false).payload().getBoolean("gardenPushEnabled"));
  }

  @Test public void opensValidatedGardenLinksFromChat() {
    String origin = "https://kinnect.io.vn";
    GardenModels.VisitLink link = GardenModels.VisitLink.fromMessage(
        "Mời bạn ghé vườn!\nhttps://kinnect.io.vn/games/sky-garden?visit=pal_1", origin);
    assertEquals(GardenModels.SKY, link.gameId);
    assertEquals("pal_1", link.userId);
    assertEquals(GardenModels.FARM, GardenModels.VisitLink.parse("/games/farm?visit=pal", origin).gameId);
    assertNull(GardenModels.VisitLink.parse("https://other.test/games/farm?visit=pal", origin));
    assertNull(GardenModels.VisitLink.parse("/games/farm?visit=pal%2Fbad", origin));
    assertNull(GardenModels.VisitLink.parse("/games/farm?visit=pal&visit=other", origin));
    assertNull(GardenModels.VisitLink.parse("/games/invalid?visit=pal", origin));
  }

  @Test public void countdownUsesElapsedTimeAcrossWallClockChanges() {
    class DeviceClock {
      long elapsed = 50_000;
      long wall = 1_700_000_000_000L;
    }
    DeviceClock device = new DeviceClock();
    GardenModels.ServerClock clock = new GardenModels.ServerClock(() -> device.elapsed);
    clock.sync(10_000);
    assertEquals(10_000, clock.nowMs());
    assertEquals(5_000, clock.remainingMs(15_000));
    device.wall -= 3_600_000;
    device.elapsed += 2_000;
    assertEquals(3_000, clock.remainingMs(15_000));
    device.wall += 7_200_000;
    clock.sync(11_000);
    assertEquals(3_000, clock.remainingMs(15_000));
    device.elapsed += 3_100;
    assertEquals(0, clock.remainingMs(15_000));
  }

  @Test public void growthStageChangesAtEachThirdAndRipensAtTheDeadline() {
    long plantedAt = 1_000;
    long readyAt = 4_000;
    assertEquals(0, GardenCanvasView.growthStage(999, plantedAt, readyAt));
    assertEquals(0, GardenCanvasView.growthStage(plantedAt, plantedAt, readyAt));
    assertEquals(0, GardenCanvasView.growthStage(1_999, plantedAt, readyAt));
    assertEquals(1, GardenCanvasView.growthStage(2_000, plantedAt, readyAt));
    assertEquals(1, GardenCanvasView.growthStage(2_999, plantedAt, readyAt));
    assertEquals(2, GardenCanvasView.growthStage(3_000, plantedAt, readyAt));
    assertEquals(2, GardenCanvasView.growthStage(3_999, plantedAt, readyAt));
    assertEquals(3, GardenCanvasView.growthStage(readyAt, plantedAt, readyAt));
    assertEquals(3, GardenCanvasView.growthStage(4_001, plantedAt, readyAt));
  }

  @Test public void growthStageHandlesShortAndImmediateTimers() {
    assertEquals(0, GardenCanvasView.growthStage(2_000, 2_000, 2_001));
    assertEquals(3, GardenCanvasView.growthStage(2_001, 2_000, 2_001));
    assertEquals(0, GardenCanvasView.growthStage(1_999, 2_000, 2_000));
    assertEquals(3, GardenCanvasView.growthStage(2_000, 2_000, 2_000));
    assertEquals(0, GardenCanvasView.growthStage(2_001, 2_000, 2_004));
    assertEquals(1, GardenCanvasView.growthStage(2_002, 2_000, 2_004));
    assertEquals(2, GardenCanvasView.growthStage(2_003, 2_000, 2_004));
  }

  @Test public void squashCompressesThenOvershootsAndSettlesAtRest() {
    assertEquals(1f, GardenCanvasView.squashScale(-0.1f), 0f);
    assertEquals(1f, GardenCanvasView.squashScale(0f), 0f);
    assertTrue(GardenCanvasView.squashScale(.25f) < 1f);
    assertTrue(GardenCanvasView.squashScale(.75f) > 1f);
    assertEquals(1f, GardenCanvasView.squashScale(1f), 0f);
    assertEquals(1f, GardenCanvasView.squashScale(1.1f), 0f);
  }

  @Test public void centerCropCoversTallAndWideViewportsAtTheSourceAspectRatio() {
    assertEquals(1f, GardenCanvasView.centerCropScale(1280, 720, 360, 720), 0f);
    assertEquals(.75f, GardenCanvasView.centerCropScale(1280, 720, 960, 300), 0f);
    assertEquals(.5f, GardenCanvasView.centerCropScale(1280, 720, 640, 360), 0f);
    assertEquals(0f, GardenCanvasView.centerCropScale(1280, 720, 0, 0), 0f);
  }

  @Test public void chatMessagesOpenFarmAndSkyGardenVisitLinks() {
    String origin = ServerConfig.DEFAULT_ORIGIN;

    GardenModels.VisitLink farm = GardenModels.VisitLink.fromMessage(
        "Ghé nông trại https://app.kinnect.io.vn/games/farm?visit=u1", origin);
    assertEquals(GardenModels.FARM, farm.gameId);
    assertEquals("u1", farm.userId);

    GardenModels.VisitLink sky = GardenModels.VisitLink.fromMessage(
        "Ghé khu vườn /games/sky-garden?visit=u2", origin);
    assertEquals(GardenModels.SKY, sky.gameId);
    assertEquals("u2", sky.userId);
  }

  @Test public void floatingRewardRisesQuicklyAndEasesToItsFinalHeight() {
    assertEquals(0f, GardenCanvasView.rewardRise(-.1f), 0f);
    assertEquals(0f, GardenCanvasView.rewardRise(0f), 0f);
    assertEquals(.75f, GardenCanvasView.rewardRise(.5f), 0f);
    assertEquals(1f, GardenCanvasView.rewardRise(1f), 0f);
    assertEquals(1f, GardenCanvasView.rewardRise(1.1f), 0f);
  }

  @Test public void requestIdsAreUniqueVersionFourUuids() {
    Set<String> ids = new HashSet<>();
    for (int i = 0; i < 256; i++) {
      String id = GardenApiClient.newRequestId();
      assertTrue(id.matches("[A-Za-z0-9_-]{1,96}"));
      UUID uuid = UUID.fromString(id);
      assertEquals(4, uuid.version());
      assertEquals(id, uuid.toString());
      assertTrue(ids.add(id));
    }
  }

  @Test public void gardenSourcesOmitDisallowedLabel() throws Exception {
    Path relative = Paths.get("android/app/src/main/java/app/kinnect/live");
    Path root = Paths.get("").toAbsolutePath();
    while (root != null && !Files.isDirectory(root.resolve(relative))) root = root.getParent();
    assertTrue("Run from the repository or one of its subdirectories", root != null);
    Path sources = root.resolve(relative);
    String forbidden = "2" + "d";
    for (String name : new String[] {"Activity", "CanvasView", "Models", "ApiClient", "Audio"}) {
      Path file = sources.resolve("Garden" + name + ".java");
      String source = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
      assertFalse(file.toString(), source.toLowerCase(Locale.ROOT).contains(forbidden));
    }
  }

  @Test public void mapsGardenActionsToExpectedSoundCues() {
    assertEquals("garden_sfx_plant", GardenAudio.actionCue("plant"));
    assertEquals("garden_sfx_water", GardenAudio.actionCue("water"));
    assertEquals("garden_sfx_water", GardenAudio.actionCue("water_friend"));
    assertEquals("garden_sfx_bug", GardenAudio.actionCue("catch-bug"));
    assertEquals("garden_sfx_bug", GardenAudio.actionCue("catch_bug_friend"));
    assertEquals("garden_sfx_harvest", GardenAudio.actionCue("harvest"));
    assertEquals("garden_sfx_harvest", GardenAudio.actionCue("harvest_friend"));
    assertEquals("garden_sfx_harvest", GardenAudio.actionCue("fulfill-order"));
    assertEquals("garden_sfx_harvest", GardenAudio.actionCue("buy_seed"));
    assertEquals("garden_sfx_upgrade", GardenAudio.actionCue("upgrade-pot"));
    assertEquals("garden_sfx_upgrade", GardenAudio.actionCue("unlock_tier"));
    assertEquals("garden_sfx_tap", GardenAudio.actionCue("update_privacy"));
    assertEquals("garden_sfx_tap", GardenAudio.actionCue(null));
  }

  @Test public void farmBoardStartsBelowTheHorizon() {
    float top = GardenCanvasView.farmBoardTop(2400f, 2.625f);
    assertTrue(top >= .38f * 2400f && top <= .42f * 2400f);
  }

  @Test public void skyBoardStartsNearTheTopQuarter() {
    float top = GardenCanvasView.skyBoardTop(2400f, 2.625f);
    assertTrue(top >= .24f * 2400f && top <= .28f * 2400f);
  }

  @Test public void skyCloudSpansNinetySixPercentOfTheBoard() {
    assertEquals(1080f * .96f, GardenCanvasView.skyCloudWidth(1080f), .001f);
  }

  @Test public void farmBedsFormTwoCenteredRowsOfThreeAt1080Pixels() {
    float density = 2.625f;
    float top = GardenCanvasView.farmBoardTop(2400, density) + 134 * density;
    GardenCanvasView.Grid beds = GardenCanvasView.farmBedGrid(1080, top, density);
    assertEquals(top, beds.top(0), .001f);
    assertEquals(beds.left(0), 1080 - beds.right(2), .001f);
    assertTrue(beds.bottom(2) < beds.top(3));
    assertTrue(beds.bottom(5) < 2400 - 96 * density);
    for (int column = 0; column < 3; column++) {
      assertEquals(beds.left(column), beds.left(column + 3), .001f);
      assertEquals(beds.top(0), beds.top(column), .001f);
      assertEquals(beds.top(3), beds.top(column + 3), .001f);
      assertTrue(beds.right(column) > beds.left(column));
      if (column > 0) assertTrue(beds.right(column - 1) < beds.left(column));
    }
  }

  @Test public void enlargedSkyPotsFitOnePaddedRowOfFourAt1080Pixels() {
    float density = 2.625f;
    float width = GardenCanvasView.skyCloudWidth(1080);
    float left = (1080 - width) / 2;
    float right = left + width;
    GardenCanvasView.Grid pots = GardenCanvasView.skyPotGrid(left, right, 700, density);
    assertTrue(left < pots.left(0));
    assertTrue(pots.right(3) < right);
    assertEquals(pots.left(0) - left, right - pots.right(3), .001f);
    for (int column = 0; column < 4; column++) {
      assertEquals(700f, pots.top(column), .001f);
      assertEquals(pots.bottom(0), pots.bottom(column), .001f);
      float cellWidth = pots.right(column) - pots.left(column);
      float scale = GardenCanvasView.cropIllustrationScale(true, cellWidth, density);
      assertTrue(scale > 2.0f);
      assertTrue(92f * scale <= cellWidth);
      if (column > 0) assertTrue(pots.right(column - 1) < pots.left(column));
    }
  }

  @Test public void plantsStartOnTheSoilInPaintedAndVectorContainers() {
    assertEquals(-34f, GardenCanvasView.plantOffset(false, true), 0f);
    assertEquals(-8f, GardenCanvasView.plantOffset(false, false), 0f);
    assertEquals(-38f, GardenCanvasView.plantOffset(true, true), 0f);
    assertEquals(-15f, GardenCanvasView.plantOffset(true, false), 0f);
  }

  @Test public void cloudPlatformMeetsThePotFootAtDifferentSpriteSizes() {
    assertEquals(158f, GardenCanvasView.skyCloudBottom(100f, 100f), .001f);
    assertEquals(216f, GardenCanvasView.skyCloudBottom(100f, 200f), .001f);
    assertEquals(246f, GardenCanvasView.skyCloudBottom(130f, 200f), .001f);
  }

  @Test public void orderBadgeCountsOnlyDeliverableOrdersInOwnGarden() throws Exception {
    GardenModels.Snapshot farm = snapshot("{\"gameId\":\"farm\",\"revision\":1,\"serverNowMs\":1000,"
        + "\"slots\":[],\"orders\":["
        + "{\"orderId\":\"ready\",\"canFulfill\":true,\"fulfilled\":false},"
        + "{\"orderId\":\"also-ready\",\"canFulfill\":true},"
        + "{\"orderId\":\"done\",\"canFulfill\":true,\"fulfilled\":true},"
        + "{\"orderId\":\"missing-items\",\"canFulfill\":false}]}");
    assertEquals(2, GardenActivity.deliverableOrderCount(farm, null));
    assertEquals(0, GardenActivity.deliverableOrderCount(farm, "pal"));
    assertEquals(0, GardenActivity.deliverableOrderCount(null, null));
  }

  @Test public void trayFollowsPendingActionsAndSkySelection() throws Exception {
    GardenModels.Snapshot sky = snapshot("{\"gameId\":\"sky-garden\",\"revision\":1,\"serverNowMs\":1000,"
        + "\"slots\":[{\"slotId\":1}]}");
    GardenModels.Slot slot = sky.boardSlots.get(0);
    GardenApiClient.Command pending = GardenApiClient.Command.privacy(false, true, null);
    assertTrue(GardenActivity.shouldShowTray(pending, 0, null));
    assertTrue(GardenActivity.shouldShowTray(null, slot.id, slot));
    assertFalse(GardenActivity.shouldShowTray(null, slot.id, null));
    assertFalse(GardenActivity.shouldShowTray(null, 0, slot));
    assertFalse(GardenActivity.shouldShowTray(null, 0, null));
  }

  @Test public void nextCloudTierUsesFirstLockedEntryEvenWhenItIsUnaffordable() throws Exception {
    GardenModels.Snapshot sky = snapshot("{\"gameId\":\"sky-garden\",\"revision\":1,"
        + "\"serverNowMs\":1000,\"slots\":[],\"tiers\":[{\"tier\":1,\"unlocked\":true},"
        + "{\"tier\":2,\"costGold\":14,\"canUnlock\":false},{\"tier\":3,\"canUnlock\":true}]}");
    GardenModels.CloudTier locked = GardenCanvasView.firstLockedTier(sky.cloudTiers);
    assertSame(sky.cloudTiers.get(1), locked);
    assertEquals(14, locked.costGold);
    assertFalse(locked.canUnlock);
    assertTrue(GardenCanvasView.tierIsLocked(sky.cloudTiers, 2));
    assertFalse(GardenCanvasView.tierIsLocked(sky.cloudTiers, 1));
    assertFalse(GardenCanvasView.tierIsLocked(sky.cloudTiers, 4));
    assertNull(GardenCanvasView.firstLockedTier(sky.cloudTiers.subList(0, 1)));
    assertNull(GardenCanvasView.firstLockedTier(sky.cloudTiers.subList(0, 0)));
  }

  @Test public void deliveryAirshipClearsHudOnTallAndShortViewports() {
    assertEquals(408f, GardenCanvasView.airshipTop(2400, 2.625f, 310), .001f);
    assertEquals(176f, GardenCanvasView.airshipTop(420, 2f, 170), .001f);
  }

  @Test public void deliveryAirshipScalesOnNarrowScreensAndCapsOnWideScreens() {
    assertEquals(99f, GardenCanvasView.airshipSize(300, 2f), .001f);
    assertEquals(228f, GardenCanvasView.airshipSize(1500, 2f), .001f);
    assertEquals(0f, GardenCanvasView.airshipSize(0, 2f), .001f);
    assertEquals(172f, GardenCanvasView.airshipCenterX(300, 2f), .001f);
    assertEquals(1349.52f, GardenCanvasView.airshipCenterX(1500, 2f), .001f);
  }

  private static GardenModels.Snapshot snapshot(String json) throws Exception {
    return new GardenModels.Snapshot(new JSONObject(json));
  }
}

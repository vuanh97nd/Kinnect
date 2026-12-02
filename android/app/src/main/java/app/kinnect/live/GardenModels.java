package app.kinnect.live;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.LongSupplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class GardenModels {
  static final String FARM = "farm";
  static final String SKY = "sky-garden";

  static final String VISIT_ERROR =
      "Không thể ghé vườn này. Kiểm tra tình trạng kết bạn, chặn hoặc quyền ghé vườn.";
  static final String HARVEST_NOTICE = "Đã thu hoạch hộ. Nông sản đã vào kho của chủ vườn.";

  private GardenModels() {}

  static boolean validUserId(String id) {
    return id != null && id.matches("[A-Za-z0-9_-]{1,96}");
  }

  static final class VisitLink {
    final String gameId, userId;

    private VisitLink(String gameId, String userId) {
      this.gameId = gameId;
      this.userId = userId;
    }

    static VisitLink parse(String link, String origin) {
      try {
        URI target = URI.create(link.trim());
        URI server = URI.create(origin);
        if (target.isAbsolute()) {
          if (!server.getScheme().equalsIgnoreCase(target.getScheme())
              || !server.getRawAuthority().equalsIgnoreCase(target.getRawAuthority())) return null;
        } else if (target.getRawAuthority() != null) return null;
        String path = target.getRawPath();
        if (path == null || !path.startsWith("/games/")) return null;
        String game = path.substring("/games/".length());
        String query = target.getQuery();
        if (!supports(game) || query == null || !query.startsWith("visit=")) return null;
        String user = query.substring("visit=".length());
        return validUserId(user) ? new VisitLink(game, user) : null;
      } catch (IllegalArgumentException invalid) {
        return null;
      }
    }

    static VisitLink fromMessage(String body, String origin) {
      for (String part : body.split("\\s+")) {
        if (part.contains("/games/")) {
          VisitLink link = parse(part, origin);
          if (link != null) return link;
        }
      }
      return null;
    }
  }

  static boolean supports(String gameId) {
    return FARM.equals(gameId) || SKY.equals(gameId);
  }

  static String title(String gameId) {
    return SKY.equals(gameId) ? "Khu Vườn Trên Mây" : "Nông Trại";
  }

  static String cropName(String cropId) {
    switch (cropId) {
      case "radish": return "Củ cải";
      case "carrot": return "Cà rốt";
      case "corn": return "Bắp";
      case "wheat": return "Lúa mì";
      case "tomato": return "Cà chua";
      case "strawberry": return "Dâu tây";
      case "pumpkin": return "Bí ngô";
      case "watermelon": return "Dưa hấu";
      case "cloudberry": return "Quả mây";
      case "sunflower": return "Hoa hướng dương";
      case "rose": return "Hoa hồng mây";
      case "lavender": return "Hoa oải hương";
      case "lotus": return "Hoa sen ngọc";
      case "starflower": return "Hoa sao đêm";
      default: return cropId;
    }
  }

  private static String potName(String quality) {
    switch (quality) {
      case "terracotta": return "Đất nung";
      case "ceramic": return "Gốm";
      case "silver_cloud": return "Bạc mây";
      case "jade": return "Ngọc bích";
      case "golden_paradise": return "Vàng Địa Đàng";
      default: return quality;
    }
  }

  static String itemName(String itemId) {
    if (itemId.startsWith("seed:")) return "Hạt giống · " + cropName(itemId.substring(5));
    if (itemId.startsWith("crop:")) return cropName(itemId.substring(5));
    if (itemId.startsWith("pot:")) return potName(itemId.substring(4));
    switch (itemId) {
      case "gold": return "Vàng trong game";
      case "xp": return "Kinh nghiệm";
      case "animal:egg": return "Trứng gà";
      case "product:vegetable_soup": return "Súp rau củ";
      default: return itemId;
    }
  }

  interface Parser<T> {
    T parse(JSONObject json) throws JSONException;
  }

  private static <T> List<T> readArray(JSONArray data, Parser<T> parser) throws JSONException {
    if (data == null) return Collections.emptyList();
    List<T> values = new ArrayList<>(data.length());
    for (int i = 0; i < data.length(); i++) values.add(parser.parse(data.getJSONObject(i)));
    return Collections.unmodifiableList(values);
  }

  static final class Snapshot {
    final String gameId, userId;
    final long revision, serverNowMs;
    final List<Slot> slots, boardSlots;
    final List<Item> inventory;
    final List<Order> orders;
    final List<CloudTier> cloudTiers;
    final List<Seed> seedShop;
    final boolean visited, allowFriendHelpHarvest;
    final Privacy privacy;
    final Assistance assistance;

    Snapshot(JSONObject json) throws JSONException {
      gameId = json.getString("gameId");
      userId = json.optString("userId", "");
      revision = json.isNull("revision") ? json.getLong("version") : json.getLong("revision");
      serverNowMs = json.getLong("serverNowMs");
      slots = readArray(json.getJSONArray("slots"), Slot::new);
      inventory = readArray(json.optJSONArray("inventory"), Item::new);
      orders = readArray(json.optJSONArray("orders"), Order::new);
      cloudTiers = readArray(json.optJSONArray("tiers"), CloudTier::new);
      seedShop = readArray(json.optJSONArray("seedShop"), Seed::new);
      List<Slot> board = new ArrayList<>(slots);
      JSONObject stations = json.optJSONObject("stations");
      if (stations != null) {
        JSONObject animal = stations.optJSONObject("animal");
        JSONObject craft = stations.optJSONObject("craft");
        if (animal != null) board.add(new Slot(animal, "animal"));
        if (craft != null) board.add(new Slot(craft, "craft"));
      }
      boardSlots = Collections.unmodifiableList(board);
      visited = json.optBoolean("visited");
      allowFriendHelpHarvest = json.optBoolean("allowFriendHelpHarvest");
      JSONObject settings = json.optJSONObject("privacy");
      privacy = settings == null ? null : new Privacy(settings);
      JSONObject help = json.optJSONObject("assistance");
      assistance = help == null ? null : new Assistance(help);
      if (!supports(gameId) || revision < 0 || serverNowMs < 0) {
        throw new JSONException("Invalid garden snapshot");
      }
    }

    List<Milestone> milestones() {
      List<Milestone> result = new ArrayList<>();
      result.add(new Milestone("first_harvest", "Vụ thu hoạch đầu tiên"));
      if (assistance != null && assistance.points > 0) {
        result.add(new Milestone("first_help", "Lần đầu giúp bạn bè"));
      }
      if (orders.stream().anyMatch(order -> order.fulfilled)) {
        result.add(new Milestone("first_order", "Đơn hàng đầu tiên"));
      }
      if (SKY.equals(gameId) && hasSecondCloudTier()) {
        result.add(new Milestone("sky_tier_2", "Tầng mây thứ hai"));
      }
      return result;
    }

    private boolean hasSecondCloudTier() {
      if (cloudTiers.isEmpty()) return slots.stream().anyMatch(slot -> slot.id == 3);
      return cloudTiers.stream().anyMatch(tier -> tier.number == 2 && tier.unlocked);
    }

    long quantity(String itemId) {
      for (Item item : inventory) {
        if (item.id.equals(itemId)) return item.quantity;
      }
      return 0;
    }

    boolean hasInputs(List<Item> inputs) {
      for (Item item : inputs) {
        if (quantity(item.id) < item.quantity) return false;
      }
      return true;
    }
  }

  static final class Privacy {
    final boolean allowFriendVisit, allowFriendHelpHarvest;
    final Boolean gardenPushEnabled;

    Privacy(JSONObject json) throws JSONException {
      allowFriendVisit = json.getBoolean("allowFriendVisit");
      allowFriendHelpHarvest = json.getBoolean("allowFriendHelpHarvest");
      gardenPushEnabled = json.isNull("gardenPushEnabled") ? null : json.getBoolean("gardenPushEnabled");
    }
  }

  static final class Assistance {
    final long points;
    final int todayPoints, dailyCap;

    Assistance(JSONObject json) throws JSONException {
      points = json.getLong("points");
      todayPoints = json.getInt("todayPoints");
      dailyCap = json.getInt(json.isNull("dailyLimit") ? "dailyCap" : "dailyLimit");
    }

    int remaining() {
      return Math.max(0, dailyCap - todayPoints);
    }

    String label() {
      return "Lượt trợ giúp còn lại hôm nay: " + remaining() + "/" + dailyCap + " (UTC)";
    }
  }

  static final class Milestone {
    final String id, label;

    Milestone(String id, String label) {
      this.id = id;
      this.label = label;
    }
  }

  static final class Slot {
    final int id, tier;
    final Job job;
    final Pot pot;
    final String name, kind;
    final List<Item> inputs, outputs;

    Slot(JSONObject json) throws JSONException {
      this(json, "crop");
    }

    Slot(JSONObject json, String kind) throws JSONException {
      this.kind = kind;
      id = json.getInt("slotId");
      tier = json.optInt("tier", id);
      JSONObject activity = json.optJSONObject("job");
      JSONObject container = json.optJSONObject("pot");
      job = activity == null ? null : new Job(activity);
      pot = container == null ? null : new Pot(container);
      name = json.optString("name", kind.equals("animal") ? "Chuồng nuôi" : "Máy chế biến");
      inputs = readArray(json.optJSONArray("inputs"), Item::new);
      outputs = readArray(json.optJSONArray("outputs"), Item::new);
    }

    boolean isCrop() {
      return "crop".equals(kind);
    }

    String label(boolean sky) {
      if (isCrop()) return (sky ? "Chậu " : "Ô đất ") + id;
      return "animal".equals(kind) ? "Chuồng nuôi" : "Máy chế biến";
    }

    String emptyLabel() {
      return isCrop() ? "Đang trống" : name;
    }

    String displayName() {
      if (!isCrop()) return name;
      return job == null ? emptyLabel() : cropName(job.cropId);
    }
  }

  static final class Job {
    final String id, cropId;
    final long plantedAtMs, readyAtMs;
    final Long wateredAtMs;
    final boolean hasBug, bugCaught;

    Job(JSONObject json) throws JSONException {
      id = json.getString("jobId");
      cropId = json.getString("cropId");
      plantedAtMs = json.getLong("plantedAtMs");
      readyAtMs = json.getLong("readyAtMs");
      wateredAtMs = json.isNull("wateredAtMs") ? null : json.getLong("wateredAtMs");
      hasBug = json.optBoolean("hasBug");
      bugCaught = json.optBoolean("bugCaught");
    }
  }

  static final class Pot {
    final String quality, qualityLabel, effectLabel;
    final boolean canUpgrade;
    final long upgradeCostGold;

    Pot(JSONObject json) {
      quality = json.optString("quality", "");
      qualityLabel = json.optString("qualityLabel", potName(quality));
      effectLabel = json.optString("effectLabel", "");
      canUpgrade = json.optBoolean("canUpgrade");
      upgradeCostGold = json.optLong("upgradeCostGold");
    }
  }

  static final class Seed {
    final String cropId, name;
    final long priceGold;

    Seed(JSONObject json) throws JSONException {
      cropId = json.getString("cropId");
      name = json.optString("name", cropName(cropId));
      priceGold = json.getLong("priceGold");
    }
  }

  static final class Item {
    final String id;
    final long quantity;

    Item(JSONObject json) throws JSONException {
      id = json.getString("itemId");
      quantity = json.getLong("quantity");
    }
  }

  static final class Order {
    final String id, name;
    final long rewardGold;
    final boolean canFulfill, fulfilled;
    final List<OrderItem> items;

    Order(JSONObject json) throws JSONException {
      id = json.getString("orderId");
      name = json.optString("name", "Đơn hàng");
      rewardGold = json.optLong("rewardGold");
      canFulfill = json.optBoolean("canFulfill");
      fulfilled = json.optBoolean("fulfilled");
      items = readArray(json.optJSONArray("items"), OrderItem::new);
    }
  }

  static final class OrderItem {
    final String cropId, itemId;
    final long quantity;

    OrderItem(JSONObject json) throws JSONException {
      cropId = json.optString("cropId", "");
      itemId = json.optString("itemId", "crop:" + cropId);
      quantity = json.getLong("quantity");
    }
  }

  static final class CloudTier {
    final int number;
    final String name;
    final long costGold;
    final boolean unlocked, canUnlock;

    CloudTier(JSONObject json) throws JSONException {
      number = json.getInt("tier");
      name = json.optString("name", "Tầng mây " + number);
      costGold = json.optLong("costGold");
      unlocked = json.optBoolean("unlocked");
      canUnlock = json.optBoolean("canUnlock");
    }
  }

  static final class Person {
    final String id, name;

    Person(JSONObject json) throws JSONException {
      id = json.getString("id");
      name = json.optString("name", json.optString("username", id));
    }
  }

  static final class Ranking {
    final String userId, name;
    final int rank;
    final long score;
    final boolean isMe;

    Ranking(JSONObject json) throws JSONException {
      userId = json.getString("userId");
      String displayName = rankingName(json, "name");
      String username = rankingName(json, "username");
      name = !displayName.isEmpty() ? displayName : !username.isEmpty() ? username : userId;
      rank = json.getInt("rank");
      score = json.getLong("score");
      isMe = json.optBoolean("isMe");
    }

    String label(String myId) {
      return isMe || userId.equals(myId) ? name + " (Bạn)" : name;
    }

    private static String rankingName(JSONObject json, String key) {
      Object value = json.opt(key);
      return value instanceof String ? ((String) value).trim() : "";
    }
  }

  static List<Ranking> rankings(JSONObject json) throws JSONException {
    return readArray(json.getJSONArray("entries"), Ranking::new);
  }

  static List<Person> friends(JSONObject json) throws JSONException {
    return readArray(json.getJSONArray("users"), Person::new);
  }

  static List<Person> groups(JSONObject json) throws JSONException {
    return readArray(json.getJSONArray("groups"), Person::new);
  }

  static final class ServerClock {
    private final LongSupplier elapsedMs;
    private long anchorMs, serverMs;
    private boolean synced;

    ServerClock(LongSupplier elapsedMs) {
      this.elapsedMs = elapsedMs;
    }

    void sync(long serverNowMs) {
      long elapsed = elapsedMs.getAsLong();
      serverMs = synced ? Math.max(serverNowMs, nowAt(elapsed)) : serverNowMs;
      anchorMs = elapsed;
      synced = true;
    }

    private long nowAt(long elapsed) {
      return serverMs + Math.max(0, elapsed - anchorMs);
    }

    long nowMs() {
      return nowAt(elapsedMs.getAsLong());
    }

    long remainingMs(long readyAtMs) {
      return Math.max(0, readyAtMs - nowMs());
    }
  }
}

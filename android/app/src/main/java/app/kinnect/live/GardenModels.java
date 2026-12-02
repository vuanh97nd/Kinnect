package app.kinnect.live;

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

  private GardenModels() {}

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
      case "cloudberry": return "Quả mây";
      default: return cropId;
    }
  }

  static String itemName(String itemId) {
    if (itemId.startsWith("seed:")) return "Hạt giống · " + cropName(itemId.substring(5));
    if (itemId.startsWith("crop:")) return cropName(itemId.substring(5));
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
    final boolean visited;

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
      if (!supports(gameId) || revision < 0 || serverNowMs < 0) {
        throw new JSONException("Invalid garden snapshot");
      }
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
      qualityLabel = json.optString("qualityLabel", quality);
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

    Ranking(JSONObject json) throws JSONException {
      userId = json.getString("userId");
      name = json.optString("name", userId);
      rank = json.getInt("rank");
      score = json.getLong("score");
    }
  }

  static List<Ranking> rankings(JSONObject json) throws JSONException {
    return readArray(json.getJSONArray("entries"), Ranking::new);
  }

  static List<Person> friends(JSONObject json) throws JSONException {
    return readArray(json.getJSONArray("users"), Person::new);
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

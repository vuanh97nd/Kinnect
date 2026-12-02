package app.kinnect.live;

import java.util.List;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

final class GardenApiClient {
  static final String DISABLED_MESSAGE =
      "Trò chơi hiện đang tạm đóng bảo trì, vui lòng quay lại sau.";

  interface Result<T> {
    void done(T data, String error, int status);
  }

  private final NativeApi api;
  private final String gameId, base;

  GardenApiClient(NativeApi api, String gameId) {
    if (!GardenModels.supports(gameId)) throw new IllegalArgumentException("Unknown game");
    this.api = api;
    this.gameId = gameId;
    base = "/api/games/gardens/" + gameId;
  }

  static String newRequestId() {
    return UUID.randomUUID().toString();
  }

  /** Keep the command and its ID together so a transport retry is idempotent. */
  static final class Command {
    private final JSONObject body = new JSONObject();

    Command(String action, String field, Object value) {
      put("requestId", newRequestId());
      put("action", action);
      put(field, value);
    }

    static Command help(String action, String targetUserId, GardenModels.Slot slot) {
      return new Command(action, "targetUserId", targetUserId)
          .put("slotId", slot.id).put("jobId", slot.job.id);
    }

    static Command privacy(boolean visit, boolean harvest, Boolean push) {
      Command command = new Command("update_privacy", "allowFriendVisit", visit)
          .put("allowFriendHelpHarvest", harvest);
      return push == null ? command : command.put("gardenPushEnabled", push);
    }

    String targetUserId() {
      return body.optString("targetUserId", "");
    }

    String successMessage() {
      switch (body.optString("action")) {
        case "harvest_friend": return GardenModels.HARVEST_NOTICE;
        case "water_friend":
        case "catch_bug_friend": return "Đã giúp bạn bè.";
        case "update_privacy": return "Đã lưu quyền riêng tư vườn.";
        default: return "Đã cập nhật khu vườn.";
      }
    }

    JSONObject payload() {
      return body;
    }

    Command put(String field, Object value) {
      try {
        body.put(field, value);
      } catch (JSONException invalid) {
        throw new IllegalArgumentException(invalid);
      }
      return this;
    }
  }

  void me(Result<GardenModels.Snapshot> result) {
    request("GET", base + "/me", null, this::snapshot, result);
  }

  void action(Command command, Result<GardenModels.Snapshot> result) {
    request("POST", base + "/actions", command.payload(), this::snapshot, result);
  }

  void leaderboard(Result<List<GardenModels.Ranking>> result) {
    request("GET", base + "/leaderboard?scope=friends", null, GardenModels::rankings, result);
  }

  void friends(Result<List<GardenModels.Person>> result) {
    request("GET", "/api/friends", null, GardenModels::friends, result);
  }

  void groups(Result<List<GardenModels.Person>> result) {
    request("GET", "/api/groups", null, GardenModels::groups, result);
  }

  void invite(boolean group, String id, Result<String> result) {
    request("POST", base + "/invite", body(group ? "groupId" : "targetUserId", id),
        json -> json.getString("messageId"), result);
  }

  void share(String milestoneId, Result<String> result) {
    request("POST", base + "/share", body("milestoneId", milestoneId), json -> json.getString("id"), result);
  }

  private static JSONObject body(String key, String value) {
    try {
      return new JSONObject().put(key, value);
    } catch (JSONException invalid) {
      throw new IllegalArgumentException(invalid);
    }
  }

  void friend(String userId, Result<GardenModels.Snapshot> result) {
    request("GET", friendPath(userId), null, json -> friendSnapshot(json, userId), result);
  }

  void visit(String userId, Result<GardenModels.Snapshot> result) {
    request("POST", friendPath(userId) + "/visit", new JSONObject(),
        json -> friendSnapshot(json, userId), result);
  }

  private String friendPath(String userId) {
    return base + "/friends/" + android.net.Uri.encode(userId);
  }

  private GardenModels.Snapshot snapshot(JSONObject data) throws JSONException {
    GardenModels.Snapshot snapshot = new GardenModels.Snapshot(data);
    if (!gameId.equals(snapshot.gameId)) throw new JSONException("Wrong game");
    return snapshot;
  }

  private GardenModels.Snapshot friendSnapshot(JSONObject data, String userId) throws JSONException {
    GardenModels.Snapshot snapshot = snapshot(data);
    if (!userId.equals(snapshot.userId)) throw new JSONException("Wrong garden owner");
    return snapshot;
  }

  static String responseError(JSONObject data, String error, int status) {
    if (status == 404 && data != null && "GARDEN_DISABLED".equals(data.optString("code"))) {
      return DISABLED_MESSAGE;
    }
    return error == null ? "Không thể kết nối với khu vườn." : error;
  }

  private <T> void request(String method, String path, JSONObject body,
      GardenModels.Parser<T> parser, Result<T> callback) {
    api.call(method, path, body, null, (data, error, status) -> {
      if (error != null || status < 200 || status >= 300) {
        callback.done(null, responseError(data, error, status), status);
        return;
      }
      T value;
      try {
        if (data == null) throw new JSONException("Empty response");
        value = parser.parse(data);
      } catch (JSONException invalid) {
        callback.done(null, "Dữ liệu khu vườn chưa hợp lệ. Vui lòng tải lại.", status);
        return;
      }
      callback.done(value, null, status);
    }, () -> callback.done(null, "Phiên đã thay đổi. Vui lòng tải lại.", -1));
  }
}

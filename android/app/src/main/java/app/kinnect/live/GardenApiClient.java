package app.kinnect.live;

import java.util.List;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

final class GardenApiClient {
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
    request("POST", base + "/actions", command.body, this::snapshot, result);
  }

  void leaderboard(Result<List<GardenModels.Ranking>> result) {
    request("GET", base + "/leaderboard?scope=friends", null, GardenModels::rankings, result);
  }

  void friends(Result<List<GardenModels.Person>> result) {
    request("GET", "/api/friends", null, GardenModels::friends, result);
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

  private <T> void request(String method, String path, JSONObject body,
      GardenModels.Parser<T> parser, Result<T> callback) {
    api.call(method, path, body, null, (data, error, status) -> {
      if (error != null || status < 200 || status >= 300) {
        callback.done(null, error == null ? "Không thể kết nối với khu vườn." : error, status);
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

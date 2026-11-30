package app.kinnect.live;

import android.app.*;
import android.widget.*;
import org.json.*;

final class LiveGamePass {
  private static final java.util.Set<Activity> pending = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<Activity, Boolean>());

  static void ensure(Activity a, Runnable ready) {
    if (a == null || a.isFinishing() || a.isDestroyed() || !pending.add(a))
      return;
    try {
      NativeApi.shared.initialize(a, ServerConfig.DEFAULT_ORIGIN);
      NativeApi.shared.call("GET", "/api/store", null, null, (state, error, status) -> {
        pending.remove(a);
        if (a.isFinishing() || a.isDestroyed())
          return;
        if (error != null || state == null) {
          Toast.makeText(a, I18n.t("Chưa kiểm tra được gói Live Game. Hãy thử lại."), Toast.LENGTH_SHORT).show();
          return;
        }
        if (state.optLong("liveGameUntil") > System.currentTimeMillis()) {
          if (ready != null)
            ready.run();
          return;
        }
        JSONArray plans = state.optJSONArray("packages");
        for (int i = 0; plans != null && i < plans.length(); i++) {
          JSONObject p = plans.optJSONObject(i);
          if (p != null && "live_game_30".equals(p.optString("id")) && p.optBoolean("available", true)) {
            PackagePurchase.buy(a, p, state, null, ready);
            return;
          }
        }
        Toast.makeText(a, I18n.t("Gói Live Game hiện chưa khả dụng. Hãy thử lại sau."), Toast.LENGTH_LONG).show();
      }, () -> {
        pending.remove(a);
        if (a.isFinishing() || a.isDestroyed())
          return;
        Toast.makeText(a, I18n.t("Phiên đã thay đổi, vui lòng thử lại."), Toast.LENGTH_SHORT).show();
      });
    } catch (RuntimeException e) {
      pending.remove(a);
      throw e;
    }
  }
}

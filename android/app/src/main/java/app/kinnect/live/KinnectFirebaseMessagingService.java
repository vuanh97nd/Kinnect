package app.kinnect.live;

import android.content.Context;

/** Direct APK stub: FCM is only bundled in the Google Play distribution. */
public final class KinnectFirebaseMessagingService {
  private KinnectFirebaseMessagingService() {}

  public static void syncTokenWithServer(Context context) {}

  public static void registerTokenOnServer(Context context, String token) {}

  public static void unregisterTokenFromServer(Context context) {
    unregisterTokenFromServer(context, null);
  }

  public static void unregisterTokenFromServer(Context context, Runnable done) {
    if (done != null)
      done.run();
  }
}

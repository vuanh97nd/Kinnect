package app.kinnect.live;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class GardenActivity extends Activity implements GardenCanvasView.Listener {
  public static final String EXTRA_GAME_ID = "gameId";
  private static final String EXTRA_VISIT = "visit";
  private static final String EXTRA_FRIEND_NAME = "friendName";
  private static final String EXTRA_MY_ID = "myId";
  private static final int WOOD = 0, WATER = 1, HARVEST = 2, BUG = 3, BUY = 4;

  private final GardenModels.ServerClock clock = new GardenModels.ServerClock(SystemClock::elapsedRealtime);
  private final Set<String> helpedJobs = new HashSet<>();
  private final Map<Integer, Bitmap> uiArt = new HashMap<>();
  private GardenApiClient api;
  private GardenModels.Snapshot snapshot;
  private GardenModels.Assistance assistance;
  private GardenApiClient.Command pending;
  private String gameId, friendId, friendName, ownUserId, actionOrigin, actionSession;
  private boolean busy, dark;
  private long gold = -1, weeklyScore = -1;
  private int scoreRequest;
  private int selectedId, ink;
  private LinearLayout tray, controls;
  private TextView status, modeTitle, goldHud, scoreHud, helpHud, selection, orderCountBadge;
  private Button mode, closeTray;
  private View shop, inventory, orders, social, settings;
  private ScrollView viewport;
  private GardenCanvasView board;
  private SharedPreferences displaySettings;
  private Dialog dialog;
  private Button readyButton;
  private long readyAtMs, lastSeconds = -1;
  private boolean readyAllowed;
  private String readyLabel, selectionLabel;
  private final Runnable hideStatus = () -> {
    if (board.isReducedMotion()) showVisitLabel();
    else status.animate().alpha(0f).setDuration(180).withEndAction(this::showVisitLabel).start();
  };

  public static Intent intent(Context context, String gameId) {
    return intent(context, gameId, null);
  }

  public static Intent intent(Context context, String gameId, String myId) {
    return new Intent(context, GardenActivity.class).putExtra(EXTRA_GAME_ID, gameId)
        .putExtra(EXTRA_MY_ID, myId);
  }

  static Intent visitIntent(Context context, GardenModels.VisitLink link) {
    return visitIntent(context, link, null);
  }

  static Intent visitIntent(Context context, GardenModels.VisitLink link, String myId) {
    return intent(context, link.gameId, myId).putExtra(EXTRA_VISIT, link.userId);
  }

  @Override protected void onCreate(Bundle saved) {
    dark = WebTheme.isDark(this);
    super.onCreate(saved);
    NativeApi.shared.initialize(this, ServerConfig.DEFAULT_ORIGIN);
    ink = 0xff4a3020;
    getWindow().setStatusBarColor(0x00000000);
    getWindow().setNavigationBarColor(0x00000000);
    if (Build.VERSION.SDK_INT >= 29) {
      getWindow().setStatusBarContrastEnforced(false);
      getWindow().setNavigationBarContrastEnforced(false);
    }
    getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        | (dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR));

    displaySettings = getSharedPreferences("garden-display", MODE_PRIVATE);
    FrameLayout root = new FrameLayout(this);
    viewport = new ScrollView(this);
    viewport.setFillViewport(true);
    viewport.setBackground(null);
    viewport.setClipToOutline(false);
    viewport.setVerticalScrollBarEnabled(false);
    root.addView(viewport, new FrameLayout.LayoutParams(-1, -1));
    board = new GardenCanvasView(this, clock, this, this::loadArt);
    board.setReducedMotion(displaySettings.getBoolean("reduceMotion", false));
    viewport.addView(board, new ScrollView.LayoutParams(-1, -2));
    viewport.addOnLayoutChangeListener((view, left, top, right, bottom,
        oldLeft, oldTop, oldRight, oldBottom) -> {
      if (bottom - top != oldBottom - oldTop) board.requestLayout();
    });

    LinearLayout topHud = createTopHud();
    root.addView(topHud, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
    FrameLayout bottomOverlay = createBottomOverlay();
    root.addView(bottomOverlay, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

    root.setOnApplyWindowInsetsListener((view, insets) -> {
      int left = insets.getSystemWindowInsetLeft() + dp(8);
      int right = insets.getSystemWindowInsetRight() + dp(8);
      topHud.setPadding(left, insets.getSystemWindowInsetTop() + dp(6), right, 0);
      bottomOverlay.setPadding(left, 0, right, insets.getSystemWindowInsetBottom() + dp(8));
      updateBoardInsets(topHud, bottomOverlay);
      return insets.consumeSystemWindowInsets();
    });
    View.OnLayoutChangeListener hudLayout = (view, left, top, right, bottom,
        oldLeft, oldTop, oldRight, oldBottom) -> updateBoardInsets(topHud, bottomOverlay);
    topHud.addOnLayoutChangeListener(hudLayout);
    bottomOverlay.addOnLayoutChangeListener(hudLayout);
    setContentView(root);

    String initial = saved == null ? getIntent().getStringExtra(EXTRA_GAME_ID)
        : saved.getString(EXTRA_GAME_ID);
    String visit = saved == null ? getIntent().getStringExtra(EXTRA_VISIT) : saved.getString(EXTRA_VISIT);
    if (GardenModels.supports(initial)) open(initial, visit, saved == null ? null : saved.getString(EXTRA_FRIEND_NAME));
    else render();
  }

  private void updateBoardInsets(LinearLayout topHud, View bottomOverlay) {
    int headerBottom = topHud.getPaddingTop() + topHud.getChildAt(0).getMeasuredHeight();
    board.setContentInsets(headerBottom + dp(4), bottomOverlay.getHeight() + dp(12));
  }

  private LinearLayout createTopHud() {
    LinearLayout topHud = vertical();
    LinearLayout header = new LinearLayout(this);
    header.setGravity(Gravity.TOP);
    topHud.addView(header, new LinearLayout.LayoutParams(-1, -2));

    LinearLayout player = new LinearLayout(this);
    player.setGravity(Gravity.CENTER_VERTICAL);
    header.addView(player, new LinearLayout.LayoutParams(0, dp(48), 1.12f));
    Button back = roundHudButton("‹", "Quay lại", 27, 42, WOOD, this::leave);
    player.addView(back, new LinearLayout.LayoutParams(dp(46), dp(46)));

    FrameLayout avatar = new FrameLayout(this);
    avatar.setContentDescription("Người làm vườn");
    avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    avatar.setClipChildren(false);
    avatar.setBackground(glossyDrawable(0xffffe29b, 0xffc27c37, 0xff834721,
        0xff64361c, 0xffffdc8c, 22));
    player.addView(avatar, new LinearLayout.LayoutParams(dp(38), dp(38)));
    GradientDrawable portrait = gradient(0xfffff3c9, 0xffdfa450, 0xffa6632b, 18);
    portrait.setShape(GradientDrawable.OVAL);
    TextView sprout = text("🌱", 16, true);
    sprout.setGravity(Gravity.CENTER);
    sprout.setIncludeFontPadding(false);
    sprout.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    sprout.setBackground(portrait);
    avatar.addView(sprout, new FrameLayout.LayoutParams(dp(29), dp(29), Gravity.CENTER));
    TextView levelStar = text("★", 12, true);
    levelStar.setTextColor(0xffffe07c);
    levelStar.setGravity(Gravity.CENTER);
    levelStar.setIncludeFontPadding(false);
    levelStar.setShadowLayer(dp(2), 0, dp(1), 0xdd482813);
    levelStar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    avatar.addView(levelStar, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.BOTTOM | Gravity.END));

    LinearLayout playerPlate = vertical();
    playerPlate.setGravity(Gravity.CENTER_VERTICAL);
    playerPlate.setPadding(dp(8), dp(3), dp(7), dp(3));
    playerPlate.setBackground(hudPlate());
    LinearLayout.LayoutParams playerPlateParams = new LinearLayout.LayoutParams(0, dp(40), 1);
    playerPlateParams.leftMargin = dp(3);
    playerPlateParams.rightMargin = dp(7);
    player.addView(playerPlate, playerPlateParams);
    modeTitle = hudText("", 14);
    playerPlate.addView(modeTitle, new LinearLayout.LayoutParams(-1, 0, 1));
    scoreHud = hudText("", 12);
    scoreHud.setTextColor(0xffffe5a1);
    playerPlate.addView(scoreHud, new LinearLayout.LayoutParams(-1, 0, 1));

    View hudGap = new View(this);
    header.addView(hudGap, new LinearLayout.LayoutParams(0, 0));
    LinearLayout rightHud = vertical();
    rightHud.setGravity(Gravity.END);
    header.addView(rightHud, new LinearLayout.LayoutParams(0, -2, 1));
    header.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
      boolean wide = r - l >= dp(402);
      LinearLayout.LayoutParams playerParams = (LinearLayout.LayoutParams) player.getLayoutParams();
      int playerWidth = wide ? dp(192) : 0;
      if (playerParams.width == playerWidth) return;
      playerParams.width = playerWidth;
      playerParams.weight = wide ? 0f : 1.12f;
      player.setLayoutParams(playerParams);
      rightHud.setLayoutParams(new LinearLayout.LayoutParams(wide ? dp(194) : 0, -2, wide ? 0 : 1));
      hudGap.setLayoutParams(new LinearLayout.LayoutParams(0, 0, wide ? 1 : 0));
    });
    LinearLayout stats = new LinearLayout(this);
    stats.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
    rightHud.addView(stats, new LinearLayout.LayoutParams(-1, dp(48)));
    FrameLayout coinPill = new FrameLayout(this);
    stats.addView(coinPill, new LinearLayout.LayoutParams(0, dp(34), 1.2f));
    goldHud = hudText("", 14);
    goldHud.setGravity(Gravity.CENTER);
    goldHud.setPadding(dp(17), 0, dp(4), 0);
    goldHud.setBackground(hudPlate());
    FrameLayout.LayoutParams goldPlate = new FrameLayout.LayoutParams(-1, dp(29), Gravity.CENTER_VERTICAL);
    goldPlate.leftMargin = dp(9);
    coinPill.addView(goldHud, goldPlate);
    coinPill.addView(image(loadArt("garden_icon_coin")),
        new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.START | Gravity.CENTER_VERTICAL));

    helpHud = hudText("", 13);
    helpHud.setGravity(Gravity.CENTER);
    helpHud.setPadding(dp(2), 0, dp(2), 0);
    helpHud.setBackground(hudPlate());
    LinearLayout.LayoutParams helpParams = new LinearLayout.LayoutParams(0, dp(29), .8f);
    helpParams.leftMargin = dp(4);
    stats.addView(helpHud, helpParams);
    settings = floatingButton("garden_icon_settings", "Cài đặt", 40, false, this::showSettings);
    stats.addView(settings, new LinearLayout.LayoutParams(dp(44), -1));

    mode = compactButton("Nông Trại ⇄ Vườn Mây", BUY, () -> {
      if (busy || pending != null) return;
      if (gameId == null) showModes();
      else open(isSky() ? GardenModels.FARM : GardenModels.SKY);
    });
    mode.setSingleLine(true);
    mode.setAutoSizeTextTypeUniformWithConfiguration(8, 13, 1, TypedValue.COMPLEX_UNIT_SP);
    mode.setPadding(dp(7), 0, dp(7), dp(4));
    rightHud.addView(mode, new LinearLayout.LayoutParams(-1, dp(42)));

    status = text("", 13, true);
    status.setBackground(hudPlate());
    gameText(status);
    status.setPadding(dp(12), dp(6), dp(12), dp(6));
    status.setGravity(Gravity.CENTER);
    status.setVisibility(View.GONE);
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    status.setOnClickListener(view -> {
      if (canRetryLoad()) refresh();
    });
    LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-2, -2);
    statusParams.gravity = Gravity.CENTER_HORIZONTAL;
    statusParams.topMargin = dp(4);
    topHud.addView(status, statusParams);
    return topHud;
  }

  private FrameLayout createBottomOverlay() {
    FrameLayout bottomOverlay = new FrameLayout(this);
    LinearLayout left = new LinearLayout(this);
    LinearLayout right = new LinearLayout(this);
    bottomOverlay.addView(left, new FrameLayout.LayoutParams(-2, -2, Gravity.LEFT | Gravity.BOTTOM));
    bottomOverlay.addView(right, new FrameLayout.LayoutParams(-2, -2, Gravity.RIGHT | Gravity.BOTTOM));
    orders = floatingButton("garden_icon_orders", "Đơn hàng", 58, true, this::showOrders);
    social = floatingButton("garden_icon_friends", "Bạn bè", 58, true, this::showSocial);
    shop = floatingButton("garden_icon_shop", "Cửa hàng", 60, true, this::showShop);
    inventory = floatingButton("garden_icon_bag", "Kho đồ", 60, true, this::showInventory);
    left.addView(orders);
    left.addView(social);
    right.addView(shop);
    right.addView(inventory);

    tray = vertical();
    tray.setBackground(glossyDrawable(0xfffff9e9, 0xffffe8b9, 0xffefc78e,
        0xff8d5735, 0xffc08a51, 18));
    tray.setElevation(dp(5));
    FrameLayout.LayoutParams trayParams = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
    bottomOverlay.addView(tray, trayParams);
    View.OnLayoutChangeListener placeTray = (view, l, t, r, b, ol, ot, or, ob) -> {
      int margin = Math.max(left.getHeight(), right.getHeight()) + dp(8);
      if (trayParams.bottomMargin != margin) {
        trayParams.bottomMargin = margin;
        tray.setLayoutParams(trayParams);
      }
    };
    left.addOnLayoutChangeListener(placeTray);
    right.addOnLayoutChangeListener(placeTray);

    LinearLayout trayHeader = new LinearLayout(this);
    trayHeader.setGravity(Gravity.CENTER_VERTICAL);
    tray.addView(trayHeader, new LinearLayout.LayoutParams(-1, -2));
    selection = text("", 14, true);
    selection.setPadding(dp(12), 0, 0, 0);
    selection.setSingleLine(true);
    selection.setEllipsize(TextUtils.TruncateAt.END);
    trayHeader.addView(selection, new LinearLayout.LayoutParams(0, -2, 1));
    closeTray = roundHudButton("✕", "Đóng bảng chọn", 15, 36, BUG, this::onClearSelection);
    trayHeader.addView(closeTray, new LinearLayout.LayoutParams(dp(46), dp(46)));

    HorizontalScrollView actions = new HorizontalScrollView(this);
    actions.setFillViewport(true);
    actions.setHorizontalScrollBarEnabled(false);
    actions.setPadding(dp(8), 0, dp(8), dp(8));
    tray.addView(actions, new LinearLayout.LayoutParams(-1, -2));
    controls = new LinearLayout(this);
    actions.addView(controls, new HorizontalScrollView.LayoutParams(-2, -2));
    return bottomOverlay;
  }

  @Override protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    String requested = intent.getStringExtra(EXTRA_GAME_ID);
    if (GardenModels.supports(requested) && !busy && pending == null) {
      open(requested, intent.getStringExtra(EXTRA_VISIT), null);
    }
  }

  @Override protected void onSaveInstanceState(Bundle out) {
    super.onSaveInstanceState(out);
    out.putString(EXTRA_GAME_ID, gameId);
    out.putString(EXTRA_VISIT, friendId);
    out.putString(EXTRA_FRIEND_NAME, friendName);
  }

  @Override protected void onResume() {
    super.onResume();
    board.setActive(true);
    if (snapshot != null && !busy && pending == null) refresh();
  }

  @Override protected void onPause() {
    board.setActive(false);
    super.onPause();
  }

  @Override protected void onDestroy() {
    status.removeCallbacks(hideStatus);
    status.animate().withEndAction(null).cancel();
    dismissDialog();
    super.onDestroy();
  }

  @Override public void onBackPressed() {
    leave();
  }

  private void leave() {
    if (friendId != null && !busy) open(gameId);
    else finish();
  }

  private void open(String id) {
    open(id, null, null);
  }

  private void open(String id, String visit, String name) {
    dismissDialog();
    if (!id.equals(gameId)) {
      helpedJobs.clear();
      assistance = null;
    }
    gameId = id;
    friendId = GardenModels.validUserId(visit) ? visit : null;
    friendName = name == null ? friendId : name;
    selectedId = 0;
    gold = weeklyScore = -1;
    snapshot = null;
    viewport.scrollTo(0, 0);
    api = new GardenApiClient(NativeApi.shared, id);
    refresh();
  }

  private void refresh() {
    dismissDialog();
    startLoading("Đang tải khu vườn…");
    if (friendId == null) api.me(this::loaded);
    else if (snapshot == null) api.visit(friendId, this::visited);
    else api.friend(friendId, (data, error, status) -> {
      if (gone()) return;
      if (data == null) loaded(null, error, status);
      else refreshQuota(() -> loaded(data, null, status));
    });
  }

  private void visited(GardenModels.Snapshot data, String error, int status) {
    if (gone()) return;
    if (data == null) loaded(null, error, status);
    else refreshQuota(() -> loaded(data, null, status));
  }

  private void refreshQuota(Runnable done) {
    api.me((own, error, status) -> {
      if (gone()) return;
      if (own != null) {
        assistance = own.assistance;
        gold = own.quantity("gold");
        ownUserId = own.userId;
      }
      if (status == -1 || status == 401 || GardenApiClient.DISABLED_MESSAGE.equals(error)) {
        loaded(null, error, status);
      } else done.run();
    });
  }

  private void loaded(GardenModels.Snapshot data, String error, int status) {
    loaded(data, error, status, "");
  }

  private void loaded(GardenModels.Snapshot data, String error, int status, String success) {
    if (gone()) return;
    busy = false;
    boolean disabled = GardenApiClient.DISABLED_MESSAGE.equals(error);
    boolean inaccessible = !disabled && friendId != null && (status == 403 || status == 404);
    if (inaccessible) error = GardenModels.VISIT_ERROR;
    if (data != null) accept(data);
    else if (disabled || inaccessible || status == -1 || status == 401) snapshot = null;
    if (disabled || status == -1 || status == 401) {
      assistance = null;
      ownUserId = null;
      gold = weeklyScore = -1;
      scoreRequest++;
    }
    if (disabled) pending = null;
    if (!TextUtils.isEmpty(error)) showStatus(error, true);
    else if (!success.isEmpty()) showStatus(success, false);
    else if (data != null && friendId == null) showStatus("Đã cập nhật khu vườn.", false);
    else showStatus("", false);
    render();
    if (data != null) requestWeeklyScore();
  }

  private void accept(GardenModels.Snapshot data) {
    if (snapshot != null && (data.revision < snapshot.revision
        || (data.revision == snapshot.revision && data.serverNowMs < snapshot.serverNowMs))) return;
    snapshot = data;
    if (friendId == null) {
      gold = data.quantity("gold");
      ownUserId = data.userId;
    }
    if (data.assistance != null) assistance = data.assistance;
    clock.sync(data.serverNowMs);
  }

  private void render() {
    mode.setEnabled(!busy && pending == null);
    mode.setAlpha(mode.isEnabled() ? 1f : 0.45f);
    status.setClickable(canRetryLoad());
    status.setFocusable(status.isClickable());
    board.setEnabled(snapshot != null && !busy && pending == null);
    board.show(snapshot, selectedId);
    updateHud();
    boolean own = snapshot != null && friendId == null && !busy && pending == null;
    setDockEnabled(shop, own);
    setDockEnabled(inventory, own);
    setDockEnabled(orders, own);
    setDockEnabled(social, own);
    setDockEnabled(settings, !busy && pending == null);
    renderSelection();
  }

  private void showStatus(String notice, boolean persistent) {
    status.removeCallbacks(hideStatus);
    status.animate().withEndAction(null).cancel();
    if (notice.isEmpty()) {
      showVisitLabel();
      return;
    }
    setStatusLabel(notice);
    if (!persistent) status.postDelayed(hideStatus, 2200);
  }

  private void showVisitLabel() {
    setStatusLabel(friendId == null ? "" : "Đang ghé vườn của " + friendName);
  }

  private void setStatusLabel(String label) {
    status.setAlpha(1f);
    status.setText(label);
    status.setVisibility(label.isEmpty() ? View.GONE : View.VISIBLE);
  }

  private boolean canRetryLoad() {
    return snapshot == null && gameId != null && !busy && pending == null;
  }

  private void updateHud() {
    modeTitle.setText(gameId == null ? "Khu vườn" : isSky() ? "Vườn Mây" : "Nông Trại");
    setHudStat(goldHud, "Vàng", gold < 0 ? "—" : Long.toString(gold));
    setHudStat(scoreHud, "Điểm tuần", weeklyScore < 0 ? "★ —" : "★ " + weeklyScore);
    setHudStat(helpHud, "Lượt giúp", assistance == null ? "—"
        : assistance.remaining() + "/" + assistance.dailyCap);
    int count = deliverableOrderCount(snapshot, friendId);
    orderCountBadge.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
    if (count > 0) orderCountBadge.setText(Integer.toString(count));
    orders.setContentDescription(count > 0 ? "Đơn hàng, " + count + " đơn có thể giao" : "Đơn hàng");
  }

  private static void setHudStat(TextView stat, String name, String value) {
    stat.setText(value);
    stat.setContentDescription(name + ": " + value);
  }

  static int deliverableOrderCount(GardenModels.Snapshot snapshot, String friendId) {
    if (snapshot == null || friendId != null) return 0;
    int count = 0;
    for (GardenModels.Order order : snapshot.orders) {
      if (order.canFulfill && !order.fulfilled) count++;
    }
    return count;
  }

  static boolean shouldShowTray(String gameId, GardenApiClient.Command pending, int selectedId,
      GardenModels.Slot selectedSlot) {
    return gameId == null || pending != null || (selectedId > 0 && selectedSlot != null);
  }

  private void requestWeeklyScore() {
    GardenApiClient source = api;
    int request = ++scoreRequest;
    source.leaderboard((rankings, error, status) -> {
      if (gone() || source != api || request != scoreRequest || rankings == null) return;
      acceptWeeklyScore(rankings);
    });
  }

  private void acceptWeeklyScore(List<GardenModels.Ranking> rankings) {
    String myId = ownId();
    weeklyScore = !myId.isEmpty() && rankings.size() < 50 ? 0 : -1;
    for (GardenModels.Ranking rank : rankings) {
      if (!rank.isMe && !myId.equals(rank.userId)) continue;
      weeklyScore = rank.score;
      break;
    }
    updateHud();
  }

  private String ownId() {
    if (ownUserId != null && !ownUserId.isEmpty()) return ownUserId;
    String id = getIntent().getStringExtra(EXTRA_MY_ID);
    return id == null ? "" : id;
  }

  private void renderSelection() {
    clearDeadline();
    controls.removeAllViews();
    ((HorizontalScrollView) controls.getParent()).scrollTo(0, 0);
    GardenModels.Slot slot = selectedSlot();
    boolean show = shouldShowTray(gameId, pending, selectedId, slot);
    tray.setVisibility(show ? View.VISIBLE : View.GONE);
    closeTray.setVisibility(show && gameId != null && pending == null ? View.VISIBLE : View.GONE);
    if (!show) return;
    if (gameId == null) {
      selection.setText("Chọn khu vườn");
      contextButton(GardenModels.title(GardenModels.FARM), true, () -> open(GardenModels.FARM));
      contextButton(GardenModels.title(GardenModels.SKY), true, () -> open(GardenModels.SKY));
      return;
    }
    if (pending != null) {
      selection.setText("Thao tác chưa đồng bộ");
      contextButton("Thử lại", !busy, () -> send(pending));
      contextButton("Đồng bộ lại", !busy, () -> {
        pending = null;
        refresh();
      });
      return;
    }
    selectionLabel = (isSky() ? "Tầng " + slot.tier + " · " : "")
        + slot.label(isSky()) + " · " + slot.displayName();
    selection.setText(selectionLabel);
    if (slot.isCrop()) cropControls(slot);
    else stationControls(slot);
    if (friendId != null) contextButton("Về vườn", !busy, () -> open(gameId));
    if (slot.job != null) {
      readyAtMs = slot.job.readyAtMs;
      readyLabel = slot.isCrop() ? "Đã chín" : "Đã xong";
      onTick();
    }
  }

  private GardenModels.Slot selectedSlot() {
    if (snapshot != null) {
      for (GardenModels.Slot slot : snapshot.boardSlots) {
        if (slot.id == selectedId) return slot;
      }
    }
    return null;
  }

  private void showModes() {
    LinearLayout detail = vertical();
    actionButton(detail, GardenModels.title(GardenModels.FARM),
        !GardenModels.FARM.equals(gameId) || friendId != null, () -> open(GardenModels.FARM));
    actionButton(detail, GardenModels.title(GardenModels.SKY),
        !GardenModels.SKY.equals(gameId) || friendId != null, () -> open(GardenModels.SKY));
    showPanel("Đổi vườn", detail);
  }

  @Override public void onAirship() {
    if (snapshot != null && !busy && pending == null) showOrders();
  }

  @Override public void onLockedTier(GardenModels.CloudTier tier) {
    if (snapshot != null && !busy && pending == null && snapshot.cloudTiers.contains(tier)) {
      LinearLayout detail = vertical();
      detail.addView(tierCard(tier), new LinearLayout.LayoutParams(-1, -2));
      showPanel("Tầng mây", detail);
    }
  }

  @Override public void onChooseSlot() {
    if (snapshot == null || busy || pending != null) return;
    LinearLayout detail = vertical();
    if (isSky()) {
      actionButton(detail, "Đơn NPC", true, this::onAirship);
      GardenModels.CloudTier locked = GardenCanvasView.firstLockedTier(snapshot.cloudTiers);
      if (locked != null) actionButton(detail, locked.name, true, () -> onLockedTier(locked));
    }
    for (GardenModels.Slot slot : snapshot.boardSlots) {
      if (isSky() && GardenCanvasView.tierIsLocked(snapshot.cloudTiers, slot.tier)) continue;
      String label = (isSky() ? "Tầng mây " + slot.tier + " · " : "")
          + slot.label(isSky()) + " · " + slot.displayName();
      if (slot.job != null) {
        label += clock.remainingMs(slot.job.readyAtMs) == 0
            ? (slot.isCrop() ? " · Đã chín" : " · Đã xong")
            : (slot.isCrop() ? " · Đang lớn" : " · Đang thực hiện");
      }
      actionButton(detail, label, true, () -> {
        dismissDialog();
        board.reveal(slot.id);
        onSlot(slot);
      });
    }
    showPanel(isSky() ? "Chọn chậu" : "Chọn ô", detail);
  }

  @Override public void onSlot(GardenModels.Slot slot) {
    if (busy || pending != null || snapshot == null || !snapshot.boardSlots.contains(slot)) return;
    selectedId = slot.id;
    board.select(selectedId);
    renderSelection();
  }

  @Override public void onClearSelection() {
    if (selectedId == 0) return;
    selectedId = 0;
    board.select(0);
    renderSelection();
  }

  @Override public void onBug(GardenModels.Slot slot) {
    onSlot(slot);
    if (busy || pending != null || selectedSlot() != slot || !isSky()
        || slot.job == null || !slot.job.hasBug) return;
    if (friendId == null) send(jobCommand("catch-bug", slot));
    else if (canHelp(slot.job)) help("catch_bug_friend", slot);
  }

  private void showSlotDetails(GardenModels.Slot slot) {
    LinearLayout detail = vertical();
    addText(detail, slot.displayName(), 17, true);
    if (slot.pot != null) {
      LinearLayout pot = visualCard("pot:" + slot.pot.quality, slot.pot.qualityLabel, 0);
      detail.addView(pot, new LinearLayout.LayoutParams(-1, -2));
      if (!slot.pot.effectLabel.isEmpty()) addText(pot, slot.pot.effectLabel, 15, false);
      if (friendId == null && slot.pot.canUpgrade) {
        long cost = slot.pot.upgradeCostGold;
        cardAction(pot, "Nâng cấp chậu · " + cost + " vàng", gold >= cost, "garden_icon_coin",
            () -> send(command("upgrade-pot", slot)));
      }
    }
    if (!slot.isCrop()) {
      listItems(detail, "Cần", slot.inputs);
      listItems(detail, "Nhận", slot.outputs);
    }
    if (slot.job != null && slot.isCrop()) {
      addText(detail, slot.job.wateredAtMs == null ? "Cần tưới nước" : "Đã tưới", 15, false);
      if (slot.job.hasBug) addText(detail, "Có bọ", 15, false);
      if (slot.job.bugCaught) addText(detail, "Đã bắt bọ", 15, false);
      if (friendId != null && helpedJobs.contains(friendId + "/" + slot.job.id)) {
        addText(detail, "Bạn đã giúp cây này.", 15, false);
      }
    }
    showPanel(slot.label(isSky()), detail);
  }

  private void seedControls(GardenModels.Slot slot, boolean available) {
    boolean hasSeeds = false;
    for (GardenModels.Item item : snapshot.inventory) {
      if (!item.id.startsWith("seed:") || item.quantity <= 0) continue;
      hasSeeds = true;
      String cropId = item.id.substring(5);
      String name = GardenModels.cropName(cropId);
      LinearLayout seed = new LinearLayout(this);
      seed.setGravity(Gravity.CENTER_VERTICAL);
      seed.setPadding(dp(8), 0, dp(8), dp(4));
      seed.setMinimumHeight(dp(48));
      seed.setBackground(hudRipple(raisedButton(WOOD)));
      seed.setAlpha(available ? 1f : .55f);
      seed.setContentDescription("Gieo " + name + ", còn " + item.quantity + " hạt");
      seed.addView(image(itemArt(item.id)), new LinearLayout.LayoutParams(dp(30), dp(30)));
      TextView title = text(name, 13, true);
      title.setPadding(dp(5), 0, dp(6), 0);
      seed.addView(title);
      seed.addView(goldPill("× " + item.quantity));
      for (int i = 0; i < seed.getChildCount(); i++) {
        seed.getChildAt(i).setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      }
      bindHudAction(seed, () -> send(command("plant", slot).put("cropId", cropId)));
      seed.setEnabled(available);
      addControl(seed);
    }
    if (hasSeeds) {
      selection.setText(selectionLabel + " · Chọn hạt để gieo");
    } else {
      selection.setText(selectionLabel + " · Hết hạt giống");
      contextButton("Cửa hàng", available, this::showShop);
    }
  }

  private boolean canHelp(GardenModels.Job job) {
    return !helpedJobs.contains(friendId + "/" + job.id)
        && (assistance == null || assistance.remaining() > 0);
  }

  private void cropControls(GardenModels.Slot slot) {
    GardenModels.Job job = slot.job;
    boolean own = friendId == null;
    boolean available = !busy && (own || job != null && canHelp(job));
    if (job == null) {
      if (own) seedControls(slot, available);
    } else {
      if (job.wateredAtMs == null) {
        contextButton(own ? "Tưới nước" : "Tưới hộ", available, WATER, () -> {
          if (own) send(jobCommand("water", slot));
          else help("water_friend", slot);
        });
      }
      if (isSky() && job.hasBug) {
        contextButton(own ? "Bắt bọ" : "Bắt bọ hộ", available, BUG, () -> onBug(slot));
      }
      if (own || snapshot.allowFriendHelpHarvest && job.wateredAtMs != null) {
        readyAllowed = available && job.wateredAtMs != null;
        readyButton = contextButton(own ? "Thu hoạch" : "Thu hoạch hộ", false, HARVEST, () -> {
          if (own) send(jobCommand("harvest", slot));
          else help("harvest_friend", slot);
        });
      }
    }
    if (job != null || slot.pot != null) {
      contextButton("Chi tiết", !busy, () -> showSlotDetails(slot));
    }
  }

  private void stationControls(GardenModels.Slot slot) {
    boolean animal = "animal".equals(slot.kind);
    if (friendId != null) {
      contextButton("Chi tiết", !busy, () -> showSlotDetails(slot));
      return;
    }
    if (slot.job == null) {
      contextButton(animal ? "Cho ăn" : "Chế biến", !busy && snapshot.hasInputs(slot.inputs),
          () -> send(command(animal ? "feed_animal" : "start_craft", slot)));
    } else {
      readyAllowed = !busy;
      readyButton = contextButton(animal ? "Thu trứng" : "Nhận thành phẩm", false, HARVEST,
          () -> send(jobCommand(animal ? "collect_animal" : "collect_craft", slot)));
    }
    contextButton("Chi tiết", !busy, () -> showSlotDetails(slot));
  }

  @Override public void onTick() {
    if (readyLabel == null) return;
    long ms = clock.remainingMs(readyAtMs);
    long seconds = ms / 1000 + (ms % 1000 == 0 ? 0 : 1);
    if (seconds == lastSeconds) return;
    lastSeconds = seconds;
    String time = seconds == 0 ? readyLabel : "Còn " + GardenCanvasView.timeLabel(seconds);
    selection.setText(time + " · " + selectionLabel);
    if (readyButton != null) readyButton.setEnabled(readyAllowed && seconds == 0);
  }

  private void showInventory() {
    LinearLayout detail = vertical();
    LinearLayout row = null;
    for (GardenModels.Item item : snapshot.inventory) {
      if (item.quantity <= 0) continue;
      LinearLayout card = visualCard(item.id, GardenModels.itemName(item.id), 0);
      addCardPill(card, "Có " + item.quantity);
      row = appendCard(detail, row, card);
    }
    if (detail.getChildCount() == 0) addText(detail, "Kho đang trống.", 16, false);
    showPanel("Kho đồ", detail);
  }

  private void showShop() {
    LinearLayout detail = vertical();
    addText(detail, "Vàng hiện có · " + gold, 16, true);
    if (!snapshot.seedShop.isEmpty()) addText(detail, "Hạt giống", 16, true);
    LinearLayout row = null;
    for (GardenModels.Seed seed : snapshot.seedShop) {
      String itemId = "seed:" + seed.cropId;
      LinearLayout card = visualCard(itemId, seed.name, 0);
      addCardPill(card, "Có " + snapshot.quantity(itemId));
      Button buy = cardAction(card, seed.priceGold + " vàng", gold >= seed.priceGold,
          "garden_icon_coin", () -> send(new GardenApiClient.Command("buy_seed", "cropId", seed.cropId)));
      buy.setContentDescription("Mua " + seed.name + ", " + seed.priceGold + " vàng");
      row = appendCard(detail, row, card);
    }
    if (isSky() && (!snapshot.cloudTiers.isEmpty() || !snapshot.slots.isEmpty())) {
      addText(detail, "Tầng mây", 16, true);
      row = null;
      for (GardenModels.CloudTier tier : snapshot.cloudTiers) {
        row = appendCard(detail, row, tierCard(tier));
      }
      if (snapshot.cloudTiers.isEmpty()) {
        Set<Integer> visibleTiers = new HashSet<>();
        for (GardenModels.Slot slot : snapshot.slots) {
          if (visibleTiers.add(slot.tier)) row = appendCard(detail, row, tierCard("Tầng mây " + slot.tier, true));
        }
      }
    } else if (snapshot.seedShop.isEmpty()) {
      addText(detail, "Cửa hàng chưa có hạt giống.", 16, false);
    }
    showPanel("Cửa hàng", detail);
  }

  private void showOrders() {
    LinearLayout detail = vertical();
    LinearLayout row = null;
    if (snapshot.orders.isEmpty()) addText(detail, "Chưa có đơn hàng.", 16, false);
    for (GardenModels.Order order : snapshot.orders) {
      LinearLayout card = visualCard("", order.name, artId("garden_icon_orders"));
      for (GardenModels.OrderItem item : order.items) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(2), 0, dp(2));
        Bitmap thumbnail = itemArt(item.itemId);
        if (thumbnail != null) {
          LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(24), dp(24));
          iconParams.rightMargin = dp(5);
          line.addView(image(thumbnail), iconParams);
        }
        TextView ingredient = text(GardenModels.itemName(item.itemId) + " × " + item.quantity,
            13, false);
        line.addView(ingredient, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(line, new LinearLayout.LayoutParams(-1, -2));
      }
      addCardPill(card, "+" + order.rewardGold + " vàng");
      String label = order.fulfilled ? "Đã giao" : "Giao hàng";
      Button deliver = cardAction(card, label, friendId == null && order.canFulfill && !order.fulfilled,
          null, () -> send(new GardenApiClient.Command("fulfill-order", "orderId", order.id)));
      deliver.setContentDescription(label + " · " + order.name + " · Thưởng " + order.rewardGold + " vàng");
      row = appendCard(detail, row, card);
    }
    showPanel("Đơn NPC", detail);
  }

  private LinearLayout tierCard(GardenModels.CloudTier tier) {
    LinearLayout card = tierCard(tier.name, tier.unlocked);
    if (!tier.unlocked) {
      Button unlock = cardAction(card, "Mở · " + tier.costGold + " vàng",
          friendId == null && tier.canUnlock, "garden_icon_coin",
          () -> send(new GardenApiClient.Command("unlock_tier", "tier", tier.number)));
      unlock.setContentDescription("Mở " + tier.name + ", " + tier.costGold + " vàng");
    }
    return card;
  }

  private LinearLayout tierCard(String name, boolean unlocked) {
    LinearLayout card = visualCard("", name, artId("garden_sky_cloud_tier"));
    addCardPill(card, unlocked ? "Đã mở" : "Đang khóa");
    return card;
  }

  private LinearLayout appendCard(LinearLayout detail, LinearLayout row, LinearLayout card) {
    if (row != null) {
      row.removeViewAt(1);
      row.getChildAt(0).getLayoutParams().height = -1;
      row.addView(card, cardColumn(-1));
      return null;
    }
    row = new LinearLayout(this);
    row.setBaselineAligned(false);
    row.addView(card, cardColumn(-2));
    row.addView(new View(this), cardColumn(0));
    detail.addView(row, new LinearLayout.LayoutParams(-1, -2));
    return row;
  }

  private LinearLayout.LayoutParams cardColumn(int height) {
    LinearLayout.LayoutParams column = new LinearLayout.LayoutParams(0, height, 1);
    column.setMargins(dp(4), dp(5), dp(4), dp(3));
    return column;
  }

  private LinearLayout visualCard(String itemId, String name, int thumbnailId) {
    LinearLayout card = vertical();
    card.setGravity(Gravity.CENTER_HORIZONTAL);
    card.setPadding(dp(6), dp(8), dp(6), dp(8));
    card.setElevation(dp(2));
    card.setBackground(gradient(0xfffffef4, 0xfff8e5be, 0xffdfb67b, 15));

    FrameLayout pedestal = new FrameLayout(this);
    GradientDrawable halo = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
        new int[] {0xfffffcde, 0xffffe6a3, 0xffeac582});
    halo.setShape(GradientDrawable.OVAL);
    halo.setStroke(dp(1), 0xfffff8d9);
    pedestal.setBackground(halo);
    pedestal.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    card.addView(pedestal, new LinearLayout.LayoutParams(dp(64), dp(64)));
    Bitmap thumbnail = thumbnailId != 0 ? loadArt(thumbnailId) : itemArt(itemId);
    View icon = image(thumbnail);
    if (thumbnail == null) {
      int kind = "animal:egg".equals(itemId) ? ItemIconDrawable.EGG
          : "product:vegetable_soup".equals(itemId) ? ItemIconDrawable.SOUP : ItemIconDrawable.BAG;
      icon.setBackground(new ItemIconDrawable(kind));
    }
    pedestal.addView(icon, new FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER));
    TextView title = text(name, 15, true);
    title.setGravity(Gravity.CENTER);
    title.setPadding(0, dp(5), 0, dp(3));
    card.addView(title, new LinearLayout.LayoutParams(-1, -2));
    return card;
  }

  private void addCardPill(LinearLayout card, String label) {
    card.addView(goldPill(label), new LinearLayout.LayoutParams(-2, -2));
  }

  private TextView goldPill(String label) {
    TextView pill = text(label, 12, true);
    pill.setTextColor(0xff5e371a);
    pill.setGravity(Gravity.CENTER);
    pill.setPadding(dp(7), dp(2), dp(7), dp(2));
    pill.setBackground(gradient(0xffffedac, 0xffefbf66, 0xffc49149, 12));
    return pill;
  }

  private Button cardAction(LinearLayout card, String label, boolean enabled, String icon,
      Runnable handler) {
    Button button = compactButton(label, BUY, handler);
    button.setTextSize(13);
    button.setMinHeight(0);
    button.setMinimumHeight(dp(44));
    button.setPadding(dp(6), dp(3), dp(6), dp(7));
    setButtonIcon(button, icon, 18);
    button.setEnabled(enabled);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
    params.topMargin = dp(7);
    card.addView(button, params);
    return button;
  }

  private void listItems(LinearLayout detail, String label, List<GardenModels.Item> items) {
    if (items.isEmpty()) return;
    addText(detail, label, 16, true);
    for (GardenModels.Item item : items) {
      addText(detail, GardenModels.itemName(item.id) + " × " + item.quantity, 15, false);
    }
  }

  private void showSocial() {
    LinearLayout detail = vertical();
    actionButton(detail, "Ghé vườn bạn bè", true, this::loadFriends);
    actionButton(detail, "Bảng xếp hạng tuần", true, this::loadRanking);
    boolean canInvite = snapshot.privacy == null || snapshot.privacy.allowFriendVisit;
    actionButton(detail, "Mời qua Chat", canInvite, this::showInvite);
    if (!canInvite) addText(detail, "Bật quyền ghé vườn để gửi lời mời.", 14, false);
    actionButton(detail, "Chia sẻ lên Feed", true, this::showShare);
    showPanel("Bạn bè & BXH", detail);
  }

  private void showSettings() {
    LinearLayout detail = vertical();
    CheckBox motion = checkBox(detail, "Giảm chuyển động", board.isReducedMotion());
    motion.setOnCheckedChangeListener((view, checked) -> {
      displaySettings.edit().putBoolean("reduceMotion", checked).apply();
      board.setReducedMotion(checked);
    });
    if (snapshot != null && friendId == null && snapshot.privacy != null) {
      actionButton(detail, "Quyền riêng tư vườn", true, this::showPrivacy);
    }
    if (gameId != null) actionButton(detail, "Tải lại", true, this::refresh);
    showPanel("Cài đặt", detail);
  }

  private void loadFriends() {
    dismissDialog();
    startLoading("Đang tải bạn bè…");
    api.friends((people, error, status) -> {
      if (!finishLoading(error, status)) return;
      LinearLayout detail = vertical();
      if (people.isEmpty()) addText(detail, "Chưa có bạn bè để ghé thăm.", 16, false);
      for (GardenModels.Person person : people) {
        actionButton(detail, "Ghé vườn của " + person.name, true, () -> visit(person));
      }
      showPanel("Bạn bè", detail);
    });
  }

  private void visit(GardenModels.Person person) {
    open(gameId, person.id, person.name);
  }

  private void help(String action, GardenModels.Slot slot) {
    send(GardenApiClient.Command.help(action, friendId, slot));
  }

  private void showPrivacy() {
    GardenModels.Privacy privacy = snapshot.privacy;
    LinearLayout detail = vertical();
    CheckBox visit = checkBox(detail, "Cho phép bạn bè ghé vườn", privacy.allowFriendVisit);
    CheckBox harvest = checkBox(detail, "Cho phép bạn bè thu hoạch hộ", privacy.allowFriendHelpHarvest);
    CheckBox push = privacy.gardenPushEnabled == null ? null
        : checkBox(detail, "Nhận thông báo khu vườn", privacy.gardenPushEnabled);
    actionButton(detail, "Lưu quyền riêng tư", true, () -> send(GardenApiClient.Command.privacy(
        visit.isChecked(), harvest.isChecked(), push == null ? null : push.isChecked())));
    showPanel("Quyền riêng tư vườn", detail);
  }

  private CheckBox checkBox(LinearLayout detail, String label, boolean checked) {
    CheckBox option = new CheckBox(this);
    option.setText(label);
    option.setTextColor(ink);
    option.setChecked(checked);
    detail.addView(option);
    return option;
  }

  private void showInvite() {
    LinearLayout detail = vertical();
    actionButton(detail, "Chọn bạn bè", true, () -> loadInviteTargets(false));
    actionButton(detail, "Chọn nhóm Chat", true, () -> loadInviteTargets(true));
    showPanel("Mời ghé vườn qua Chat", detail);
  }

  private void loadInviteTargets(boolean group) {
    dismissDialog();
    startLoading("Đang tải danh sách Chat…");
    GardenApiClient.Result<List<GardenModels.Person>> result = (people, error, status) -> {
      if (!finishLoading(error, status)) return;
      LinearLayout detail = vertical();
      if (people.isEmpty()) addText(detail, group ? "Chưa có nhóm để mời." : "Chưa có bạn bè để mời.", 16, false);
      for (GardenModels.Person person : people) {
        actionButton(detail, "Mời " + person.name, true, () -> {
          dismissDialog();
          startLoading("Đang gửi lời mời…");
          api.invite(group, person.id, (receipt, failure, code) ->
              finishLoading(failure, code, "Đã gửi lời mời qua Chat."));
        });
      }
      showPanel(group ? "Mời nhóm Chat" : "Mời bạn bè", detail);
    };
    if (group) api.groups(result);
    else api.friends(result);
  }

  private void showShare() {
    LinearLayout detail = vertical();
    for (GardenModels.Milestone milestone : snapshot.milestones()) {
      actionButton(detail, milestone.label, true, () -> {
        dismissDialog();
        startLoading("Đang chia sẻ thành tích…");
        api.share(milestone.id, (receipt, failure, status) ->
            finishLoading(failure, status, "Đã chia sẻ thành tích lên Feed."));
      });
    }
    showPanel("Chia sẻ thành tích lên Feed", detail);
  }

  private void loadRanking() {
    dismissDialog();
    startLoading("Đang tải bảng xếp hạng…");
    api.leaderboard((rankings, error, status) -> {
      if (!finishLoading(error, status)) return;
      scoreRequest++;
      acceptWeeklyScore(rankings);
      LinearLayout detail = vertical();
      if (rankings.isEmpty()) addText(detail, "Chưa có điểm trong tuần này.", 16, false);
      String myId = ownId();
      for (GardenModels.Ranking rank : rankings) {
        addText(detail, rank.rank + ". " + rank.label(myId) + " · " + rank.score + " điểm", 16, false);
      }
      showPanel("Xếp hạng tuần · Bạn bè", detail);
    });
  }

  private void startLoading(String label) {
    busy = true;
    showStatus(label, true);
    render();
  }

  private boolean finishLoading(String error, int status) {
    return finishLoading(error, status, "");
  }

  private boolean finishLoading(String error, int status, String success) {
    if (gone()) return false;
    if (GardenApiClient.DISABLED_MESSAGE.equals(error)) {
      loaded(null, error, status);
      return false;
    }
    busy = false;
    if (status == -1 || status == 401) {
      loaded(null, error, status);
      return false;
    }
    boolean failed = !TextUtils.isEmpty(error);
    showStatus(failed ? error : success, failed);
    render();
    return !failed;
  }

  private void send(GardenApiClient.Command command) {
    String target = command.targetUserId();
    boolean helping = friendId != null;
    if (busy || (helping ? !friendId.equals(target) : !target.isEmpty())) return;
    dismissDialog();
    String origin = NativeApi.shared.origin();
    String session = NativeApi.shared.cookieFor(origin);
    if (pending == command && (!origin.equals(actionOrigin) || !session.equals(actionSession))) {
      pending = null;
      snapshot = null;
      assistance = null;
      ownUserId = null;
      gold = weeklyScore = -1;
      scoreRequest++;
      helpedJobs.clear();
      refresh();
      return;
    }
    actionOrigin = origin;
    actionSession = session;
    int slotId = command.payload().optInt("slotId");
    String action = command.payload().optString("action");
    long beforeGold = gold;
    startLoading("Đang cập nhật khu vườn…");
    api.action(command, (data, error, status) -> {
      if (gone()) return;
      if (GardenApiClient.DISABLED_MESSAGE.equals(error)) {
        loaded(null, error, status);
        return;
      }
      busy = false;
      if (data != null) {
        boolean retry = pending == command;
        pending = null;
        if (helping) {
          helpedJobs.add(target + "/" + command.payload().optString("jobId"));
          assistance = data.assistance;
          board.actionFeedback(slotId, action, "+1");
          busy = true;
          if (retry) refreshQuota(() -> reloadAfterHelp(null, command.successMessage()));
          else reloadAfterHelp(null, command.successMessage());
          return;
        }
        if (retry) {
          board.actionFeedback(slotId, action, rewardLabel(action, beforeGold, data));
          refresh();
          return;
        }
        accept(data);
        showStatus(command.successMessage(), false);
        render();
        board.actionFeedback(slotId, action, rewardLabel(action, beforeGold, data));
        if ("harvest".equals(action)) requestWeeklyScore();
        return;
      } else {
        pending = status == 0 || status >= 500 || (status >= 200 && status < 300) ? command : null;
        showStatus(TextUtils.isEmpty(error) ? "" : error, true);
        if (helping && status == 404) {
          snapshot = null;
          showStatus(GardenModels.VISIT_ERROR, true);
        } else if (helping && (status == 403 || status == 409 || status == 429)) {
          busy = true;
          refreshQuota(() -> reloadAfterHelp(error, ""));
          return;
        } else if (status == 409) {
          String conflict = error;
          busy = true;
          render();
          api.me((latest, refreshError, refreshStatus) -> loaded(latest,
              refreshError == null ? conflict : refreshError, refreshStatus));
          return;
        }
        if (status == -1 || status == 401) {
          loaded(null, error, status);
          return;
        }
      }
      render();
    });
  }

  private String rewardLabel(String action, long beforeGold, GardenModels.Snapshot data) {
    long earned = data.quantity("gold") - beforeGold;
    if (beforeGold >= 0 && earned > 0
        && ("harvest".equals(action) || "fulfill-order".equals(action))) {
      return "+" + earned + " vàng";
    }
    if ("catch-bug".equals(action) || "collect_animal".equals(action)
        || "collect_craft".equals(action)) return "+1";
    return null;
  }

  private void reloadAfterHelp(String actionError, String success) {
    api.friend(friendId, (latest, error, status) ->
        loaded(latest, TextUtils.isEmpty(error) ? actionError : error, status, success));
  }

  private GardenApiClient.Command command(String action, GardenModels.Slot slot) {
    return new GardenApiClient.Command(action, "slotId", slot.id);
  }

  private GardenApiClient.Command jobCommand(String action, GardenModels.Slot slot) {
    return command(action, slot).put("jobId", slot.job.id);
  }

  private boolean isSky() {
    return GardenModels.SKY.equals(gameId);
  }

  private boolean gone() {
    return isFinishing() || isDestroyed();
  }

  private void showPanel(String heading, LinearLayout detail) {
    dismissDialog();
    Dialog panel = new Dialog(this, dark ? android.R.style.Theme_Material_Dialog_Alert
        : android.R.style.Theme_Material_Light_Dialog_Alert);
    panel.requestWindowFeature(Window.FEATURE_NO_TITLE);

    LinearLayout card = vertical();
    int frame = dp(5);
    GradientDrawable parchment = surface(0xfffff7e2, 23);
    parchment.setStroke(frame, 0xff92552e);
    card.setBackground(parchment);
    card.setPadding(frame + dp(2), frame + dp(2), frame + dp(2), frame + dp(2));

    LinearLayout header = new LinearLayout(this);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.setPadding(dp(14), dp(3), dp(4), dp(3));
    header.setBackground(glossyDrawable(0xffd79862, 0xffb06a3b, 0xff944b27,
        0xff68381e, 0xffe5b782, 16));
    TextView title = text(heading, 20, true);
    gameText(title);
    if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
    header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    Button close = roundHudButton("✕", "Đóng", 17, 38, BUG, panel::dismiss);
    header.addView(close, new LinearLayout.LayoutParams(dp(48), dp(48)));
    card.addView(header, new LinearLayout.LayoutParams(-1, -2));

    detail.setPadding(dp(10), dp(6), dp(10), dp(12));
    ScrollView scroll = new ScrollView(this);
    scroll.addView(detail, new ScrollView.LayoutParams(-1, -2));
    card.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
    panel.setContentView(card);
    panel.setOnDismissListener(closed -> {
      if (dialog == closed) dialog = null;
    });
    dialog = panel;
    Window window = panel.getWindow();
    window.setBackgroundDrawable(new ColorDrawable(0));
    window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
    window.setDimAmount(.46f);
    panel.show();
    int availableWidth = viewport.getWidth();
    if (availableWidth <= 0) availableWidth = getResources().getDisplayMetrics().widthPixels;
    window.setLayout(Math.min(dp(468), availableWidth - dp(24)), -2);
    close.requestFocus();
  }

  private void dismissDialog() {
    Dialog current = dialog;
    dialog = null;
    if (current != null) current.dismiss();
  }

  private void clearDeadline() {
    readyLabel = null;
    readyButton = null;
    lastSeconds = -1;
  }

  private LinearLayout vertical() {
    LinearLayout layout = new LinearLayout(this);
    layout.setOrientation(LinearLayout.VERTICAL);
    return layout;
  }

  private TextView text(String label, int size, boolean bold) {
    TextView view = new TextView(this);
    view.setText(label);
    view.setTextSize(size);
    view.setTextColor(ink);
    if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
    return view;
  }

  private TextView addText(LinearLayout parent, String label, int size, boolean bold) {
    TextView view = text(label, size, bold);
    view.setPadding(0, dp(7), 0, dp(7));
    parent.addView(view, new LinearLayout.LayoutParams(-1, -2));
    return view;
  }

  private Button button(String label, Runnable handler) {
    Button button = new Button(this);
    button.setText(label);
    button.setAllCaps(false);
    button.setStateListAnimator(null);
    button.setTextColor(ink);
    button.setOnClickListener(view -> {
      view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
      handler.run();
    });
    return button;
  }

  private TextView hudText(String label, int size) {
    TextView stat = text(label, size, true);
    gameText(stat);
    stat.setSingleLine(true);
    stat.setGravity(Gravity.CENTER_VERTICAL);
    stat.setIncludeFontPadding(false);
    stat.setAutoSizeTextTypeUniformWithConfiguration(8, size, 1, TypedValue.COMPLEX_UNIT_SP);
    return stat;
  }

  private Drawable hudPlate() {
    return gradient(0xc43c2415, 0xb81e2e3e, 0x88ffdc9f, 14);
  }

  private void gameText(TextView view) {
    view.setTextColor(0xfffffdf6);
    view.setShadowLayer(4f, 0, 2f, 0xcc1a1008);
  }

  private Drawable hudRipple(Drawable face) {
    return new RippleDrawable(ColorStateList.valueOf(0x55fff4de), face, null);
  }

  private Button roundHudButton(String label, String description, int size, int diameter,
      int style, Runnable handler) {
    Button button = button(label, handler);
    button.setContentDescription(description);
    button.setTypeface(Typeface.DEFAULT_BOLD);
    button.setTextSize(size);
    gameText(button);
    int inset = dp((46 - diameter) / 2f);
    Drawable face = style == BUG
        ? glossyDrawable(0xffff9b79, 0xffdb4c31, 0xffa93324, 0xff792919, 0xffffd083, 24)
        : glossyDrawable(0xffffdf99, 0xffbb7534, 0xff915120, 0xff593017, 0xfff3b95b, 24);
    button.setBackground(new InsetDrawable(hudRipple(face), inset));
    button.setMinWidth(0);
    button.setMinHeight(0);
    button.setMinimumWidth(0);
    button.setMinimumHeight(0);
    button.setPadding(0, 0, 0, dp(3));
    return button;
  }

  private View floatingButton(String asset, String label, int size, boolean caption, Runnable handler) {
    LinearLayout button = vertical();
    button.setGravity(Gravity.CENTER);
    button.setPadding(dp(2), 0, dp(2), 0);
    button.setContentDescription(label);
    button.setForeground(new RippleDrawable(ColorStateList.valueOf(0x77fff4cc), null,
        surface(0xffffffff, 20)));
    bindHudAction(button, handler);

    FrameLayout emblem = new FrameLayout(this);
    button.addView(emblem, new LinearLayout.LayoutParams(dp(size), dp(size)));
    emblem.addView(image(loadArt(asset)), new FrameLayout.LayoutParams(-1, -1));
    if ("garden_icon_orders".equals(asset)) {
      orderCountBadge = hudText("", 11);
      orderCountBadge.setGravity(Gravity.CENTER);
      orderCountBadge.setMinimumWidth(dp(21));
      orderCountBadge.setPadding(dp(4), 0, dp(4), dp(3));
      orderCountBadge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      orderCountBadge.setBackground(glossyDrawable(0xffffb2a0, 0xffff5043, 0xffcd2a24,
          0xff8d241b, 0xffffda98, 12));
      emblem.addView(orderCountBadge, new FrameLayout.LayoutParams(-2, dp(21), Gravity.TOP | Gravity.RIGHT));
    }
    if (caption) {
      TextView name = hudText(label, 12);
      name.setGravity(Gravity.CENTER);
      name.setPadding(0, dp(1), 0, dp(2));
      name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      button.addView(name, new LinearLayout.LayoutParams(dp(size), dp(23)));
    }
    return button;
  }

  private void bindHudAction(View button, Runnable handler) {
    button.setOnClickListener(view -> {
      view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
      handler.run();
    });
    button.setFocusable(true);
  }

  private int artId(String name) {
    return getResources().getIdentifier(name, "drawable", getPackageName());
  }

  private Bitmap loadArt(String name) {
    return loadArt(artId(name));
  }

  private Bitmap loadArt(int id) {
    return id == 0 ? null : uiArt.computeIfAbsent(id, key -> BitmapFactory.decodeResource(getResources(), key));
  }

  private Bitmap itemArt(String itemId) {
    if ("gold".equals(itemId)) return loadArt("garden_icon_coin");
    if ("animal:egg".equals(itemId) || "product:vegetable_soup".equals(itemId)) return null;
    if (itemId.startsWith("pot:")) return board.potArt(itemId.substring(4));
    int separator = itemId.indexOf(':');
    Bitmap crop = board.cropArt(itemId.substring(separator + 1));
    return crop != null ? crop : loadArt("garden_icon_bag");
  }

  private ImageView image(Bitmap bitmap) {
    ImageView image = new ImageView(this);
    image.setScaleType(ImageView.ScaleType.FIT_CENTER);
    image.setImageBitmap(bitmap);
    image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    return image;
  }

  private void setButtonIcon(Button button, String name, int size) {
    if (name == null) return;
    Bitmap bitmap = loadArt(name);
    if (bitmap == null) return;
    BitmapDrawable icon = new BitmapDrawable(getResources(), bitmap);
    icon.setBounds(0, 0, dp(size), dp(size));
    button.setCompoundDrawablePadding(dp(4));
    button.setCompoundDrawablesRelative(icon, null, null, null);
  }

  private static void setDockEnabled(View button, boolean enabled) {
    button.setEnabled(enabled);
    button.setAlpha(enabled ? 1f : 0.45f);
  }

  private static final class ItemIconDrawable extends Drawable {
    static final int EGG = 0, SOUP = 1, BAG = 2;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shape = new Path();
    private final int kind;
    private int alpha = 255;

    ItemIconDrawable(int kind) {
      this.kind = kind;
    }

    @Override public void draw(Canvas canvas) {
      int checkpoint = canvas.save();
      canvas.translate(getBounds().left, getBounds().top);
      canvas.scale(getBounds().width() / 52f, getBounds().height() / 52f);
      color(0x32844d24);
      canvas.drawOval(7, 41, 45, 48, paint);
      shape.rewind();
      if (kind == EGG) {
        shape.moveTo(26, 5);
        shape.cubicTo(35, 5, 42, 25, 42, 33);
        shape.cubicTo(42, 50, 10, 50, 10, 33);
        shape.cubicTo(10, 25, 17, 5, 26, 5);
        color(0xffc98b4c);
        canvas.drawPath(shape, paint);
        canvas.save();
        canvas.scale(.88f, .9f, 24, 18);
        color(0xffffe9b8);
        canvas.drawPath(shape, paint);
        canvas.restore();
        color(0xfffff8d8);
        canvas.drawOval(17, 14, 24, 29, paint);
      } else if (kind == SOUP) {
        shape.moveTo(5, 25);
        shape.quadTo(9, 45, 26, 45);
        shape.quadTo(43, 45, 47, 25);
        color(0xffad542e);
        canvas.drawPath(shape, paint);
        color(0xffffe3a5);
        canvas.drawOval(4, 18, 48, 32, paint);
        color(0xffe49242);
        canvas.drawOval(8, 21, 44, 29, paint);
        color(0xff6f9c42);
        canvas.drawOval(16, 23, 22, 27, paint);
        canvas.drawOval(28, 24, 35, 28, paint);
      } else {
        color(0xffad6834);
        canvas.drawRoundRect(9, 14, 43, 44, 8, 8, paint);
        color(0xffe3a258);
        canvas.drawRoundRect(10, 15, 42, 32, 7, 7, paint);
        color(0xffffdf8a);
        canvas.drawRoundRect(22, 27, 30, 35, 2, 2, paint);
      }
      canvas.restoreToCount(checkpoint);
    }

    private void color(int color) {
      paint.setColor(color);
      paint.setAlpha(android.graphics.Color.alpha(color) * alpha / 255);
    }

    @Override public void setAlpha(int alpha) {
      this.alpha = alpha;
      invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter filter) {
      paint.setColorFilter(filter);
      invalidateSelf();
    }

    @Override public int getOpacity() {
      return PixelFormat.TRANSLUCENT;
    }
  }

  private Button contextButton(String label, boolean enabled, Runnable handler) {
    return contextButton(label, enabled, WOOD, handler);
  }

  private Button contextButton(String label, boolean enabled, int action, Runnable handler) {
    Button button = compactButton(label, action, handler);
    button.setPadding(dp(10), dp(3), dp(10), dp(7));
    if (action == WATER) setButtonIcon(button, "garden_icon_water", 24);
    if (action == HARVEST) setButtonIcon(button, "garden_icon_sickle", 24);
    button.setEnabled(enabled);
    addControl(button);
    return button;
  }

  private void addControl(View control) {
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
    params.setMargins(0, dp(3), dp(5), 0);
    controls.addView(control, params);
  }

  private Button compactButton(String label, int action, Runnable handler) {
    Button button = button(label, handler);
    button.setMinWidth(0);
    button.setMinimumWidth(0);
    button.setMinimumHeight(dp(48));
    button.setPadding(dp(3), dp(3), dp(3), dp(3));
    styleAction(button, action);
    return button;
  }

  private GradientDrawable surface(int color, int radius) {
    GradientDrawable surface = new GradientDrawable();
    surface.setColor(color);
    surface.setCornerRadius(dp(radius));
    return surface;
  }

  private GradientDrawable gradient(int top, int bottom, int edge, int radius) {
    GradientDrawable drawable = new GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM, new int[] {top, bottom});
    drawable.setCornerRadius(dp(radius));
    drawable.setStroke(dp(1), edge);
    return drawable;
  }

  private LayerDrawable glossyDrawable(int topColor, int midColor, int botColor, int lipColor,
      int borderColor, int radiusDp) {
    GradientDrawable base = surface(lipColor, radiusDp);
    base.setStroke(dp(1), borderColor);
    GradientDrawable face = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
        new int[] {topColor, midColor, botColor});
    face.setCornerRadius(dp(radiusDp));
    face.setStroke(dp(1), borderColor);
    GradientDrawable shine = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
        new int[] {0x9afffff5, 0x18fff6da});
    shine.setCornerRadius(dp(radiusDp));
    LayerDrawable layers = new LayerDrawable(new Drawable[] {base, face, shine});
    layers.setPaddingMode(LayerDrawable.PADDING_MODE_STACK);
    layers.setLayerInset(1, 0, 0, 0, dp(4));
    layers.setLayerInset(2, dp(6), dp(2), dp(6), 0);
    layers.setLayerHeight(2, dp(7));
    layers.setLayerGravity(2, Gravity.TOP | Gravity.FILL_HORIZONTAL);
    return layers;
  }

  private Drawable raisedButton(int action) {
    switch (action) {
      case WATER:
        return glossyDrawable(0xff83ddff, 0xff278fda, 0xff176cad, 0xff11466e, 0xff71c4fa, 13);
      case HARVEST:
      case BUY:
        return glossyDrawable(0xff91de80, 0xff3b9c43, 0xff247039, 0xff164c28, 0xff9cce6a, 13);
      case BUG:
        return glossyDrawable(0xffffab79, 0xffe96537, 0xffb84324, 0xff823018, 0xfff7aa73, 13);
      default:
        return glossyDrawable(0xfffff7db, 0xfff3d49e, 0xffe2ad73, 0xff9d6039, 0xffca945c, 13);
    }
  }

  private void styleAction(Button button, int action) {
    int[][] states = {{-android.R.attr.state_enabled}, {}};
    button.setTypeface(Typeface.DEFAULT_BOLD);
    if (action != WOOD) gameText(button);
    button.setTextColor(new ColorStateList(states,
        new int[] {0xff5c4734, action == WOOD ? ink : 0xfffffff7}));
    StateListDrawable faces = new StateListDrawable();
    faces.addState(states[0], gradient(0xffeadfcb, 0xffc8b69d, 0xffa9967f, 13));
    faces.addState(new int[] {android.R.attr.state_focused},
        glossyDrawable(0xffffe196, 0xffbf8647, 0xff895028, 0xff61381e, 0xffffef9c, 13));
    faces.addState(states[1], raisedButton(action));
    button.setBackground(hudRipple(faces));
  }

  private Button actionButton(LinearLayout parent, String label, boolean enabled, Runnable handler) {
    Button button = button(label, handler);
    styleAction(button, WOOD);
    button.setPadding(dp(12), dp(8), dp(12), dp(8));
    button.setMinimumHeight(dp(48));
    button.setEnabled(enabled);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    params.topMargin = dp(7);
    parent.addView(button, params);
    return button;
  }

  private int dp(float value) {
    return Math.round(value * getResources().getDisplayMetrics().density);
  }
}

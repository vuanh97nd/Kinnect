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
import java.util.ArrayList;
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
  private static final int WOOD = 0, WATER = 1, HARVEST = 2, BUG = 3;

  private final GardenModels.ServerClock clock = new GardenModels.ServerClock(SystemClock::elapsedRealtime);
  private final Set<String> helpedJobs = new HashSet<>();
  private final Map<String, Bitmap> cropThumbnails = new HashMap<>();
  private GardenApiClient api;
  private GardenModels.Snapshot snapshot;
  private GardenModels.Assistance assistance;
  private GardenApiClient.Command pending;
  private String gameId, friendId, friendName, ownUserId, actionOrigin, actionSession;
  private boolean busy, dark;
  private long gold = -1, weeklyScore = -1;
  private int scoreRequest;
  private int selectedId, ink;
  private int lastInsetTop, lastInsetBottom;
  private LinearLayout tray, controls, menu;
  private TextView status, goldHud, scoreHud, helpHud, selection, orderCountBadge;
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
    ink = dark ? 0xffffead0 : 0xff4a3020;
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
    for (String crop : new String[] {"radish", "carrot", "corn", "cloudberry"}) {
      int id = getResources().getIdentifier("garden_crop_" + crop, "drawable", getPackageName());
      if (id != 0) cropThumbnails.put(crop, BitmapFactory.decodeResource(getResources(), id));
    }
    board = new GardenCanvasView(this, clock, this, cropThumbnails);
    board.setReducedMotion(displaySettings.getBoolean("reduceMotion", false));
    viewport.addView(board, new ScrollView.LayoutParams(-1, -2));
    viewport.addOnLayoutChangeListener((view, left, top, right, bottom,
        oldLeft, oldTop, oldRight, oldBottom) -> {
      if (bottom - top != oldBottom - oldTop) board.requestLayout();
    });

    LinearLayout topHud = createTopHud();
    root.addView(topHud, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
    LinearLayout bottomOverlay = createBottomOverlay();
    root.addView(bottomOverlay, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

    root.setOnApplyWindowInsetsListener((view, insets) -> {
      lastInsetTop = insets.getSystemWindowInsetTop();
      lastInsetBottom = insets.getSystemWindowInsetBottom();
      int left = insets.getSystemWindowInsetLeft() + dp(10);
      int right = insets.getSystemWindowInsetRight() + dp(10);
      topHud.setPadding(left, lastInsetTop + dp(6), right, 0);
      bottomOverlay.setPadding(left, 0, right, lastInsetBottom + dp(8));
      updateBoardInsets(bottomOverlay);
      return insets.consumeSystemWindowInsets();
    });
    bottomOverlay.addOnLayoutChangeListener((view, left, top, right, bottom,
        oldLeft, oldTop, oldRight, oldBottom) -> {
      if (view.getHeight() > 0) updateBoardInsets(view);
    });
    setContentView(root);

    String initial = saved == null ? getIntent().getStringExtra(EXTRA_GAME_ID)
        : saved.getString(EXTRA_GAME_ID);
    String visit = saved == null ? getIntent().getStringExtra(EXTRA_VISIT) : saved.getString(EXTRA_VISIT);
    if (GardenModels.supports(initial)) open(initial, visit, saved == null ? null : saved.getString(EXTRA_FRIEND_NAME));
    else render();
  }

  private void updateBoardInsets(View bottomOverlay) {
    board.setContentInsets(lastInsetTop + dp(64),
        Math.max(lastInsetBottom + dp(188), bottomOverlay.getHeight() + dp(12)));
  }

  private LinearLayout createTopHud() {
    LinearLayout topHud = vertical();
    LinearLayout header = new LinearLayout(this);
    header.setGravity(Gravity.CENTER_VERTICAL);
    topHud.addView(header, new LinearLayout.LayoutParams(-1, -2));
    Button back = roundHudButton("‹", "Quay lại", 24, 42, this::leave);
    header.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));

    LinearLayout hud = new LinearLayout(this);
    hud.setGravity(Gravity.CENTER_VERTICAL);
    hud.setPadding(dp(8), dp(5), dp(8), dp(5));
    hud.setBackground(gradient(dark ? 0xe84c3023 : 0xf2fff4de,
        dark ? 0xe84c3023 : 0xe8eed1a2, 0xff9c623b, 18));
    LinearLayout.LayoutParams hudParams = new LinearLayout.LayoutParams(0, -2, 1);
    hudParams.setMargins(dp(6), 0, dp(6), 0);
    header.addView(hud, hudParams);
    View coin = new View(this);
    GradientDrawable coinFace = surface(0xffffd24a, 0);
    coinFace.setShape(GradientDrawable.OVAL);
    coinFace.setStroke(dp(1), 0xffb87a14);
    coin.setBackground(coinFace);
    hud.addView(coin, new LinearLayout.LayoutParams(dp(9), dp(9)));
    goldHud = hudStat(hud, 3, "Vàng", true);
    scoreHud = hudStat(hud, 6, "Điểm tuần", true);
    helpHud = hudStat(hud, 6, "Lượt giúp", false);

    mode = button("Nông Trại ⇄ Vườn Mây", () -> {
      if (busy || pending != null) return;
      if (gameId == null) showModes();
      else open(isSky() ? GardenModels.FARM : GardenModels.SKY);
    });
    mode.setSingleLine(true);
    mode.setTypeface(Typeface.DEFAULT_BOLD);
    mode.setTextSize(11);
    mode.setMinWidth(0);
    mode.setMinimumWidth(0);
    mode.setMinHeight(dp(42));
    mode.setMinimumHeight(dp(42));
    mode.setBackground(hudRipple(woodFace(18)));
    mode.setPadding(dp(9), 0, dp(9), 0);
    header.addView(mode, new LinearLayout.LayoutParams(-2, -2));

    status = text("", 13, true);
    GradientDrawable banner = surface(0xe637251b, 18);
    banner.setStroke(dp(1), 0x66ffd89a);
    status.setBackground(banner);
    status.setTextColor(0xfffff4de);
    status.setPadding(dp(12), dp(6), dp(12), dp(6));
    status.setGravity(Gravity.CENTER);
    status.setVisibility(View.GONE);
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    status.setOnClickListener(view -> {
      if (canRetryLoad()) refresh();
    });
    LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-2, -2);
    statusParams.gravity = Gravity.CENTER_HORIZONTAL;
    statusParams.topMargin = dp(6);
    topHud.addView(status, statusParams);
    return topHud;
  }

  private LinearLayout createBottomOverlay() {
    LinearLayout bottomOverlay = vertical();
    bottomOverlay.setClipChildren(false);
    bottomOverlay.setClipToPadding(false);
    tray = vertical();
    tray.setBackground(gradient(dark ? 0xf24a3020 : 0xf5fff4de,
        dark ? 0xf03a2519 : 0xeeefd3ad, 0xffb98558, 16));
    tray.setElevation(dp(6));
    LinearLayout.LayoutParams trayParams = new LinearLayout.LayoutParams(-1, -2);
    trayParams.bottomMargin = dp(8);
    bottomOverlay.addView(tray, trayParams);

    LinearLayout trayHeader = new LinearLayout(this);
    trayHeader.setGravity(Gravity.CENTER_VERTICAL);
    tray.addView(trayHeader, new LinearLayout.LayoutParams(-1, -2));
    selection = text("", 13, true);
    selection.setPadding(dp(10), dp(6), 0, dp(2));
    selection.setSingleLine(true);
    selection.setEllipsize(TextUtils.TruncateAt.END);
    trayHeader.addView(selection, new LinearLayout.LayoutParams(0, -2, 1));
    closeTray = roundHudButton("✕", "Đóng bảng chọn", 15, 36, this::onClearSelection);
    trayHeader.addView(closeTray, new LinearLayout.LayoutParams(dp(44), dp(44)));

    HorizontalScrollView actions = new HorizontalScrollView(this);
    actions.setFillViewport(true);
    actions.setMinimumHeight(dp(55));
    actions.setHorizontalScrollBarEnabled(false);
    actions.setPadding(dp(6), 0, dp(6), dp(4));
    tray.addView(actions, new LinearLayout.LayoutParams(-1, -2));
    controls = new LinearLayout(this);
    actions.addView(controls, new HorizontalScrollView.LayoutParams(-2, -2));

    menu = new LinearLayout(this);
    menu.setBackground(woodFace(20));
    menu.setElevation(dp(6));
    menu.setPadding(dp(6), dp(5), dp(6), dp(5));
    bottomOverlay.addView(menu, new LinearLayout.LayoutParams(-1, -2));
    shop = dockButton(DockIconDrawable.SHOP, "Cửa hàng", this::showShop);
    inventory = dockButton(DockIconDrawable.INVENTORY, "Kho", this::showInventory);
    orders = dockButton(DockIconDrawable.ORDERS, "Đơn NPC", this::showOrders);
    social = dockButton(DockIconDrawable.SOCIAL, "Bạn bè", this::showSocial);
    settings = dockButton(DockIconDrawable.SETTINGS, "Cài đặt", this::showSettings);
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
    setHudStat(goldHud, "Vàng", gold < 0 ? "—" : Long.toString(gold));
    setHudStat(scoreHud, "Điểm tuần", weeklyScore < 0 ? "★ —" : "★ " + weeklyScore);
    setHudStat(helpHud, "Lượt giúp", assistance == null ? "—"
        : assistance.remaining() + "/" + assistance.dailyCap);
    int count = deliverableOrderCount(snapshot, friendId);
    orderCountBadge.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
    if (count > 0) orderCountBadge.setText(Integer.toString(count));
    orders.setContentDescription(count > 0 ? "Đơn NPC, " + count + " đơn có thể giao" : "Đơn NPC");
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

  @Override public void onChooseSlot() {
    if (snapshot == null || busy || pending != null || snapshot.boardSlots.isEmpty()) return;
    LinearLayout detail = vertical();
    for (GardenModels.Slot slot : snapshot.boardSlots) {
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
      addText(detail, "Phẩm chất · " + slot.pot.qualityLabel, 15, false);
      addText(detail, "Hiệu ứng · " + slot.pot.effectLabel, 15, false);
      if (friendId == null && slot.pot.canUpgrade) {
        long cost = slot.pot.upgradeCostGold;
        actionButton(detail, "Nâng cấp chậu · " + cost + " vàng", gold >= cost,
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
      Button seed = contextButton(name + " × " + item.quantity, available,
          () -> send(command("plant", slot).put("cropId", cropId)));
      seed.setContentDescription("Gieo " + name + ", còn " + item.quantity + " hạt");
      Bitmap crop = cropThumbnails.get(cropId);
      if (crop != null) {
        BitmapDrawable icon = new BitmapDrawable(getResources(), crop);
        float scale = (float) dp(26) / Math.max(crop.getWidth(), crop.getHeight());
        icon.setBounds(0, 0, Math.round(crop.getWidth() * scale),
            Math.round(crop.getHeight() * scale));
        seed.setCompoundDrawablePadding(dp(5));
        seed.setCompoundDrawablesRelative(icon, null, null, null);
      }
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
    boolean empty = true;
    for (GardenModels.Item item : snapshot.inventory) {
      if (item.quantity <= 0) continue;
      LinearLayout row = itemRow(detail, item.id, GardenModels.itemName(item.id), "");
      TextView stock = goldPill("× " + item.quantity);
      stock.setMaxWidth(dp(110));
      row.addView(stock, new LinearLayout.LayoutParams(-2, -2));
      empty = false;
    }
    if (empty) addText(detail, "Kho đang trống.", 16, false);
    showPanel("Kho đồ", detail);
  }

  private void showShop() {
    LinearLayout detail = vertical();
    addText(detail, "Vàng hiện có · " + gold, 16, true);
    if (!snapshot.seedShop.isEmpty()) addText(detail, "Hạt giống", 16, true);
    for (GardenModels.Seed seed : snapshot.seedShop) {
      String itemId = "seed:" + seed.cropId;
      LinearLayout row = itemRow(detail, itemId, seed.name,
          "Có " + snapshot.quantity(itemId) + " hạt");
      Button buy = rowAction(row, "Mua", seed.priceGold + " vàng",
          snapshot.quantity("gold") >= seed.priceGold,
          () -> send(new GardenApiClient.Command("buy_seed", "cropId", seed.cropId)));
      buy.setContentDescription("Mua " + seed.name + ", " + seed.priceGold + " vàng");
    }
    if (isSky()) actionButton(detail, "Tầng mây", true, this::showTiers);
    if (snapshot.seedShop.isEmpty() && !isSky()) {
      addText(detail, "Cửa hàng chưa có hạt giống.", 16, false);
    }
    showPanel("Cửa hàng", detail);
  }

  private void showOrders() {
    LinearLayout detail = vertical();
    if (snapshot.orders.isEmpty()) addText(detail, "Chưa có đơn hàng.", 16, false);
    for (GardenModels.Order order : snapshot.orders) {
      StringBuilder items = new StringBuilder();
      for (GardenModels.OrderItem item : order.items) {
        if (items.length() > 0) items.append('\n');
        items.append(GardenModels.itemName(item.itemId)).append(" × ").append(item.quantity);
      }
      LinearLayout row = itemRow(detail, order.items.isEmpty() ? "" : order.items.get(0).itemId,
          order.name, items.toString());
      Button deliver = rowAction(row, order.fulfilled ? "Đã giao" : "Giao hàng",
          order.rewardGold + " vàng", order.canFulfill && !order.fulfilled,
          () -> send(new GardenApiClient.Command("fulfill-order", "orderId", order.id)));
      deliver.setContentDescription(deliver.getText() + " · " + order.name
          + " · Thưởng " + order.rewardGold + " vàng");
    }
    showPanel("Đơn hàng NPC", detail);
  }

  private LinearLayout itemRow(LinearLayout detail, String itemId, String name, String description) {
    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(dp(8), dp(7), dp(8), dp(7));
    row.setBackground(gradient(dark ? 0xff51392c : 0xfffffbef,
        dark ? 0xff453025 : 0xfff5e3c6, dark ? 0xff78543a : 0xffd8ac78, 14));
    LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
    rowParams.topMargin = dp(7);
    detail.addView(row, rowParams);

    FrameLayout tile = new FrameLayout(this);
    tile.setBackground(surface(dark ? 0xff674930 : 0xffffe8bc, 10));
    tile.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    row.addView(tile, new LinearLayout.LayoutParams(dp(38), dp(38)));
    int separator = itemId.indexOf(':');
    Bitmap thumbnail = cropThumbnails.get(separator < 0 ? itemId : itemId.substring(separator + 1));
    if (thumbnail != null) {
      ImageView image = new ImageView(this);
      image.setScaleType(ImageView.ScaleType.FIT_CENTER);
      image.setPadding(dp(3), dp(3), dp(3), dp(3));
      image.setImageBitmap(thumbnail);
      tile.addView(image, new FrameLayout.LayoutParams(-1, -1));
    } else {
      View emblem = new View(this);
      int kind = DockIconDrawable.INVENTORY;
      switch (itemId) {
        case "animal:egg": kind = DockIconDrawable.EGG; break;
        case "product:vegetable_soup": kind = DockIconDrawable.SOUP; break;
        case "gold": kind = DockIconDrawable.COIN; break;
        default: break;
      }
      emblem.setBackground(new DockIconDrawable(kind, ink, dark ? 0xffffce81 : 0xffa1582b));
      tile.addView(emblem, new FrameLayout.LayoutParams(dp(25), dp(25), Gravity.CENTER));
    }

    LinearLayout copy = vertical();
    LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(0, -2, 1);
    copyParams.setMarginStart(dp(9));
    copyParams.setMarginEnd(dp(7));
    row.addView(copy, copyParams);
    copy.addView(text(name, 15, true));
    if (!description.isEmpty()) {
      TextView subtitle = text(description, 13, false);
      subtitle.setTextColor(dark ? 0xffecd0b2 : 0xff6e4b33);
      copy.addView(subtitle);
    }
    return row;
  }

  private TextView goldPill(String label) {
    TextView pill = text(label, 12, true);
    pill.setTextColor(0xff5e371a);
    pill.setGravity(Gravity.CENTER);
    pill.setPadding(dp(8), dp(3), dp(8), dp(3));
    pill.setBackground(gradient(0xffffedac, 0xffefbf66, 0xffc49149, 12));
    return pill;
  }

  private Button rowAction(LinearLayout row, String label, String price, boolean enabled,
      Runnable handler) {
    LinearLayout trailing = vertical();
    row.addView(trailing, new LinearLayout.LayoutParams(dp(82), -2));
    trailing.addView(goldPill(price), new LinearLayout.LayoutParams(-1, -2));
    Button button = compactButton(label, handler);
    button.setTextSize(13);
    button.setEnabled(enabled);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
    params.topMargin = dp(4);
    trailing.addView(button, params);
    return button;
  }

  private void showTiers() {
    LinearLayout detail = vertical();
    if (snapshot.cloudTiers.isEmpty()) {
      List<Integer> visibleTiers = new ArrayList<>();
      for (GardenModels.Slot slot : snapshot.slots) {
        if (visibleTiers.contains(slot.tier)) continue;
        visibleTiers.add(slot.tier);
        addText(detail, "Tầng mây " + slot.tier, 16, true);
      }
      if (visibleTiers.isEmpty()) addText(detail, "Chưa có tầng mây.", 16, false);
    }
    for (GardenModels.CloudTier tier : snapshot.cloudTiers) {
      addText(detail, tier.name, 17, true);
      if (tier.unlocked) addText(detail, "Đã mở", 15, false);
      else actionButton(detail, "Mở tầng · " + tier.costGold + " vàng", tier.canUnlock,
          () -> send(new GardenApiClient.Command("unlock_tier", "tier", tier.number)));
    }
    showPanel("Tầng mây", detail);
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
    int frame = dp(2.5f);
    GradientDrawable parchment = surface(dark ? 0xff3a2820 : 0xfffff6e2, 23);
    parchment.setStroke(frame, 0xff9c623b);
    card.setBackground(parchment);
    card.setPadding(frame + dp(2), frame + dp(2), frame + dp(2), frame + dp(2));

    LinearLayout header = new LinearLayout(this);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.setPadding(dp(14), dp(3), dp(4), dp(3));
    header.setBackground(gradient(0xffb47447, 0xff854d2b, 0xff754322, 17));
    TextView title = text(heading, 20, true);
    title.setTextColor(0xfffff8e7);
    if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
    header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    Button close = button("✕", panel::dismiss);
    close.setContentDescription("Đóng");
    close.setTextColor(0xfffff8e7);
    close.setTextSize(17);
    close.setTypeface(Typeface.DEFAULT_BOLD);
    GradientDrawable closeFace = gradient(0xff9f6039, 0xff663617, 0xffe2b17c, 0);
    closeFace.setShape(GradientDrawable.OVAL);
    close.setBackground(new InsetDrawable(hudRipple(closeFace), dp(5)));
    close.setPadding(0, 0, 0, 0);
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
    panel.show();
    int availableWidth = viewport.getWidth();
    if (availableWidth <= 0) availableWidth = getResources().getDisplayMetrics().widthPixels;
    window.setLayout(Math.min(dp(480), availableWidth - dp(32)), -2);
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
    button.setTextColor(ink);
    button.setOnClickListener(view -> {
      view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
      handler.run();
    });
    return button;
  }

  private TextView hudStat(LinearLayout row, int gap, String name, boolean flex) {
    TextView stat = text("", 11, true);
    stat.setSingleLine(true);
    stat.setEllipsize(TextUtils.TruncateAt.END);
    stat.setContentDescription(name);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(flex ? 0 : -2, -2, flex ? 1 : 0);
    params.setMarginStart(dp(gap));
    row.addView(stat, params);
    return stat;
  }

  private GradientDrawable woodFace(int radius) {
    return gradient(dark ? 0xf2755035 : 0xf5fff3d4,
        dark ? 0xf04b3020 : 0xf0e9be8b, 0xffb98558, radius);
  }

  private Drawable hudRipple(Drawable face) {
    return new RippleDrawable(ColorStateList.valueOf(dark ? 0x55fff4de : 0x337d4828), face, null);
  }

  private Button roundHudButton(String label, String description, int size, int diameter,
      Runnable handler) {
    Button button = button(label, handler);
    button.setContentDescription(description);
    button.setTypeface(Typeface.DEFAULT_BOLD);
    button.setTextSize(size);
    GradientDrawable face = woodFace(0);
    face.setShape(GradientDrawable.OVAL);
    button.setBackground(new InsetDrawable(hudRipple(face), dp((44 - diameter) / 2f)));
    button.setPadding(0, 0, 0, 0);
    return button;
  }

  private View dockButton(int kind, String label, Runnable handler) {
    LinearLayout button = vertical();
    button.setGravity(Gravity.CENTER);
    button.setMinimumHeight(dp(48));
    button.setBackground(new RippleDrawable(
        ColorStateList.valueOf(dark ? 0x55fff4de : 0x337d4828), null, surface(0xffffffff, 12)));
    button.setContentDescription(label);
    button.setOnClickListener(view -> {
      view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
      handler.run();
    });
    button.setFocusable(true);

    FrameLayout emblem = new FrameLayout(this);
    emblem.setClipChildren(false);
    button.addView(emblem, new LinearLayout.LayoutParams(dp(44), dp(29)));
    View glyph = new View(this);
    glyph.setBackground(new DockIconDrawable(kind, ink, dark ? 0xffffce81 : 0xffa1582b));
    emblem.addView(glyph, new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
    if (kind == DockIconDrawable.ORDERS) {
      orderCountBadge = text("", 10, true);
      orderCountBadge.setTextColor(0xffffffff);
      orderCountBadge.setGravity(Gravity.CENTER);
      orderCountBadge.setSingleLine(true);
      orderCountBadge.setIncludeFontPadding(false);
      orderCountBadge.setMinWidth(dp(16));
      orderCountBadge.setMinHeight(dp(16));
      orderCountBadge.setPadding(dp(3), 0, dp(3), 0);
      orderCountBadge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      GradientDrawable badgeFace = surface(0xffc62828, 12);
      badgeFace.setStroke(dp(1), 0xfffff4de);
      orderCountBadge.setBackground(badgeFace);
      emblem.addView(orderCountBadge, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));
    }

    TextView caption = text(label, 11, true);
    caption.setSingleLine(true);
    caption.setEllipsize(TextUtils.TruncateAt.END);
    caption.setGravity(Gravity.CENTER);
    caption.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    button.addView(caption, new LinearLayout.LayoutParams(-1, -2));
    menu.addView(button, new LinearLayout.LayoutParams(0, -1, 1));
    return button;
  }

  private static void setDockEnabled(View button, boolean enabled) {
    button.setEnabled(enabled);
    button.setAlpha(enabled ? 1f : 0.45f);
  }

  private static final class DockIconDrawable extends Drawable {
    static final int SHOP = 0, INVENTORY = 1, ORDERS = 2, SOCIAL = 3, SETTINGS = 4;
    static final int EGG = 5, SOUP = 6, COIN = 7;
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shape = new Path();
    private final int kind, ink, accent;
    private int alpha = 255;

    DockIconDrawable(int kind, int ink, int accent) {
      this.kind = kind;
      this.ink = ink;
      this.accent = accent;
      stroke.setStyle(Paint.Style.STROKE);
      stroke.setStrokeWidth(1.9f);
      stroke.setStrokeCap(Paint.Cap.ROUND);
      stroke.setStrokeJoin(Paint.Join.ROUND);
    }

    @Override public void draw(Canvas canvas) {
      int checkpoint = canvas.save();
      canvas.translate(getBounds().left, getBounds().top);
      canvas.scale(getBounds().width() / 26f, getBounds().height() / 26f);
      setColor(ink);
      switch (kind) {
        case SHOP:
          canvas.drawRoundRect(4, 10, 22, 23, 2, 2, stroke);
          canvas.drawRoundRect(11, 15, 16, 23, 1, 1, stroke);
          setColor(accent);
          shape.rewind();
          shape.moveTo(3, 10);
          shape.lineTo(6, 4);
          shape.lineTo(20, 4);
          shape.lineTo(23, 10);
          shape.quadTo(21, 14, 18, 11);
          shape.quadTo(15.5f, 14, 13, 11);
          shape.quadTo(10.5f, 14, 8, 11);
          shape.quadTo(5, 14, 3, 10);
          canvas.drawPath(shape, stroke);
          break;
        case INVENTORY:
          canvas.drawRoundRect(3, 6, 23, 22, 3, 3, stroke);
          canvas.drawLine(3, 12, 23, 12, stroke);
          setColor(accent);
          canvas.drawRoundRect(11, 10, 15, 16, 1, 1, stroke);
          break;
        case ORDERS:
          canvas.drawRoundRect(5, 5, 21, 23, 2, 2, stroke);
          canvas.drawRoundRect(9, 3, 17, 8, 1, 1, stroke);
          canvas.drawLine(9, 12, 17, 12, stroke);
          setColor(accent);
          canvas.drawLine(9, 17, 12, 19, stroke);
          canvas.drawLine(12, 19, 17, 15, stroke);
          break;
        case SOCIAL:
          canvas.drawCircle(10, 8, 3.4f, stroke);
          shape.rewind();
          shape.moveTo(3, 21);
          shape.cubicTo(3, 13, 17, 13, 17, 21);
          canvas.drawPath(shape, stroke);
          setColor(accent);
          canvas.drawCircle(19, 10, 2.6f, stroke);
          shape.rewind();
          shape.moveTo(18, 16);
          shape.quadTo(24, 16, 24, 21);
          canvas.drawPath(shape, stroke);
          break;
        case SETTINGS:
          shape.rewind();
          for (int i = 0; i < 32; i++) {
            double angle = (i - 1.5) * Math.PI / 16;
            float radius = i % 4 < 2 ? 10.5f : 8.4f;
            float x = 13 + (float) Math.cos(angle) * radius;
            float y = 13 + (float) Math.sin(angle) * radius;
            if (i == 0) shape.moveTo(x, y);
            else shape.lineTo(x, y);
          }
          shape.close();
          canvas.drawPath(shape, stroke);
          setColor(accent);
          canvas.drawCircle(13, 13, 3.4f, stroke);
          break;
        case EGG:
          shape.rewind();
          shape.moveTo(13, 3);
          shape.cubicTo(17, 3, 21, 11, 21, 16);
          shape.cubicTo(21, 25, 5, 25, 5, 16);
          shape.cubicTo(5, 11, 9, 3, 13, 3);
          shape.close();
          canvas.drawPath(shape, stroke);
          setColor(accent);
          canvas.drawArc(8, 13, 18, 20, 80, 105, false, stroke);
          break;
        case SOUP:
          shape.rewind();
          shape.moveTo(3, 13);
          shape.quadTo(5, 22, 13, 22);
          shape.quadTo(21, 22, 23, 13);
          shape.close();
          canvas.drawPath(shape, stroke);
          setColor(accent);
          canvas.drawLine(10, 9, 12, 5, stroke);
          canvas.drawLine(16, 9, 18, 5, stroke);
          break;
        case COIN:
          setColor(accent);
          canvas.drawCircle(13, 13, 9, stroke);
          canvas.drawCircle(13, 13, 5.8f, stroke);
          canvas.drawLine(13, 11, 13, 15, stroke);
          break;
        default:
          break;
      }
      canvas.restoreToCount(checkpoint);
    }

    private void setColor(int color) {
      stroke.setColor(color);
      stroke.setAlpha(alpha);
    }

    @Override public void setAlpha(int alpha) {
      this.alpha = alpha;
      invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter filter) {
      stroke.setColorFilter(filter);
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
    button.setPadding(dp(10), dp(3), dp(10), dp(3));
    button.setEnabled(enabled);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
    params.setMargins(0, dp(3), dp(5), 0);
    controls.addView(button, params);
    return button;
  }

  private Button compactButton(String label, Runnable handler) {
    return compactButton(label, WOOD, handler);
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

  private Drawable raisedButton(int action) {
    GradientDrawable base = surface(dark ? 0xff2a1b15 : 0xff9c6845, 12);
    GradientDrawable face;
    switch (action) {
      case WATER: face = gradient(0xff50b2f7, 0xff297ec2, 0xff216caa, 12); break;
      case HARVEST: face = gradient(0xffffd24d, 0xffde8d12, 0xffb77a21, 12); break;
      case BUG: face = gradient(0xffff8c5a, 0xffd95829, 0xffb94923, 12); break;
      default: face = gradient(dark ? 0xff765438 : 0xfffff1d1,
          dark ? 0xff573923 : 0xffe9bd88, dark ? 0xffb48c60 : 0xffb98558, 12);
    }
    LayerDrawable layers = new LayerDrawable(new Drawable[] {base, face});
    layers.setLayerInset(1, 0, 0, 0, dp(3));
    return layers;
  }

  private void styleAction(Button button, int action) {
    int[][] states = {{-android.R.attr.state_enabled}, {}};
    int color = ink;
    if (action == WATER || action == BUG) color = 0xffffffff;
    if (action == HARVEST) color = 0xff4a301a;
    int[] colors = {dark ? 0xffcdb49b : 0xff73583f, color};
    button.setTypeface(Typeface.DEFAULT_BOLD);
    if (action == WATER || action == BUG) button.setShadowLayer(dp(1), 0, dp(1), 0x98000000);
    button.setTextColor(new ColorStateList(states, colors));
    StateListDrawable faces = new StateListDrawable();
    faces.addState(states[0], surface(dark ? 0xff473327 : 0xffeedec7, 12));
    faces.addState(states[1], raisedButton(action));
    button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x337d4828), faces, null));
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

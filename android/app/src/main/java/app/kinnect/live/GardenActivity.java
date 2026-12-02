package app.kinnect.live;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class GardenActivity extends Activity implements GardenCanvasView.Listener {
  public static final String EXTRA_GAME_ID = "gameId";
  private static final String EXTRA_VISIT = "visit";
  private static final String EXTRA_FRIEND_NAME = "friendName";
  private static final String EXTRA_MY_ID = "myId";

  private final GardenModels.ServerClock clock = new GardenModels.ServerClock(SystemClock::elapsedRealtime);
  private final Set<String> helpedJobs = new HashSet<>();
  private GardenApiClient api;
  private GardenModels.Snapshot snapshot;
  private GardenModels.Assistance assistance;
  private GardenApiClient.Command pending;
  private String gameId, friendId, friendName, ownUserId, actionOrigin, actionSession;
  private String message = "";
  private boolean busy, dark;
  private long gold = -1, weeklyScore = -1;
  private int scoreRequest;
  private int selectedId, ink, background;
  private LinearLayout controls, menu;
  private TextView title, subtitle, status, goldHud, scoreHud, helpHud, selection;
  private Button mode, shop, inventory, orders, social, settings;
  private ScrollView viewport;
  private GardenCanvasView board;
  private SharedPreferences displaySettings;
  private AlertDialog dialog;
  private Button readyButton;
  private long readyAtMs, lastSeconds = -1;
  private boolean readyAllowed;
  private String readyLabel, selectionLabel;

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
    background = dark ? 0xff30231f : 0xfff8ead7;
    getWindow().setStatusBarColor(background);
    getWindow().setNavigationBarColor(background);
    getWindow().getDecorView().setSystemUiVisibility(dark ? 0
        : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

    displaySettings = getSharedPreferences("garden-display", MODE_PRIVATE);
    LinearLayout root = vertical();
    root.setBackgroundColor(background);
    LinearLayout page = vertical();
    page.setPadding(dp(10), 0, dp(10), dp(4));
    root.addView(page, new LinearLayout.LayoutParams(-1, -1));
    root.setOnApplyWindowInsetsListener((view, insets) -> {
      view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
          insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
      return insets.consumeSystemWindowInsets();
    });
    setContentView(root);

    LinearLayout header = new LinearLayout(this);
    header.setGravity(Gravity.CENTER_VERTICAL);
    page.addView(header);
    Button back = compactButton("‹", this::leave);
    back.setTextSize(22);
    back.setContentDescription("Quay lại");
    header.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
    LinearLayout identity = vertical();
    identity.setPadding(dp(6), 0, dp(4), 0);
    header.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
    title = text("", 19, true);
    title.setAccessibilityHeading(true);
    identity.addView(title);
    subtitle = text("", 12, false);
    subtitle.setSingleLine();
    subtitle.setEllipsize(TextUtils.TruncateAt.END);
    identity.addView(subtitle);
    mode = compactButton("Đổi vườn", this::showModes);
    mode.setPadding(dp(11), 0, dp(11), 0);
    header.addView(mode, new LinearLayout.LayoutParams(-2, -2));

    LinearLayout hud = new LinearLayout(this);
    hud.setPadding(dp(4), dp(5), dp(4), dp(5));
    hud.setBackground(gradient(dark ? 0xff805738 : 0xffc99260,
        dark ? 0xff4c3023 : 0xff9c623b, dark ? 0xff996c49 : 0xff8c5635, 16));
    hud.setElevation(dp(3));
    LinearLayout.LayoutParams hudParams = new LinearLayout.LayoutParams(-1, -2);
    hudParams.setMargins(dp(2), dp(4), dp(2), dp(4));
    page.addView(hud, hudParams);
    goldHud = hudStat(hud);
    scoreHud = hudStat(hud);
    helpHud = hudStat(hud);
    status = text("", 13, false);
    status.setMaxLines(3);
    page.addView(status);
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

    viewport = new ScrollView(this);
    viewport.setFillViewport(true);
    viewport.setBackground(surface(dark ? 0xff503827 : 0xfffff4de, 16));
    viewport.setClipToOutline(true);
    LinearLayout.LayoutParams field = new LinearLayout.LayoutParams(-1, 0, 1);
    field.topMargin = dp(6);
    page.addView(viewport, field);
    board = new GardenCanvasView(this, clock, this);
    board.setReducedMotion(displaySettings.getBoolean("reduceMotion", false));
    viewport.addView(board, new ScrollView.LayoutParams(-1, -2));

    selection = text("", 13, true);
    selection.setPadding(dp(9), dp(6), dp(9), 0);
    selection.setSingleLine();
    selection.setEllipsize(TextUtils.TruncateAt.END);
    LinearLayout tray = vertical();
    tray.setBackground(gradient(dark ? 0xff54392a : 0xfffff4de,
        dark ? 0xff3e2a21 : 0xffefd3ad, dark ? 0xff825a3e : 0xffcfac80, 14));
    LinearLayout.LayoutParams trayParams = new LinearLayout.LayoutParams(-1, -2);
    trayParams.topMargin = dp(6);
    page.addView(tray, trayParams);
    tray.addView(selection);
    HorizontalScrollView actions = new HorizontalScrollView(this);
    actions.setFillViewport(true);
    actions.setMinimumHeight(dp(55));
    actions.setHorizontalScrollBarEnabled(false);
    actions.setPadding(dp(6), 0, dp(6), dp(4));
    tray.addView(actions, new LinearLayout.LayoutParams(-1, -2));
    controls = new LinearLayout(this);
    actions.addView(controls, new HorizontalScrollView.LayoutParams(-2, -2));

    menu = new LinearLayout(this);
    page.addView(menu, new LinearLayout.LayoutParams(-1, -2));
    shop = menuButton("Cửa hàng", this::showShop);
    inventory = menuButton("Kho đồ", this::showInventory);
    orders = menuButton("Đơn NPC", this::showOrders);
    social = menuButton("Bạn bè & BXH", this::showSocial);
    settings = menuButton("Cài đặt", this::showSettings);

    String initial = saved == null ? getIntent().getStringExtra(EXTRA_GAME_ID)
        : saved.getString(EXTRA_GAME_ID);
    String visit = saved == null ? getIntent().getStringExtra(EXTRA_VISIT) : saved.getString(EXTRA_VISIT);
    if (GardenModels.supports(initial)) open(initial, visit, saved == null ? null : saved.getString(EXTRA_FRIEND_NAME));
    else render();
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
    busy = true;
    message = "Đang tải khu vườn…";
    render();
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
    if (gone()) return;
    busy = false;
    boolean disabled = GardenApiClient.DISABLED_MESSAGE.equals(error);
    boolean inaccessible = !disabled && friendId != null && (status == 403 || status == 404);
    message = inaccessible ? GardenModels.VISIT_ERROR : error == null ? "" : error;
    if (data != null) accept(data);
    else if (disabled || inaccessible || status == -1 || status == 401) snapshot = null;
    if (disabled || status == -1 || status == 401) {
      assistance = null;
      ownUserId = null;
      gold = weeklyScore = -1;
      scoreRequest++;
    }
    if (disabled) pending = null;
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
    boolean sky = isSky();
    int accent = sky ? (dark ? 0xffd3c3ff : 0xff544487) : (dark ? 0xffb5e5c4 : 0xff32644a);
    title.setText(gameId == null ? "Trò chơi" : GardenModels.title(gameId));
    title.setTextColor(accent);
    mode.setEnabled(!busy && pending == null);
    subtitle.setText(gameId == null ? "Chọn khu vườn"
        : friendId == null ? "Vườn của bạn" : "Vườn của " + friendName);
    status.setText(message);
    status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    board.setEnabled(snapshot != null && !busy && pending == null);
    board.show(snapshot, selectedId);
    updateHud();
    boolean own = snapshot != null && friendId == null && !busy && pending == null;
    shop.setEnabled(own);
    inventory.setEnabled(own);
    orders.setEnabled(own);
    social.setEnabled(own);
    settings.setEnabled(!busy && pending == null);
    renderSelection();
  }

  private void updateHud() {
    goldHud.setText("Vàng\n" + (gold < 0 ? "—" : Long.toString(gold)));
    scoreHud.setText("Điểm tuần\n" + (weeklyScore < 0 ? "—" : Long.toString(weeklyScore)));
    helpHud.setText("Lượt giúp\n" + (assistance == null ? "—"
        : assistance.remaining() + "/" + assistance.dailyCap));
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
    GardenModels.Slot slot = selectedSlot();
    if (slot == null) {
      selection.setText(isSky() ? "Chạm để chọn chậu" : "Chạm để chọn ô");
      if (snapshot != null && !snapshot.boardSlots.isEmpty()) {
        contextButton(isSky() ? "Danh sách chậu" : "Danh sách ô", !busy, this::onChooseSlot);
      }
      if (friendId != null) contextButton("Về vườn của bạn", !busy, () -> open(gameId));
      if (snapshot == null && gameId != null) contextButton("Tải lại", !busy, this::refresh);
      return;
    }
    selectionLabel = (isSky() ? "Tầng " + slot.tier + " · " : "")
        + slot.label(isSky()) + " · " + slot.displayName();
    selection.setText(selectionLabel);
    if (slot.isCrop()) cropControls(slot);
    else stationControls(slot);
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
    List<GardenModels.Slot> slots = snapshot.boardSlots;
    String[] labels = new String[slots.size()];
    for (int i = 0; i < slots.size(); i++) {
      GardenModels.Slot slot = slots.get(i);
      String label = (isSky() ? "Tầng mây " + slot.tier + " · " : "")
          + slot.label(isSky()) + " · " + slot.displayName();
      if (slot.job != null) {
        label += clock.remainingMs(slot.job.readyAtMs) == 0
            ? (slot.isCrop() ? " · Đã chín" : " · Đã xong")
            : (slot.isCrop() ? " · Đang lớn" : " · Đang thực hiện");
      }
      labels[i] = label;
    }
    dismissDialog();
    dialog = new AlertDialog.Builder(this, dialogTheme()).setTitle(isSky() ? "Chọn chậu" : "Chọn ô")
        .setItems(labels, (choice, index) -> {
          GardenModels.Slot slot = slots.get(index);
          board.reveal(slot.id);
          onSlot(slot);
        })
        .setNegativeButton("Đóng", null).show();
  }

  @Override public void onSlot(GardenModels.Slot slot) {
    if (busy || pending != null || snapshot == null || !snapshot.boardSlots.contains(slot)) return;
    selectedId = slot.id;
    board.select(selectedId);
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
      Bitmap crop = board.cropArt(cropId);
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
        contextButton(own ? "Tưới nước" : "Tưới hộ", available, () -> {
          if (own) send(jobCommand("water", slot));
          else help("water_friend", slot);
        });
      }
      if (isSky() && job.hasBug) {
        contextButton(own ? "Bắt bọ" : "Bắt bọ hộ", available, () -> onBug(slot));
      }
      if (own || snapshot.allowFriendHelpHarvest && job.wateredAtMs != null) {
        readyAllowed = available && job.wateredAtMs != null;
        readyButton = contextButton(own ? "Thu hoạch" : "Thu hoạch hộ", false, () -> {
          if (own) send(jobCommand("harvest", slot));
          else help("harvest_friend", slot);
        });
      }
    }
    if (job != null || slot.pot != null) {
      contextButton("Chi tiết", !busy, () -> showSlotDetails(slot));
    }
    if (!own) contextButton("Về vườn", !busy, () -> open(gameId));
  }

  private void stationControls(GardenModels.Slot slot) {
    boolean animal = "animal".equals(slot.kind);
    if (slot.job == null) {
      contextButton(animal ? "Cho ăn" : "Chế biến", !busy && snapshot.hasInputs(slot.inputs),
          () -> send(command(animal ? "feed_animal" : "start_craft", slot)));
    } else {
      readyAllowed = !busy;
      readyButton = contextButton(animal ? "Thu trứng" : "Nhận thành phẩm", false,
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
      addText(detail, GardenModels.itemName(item.id) + " × " + item.quantity, 16, false);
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
      actionButton(detail, "Mua " + seed.name + " · " + seed.priceGold + " vàng",
          snapshot.quantity("gold") >= seed.priceGold,
          () -> send(new GardenApiClient.Command("buy_seed", "cropId", seed.cropId)));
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
      addText(detail, order.name, 17, true);
      for (GardenModels.OrderItem item : order.items) {
        addText(detail, GardenModels.itemName(item.itemId) + " × " + item.quantity, 15, false);
      }
      addText(detail, "Thưởng " + order.rewardGold + " vàng", 15, false);
      actionButton(detail, order.fulfilled ? "Đã giao" : "Giao hàng", order.canFulfill,
          () -> send(new GardenApiClient.Command("fulfill-order", "orderId", order.id)));
    }
    showPanel("Đơn hàng NPC", detail);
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
    message = label;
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
    message = error == null ? success : error;
    if (status == -1 || status == 401) {
      loaded(null, error, status);
      return false;
    }
    render();
    return error == null;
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
          if (retry) refreshQuota(() -> reloadAfterHelp(command.successMessage()));
          else reloadAfterHelp(command.successMessage());
          return;
        }
        if (retry) {
          board.actionFeedback(slotId, action, rewardLabel(action, beforeGold, data));
          refresh();
          return;
        }
        accept(data);
        message = command.successMessage();
        render();
        board.actionFeedback(slotId, action, rewardLabel(action, beforeGold, data));
        if ("harvest".equals(action)) requestWeeklyScore();
        return;
      } else {
        pending = status == 0 || status >= 500 || (status >= 200 && status < 300) ? command : null;
        message = error;
        if (helping && status == 404) {
          snapshot = null;
          message = GardenModels.VISIT_ERROR;
        } else if (helping && (status == 403 || status == 409 || status == 429)) {
          busy = true;
          refreshQuota(() -> reloadAfterHelp(error));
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

  private void reloadAfterHelp(String notice) {
    api.friend(friendId, (latest, error, status) ->
        loaded(latest, error == null ? notice : error, status));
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
    detail.setPadding(dp(20), dp(8), dp(20), dp(12));
    detail.setBackgroundColor(background);
    ScrollView scroll = new ScrollView(this);
    scroll.addView(detail);
    dialog = new AlertDialog.Builder(this, dialogTheme()).setTitle(heading).setView(scroll)
        .setNegativeButton("Đóng", null).create();
    dialog.setOnDismissListener(closed -> {
      if (dialog == closed) {
        dialog = null;
      }
    });
    dialog.show();
  }

  private int dialogTheme() {
    return dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert;
  }

  private void dismissDialog() {
    AlertDialog current = dialog;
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
    button.setOnClickListener(view -> handler.run());
    return button;
  }

  private TextView hudStat(LinearLayout row) {
    TextView stat = text("", 13, true);
    stat.setGravity(Gravity.CENTER);
    stat.setPadding(dp(3), dp(4), dp(3), dp(4));
    stat.setBackground(gradient(dark ? 0xff67482f : 0xfffff3d7,
        dark ? 0xff503624 : 0xfff1d5a6, dark ? 0xff9f7652 : 0xffb28356, 12));
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, 1);
    params.setMargins(dp(2), 0, dp(2), 0);
    row.addView(stat, params);
    return stat;
  }

  private Button menuButton(String label, Runnable handler) {
    Button button = compactButton(label, handler);
    button.setTextSize(12);
    button.setMaxLines(2);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, 1);
    params.setMargins(dp(2), dp(4), dp(2), 0);
    menu.addView(button, params);
    return button;
  }

  private Button contextButton(String label, boolean enabled, Runnable handler) {
    Button button = compactButton(label, handler);
    button.setPadding(dp(10), dp(3), dp(10), dp(3));
    button.setEnabled(enabled);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
    params.setMargins(0, dp(3), dp(5), 0);
    controls.addView(button, params);
    return button;
  }

  private Button compactButton(String label, Runnable handler) {
    Button button = button(label, handler);
    button.setMinWidth(0);
    button.setMinimumWidth(0);
    button.setMinimumHeight(dp(48));
    button.setPadding(dp(3), dp(3), dp(3), dp(3));
    styleAction(button);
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

  private Drawable raisedButton() {
    GradientDrawable base = surface(dark ? 0xff2a1b15 : 0xff9c6845, 12);
    GradientDrawable face = gradient(dark ? 0xff765438 : 0xfffff1d1,
        dark ? 0xff573923 : 0xffe9bd88, dark ? 0xffb48c60 : 0xffb98558, 12);
    LayerDrawable layers = new LayerDrawable(new Drawable[] {base, face});
    layers.setLayerInset(1, 0, 0, 0, dp(3));
    return layers;
  }

  private void styleAction(Button button) {
    int[][] states = {{-android.R.attr.state_enabled}, {}};
    int[] colors = {dark ? 0xffcdb49b : 0xff73583f, ink};
    button.setTextColor(new ColorStateList(states, colors));
    StateListDrawable faces = new StateListDrawable();
    faces.addState(states[0], surface(dark ? 0xff473327 : 0xffeedec7, 12));
    faces.addState(states[1], raisedButton());
    button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x337d4828), faces, null));
  }

  private Button actionButton(LinearLayout parent, String label, boolean enabled, Runnable handler) {
    Button button = button(label, handler);
    styleAction(button);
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

package app.kinnect.live;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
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
  private String gameId, friendId, friendName, actionOrigin, actionSession;
  private String message = "";
  private boolean busy, dark;
  private int selectedId, ink, background, card, accent;
  private LinearLayout controls;
  private TextView title, subtitle, status;
  private Button farmMode, skyMode;
  private GardenCanvasView board;
  private AlertDialog dialog;
  private Button readyButton;
  private TextView readyText;
  private long readyAtMs, lastSeconds = -1;
  private boolean readyAllowed;
  private String readyLabel;

  public static Intent intent(Context context, String gameId, String myId) {
    return new Intent(context, GardenActivity.class).putExtra(EXTRA_GAME_ID, gameId)
        .putExtra(EXTRA_MY_ID, myId);
  }

  static Intent visitIntent(Context context, GardenModels.VisitLink link, String myId) {
    return intent(context, link.gameId, myId).putExtra(EXTRA_VISIT, link.userId);
  }

  @Override protected void onCreate(Bundle saved) {
    dark = WebTheme.isDark(this);
    super.onCreate(saved);
    NativeApi.shared.initialize(this, ServerConfig.DEFAULT_ORIGIN);
    ink = dark ? 0xffedf2fa : 0xff1e2932;
    background = dark ? 0xff172126 : 0xfff6f8f5;
    card = dark ? 0xff27343d : 0xffffffff;
    getWindow().setStatusBarColor(background);
    getWindow().setNavigationBarColor(background);
    getWindow().getDecorView().setSystemUiVisibility(dark ? 0
        : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.setBackgroundColor(background);
    LinearLayout page = vertical();
    page.setPadding(dp(16), dp(12), dp(16), dp(20));
    scroll.addView(page);
    scroll.setOnApplyWindowInsetsListener((view, insets) -> {
      view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
          insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
      return insets.consumeSystemWindowInsets();
    });
    setContentView(scroll);

    LinearLayout header = new LinearLayout(this);
    page.addView(header);
    Button back = button("‹", this::leave);
    back.setContentDescription("Quay lại");
    header.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
    title = text("", 25, true);
    title.setPadding(dp(10), dp(4), 0, dp(8));
    title.setAccessibilityHeading(true);
    header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

    LinearLayout modeRow = new LinearLayout(this);
    page.addView(modeRow);
    farmMode = button(GardenModels.title(GardenModels.FARM), () -> open(GardenModels.FARM));
    skyMode = button(GardenModels.title(GardenModels.SKY), () -> open(GardenModels.SKY));
    modeRow.addView(farmMode, new LinearLayout.LayoutParams(0, -2, 1));
    modeRow.addView(skyMode, new LinearLayout.LayoutParams(0, -2, 1));
    subtitle = addText(page, "", 16, true);
    status = addText(page, "", 14, false);
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    board = new GardenCanvasView(this, clock, this);
    page.addView(board, new LinearLayout.LayoutParams(-1, -2));
    controls = vertical();
    page.addView(controls, new LinearLayout.LayoutParams(-1, -2));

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
    snapshot = null;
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
      if (own != null) assistance = own.assistance;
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
    if (disabled || status == -1 || status == 401) assistance = null;
    if (disabled) pending = null;
    render();
  }

  private void accept(GardenModels.Snapshot data) {
    if (snapshot != null && (data.revision < snapshot.revision
        || (data.revision == snapshot.revision && data.serverNowMs < snapshot.serverNowMs))) return;
    snapshot = data;
    if (data.assistance != null) assistance = data.assistance;
    clock.sync(data.serverNowMs);
  }

  private void render() {
    boolean sky = isSky();
    accent = sky ? (dark ? 0xffd3c3ff : 0xff544487) : (dark ? 0xffb5e5c4 : 0xff32644a);
    title.setText(gameId == null ? "Trò chơi" : GardenModels.title(gameId));
    styleMode(farmMode, GardenModels.FARM);
    styleMode(skyMode, GardenModels.SKY);
    subtitle.setText(gameId == null ? "Chọn khu vườn"
        : friendId == null ? "Vườn của bạn" : "Vườn của " + friendName);
    status.setText(message);
    status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    board.setVisibility(snapshot == null ? View.GONE : View.VISIBLE);
    board.setEnabled(!busy && pending == null);
    board.show(snapshot, selectedId);

    controls.removeAllViews();
    if (gameId == null) return;
    if (assistance != null) addText(controls, assistance.label(), 14, false);
    if (pending != null) {
      actionButton(controls, "Thử lại thao tác", !busy, () -> send(pending));
      actionButton(controls, "Đồng bộ lại", !busy, () -> {
        pending = null;
        refresh();
      });
      return;
    }
    if (snapshot != null && friendId == null) {
      actionButton(controls, "Kho đồ", !busy, this::showInventory);
      if (sky) actionButton(controls, "Tầng mây", !busy, this::showTiers);
      else actionButton(controls, "Đơn hàng NPC", !busy, this::showOrders);
      actionButton(controls, "Bạn bè", !busy, this::loadFriends);
      if (snapshot.privacy != null) {
        actionButton(controls, "Quyền riêng tư vườn", !busy, this::showPrivacy);
      }
      boolean canInvite = snapshot.privacy == null || snapshot.privacy.allowFriendVisit;
      actionButton(controls, "Mời qua Chat", !busy && canInvite, this::showInvite);
      if (!canInvite) addText(controls, "Bật quyền ghé vườn để gửi lời mời.", 14, false);
      actionButton(controls, "Chia sẻ lên Feed", !busy, this::showShare);
      actionButton(controls, "Xếp hạng tuần", !busy, this::loadRanking);
    }
    if (friendId != null) actionButton(controls, "Về vườn của bạn", !busy, () -> open(gameId));
    actionButton(controls, "Tải lại", !busy, this::refresh);
  }

  private void styleMode(Button mode, String id) {
    boolean selected = id.equals(gameId);
    mode.setSelected(selected);
    mode.setTextColor(selected ? accent : ink);
    mode.setBackgroundTintList(ColorStateList.valueOf(selected
        ? (dark ? 0xff364950 : 0xffe5eee4) : card));
    mode.setEnabled(!busy && pending == null);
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
        .setItems(labels, (choice, index) -> onSlot(slots.get(index)))
        .setNegativeButton("Đóng", null).show();
  }

  @Override public void onSlot(GardenModels.Slot slot) {
    if (busy || pending != null || snapshot == null || !snapshot.boardSlots.contains(slot)) return;
    selectedId = slot.id;
    board.select(selectedId);
    LinearLayout detail = vertical();
    addText(detail, slot.displayName(), 17, true);
    if (slot.pot != null) {
      addText(detail, "Phẩm chất · " + slot.pot.qualityLabel, 15, false);
      addText(detail, "Hiệu ứng · " + slot.pot.effectLabel, 15, false);
    }
    showPanel(slot.label(isSky()), detail);
    if (slot.isCrop()) cropControls(detail, slot);
    else stationControls(detail, slot);
    onTick();
  }

  private void cropControls(LinearLayout detail, GardenModels.Slot slot) {
    GardenModels.Job job = slot.job;
    boolean own = friendId == null;
    if (job == null && own) {
      boolean hasSeed = false;
      for (GardenModels.Item item : snapshot.inventory) {
        if (!item.id.startsWith("seed:") || item.quantity <= 0) continue;
        hasSeed = true;
        String cropId = item.id.substring(5);
        actionButton(detail, "Trồng " + GardenModels.cropName(cropId), true,
            () -> send(command("plant", slot).put("cropId", cropId)));
      }
      if (!hasSeed) addText(detail, "Kho đã hết hạt giống.", 15, false);
    }
    if (job != null) {
      addText(detail, job.wateredAtMs == null ? "Cần tưới nước" : "Đã tưới", 15, false);
      if (job.hasBug) addText(detail, "Có bọ", 15, false);
      if (job.bugCaught) addText(detail, "Đã bắt bọ", 15, false);
      setDeadline(detail, job.readyAtMs, "Đã chín");
      if (own) {
        if (job.wateredAtMs == null) {
          actionButton(detail, "Tưới nước", true, () -> send(jobCommand("water", slot)));
        }
        if (isSky() && job.hasBug) {
          actionButton(detail, "Bắt bọ", true, () -> send(jobCommand("catch-bug", slot)));
        }
        readyAllowed = job.wateredAtMs != null;
        readyButton = actionButton(detail, "Thu hoạch", false, () -> send(jobCommand("harvest", slot)));
      } else {
        if (assistance != null) addText(detail, assistance.label(), 14, false);
        boolean alreadyHelped = helpedJobs.contains(friendId + "/" + job.id);
        boolean canHelp = !alreadyHelped && (assistance == null || assistance.remaining() > 0);
        if (alreadyHelped) addText(detail, "Bạn đã giúp cây này.", 15, false);
        if (job.wateredAtMs == null) {
          actionButton(detail, "Tưới hộ", canHelp, () -> help("water_friend", slot));
        }
        if (isSky() && job.hasBug) {
          actionButton(detail, "Bắt bọ hộ", canHelp, () -> help("catch_bug_friend", slot));
        }
        if (snapshot.allowFriendHelpHarvest && job.wateredAtMs != null) {
          addText(detail, "Nông sản sẽ vào kho của chủ vườn.", 15, false);
          readyAllowed = canHelp;
          readyButton = actionButton(detail, "Thu hoạch hộ", false, () -> help("harvest_friend", slot));
        }
      }
    }
    if (own && slot.pot != null && slot.pot.canUpgrade) {
      long cost = slot.pot.upgradeCostGold;
      actionButton(detail, "Nâng cấp chậu · " + cost + " vàng", snapshot.quantity("gold") >= cost,
          () -> send(command("upgrade-pot", slot)));
    }
  }

  private void stationControls(LinearLayout detail, GardenModels.Slot slot) {
    boolean animal = "animal".equals(slot.kind);
    listItems(detail, "Cần", slot.inputs);
    listItems(detail, "Nhận", slot.outputs);
    if (slot.job == null) {
      actionButton(detail, animal ? "Cho ăn" : "Bắt đầu chế biến", snapshot.hasInputs(slot.inputs),
          () -> send(command(animal ? "feed_animal" : "start_craft", slot)));
      return;
    }
    setDeadline(detail, slot.job.readyAtMs, "Đã xong");
    readyAllowed = true;
    readyButton = actionButton(detail, animal ? "Thu trứng" : "Nhận thành phẩm", false,
        () -> send(jobCommand(animal ? "collect_animal" : "collect_craft", slot)));
  }

  private void setDeadline(LinearLayout detail, long deadline, String finished) {
    readyAtMs = deadline;
    readyLabel = finished;
    readyText = addText(detail, "", 15, true);
  }

  @Override public void onTick() {
    if (readyText == null) return;
    long ms = clock.remainingMs(readyAtMs);
    long seconds = ms / 1000 + (ms % 1000 == 0 ? 0 : 1);
    if (seconds == lastSeconds) return;
    lastSeconds = seconds;
    readyText.setText(seconds == 0 ? readyLabel : "Còn " + GardenCanvasView.timeLabel(seconds));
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
    if (!snapshot.seedShop.isEmpty()) addText(detail, "Hạt giống", 17, true);
    for (GardenModels.Seed seed : snapshot.seedShop) {
      actionButton(detail, "Mua " + seed.name + " · " + seed.priceGold + " vàng",
          snapshot.quantity("gold") >= seed.priceGold,
          () -> send(new GardenApiClient.Command("buy_seed", "cropId", seed.cropId)));
    }
    showPanel("Kho đồ", detail);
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

  private void loadFriends() {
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
    startLoading("Đang tải bảng xếp hạng…");
    api.leaderboard((rankings, error, status) -> {
      if (!finishLoading(error, status)) return;
      LinearLayout detail = vertical();
      if (rankings.isEmpty()) addText(detail, "Chưa có điểm trong tuần này.", 16, false);
      String myId = getIntent().getStringExtra(EXTRA_MY_ID);
      if (snapshot != null && !snapshot.userId.isEmpty()) myId = snapshot.userId;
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
    if (status == -1 || status == 401) snapshot = null;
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
      helpedJobs.clear();
      refresh();
      return;
    }
    actionOrigin = origin;
    actionSession = session;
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
          busy = true;
          if (retry) refreshQuota(() -> reloadAfterHelp(command.successMessage()));
          else reloadAfterHelp(command.successMessage());
          return;
        }
        if (retry) {
          refresh();
          return;
        }
        accept(data);
        message = command.successMessage();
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
        if (status == -1 || status == 401) snapshot = null;
      }
      render();
    });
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
        clearDeadline();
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
    clearDeadline();
    if (current != null) current.dismiss();
  }

  private void clearDeadline() {
    readyText = null;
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

  private Button actionButton(LinearLayout parent, String label, boolean enabled, Runnable handler) {
    Button button = button(label, handler);
    GradientDrawable surface = new GradientDrawable();
    surface.setColor(card);
    surface.setCornerRadius(dp(12));
    button.setBackground(surface);
    int[][] states = {{-android.R.attr.state_enabled}, {}};
    int[] colors = {dark ? 0xffa0abb6 : 0xff636c72, accent};
    button.setTextColor(new ColorStateList(states, colors));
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

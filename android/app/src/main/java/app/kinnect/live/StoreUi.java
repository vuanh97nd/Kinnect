package app.kinnect.live;

import android.app.*;

import android.content.*;

import android.graphics.*;

import android.graphics.drawable.*;

import android.view.*;

import android.widget.*;

import org.json.*;

import java.util.*;

public final class StoreUi implements StoreBilling.Events {

  private final Activity activity;

  private final ViewGroup container;

  private final ViewGroup headerActionContainer;

  private final Runnable onStyleChanged;

  private final CommerceUi ui;

  private final StoreBilling billing;

  private final Map<String, String> prices = new HashMap<>();

  private final ArrayDeque<String[]> receiptQueue = new ArrayDeque<>();

  private JSONObject catalog;

  private LinearLayout body;

  private String selectedTab = "style";

  private boolean busy;

  private boolean closed;

  private JSONObject previewPackage;

  static class SquareFrameLayout extends FrameLayout {

    public SquareFrameLayout(Context context) {
      super(context);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {

      super.onMeasure(widthMeasureSpec, widthMeasureSpec);

    }

  }

  public StoreUi(Activity activity, ViewGroup container, ViewGroup headerActionContainer, Runnable onStyleChanged) {
    this(activity, container, headerActionContainer, onStyleChanged, true);
  }

  StoreUi(Activity activity, ViewGroup container, ViewGroup headerActionContainer, Runnable onStyleChanged,
      boolean autoLoad) {
    this.activity = activity;
    this.container = container;
    this.headerActionContainer = headerActionContainer;
    this.onStyleChanged = onStyleChanged;
    this.ui = new CommerceUi(activity);
    this.billing = StoreBilling.create(activity);
    NativeApi.shared.initialize(activity, ServerConfig.DEFAULT_ORIGIN);
    if (autoLoad) {
      JSONObject cached = NativeApi.shared.cachedGet("/api/store");
      if (cached != null) {
        catalog = cached;
        draw();
      } else {
        renderLoading();
      }
      load(true);
    }
  }

  void setCatalogAndTab(JSONObject nextCatalog, String nextTab) {
    this.catalog = nextCatalog;
    if (nextTab != null && !nextTab.isEmpty()) {
      this.selectedTab = nextTab;
    }
  }

  String currentTab() {
    return selectedTab;
  }

  JSONObject currentCatalog() {
    return catalog;
  }

  void selectTabInternal(String key) {
    selectTab(key);
  }

  void showPlanInternal(JSONObject p) {
    showPlan(p);
  }

  void reloadInternal(boolean connect) {
    load(connect);
  }

  private int dp(int value) {

    return Math.round(value * activity.getResources().getDisplayMetrics().density * WebDesign.UI_SCALE);

  }

  private String tr(String s) {

    return I18n.t(s);

  }

  private int variant() {

    return WebTheme.isDark(activity) ? 1 : 0;

  }

  private GradientDrawable round(int color, int radius) {

    GradientDrawable d = new GradientDrawable();

    d.setColor(color);

    d.setCornerRadius(dp(radius));

    return d;

  }

  private GradientDrawable gradient(int a, int b, int radius) {

    GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] { a, b });

    g.setCornerRadius(dp(radius));

    return g;

  }

  private boolean owns(String id) {

    JSONArray owned = catalog == null ? null : catalog.optJSONArray("owned");

    if (owned != null) {

      for (int i = 0; i < owned.length(); i++) {

        if (id.equals(owned.optString(i)))
          return true;

      }

    }

    return false;

  }

  private boolean ownsPackage(String id) {

    JSONArray all = catalog == null ? null : catalog.optJSONArray("ownedPackages");

    if (all != null) {

      for (int i = 0; i < all.length(); i++) {

        if (id.equals(all.optString(i)))
          return true;

      }

    }

    return false;

  }

  private boolean isEquipped(JSONObject p) {

    if (catalog == null)
      return false;

    String id = p.optString("id"), kind = p.optString("kind");

    if (kind.equals("style"))
      return id.equals(catalog.optString("appearance"));

    if (kind.equals("live") && !id.equals("live_game_30")) {

      String liveDeco = catalog.isNull("liveDecoration") ? "" : catalog.optString("liveDecoration");

      if (liveDeco.isEmpty())
        liveDeco = catalog.isNull("liveTheme") ? "" : catalog.optString("liveTheme");

      return id.equals(liveDeco);

    }

    if (kind.equals("member"))
      return id.equals(catalog.optString("membership"));

    return false;

  }

  private String amount(long n) {

    return java.text.NumberFormat.getIntegerInstance(new Locale("vi", "VN")).format(n);

  }

  private String balanceText() {

    if (catalog == null)
      return "";

    return CoinBalanceCard
        .display(catalog.optLong("purchasedCoins") + catalog.optLong("giftedCoins", catalog.optLong("trialCoins")));

  }

  void renderLoading() {
    if (container == null)
      return;
    container.removeAllViews();
    container.addView(UiMotion.storeSkeleton(activity), new LinearLayout.LayoutParams(-1, -2));
  }

  private void load(boolean connect) {

    NativeApi.shared.call("GET", "/api/store", null, (data, error, status) -> {

      if (closed || activity.isFinishing() || activity.isDestroyed())
        return;

      if (error != null) {

        if (catalog == null) {

          message(tr("Chưa tải được cửa hàng. Hãy thử lại."));

          if (container != null) {

            container.removeAllViews();

            LinearLayout errBox = ui.col();

            errBox.addView(ui.text(tr("Chưa tải được cửa hàng."), 15, ui.ink, true));

            ui.add(errBox, ui.action(tr("Thử lại"), "refresh_cw", () -> load(true)), 12);

            container.addView(errBox);

          }

        }

        return;

      }

      catalog = data;

      draw();

    });

  }

  private void selectTab(String key) {

    selectedTab = key;

    draw();

  }

  private void storeMenu() {

    new Sheet(activity).setTitle(tr("Cửa hàng")).setItemIcons(new String[] { "rotate_ccw", "palette", "info" })
        .setItems(

            new String[] { tr("Khôi phục giao dịch"), tr("Phong cách mặc định"), tr("Thông tin") },

            (d, n) -> {

              if (n == 0) {

                billing.restore();

                load(false);

              } else if (n == 1) {

                apply("");

              } else {

                new Sheet(activity).setTitle(tr("Cửa hàng"))

                    .setMessage(tr(
                        "Quyền lợi gắn với tài khoản Kinnect. Xem thử không thay đổi hồ sơ. Giá thanh toán chỉ hiển thị khi Google Play sẵn sàng."))

                    .setPositiveButton(tr("Đóng"), null).show();

              }

            }

        ).show();

  }

  private LinearLayout walletChip() {

    LinearLayout chip = ui.row();

    chip.setGravity(Gravity.CENTER_VERTICAL);

    int raw48 = ui.dpRaw(48);

    chip.setMinimumHeight(raw48);

    chip.setMinimumWidth(raw48);

    chip.setPadding(ui.dp(9), 0, ui.dp(9), 0);

    chip.setBackground(ui.round(ui.soft, 99));

    ImageView icon = new ImageView(activity);

    icon.setImageDrawable(ui.glyph("wallet", ui.purpleText, 16));

    chip.addView(icon, new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)));

    TextView amt = KinnectText.tabular(ui.text(balanceText(), 13, ui.purpleText, true));

    amt.setPadding(ui.dp(6), 0, 0, 0);

    amt.setSingleLine(true);

    chip.addView(amt);

    chip.setContentDescription(I18n.t("Mở ví"));

    chip.setOnClickListener(v -> activity.startActivity(new Intent(activity, WalletActivity.class)));
    UiMotion.attachTactile(chip);

    return chip;

  }

  private View storeHeroBanner() {

    LinearLayout banner = ui.col();

    banner.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(16));

    GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
        new int[] { 0xff3b1e6d, 0xff1e1338 });

    bg.setCornerRadius(ui.dp(20));

    banner.setBackground(bg);

    LinearLayout topRow = ui.row();

    topRow.setGravity(Gravity.CENTER_VERTICAL);

    LinearLayout tag = ui.row();

    tag.setGravity(Gravity.CENTER_VERTICAL);

    ImageView tagIcon = new ImageView(activity);

    tagIcon.setImageDrawable(ui.glyph("store", 0xffe9d5ff, 14));

    tag.addView(tagIcon, new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14)));

    TextView tagText = ui.text("KINNECT SHOP", 11, 0xffe9d5ff, true);

    tagText.setLetterSpacing(0.12f);

    tagText.setPadding(ui.dp(6), 0, 0, 0);

    tag.addView(tagText);

    topRow.addView(tag, new LinearLayout.LayoutParams(0, -2, 1));

    LinearLayout pill = ui.row();

    pill.setGravity(Gravity.CENTER_VERTICAL);

    pill.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));

    pill.setBackground(ui.round(0x2effffff, 99));

    ImageView spark = new ImageView(activity);

    spark.setImageDrawable(ui.glyph("sparkles", Color.WHITE, 12));

    pill.addView(spark, new LinearLayout.LayoutParams(ui.dp(12), ui.dp(12)));

    TextView pillText = ui.text(tr("Xem thử miễn phí"), 11, Color.WHITE, true);

    pillText.setPadding(ui.dp(4), 0, 0, 0);

    pill.addView(pillText);

    topRow.addView(pill);

    banner.addView(topRow);

    TextView title = ui.text("Thêm sắc màu.\nThêm chất riêng.", 19, Color.WHITE, true);

    title.setPadding(0, ui.dp(10), 0, 0);

    title.setLineSpacing(ui.dp(2), 1f);

    banner.addView(title);

    return banner;

  }

  private View interactivePreviewBanner(JSONObject p) {

    JSONArray colors = p.optJSONArray("colors");

    int first = 0xff7c3aed, last = 0xffc026d3;

    if (colors != null && colors.length() >= 2) {

      try {

        first = Color.parseColor(colors.getString(0));

        last = Color.parseColor(colors.getString(1));

      } catch (Exception ignored) {
      }

    }

    LinearLayout banner = ui.col();

    banner.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));

    GradientDrawable bg = new GradientDrawable();

    bg.setColor(0xff1a102e);

    bg.setStroke(ui.dp(2), (first & 0x00ffffff) | 0x80000000);

    bg.setCornerRadius(ui.dp(18));

    banner.setBackground(bg);

    LinearLayout head = ui.row();

    head.setGravity(Gravity.CENTER_VERTICAL);

    TextView title = ui.text(tr("Xem thử") + " · " + tr(p.optString("name")), 14, Color.WHITE, true);

    head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

    FrameLayout close = ui.icon("close", tr("Đóng"), () -> {

      previewPackage = null;

      draw();

    });

    int closeSize = Math.max(ui.dp(48), Math.round(48 * activity.getResources().getDisplayMetrics().density));

    head.addView(close, new LinearLayout.LayoutParams(closeSize, closeSize));

    banner.addView(head);

    FrameLayout halo = new FrameLayout(activity);

    int avatarSize = ui.dp(76);

    LinearLayout.LayoutParams haloLp = new LinearLayout.LayoutParams(avatarSize, avatarSize);

    haloLp.gravity = Gravity.CENTER_HORIZONTAL;

    haloLp.topMargin = ui.dp(10);

    haloLp.bottomMargin = ui.dp(10);

    halo.addView(new StorePackageDesign.Art(activity, p), new FrameLayout.LayoutParams(-1, -1));

    banner.addView(halo, haloLp);

    TextView balloon = ui.text(tr("Xin chào! Đây là bản xem thử."), 14, Color.WHITE, false);

    balloon.setGravity(Gravity.CENTER);

    balloon.setPadding(ui.dp(16), ui.dp(9), ui.dp(16), ui.dp(9));

    int bgFirst = wcagAdapt(first, Color.WHITE, 0xff141024, 4.5);

    int bgLast = wcagAdapt(last, Color.WHITE, 0xff141024, 4.5);

    GradientDrawable balBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] { bgFirst, bgLast });

    balBg.setCornerRadius(ui.dp(16));

    balloon.setBackground(balBg);

    LinearLayout.LayoutParams balLp = new LinearLayout.LayoutParams(-1, -2);

    balLp.leftMargin = ui.dp(16);

    balLp.rightMargin = ui.dp(16);

    banner.addView(balloon, balLp);

    TextView note = ui.text(tr("Xem thử không thay đổi hồ sơ thực tế của bạn."), 11, 0xccffffff, false);

    note.setGravity(Gravity.CENTER);

    note.setPadding(0, ui.dp(8), 0, 0);

    banner.addView(note);

    return banner;

  }

  private void previewPlan(JSONObject p) {

    previewPackage = p;

    draw();

  }

  public void draw() {

    if (closed || container == null)
      return;

    if (headerActionContainer != null) {

      headerActionContainer.removeAllViews();

      int raw48 = ui.dpRaw(48);

      if (catalog != null) {

        LinearLayout chip = walletChip();

        headerActionContainer.addView(chip, new LinearLayout.LayoutParams(-2, raw48));

        UiMetrics.enforceMinTouchTarget(chip);

      }

      FrameLayout options = ui.icon("ellipsis", tr("Tùy chọn cửa hàng"), this::storeMenu);

      LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(raw48, raw48);

      op.leftMargin = ui.dp(4);

      headerActionContainer.addView(options, op);

      UiMetrics.enforceMinTouchTarget(options);

    }

    container.removeAllViews();

    // 1. Hero banner matching iOS StoreView

    container.addView(storeHeroBanner(), new LinearLayout.LayoutParams(-1, -2));

    // 2. 6 Category Filter Tabs

    HorizontalScrollView strip = new HorizontalScrollView(activity);

    strip.setHorizontalScrollBarEnabled(false);

    LinearLayout tabs = ui.row();

    tabs.setPadding(0, ui.dp(10), 0, ui.dp(8));

    for (String key : new String[] { "style", "studio", "live", "gifts", "member", "owned" }) {

      String title = key.equals("style") ? tr("Phong cách")

          : key.equals("studio") ? tr("Studio")

              : key.equals("live") ? tr("Live")

                  : key.equals("gifts") ? tr("Quà")

                      : key.equals("member") ? tr("Thành viên")

                          : tr("Của tôi");

      Button tab = ui.action(title, null, () -> selectTab(key));

      tab.setTag("store:tab:" + key);

      tab.setTextSize(WebDesign.META);

      tab.setPadding(ui.dp(12), ui.dp(5), ui.dp(12), ui.dp(5));

      tab.setCompoundDrawablesRelative(ui.glyph(
          key.equals("style") ? "palette"
              : key.equals("live") ? "radio"
                  : key.equals("studio") ? "clapperboard"
                      : key.equals("gifts") ? "gift" : key.equals("member") ? "crown" : "check",
          selectedTab.equals(key) ? Color.WHITE : ui.purpleText, 16), null, null, null);

      tab.setCompoundDrawablePadding(ui.dp(4));

      tab.setMinLines(1);

      int raw48 = ui.dpRaw(48);

      tab.setMinHeight(raw48);

      tab.setMinimumHeight(raw48);

      tab.setMinWidth(raw48);

      tab.setMinimumWidth(raw48);

      tab.setGravity(Gravity.CENTER);

      if (selectedTab.equals(key)) {

        tab.setTextColor(Color.WHITE);

        tab.setBackground(gradient(WebDesign.HERO_GRADIENT[0], WebDesign.HERO_GRADIENT[1], 99));

      } else {

        tab.setTextColor(ui.purpleText);

        tab.setBackground(ui.round(ui.soft, 14));

      }

      LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-2, -2);

      at.setMargins(0, 0, ui.dp(6), 0);

      tabs.addView(tab, at);

      UiMetrics.enforceMinTouchTarget(tab);

      if (selectedTab.equals(key)) {

        tab.post(() -> strip.smoothScrollTo(tab.getLeft() - ui.dp(12), 0));

      }

    }

    strip.addView(tabs);

    container.addView(strip, new LinearLayout.LayoutParams(-1, -2));

    // 3. Interactive live preview banner when active

    if (previewPackage != null) {

      LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, -2);

      plp.bottomMargin = ui.dp(10);

      container.addView(interactivePreviewBanner(previewPackage), plp);

    }

    body = ui.col();

    body.setPadding(0, ui.dp(4), 0, ui.dp(24));

    container.addView(body, new LinearLayout.LayoutParams(-1, -2));

    if (catalog == null)
      return;

    if (!selectedTab.equals("owned") && catalog.optJSONArray("packages") != null) {

      if (selectedTab.equals("studio")) {

        JSONArray studioPlans = catalog.optJSONArray("packages");

        List<JSONObject> videoPlans = new ArrayList<>(), photoPlans = new ArrayList<>();

        for (int i = 0; studioPlans != null && i < studioPlans.length(); i++) {

          JSONObject p = studioPlans.optJSONObject(i);

          if (p == null || !p.optString("kind").equals("studio"))
            continue;

          if ("video".equals(p.optString("line")))
            videoPlans.add(p);

          else
            photoPlans.add(p);

        }

        if (!videoPlans.isEmpty())
          planSection(body, "Studio Video Pro", videoPlans);

        if (!photoPlans.isEmpty())
          planSection(body, "Studio Ảnh Pro", photoPlans);

      }

      if (selectedTab.equals("live")) {

        LinearLayout free = ui.section();

        free.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));

        free.addView(ui.text("Trò chuyện", 15, ui.ink, true));

        free.addView(ui.text("Miễn phí", 12, ui.purpleText, true));

        ui.add(body, free, 8);

      }

      if (!selectedTab.equals("studio")) {

        JSONArray plans = catalog.optJSONArray("packages");

        List<JSONObject> gridPlans = new ArrayList<>();

        for (int i = 0; plans != null && i < plans.length(); i++) {

          JSONObject p = plans.optJSONObject(i);

          if (p != null && selectedTab.equals(p.optString("kind"))
              && !(Distribution.PLAY && "live_game_30".equals(p.optString("id"))))
            gridPlans.add(p);

        }

        planGrid(body, gridPlans);

      }

    } else {

      List<View> styleTiles = new ArrayList<>(), studioTiles = new ArrayList<>(), liveTiles = new ArrayList<>(),
          giftTiles = new ArrayList<>(), memberTiles = new ArrayList<>();

      JSONArray all = catalog.optJSONArray("packages");

      for (int i = 0; all != null && i < all.length(); i++) {

        JSONObject p = all.optJSONObject(i);

        if (p == null || !ownsPackage(p.optString("id")))
          continue;

        String kind = p.optString("kind");

        if (kind.equals("style"))
          styleTiles.add(planTile(p, true));

        else if (kind.equals("live") && !p.optString("id").equals("live_game_30"))
          liveTiles.add(planTile(p, true));

        else if (kind.equals("gifts"))
          giftTiles.add(planTile(p, true));

        else if (kind.equals("member"))
          memberTiles.add(planTile(p, true));

      }

      if (catalog.optLong("studioVideoUntil") > System.currentTimeMillis())
        studioTiles.add(studioLineTile(true));

      if (catalog.optLong("studioPhotoUntil") > System.currentTimeMillis())
        studioTiles.add(studioLineTile(false));

      if (!Distribution.PLAY && catalog.optLong("liveGameUntil") > System.currentTimeMillis())
        liveTiles.add(livePassTile());

      LinearLayout invBox = null;

      JSONArray inv = catalog.optJSONArray("giftInventory");

      if (inv != null && inv.length() > 0) {

        invBox = ui.section();

        invBox.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));

        GradientDrawable boxBg = ui.round(ui.card, 14);

        boxBg.setStroke(Math.max(1, ui.dp(1)), WebDesign.LINE[WebTheme.isDark(activity) ? 1 : 0]);

        invBox.setBackground(boxBg);

        invBox.setElevation(0);

        invBox.addView(ui.text("Kho quà Live", 14, ui.ink, true));

        for (int i = 0; i < inv.length(); i++) {

          JSONObject g = inv.optJSONObject(i);

          if (g == null || g.optInt("quantity") <= 0)
            continue;

          String gid = g.optString("giftId"), gname = LiveGiftExperience.name(gid);

          LinearLayout line = ui.row();

          line.setPadding(0, ui.dp(4), 0, ui.dp(4));

          line.addView(ui.text(gname != null ? gname : gid, 12, ui.ink, false),
              new LinearLayout.LayoutParams(0, -2, 1));

          TextView qty = KinnectText.tabular(ui.badge(tr("Trong kho") + " · " + g.optInt("quantity")));

          qty.setTextSize(10);

          line.addView(qty);

          invBox.addView(line);

        }

      }

      int count = 0;

      if (!styleTiles.isEmpty()) {

        ownSection(body, "Phong cách", styleTiles);

        count += styleTiles.size();

      }

      if (!studioTiles.isEmpty()) {

        ownSection(body, "Studio", studioTiles);

        count += studioTiles.size();

      }

      if (!liveTiles.isEmpty()) {

        ownSection(body, "Live", liveTiles);

        count += liveTiles.size();

      }

      if (invBox != null || !giftTiles.isEmpty()) {

        TextView head = ui.text("Quà", 14, ui.ink, true);

        head.setPadding(ui.dp(2), ui.dp(10), 0, ui.dp(2));

        body.addView(head);

        if (invBox != null) {

          ui.add(body, invBox, 8);

          count++;

        }

        if (!giftTiles.isEmpty()) {

          ownedGrid(body, giftTiles);

          count += giftTiles.size();

        }

      }

      if (!memberTiles.isEmpty()) {

        ownSection(body, "Thành viên", memberTiles);

        count += memberTiles.size();

      }

      if (count == 0)
        ui.add(body, ui.empty("shopping_bag", "Chưa có sản phẩm"), 24);

    }

  }

  private void buyPlan(JSONObject p) {

    if (Distribution.PLAY && p != null && "live_game_30".equals(p.optString("id")))
      return;

    PackagePurchase.buy(activity, p, catalog, () -> load(false), () -> usePackage(p));

  }

  private boolean isConsumableGift(JSONObject p) {

    String kind = p.optString("kind"), id = p.optString("id");

    return "gifts".equals(kind) || id.startsWith("gift_");

  }

  private boolean isStackableStudio(JSONObject p) {

    String kind = p.optString("kind"), id = p.optString("id");

    return "studio".equals(kind) || id.startsWith("studio_");

  }

  private boolean isMembership(JSONObject p) {

    String kind = p.optString("kind"), id = p.optString("id");

    return "member".equals(kind) || id.startsWith("member_");

  }

  private boolean studioLineActive(JSONObject p) {

    if (catalog == null || !isStackableStudio(p))
      return false;

    String line = p.optString("line");

    if ("video".equals(line))
      return catalog.optLong("studioVideoUntil") > System.currentTimeMillis();

    if ("photo".equals(line))
      return catalog.optLong("studioPhotoUntil") > System.currentTimeMillis();

    return catalog.optLong("studioProUntil") > System.currentTimeMillis();

  }

  private void usePackage(JSONObject p) {

    String kind = p.optString("kind"), id = p.optString("id");

    if (kind.equals("studio")) {

      chooseMedia();

      return;

    }

    if (kind.equals("style")) {

      apply(isEquipped(p) ? "" : id);

      return;

    }

    if (kind.equals("live") && !id.equals("live_game_30")) {

      try {

        final String target = isEquipped(p) ? "" : id;

        NativeApi.shared.call("POST", "/api/store/packages/apply", new JSONObject().put("productId", target),
            (data, error, status) -> {

              if (closed || activity.isFinishing() || activity.isDestroyed())
                return;

              if (error != null)
                message(tr("Chưa áp dụng được."));

              else {

                message(target.isEmpty() ? tr("Đã gỡ trang trí.") : tr("Đã áp dụng phong cách."));

                load(false);

                if (onStyleChanged != null)
                  onStyleChanged.run();

              }

            });

      } catch (Exception ignored) {
      }

      return;

    }

    if (id.equals("live_game_30")) {

      if (!Distribution.PLAY) {

        activity.startActivity(new Intent(activity, StudioActivity.class).putExtra(StudioActivity.EXTRA_MODE, "live"));

      }

      return;

    }

    if (isMembership(p))
      return;

    selectedTab = "owned";

    load(false);

  }

  private void apply(String id) {

    try {

      final String target = id == null ? "" : id;

      NativeApi.shared.call("POST", "/api/store/style", new JSONObject().put("productId", target),
          (data, error, status) -> {

            if (closed || activity.isFinishing() || activity.isDestroyed())
              return;

            if (error != null)
              message(error);

            else {

              message(target.isEmpty() ? tr("Đã gỡ trang trí.") : tr("Đã áp dụng phong cách."));

              load(false);

              if (onStyleChanged != null)
                onStyleChanged.run();

            }

          });

    } catch (Exception e) {

      message(tr("Chưa áp dụng được phong cách."));

    }

  }

  private LinearLayout tileCard() {
    LinearLayout card = ui.section();
    card.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
    GradientDrawable bg = ui.round(ui.card, 16);
    bg.setStroke(Math.max(1, ui.dp(1)), WebDesign.LINE[WebTheme.isDark(activity) ? 1 : 0]);
    card.setBackground(bg);
    card.setElevation(0);
    UiMotion.attachTactile(card, 0.97f, true);
    return card;
  }

  private String kindLabel(String kind) {

    if (kind.equals("style"))
      return tr("Phong cách");

    if (kind.equals("member"))
      return tr("Thành viên");

    if (kind.equals("gifts"))
      return tr("Quà Live");

    if (kind.equals("live"))
      return tr("Live");

    if (kind.equals("studio"))
      return tr("Studio");

    return tr("Gói");

  }

  private static int ribbonColor(String tier) {

    return "legendary".equals(tier) ? 0xfffbbf24

        : "epic".equals(tier) ? 0xffd8b4fe

            : "rare".equals(tier) ? 0xff7dd3fc

                : Color.WHITE;

  }

  private TextView chipAction(String label, boolean enabled, Runnable click) {

    TextView t = ui.text(label, 11, Color.WHITE, true);

    t.setGravity(Gravity.CENTER);

    t.setSingleLine(true);

    t.setEllipsize(android.text.TextUtils.TruncateAt.END);

    int raw48 = ui.dpRaw(48);

    t.setMinHeight(raw48);

    t.setMinimumHeight(raw48);

    t.setMinWidth(raw48);

    t.setMinimumWidth(raw48);

    t.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));

    t.setBackground(ui.round(enabled ? ui.purple : ui.soft, 99));

    if (!enabled)
      t.setTextColor(ui.mutedStrict);

    if (enabled && click != null) {
      t.setOnClickListener(v -> click.run());
      UiMotion.attachTactile(t, 0.97f, true);
    }

    return t;

  }

  private View planTile(JSONObject p, boolean owned) {

    String id = p.optString("id"), kind = p.optString("kind"), tier = p.optString("tier");

    boolean studio = isStackableStudio(p);

    boolean gift = isConsumableGift(p);

    boolean member = isMembership(p);

    boolean available = p.optBoolean("available", true);

    boolean active = ownsPackage(id);

    boolean lineActive = active || studioLineActive(p);

    int v = variant();

    LinearLayout card = tileCard();

    card.setTag("store:plan:" + id);

    {

      SquareFrameLayout artWrap = new SquareFrameLayout(activity);

      artWrap.addView(new StorePackageDesign.Art(activity, p), new FrameLayout.LayoutParams(-1, -1));

      if (!owned && !tier.isEmpty()) {

        TextView ribbon = ui.badge(StorePackageDesign.tierLabel(tier));

        ribbon.setTextSize(9);

        ribbon.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));

        ribbon.setTextColor(ribbonColor(tier));

        ribbon.setBackground(ui.round(0xcc111018, 99));

        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);

        rlp.setMargins(0, ui.dp(4), ui.dp(4), 0);

        artWrap.addView(ribbon, rlp);

      }

      if (active) {

        TextView badge = ui.badge((member || isEquipped(p)) ? tr("Đang dùng") : tr("Đã có"));

        badge.setTextSize(9);

        badge.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));

        badge.setTextColor(0xff75c89c);

        badge.setBackground(ui.round(0xcc111018, 99));

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);

        blp.setMargins(ui.dp(4), ui.dp(4), 0, 0);

        artWrap.addView(badge, blp);

      }

      card.addView(artWrap, new LinearLayout.LayoutParams(-1, -2));

    }

    String label = p.optString("name");

    if (label.isEmpty())
      label = studio ? tr("Studio") : tr("Gói");

    TextView name = ui.text(label, 14, ui.ink, true);

    name.setMaxLines(1);

    name.setEllipsize(android.text.TextUtils.TruncateAt.END);

    LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-1, -2);

    np.topMargin = ui.dp(6);

    card.addView(name, np);

    String[] ident = StorePackageDesign.identity(id);

    String descText = ident != null && ident.length > 1 ? ident[1] : kindLabel(kind);

    TextView meta = ui.text(descText, 11, ui.mutedStrict, false);

    meta.setMaxLines(1);

    meta.setEllipsize(android.text.TextUtils.TruncateAt.END);

    meta.setPadding(0, ui.dp(1), 0, 0);

    card.addView(meta);

    // Coin price chip
    TextView price = KinnectText
        .tabular(ui.text(amount(p.optLong("priceCoins")) + " " + tr("xu"), 13, v == 1 ? 0xfffbbf24 : 0xffb45309, true));
    price.setTag("store:price:" + id);

    price.setCompoundDrawablesRelative(CoinBalanceCard.coin(activity, ui.dp(13)), null, null, null);

    price.setCompoundDrawablePadding(ui.dp(4));

    LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-1, -2);

    pp.topMargin = ui.dp(4);

    card.addView(price, pp);

    // Actions row

    LinearLayout actionRow = ui.row();

    actionRow.setPadding(0, ui.dp(6), 0, 0);

    actionRow.setGravity(Gravity.CENTER_VERTICAL);

    TextView previewBtn = chipAction(studio && lineActive ? tr("Mở") : tr("Xem thử"), true, () -> {

      if (studio && lineActive)
        usePackage(p);

      else
        previewPlan(p);

    });

    GradientDrawable prevBg = ui.round(ui.soft, 99);

    prevBg.setStroke(Math.max(1, ui.dp(1)), WebDesign.LINE[v]);

    previewBtn.setBackground(prevBg);

    previewBtn.setTextColor(v == 1 ? WebDesign.STORE_DARK_PREVIEW_TEXT : WebDesign.PURPLE_TEXT_STRICT[0]);

    LinearLayout.LayoutParams prp = new LinearLayout.LayoutParams(0, -2, 1);

    prp.rightMargin = ui.dp(3);

    actionRow.addView(previewBtn, prp);

    UiMetrics.enforceMinTouchTarget(previewBtn);

    TextView buyBtn;

    if (gift) {

      buyBtn = available ? chipAction(active ? tr("Mua thêm") : tr("Đổi"), true, () -> buyPlan(p))
          : chipAction(tr("Sắp ra mắt"), false, null);

      if (available)
        buyBtn.setBackground(gradient(WebDesign.HERO_GRADIENT[0], WebDesign.HERO_GRADIENT[1], 99));

    } else if (studio) {

      if (available) {

        buyBtn = chipAction(lineActive ? tr("Gia hạn") : tr("Đổi"), true, () -> buyPlan(p));

        buyBtn.setBackground(gradient(WebDesign.HERO_GRADIENT[0], WebDesign.HERO_GRADIENT[1], 99));

      }

      else if (lineActive)
        buyBtn = chipAction(tr("Dùng"), true, () -> usePackage(p));

      else
        buyBtn = chipAction(tr("Sắp ra mắt"), false, null);

    } else if (member) {

      boolean hasOtherMembership = !active && catalog != null && !catalog.optString("membership").isEmpty();

      if (active) {

        buyBtn = chipAction(tr("Đang dùng"), false, null);

        buyBtn.setBackground(ui.round(WebDesign.STORE_DARK_REMOVE_BG, 99));

        buyBtn.setTextColor(Color.WHITE);

      } else if (hasOtherMembership) {

        buyBtn = chipAction(tr("Đang có gói"), false, null);

      } else if (!available) {

        buyBtn = chipAction(tr("Sắp ra mắt"), false, null);

      } else {

        buyBtn = chipAction(tr("Đổi"), true, () -> buyPlan(p));

        buyBtn.setBackground(gradient(WebDesign.HERO_GRADIENT[0], WebDesign.HERO_GRADIENT[1], 99));

      }

    } else if (active) {

      boolean eq = isEquipped(p);

      buyBtn = chipAction(eq ? tr("Gỡ") : tr("Dùng"), true, () -> usePackage(p));

      if (eq) {

        buyBtn.setBackground(ui.round(WebDesign.STORE_DARK_REMOVE_BG, 99));

        buyBtn.setTextColor(Color.WHITE);

      }

    } else if (!available) {

      buyBtn = chipAction(tr("Sắp ra mắt"), false, null);

    } else {

      buyBtn = chipAction(tr("Đổi"), true, () -> buyPlan(p));

      buyBtn.setBackground(gradient(WebDesign.HERO_GRADIENT[0], WebDesign.HERO_GRADIENT[1], 99));

    }

    LinearLayout.LayoutParams byp = new LinearLayout.LayoutParams(0, -2, 1);

    byp.leftMargin = ui.dp(3);

    actionRow.addView(buyBtn, byp);

    UiMetrics.enforceMinTouchTarget(buyBtn);

    card.addView(actionRow);

    card.setOnClickListener(w -> showPlan(p));

    return card;

  }

  private void planGrid(LinearLayout parent, List<JSONObject> plans) {

    for (int i = 0; i < plans.size(); i += 2) {

      LinearLayout row = ui.row();

      row.setBaselineAligned(false);

      LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);

      rp.topMargin = ui.dp(8);

      parent.addView(row, rp);

      View first = planTile(plans.get(i), false);

      LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0, -2, 1);

      fp.rightMargin = ui.dp(4);

      row.addView(first, fp);

      if (i + 1 < plans.size()) {

        View second = planTile(plans.get(i + 1), false);

        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, -2, 1);

        sp.leftMargin = ui.dp(4);

        row.addView(second, sp);

      } else {

        row.addView(new View(activity), new LinearLayout.LayoutParams(0, -2, 1));

      }

    }

  }

  private void ownedGrid(LinearLayout parent, List<View> tiles) {

    for (int i = 0; i < tiles.size(); i += 2) {

      LinearLayout row = ui.row();

      row.setBaselineAligned(false);

      LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);

      rp.topMargin = ui.dp(8);

      parent.addView(row, rp);

      View first = tiles.get(i);

      LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0, -2, 1);

      fp.rightMargin = ui.dp(4);

      row.addView(first, fp);

      if (i + 1 < tiles.size()) {

        View second = tiles.get(i + 1);

        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, -2, 1);

        sp.leftMargin = ui.dp(4);

        row.addView(second, sp);

      } else {

        row.addView(new View(activity), new LinearLayout.LayoutParams(0, -2, 1));

      }

    }

  }

  private void ownSection(LinearLayout parent, String title, List<View> tiles) {

    TextView head = ui.text(title, 14, ui.ink, true);

    head.setPadding(ui.dp(2), ui.dp(10), 0, ui.dp(2));

    parent.addView(head);

    ownedGrid(parent, tiles);

  }

  private void planSection(LinearLayout parent, String title, List<JSONObject> plans) {

    TextView head = ui.text(title, 14, ui.ink, true);

    head.setPadding(ui.dp(2), ui.dp(10), 0, ui.dp(2));

    parent.addView(head);

    planGrid(parent, plans);

  }

  private String durationText(long until) {

    if (until > 4102444800000L)
      return tr("Không giới hạn");

    long days = Math.max(0, (until - System.currentTimeMillis() + 86399999L) / 86400000L);

    if (days <= 0)
      return tr("Hết hạn");

    long years = days / 365, months = (days % 365) / 30, rest = days % 30;

    StringBuilder out = new StringBuilder();

    if (years > 0)
      out.append(years).append(" ").append(tr("năm"));

    if (months > 0) {

      if (out.length() > 0)
        out.append(" ");

      out.append(months).append(" ").append(tr("tháng"));

    }

    if (rest > 0) {

      if (out.length() > 0)
        out.append(" ");

      out.append(rest).append(" ").append(tr("ngày"));

    }

    return tr("Còn") + " " + out;

  }

  private View livePassTile() {

    long passUntil = catalog.optLong("liveGameUntil");

    LinearLayout card = tileCard();

    card.setTag("store:pass:live_game");

    FrameLayout art = new FrameLayout(activity);

    JSONObject pass = null;

    JSONArray packAll = catalog.optJSONArray("packages");

    for (int i = 0; packAll != null && i < packAll.length(); i++) {

      JSONObject cand = packAll.optJSONObject(i);

      if (cand != null && cand.optString("id").equals("live_game_30")) {

        pass = cand;

        break;

      }

    }

    SquareFrameLayout sqArt = new SquareFrameLayout(activity);

    if (pass != null)
      sqArt.addView(new StorePackageDesign.Art(activity, pass), new FrameLayout.LayoutParams(-1, -1));

    card.addView(sqArt, new LinearLayout.LayoutParams(-1, -2));

    TextView name = ui.text("Live Game", 13, ui.ink, true);

    name.setPadding(0, ui.dp(6), 0, 0);

    card.addView(name);

    String untilText = passUntil > 4102444800000L ? tr("Không giới hạn")
        : tr("Hết hạn") + " · "
            + new java.text.SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(new Date(passUntil));

    TextView meta = ui.text(untilText, 10, ui.mutedStrict, false);

    meta.setMaxLines(1);

    meta.setEllipsize(android.text.TextUtils.TruncateAt.END);

    meta.setPadding(0, ui.dp(1), 0, 0);

    card.addView(meta);

    LinearLayout footer = ui.row();

    footer.setPadding(0, ui.dp(4), 0, 0);

    footer.addView(ui.text(tr("Đang dùng"), 10, ui.purpleText, true), new LinearLayout.LayoutParams(0, -2, 1));

    card.addView(footer);

    return card;

  }

  private View studioLineTile(boolean video) {

    long until = catalog.optLong(video ? "studioVideoUntil" : "studioPhotoUntil");

    LinearLayout card = tileCard();

    card.setTag("store:studio_" + (video ? "video" : "photo"));

    FrameLayout art = new FrameLayout(activity);

    JSONObject artSource = null;

    JSONArray artAll = catalog.optJSONArray("packages");

    for (int i = 0; artAll != null && i < artAll.length(); i++) {

      JSONObject cand = artAll.optJSONObject(i);

      if (cand != null && cand.optString("kind").equals("studio") && video == cand.optString("line").equals("video")) {

        artSource = cand;

        break;

      }

    }

    SquareFrameLayout sqArt = new SquareFrameLayout(activity);

    if (artSource != null)
      sqArt.addView(new StorePackageDesign.Art(activity, artSource), new FrameLayout.LayoutParams(-1, -1));

    card.addView(sqArt, new LinearLayout.LayoutParams(-1, -2));

    TextView name = ui.text(video ? "Studio Video Pro" : "Studio Ảnh Pro", 13, ui.ink, true);

    name.setPadding(0, ui.dp(6), 0, 0);

    card.addView(name);

    TextView meta = ui.text(durationText(until), 10, ui.mutedStrict, false);

    meta.setMaxLines(1);

    meta.setEllipsize(android.text.TextUtils.TruncateAt.END);

    meta.setPadding(0, ui.dp(1), 0, 0);

    card.addView(meta);

    LinearLayout footer = ui.row();

    footer.setPadding(0, ui.dp(4), 0, 0);

    footer.addView(ui.text(tr("Đã có"), 10, ui.purpleText, true), new LinearLayout.LayoutParams(0, -2, 1));

    card.addView(footer);

    card.setOnClickListener(v -> chooseMedia());

    return card;

  }

  private void showPlan(JSONObject p) {

    String id = p.optString("id");

    if (Distribution.PLAY && "live_game_30".equals(id))
      return;

    boolean active = ownsPackage(id), gift = isConsumableGift(p), studio = isStackableStudio(p),
        member = isMembership(p), available = p.optBoolean("available", true),
        lineActive = active || studioLineActive(p);

    try {

      JSONObject details = new JSONObject(p.toString());

      if (!details.has("available"))
        details.put("available", available);

      details.put("adminAccess", catalog != null && catalog.optBoolean("adminAccess"));

      Runnable action = null;

      if (gift) {

        details.put("actionLabel", active ? "Mua thêm" : "Mua gói");

        if (available)
          action = () -> buyPlan(p);

      } else if (studio) {

        if (available) {

          details.put("actionLabel", lineActive ? "Gia hạn" : "Mua gói");

          action = () -> buyPlan(p);

        } else if (lineActive) {

          details.put("actionLabel", "Dùng ngay");

          action = () -> usePackage(p);

        }

      } else if (member) {

        boolean hasMembership = catalog != null && !catalog.optString("membership").isEmpty();

        if (!active && !hasMembership && available) {

          details.put("actionLabel", "Mua gói");

          action = () -> buyPlan(p);

        }

      } else if (active) {

        details.put("actionLabel", isEquipped(p) ? "Gỡ trang bị" : "Dùng ngay");

        action = () -> usePackage(p);

      } else if (available) {

        details.put("actionLabel", "Mua gói");

        action = () -> buyPlan(p);

      }

      StorePackageDesign.details(activity, details, action);

    } catch (JSONException ignored) {
    }

  }

  private static double wcagLinear(int c) {
    double s = c / 255.0;
    return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
  }

  private static double wcagLuminance(int color) {
    return 0.2126 * wcagLinear((color >> 16) & 0xff)
        + 0.7152 * wcagLinear((color >> 8) & 0xff)
        + 0.0722 * wcagLinear(color & 0xff);
  }

  private static double wcagContrast(int a, int b) {
    double l1 = wcagLuminance(a), l2 = wcagLuminance(b);
    return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
  }

  private static int wcagComposite(int fg, int bg) {
    int a = (fg >>> 24) & 0xff;
    if (a >= 255)
      return 0xff000000 | (fg & 0x00ffffff);
    int r = (((fg >> 16) & 0xff) * a + ((bg >> 16) & 0xff) * (255 - a) + 127) / 255;
    int g = (((fg >> 8) & 0xff) * a + ((bg >> 8) & 0xff) * (255 - a) + 127) / 255;
    int b = ((fg & 0xff) * a + (bg & 0xff) * (255 - a) + 127) / 255;
    return 0xff000000 | ((r & 0xff) << 16) | ((g & 0xff) << 8) | (b & 0xff);
  }

  private static int wcagBlend(int from, int to, double t) {
    int r = (int) Math.round(((from >> 16) & 0xff) * (1.0 - t) + ((to >> 16) & 0xff) * t);
    int g = (int) Math.round(((from >> 8) & 0xff) * (1.0 - t) + ((to >> 8) & 0xff) * t);
    int b = (int) Math.round((from & 0xff) * (1.0 - t) + (to & 0xff) * t);
    return 0xff000000 | ((r & 0xff) << 16) | ((g & 0xff) << 8) | (b & 0xff);
  }

  private static int wcagAdapt(int accent, int against, int target, double minRatio) {
    int base = wcagComposite(accent, against);
    for (int i = 0; i <= 200; i++) {
      int candidate = i == 0 ? base : wcagBlend(base, target, i / 200.0);
      if (wcagContrast(candidate, against) >= minRatio)
        return candidate;
    }
    return 0xff000000 | (target & 0x00ffffff);
  }

  private void chooseMedia() {

    new Sheet(activity).setTitle("Studio Pro").setItemIcons(new String[] { "image", "clapperboard" }).setItems(

        new String[] { tr("Ảnh"), tr("Video") },

        (d, w) -> {

          try {

            activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(w == 0 ? "image/*" : "video/*"), w == 0 ? 701 : 700);

          } catch (Exception e) {

            message(tr("Không mở được thư viện tệp."));

          }

        }

    ).setNegativeButton(tr("Quay lại"), null).show();

  }

  public void prices(Map<String, String> value) {

    activity.runOnUiThread(() -> {

      if (closed || activity.isDestroyed())
        return;

      prices.clear();

      prices.putAll(value);

      if (catalog != null)
        draw();

    });

  }

  public void receipt(String product, String token) {

    activity.runOnUiThread(() -> {

      if (closed || activity.isDestroyed())
        return;

      receiptQueue.add(new String[] { product, token });

      verifyNext();

    });

  }

  private void verifyNext() {

    if (busy || receiptQueue.isEmpty() || closed || activity.isDestroyed())
      return;

    busy = true;

    String[] receipt = receiptQueue.remove();

    try {

      NativeApi.shared.call("POST", "/api/store/verify",
          new JSONObject().put("productId", receipt[0]).put("purchaseToken", receipt[1]), (data, error, status) -> {

            busy = false;

            if (closed || activity.isDestroyed())
              return;

            message(error != null ? error
                : data.optString("state").equals("PURCHASED") ? tr("Giao dịch đã xác minh. Quyền lợi đã được cập nhật.")
                    : tr("Giao dịch đang chờ xử lý; chưa cấp quyền lợi."));

            if (receiptQueue.isEmpty())
              load(false);

            else
              verifyNext();

          });

    } catch (Exception e) {

      busy = false;

      message(tr("Chưa xác minh được giao dịch."));

      verifyNext();

    }

  }

  public void message(String text) {

    activity.runOnUiThread(() -> {

      if (!closed && !activity.isDestroyed() && !SuccessEffects.message(activity, text)) {

        Toast.makeText(activity, I18n.t(text), Toast.LENGTH_LONG).show();

      }

    });

  }

  public void close() {

    closed = true;

    SuccessEffects.clear(activity);

    if (billing != null)
      billing.close();

  }

}

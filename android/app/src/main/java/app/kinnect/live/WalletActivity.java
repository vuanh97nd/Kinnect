package app.kinnect.live;

import android.app.*;
import android.os.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;

public final class WalletActivity extends Activity implements StoreBilling.Events {
  private CommerceUi ui;
  private FrameLayout bodyHost;
  private JSONObject wallet;
  private boolean hidden, initialResume = true, verifyingTopUp = false, closed = false, withdrawSubmitting = false;
  private String filter = "all";
  private String connectedPlaySig = "";
  private String activeWithdrawRequestId = "";
  private StoreBilling billing;
  private final Map<String, String> playPrices = new HashMap<>();
  private final ArrayDeque<String[]> receiptQueue = new ArrayDeque<>();
  private Runnable activeTopUpRefresh;
  private Dialog topUpDialog, withdrawDialog;

  @Override
  public void setContentView(View view) {
    super.setContentView(CommerceChrome.wrap(this, view));
  }

  @Override
  protected void attachBaseContext(Context c) {
    super.attachBaseContext(I18n.localized(c));
  }

  @Override
  public void onCreate(Bundle b) {
    boolean dark = WebTheme.isDark(this);
    setTheme(getResources().getIdentifier(dark ? "Kinnect.App.Dark" : "Kinnect.App.Light", "style", getPackageName()));
    super.onCreate(b);
    ui = new CommerceUi(this);
    UiMetrics.styleSystemBars(this, ui.bg, ui.bg, !dark);
    billing = StoreBilling.create(this);
    bodyHost = new FrameLayout(this);
    bodyHost.setBackgroundColor(ui.bg);
    setContentView(bodyHost);
    NativeApi.shared.initialize(this, ServerConfig.DEFAULT_ORIGIN);
    load();
  }

  @Override
  protected void onResume() {
    super.onResume();
    CommerceChrome.refreshAccount(this);
    if (initialResume) {
      initialResume = false;
    } else {
      load();
    }
  }

  @Override
  protected void onDestroy() {
    closed = true;
    activeTopUpRefresh = null;
    if (topUpDialog != null) {
      try {
        topUpDialog.dismiss();
      } catch (Exception ignored) {
      }
      topUpDialog = null;
    }
    if (withdrawDialog != null) {
      try {
        withdrawDialog.dismiss();
      } catch (Exception ignored) {
      }
      withdrawDialog = null;
    }
    if (billing != null) {
      billing.close();
      billing = null;
    }
    super.onDestroy();
  }

  private void setBody(View view) {
    if (bodyHost == null) {
      bodyHost = new FrameLayout(this);
      bodyHost.setBackgroundColor(ui.bg);
      setContentView(bodyHost);
    }
    bodyHost.removeAllViews();
    bodyHost.addView(view, new FrameLayout.LayoutParams(-1, -1));
  }

  private void showLoadError() {
    LinearLayout errPage = ui.col();
    errPage.setBackgroundColor(ui.bg);
    errPage.addView(header());
    errPage.addView(ui.empty("wallet", "Chưa tải được ví"));
    Button retry = ui.action("Thử lại", "refresh_cw", this::load);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.setMargins(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(16));
    errPage.addView(retry, lp);
    setBody(errPage);
  }

  private String number(long value) {
    java.util.Locale loc = "en".equals(I18n.current())
        ? java.util.Locale.US
        : java.util.Locale.forLanguageTag("vi-VN");
    return java.text.NumberFormat.getIntegerInstance(loc).format(value);
  }

  private void connectPlayBilling(JSONObject w) {
    connectPlayBilling(w, false);
  }

  private void connectPlayBilling(JSONObject w, boolean force) {
    if (billing == null || !Distribution.PLAY || w == null)
      return;
    JSONArray packs = w.optJSONArray("coinPacks");
    List<String> skus = new ArrayList<>();
    for (int i = 0; packs != null && i < packs.length(); i++) {
      JSONObject p = packs.optJSONObject(i);
      if (p == null)
        continue;
      String sku = p.optString("playProductId", "kinnect_" + p.optString("id"));
      if (!sku.isEmpty() && !skus.contains(sku))
        skus.add(sku);
    }
    if (skus.isEmpty())
      return;
    String accountId = w.optString("accountId", "");
    String sig = accountId + "|" + skus.toString();
    if (!force && sig.equals(connectedPlaySig) && !playPrices.isEmpty())
      return;
    connectedPlaySig = sig;
    billing.connect(skus, accountId, this);
  }

  @Override
  public void prices(Map<String, String> prices) {
    runOnUiThread(() -> {
      if (closed || isFinishing() || isDestroyed())
        return;
      playPrices.clear();
      if (prices != null)
        playPrices.putAll(prices);
      if (activeTopUpRefresh != null)
        activeTopUpRefresh.run();
    });
  }

  @Override
  public void receipt(String product, String token) {
    runOnUiThread(() -> {
      if (closed || isFinishing() || isDestroyed())
        return;
      receiptQueue.add(new String[] { product, token });
      verifyNextTopUp();
    });
  }

  @Override
  public void message(String msg) {
    runOnUiThread(() -> {
      if (closed || isFinishing() || isDestroyed() || msg == null || msg.isEmpty())
        return;
      Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    });
  }

  private void verifyNextTopUp() {
    if (verifyingTopUp || receiptQueue.isEmpty() || closed || isFinishing() || isDestroyed())
      return;
    verifyingTopUp = true;
    final String[] item = receiptQueue.remove();
    try {
      JSONObject body = new JSONObject()
          .put("productId", item[0])
          .put("purchaseToken", item[1]);
      NativeApi.shared.call("POST", "/api/wallet/top-up/verify", body, (data, error, status) -> {
        verifyingTopUp = false;
        if (closed || isFinishing() || isDestroyed())
          return;
        if (error != null || data == null) {
          Toast.makeText(this, error != null ? error : I18n.t("Chưa xác minh được giao dịch Google Play."),
              Toast.LENGTH_LONG).show();
        } else if ("PENDING".equals(data.optString("state"))) {
          Toast.makeText(this, I18n.t("Giao dịch đang chờ Google Play xác nhận."), Toast.LENGTH_LONG).show();
        } else {
          if (billing != null)
            billing.consume(item[1]);
          long credited = data.optLong("coinsCredited", 0);
          if (credited > 0 && !data.optBoolean("duplicate")) {
            Toast.makeText(this, I18n.t("Đã nạp thành công +") + number(credited) + " " + I18n.t("xu") + "!",
                Toast.LENGTH_LONG).show();
          }
          if (topUpDialog != null && topUpDialog.isShowing()) {
            try {
              topUpDialog.dismiss();
            } catch (Exception ignored) {
            }
          }
          if (data.optJSONObject("wallet") != null) {
            draw(data.optJSONObject("wallet"));
          } else {
            load();
          }
        }
        verifyNextTopUp();
      });
    } catch (JSONException e) {
      verifyingTopUp = false;
      verifyNextTopUp();
    }
  }

  private void load() {
    JSONObject cached = NativeApi.shared.cachedGet("/api/wallet");
    final String cachedSig = cached == null ? "" : cached.toString();
    if (cached != null) {
      draw(cached);
    } else {
      LinearLayout page = ui.col();
      page.setBackgroundColor(ui.bg);
      page.addView(header());
      page.addView(UiMotion.walletSkeleton(this));
      setBody(page);
    }
    NativeApi.shared.call("GET", "/api/wallet", null, null, (data, error, status) -> {
      if (isFinishing() || isDestroyed())
        return;
      if (error != null) {
        if (wallet == null)
          showLoadError();
        return;
      }
      if (wallet == null || !data.toString().equals(cachedSig)) {
        draw(data);
      }
      connectPlayBilling(data);
    }, () -> {
      if (!isFinishing() && !isDestroyed() && wallet == null)
        showLoadError();
    });
  }

  private void info() {
    new Sheet(this)
        .setTitle(I18n.t("Ví Kinnect"))
        .setMessage(I18n.t(
            "Xu tặng và quà nhận từ xu tặng không rút được. Xu mua và thu nhập được theo dõi riêng. Hiện hỗ trợ nạp xu qua Google Play; tính năng rút tiền hiện chưa hoạt động."))
        .setPositiveButton(I18n.t("Đóng"), null)
        .show();
  }

  private LinearLayout header() {
    LinearLayout wrap = ui.col();
    wrap.setBackgroundColor(ui.card);
    wrap.setElevation(ui.dp(2));
    LinearLayout line = ui.row();
    line.setPadding(ui.dp(6), 0, ui.dp(12), 0);
    int raw48 = ui.dpRaw(48);
    FrameLayout back = ui.backButton(this::finish);
    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(raw48, raw48);
    bp.rightMargin = ui.dp(4);
    line.addView(back, bp);
    UiMetrics.enforceMinTouchTarget(back);
    TextView title = ui.text("Ví", WebDesign.TITLE, ui.ink, true);
    title.setSingleLine(true);
    title.setEllipsize(android.text.TextUtils.TruncateAt.END);
    line.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    FrameLayout infoIcon = ui.icon("info", "Thông tin ví", this::info);
    line.addView(infoIcon, new LinearLayout.LayoutParams(raw48, raw48));
    UiMetrics.enforceMinTouchTarget(infoIcon);
    FrameLayout refreshIcon = ui.icon("refresh_cw", "Làm mới", this::load);
    LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(raw48, raw48);
    rp.leftMargin = ui.dp(4);
    line.addView(refreshIcon, rp);
    UiMetrics.enforceMinTouchTarget(refreshIcon);
    wrap.addView(line, new LinearLayout.LayoutParams(-1, Math.max(raw48, ui.dpRaw(UiMetrics.HEADER_HEIGHT))));
    View divider = new View(this);
    divider.setBackgroundColor(WebDesign.LINE[WebTheme.isDark(this) ? 1 : 0]);
    wrap.addView(divider, new LinearLayout.LayoutParams(-1, 1));
    return wrap;
  }

  private LinearLayout compactCard() {
    LinearLayout card = ui.section();
    card.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
    GradientDrawable bg = ui.round(ui.card, 16);
    bg.setStroke(Math.max(1, ui.dp(1)), WebDesign.LINE[WebTheme.isDark(this) ? 1 : 0]);
    card.setBackground(bg);
    card.setElevation(0);
    return card;
  }

  private String entryCategory(JSONObject entry) {
    String cat = entry.optString("category");
    if (!cat.isEmpty())
      return cat;
    String kind = entry.optString("kind");
    if (kind.equals("signup_trial") || kind.equals("admin_trial") || kind.equals("live_gift_received_trial"))
      return "grant";
    if (kind.equals("store_trial") || kind.equals("store_paid") || kind.equals("live_gift_trial")
        || kind.equals("live_gift_paid"))
      return "spend";
    if (kind.equals("coin_purchase"))
      return "topup";
    if (kind.equals("withdrawal_hold") || kind.equals("withdrawal_refund"))
      return "withdraw";
    return "income";
  }

  private String entryIcon(String kind) {
    if (kind.equals("signup_trial") || kind.equals("admin_trial"))
      return "sparkles";
    if (kind.equals("store_trial") || kind.equals("store_paid"))
      return "store";
    if (kind.equals("coin_purchase"))
      return "plus";
    if (kind.equals("creator_settlement") || kind.equals("withdrawal_hold") || kind.equals("withdrawal_refund"))
      return "arrow_up_right";
    return "gift";
  }

  private String withdrawalStatusLabel(String status) {
    if ("approved".equals(status))
      return I18n.t("Đã duyệt · Chờ chuyển khoản");
    if ("paid".equals(status))
      return I18n.t("Đã chuyển tiền");
    if ("rejected".equals(status))
      return I18n.t("Đã từ chối · Đã hoàn ví");
    if ("cancelled".equals(status))
      return I18n.t("Đã hủy · Đã hoàn ví");
    return I18n.t("Đang chờ duyệt");
  }

  private void draw(JSONObject w) {
    wallet = w;
    if (ui == null)
      ui = new CommerceUi(this);
    LinearLayout root = ui.col();
    root.setBackgroundColor(ui.bg);
    root.addView(header());
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.setClipToPadding(false);
    final LinearLayout page = ui.col();
    final int padH = ui.dp(16), padT = ui.dp(8), padB = UiMetrics.dpRaw(this, 24) + ui.dp(24);
    page.setPadding(padH, padT, padH, padB);
    scroll.setOnApplyWindowInsetsListener((v, insets) -> {
      int navBottom = Build.VERSION.SDK_INT >= 30
          ? insets.getInsets(WindowInsets.Type.navigationBars()).bottom
          : insets.getSystemWindowInsetBottom();
      page.setPadding(padH, padT, padH, padB + navBottom);
      return insets;
    });
    scroll.addView(page);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    setBody(root);

    page.addView(new CoinBalanceCard(this, w, false, hidden, () -> {
      hidden = !hidden;
      draw(wallet);
    }));

    LinearLayout shortcuts = ui.row();
    shortcuts.setGravity(Gravity.TOP);
    int raw48 = ui.dpRaw(48);
    final boolean payoutEnabled = w.optBoolean("payoutEnabled", false);
    int lineCol = WebDesign.LINE[WebTheme.isDark(this) ? 1 : 0];
    String[][] actions = { { "plus", "Nạp xu" }, { "arrow_up_right", "Rút tiền" }, { "store", "Cửa hàng" } };
    for (int n = 0; n < actions.length; n++) {
      final int index = n;
      final boolean mutedAction = (index == 1 && !payoutEnabled);
      final Runnable runAction = () -> {
        if (index == 2)
          ui.go(StoreActivity.class);
        else if (index == 0)
          topUp();
        else
          withdrawSheet();
      };
      LinearLayout cell = ui.col();
      cell.setGravity(Gravity.CENTER);
      cell.setPadding(ui.dp(6), ui.dp(10), ui.dp(6), ui.dp(8));
      cell.setBackground(
          new RippleDrawable(android.content.res.ColorStateList.valueOf((ui.purple & 0x00ffffff) | 0x18000000), null,
              ui.round(Color.BLACK, 16)));
      cell.setClickable(true);
      cell.setFocusable(true);
      cell.setContentDescription(I18n.t(actions[n][1]) + (mutedAction ? " · " + I18n.t("Chưa hoạt động") : ""));
      cell.setOnClickListener(v -> runAction.run());
      FrameLayout scBtn = new FrameLayout(this);
      GradientDrawable circleBg = ui.round(mutedAction ? ui.soft : ui.card, 99);
      circleBg.setStroke(Math.max(1, ui.dp(1)), lineCol);
      scBtn.setBackground(circleBg);
      scBtn.setElevation(mutedAction ? 0 : ui.dp(1));
      ImageView scIcon = new ImageView(this);
      scIcon.setImageDrawable(ui.glyph(actions[n][0], mutedAction ? ui.mutedStrict : ui.purpleText, 22));
      scBtn.addView(scIcon, new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER));
      scBtn.setDuplicateParentStateEnabled(true);
      cell.addView(scBtn, new LinearLayout.LayoutParams(raw48, raw48));
      TextView t = ui.text(actions[n][1], 12, mutedAction ? ui.mutedStrict : ui.ink, true);
      t.setGravity(Gravity.CENTER);
      t.setPadding(0, ui.dp(7), 0, 0);
      cell.addView(t);
      UiMotion.attachTactile(cell, 0.96f, true);
      shortcuts.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
      UiMetrics.enforceMinTouchTarget(cell);
    }
    page.addView(shortcuts);

    LinearLayout stats = ui.row();
    stats.setBaselineAligned(false);
    long withdrawableVnd = w.optLong("withdrawableVnd", w.optLong("earningsVnd"));
    long minWithdraw = w.optLong("minWithdrawalVnd", 50000);
    LinearLayout income = compactCard();
    Drawable incomeBg = income.getBackground();
    if (incomeBg != null) {
      income.setBackground(new RippleDrawable(
          android.content.res.ColorStateList.valueOf((ui.purple & 0x00ffffff) | 0x22000000),
          incomeBg,
          ui.round(Color.BLACK, 16)));
    }
    income.setClickable(true);
    income.setFocusable(true);
    income.addView(ui.text("Tiền có thể rút", 11, ui.mutedStrict, false));
    TextView earned = KinnectText.tabular(ui.text(hidden ? "••••" : number(withdrawableVnd) + "đ", 20, ui.ink, true));
    earned.setSingleLine(true);
    earned.setTag("wallet:earnings");
    earned.setPadding(0, ui.dp(6), 0, ui.dp(2));
    income.addView(earned);
    income
        .addView(ui.text(payoutEnabled ? (I18n.t("Tối thiểu ") + number(minWithdraw) + "đ") : I18n.t("Chưa hoạt động"),
            10, payoutEnabled ? ui.purpleText : ui.mutedStrict, payoutEnabled));
    income.setOnClickListener(v -> withdrawSheet());
    UiMotion.attachTactile(income, 0.98f, true);
    LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, -2, 1);
    ilp.rightMargin = ui.dp(4);
    stats.addView(income, ilp);

    LinearLayout trialGifts = compactCard();
    trialGifts.addView(ui.text("Quà từ xu tặng", 11, ui.mutedStrict, false));
    TextView giftAmount = KinnectText.tabular(
        ui.text(hidden ? "••••" : number(w.optLong("giftedGiftValueCoins")) + " " + I18n.t("xu"), 20, ui.ink, true));
    giftAmount.setSingleLine(true);
    giftAmount.setPadding(0, ui.dp(6), 0, ui.dp(2));
    trialGifts.addView(giftAmount);
    trialGifts.addView(ui.text(I18n.t("Không rút"), 10, ui.mutedStrict, false));
    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1);
    tlp.leftMargin = ui.dp(4);
    stats.addView(trialGifts, tlp);
    ui.add(page, stats, 8);

    JSONArray withdrawals = w.optJSONArray("withdrawals");
    if (withdrawals != null && withdrawals.length() > 0) {
      TextView wdHead = ui.text("Yêu cầu rút tiền", 15, ui.ink, true);
      wdHead.setPadding(ui.dp(2), ui.dp(16), 0, ui.dp(8));
      page.addView(wdHead);
      LinearLayout wdCard = compactCard();
      wdCard.setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(6));
      int limit = Math.min(5, withdrawals.length());
      for (int i = 0; i < limit; i++) {
        JSONObject item = withdrawals.optJSONObject(i);
        if (item == null)
          continue;
        final String wdId = item.optString("id");
        final String wdStatus = item.optString("status", "pending");
        LinearLayout row = ui.row();
        row.setPadding(0, ui.dp(8), 0, ui.dp(8));
        LinearLayout copy = ui.col();
        copy.addView(KinnectText.tabular(
            ui.text(number(item.optLong("amountVnd")) + "đ · " + item.optString("bankName"), 13, ui.ink, true)));
        copy.addView(ui.text(item.optString("accountNumberMasked", item.optString("accountNumber")) + " · "
            + withdrawalStatusLabel(wdStatus), 11, ui.mutedStrict, false));
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        if ("pending".equals(wdStatus)) {
          Button cancelBtn = ui.action("Hủy", null, () -> cancelWithdrawalRequest(wdId));
          cancelBtn.setTextSize(11);
          cancelBtn.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
          cancelBtn.setBackground(ui.round(ui.soft, 99));
          cancelBtn.setTextColor(ui.purpleText);
          row.addView(cancelBtn, new LinearLayout.LayoutParams(-2, raw48));
        }
        wdCard.addView(row);
      }
      page.addView(wdCard);
    }

    TextView history = ui.text("Giao dịch", 15, ui.ink, true);
    history.setPadding(ui.dp(2), ui.dp(16), 0, ui.dp(8));
    page.addView(history);

    HorizontalScrollView filterStrip = new HorizontalScrollView(this);
    filterStrip.setHorizontalScrollBarEnabled(false);
    LinearLayout filters = ui.row();
    filters.setPadding(0, 0, 0, ui.dp(10));
    String[][] cats = { { "all", "Tất cả" }, { "topup", "Nạp xu" }, { "withdraw", "Rút tiền" }, { "spend", "Chi tiêu" },
        { "grant", "Nhận xu" }, { "income", "Thu nhập" } };
    for (String[] cat : cats) {
      final String key = cat[0];
      boolean active = key.equals(filter);
      Button chip = ui.action(cat[1], null, () -> {
        filter = key;
        draw(wallet);
      });
      chip.setTag("wallet:filter:" + key);
      chip.setTextSize(12);
      chip.setMinLines(1);
      chip.setMinHeight(raw48);
      chip.setMinimumHeight(raw48);
      chip.setMinWidth(raw48);
      chip.setMinimumWidth(raw48);
      chip.setGravity(Gravity.CENTER);
      chip.setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(6));
      chip.setTextColor(active ? Color.WHITE : ui.purpleText);
      chip.setBackground(ui.round(active ? ui.purple : ui.soft, 99));
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
      lp.rightMargin = ui.dp(6);
      filters.addView(chip, lp);
      UiMetrics.enforceMinTouchTarget(chip);
    }
    filterStrip.addView(filters);
    page.addView(filterStrip);

    JSONArray entries = w.optJSONArray("entries");
    LinearLayout list = compactCard();
    list.setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(4));
    list.setTag("wallet:history");
    int shown = 0;
    if (entries != null) {
      for (int n = 0; n < entries.length(); n++) {
        JSONObject entry = entries.optJSONObject(n);
        if (entry == null)
          continue;
        String cat = entryCategory(entry);
        if (!filter.equals("all") && !filter.equals(cat))
          continue;
        shown++;
        LinearLayout row = ui.row();
        row.setPadding(0, ui.dp(8), 0, ui.dp(8));
        row.setMinimumHeight(raw48);
        String kind = entry.optString("kind");
        ImageView glyph = new ImageView(this);
        glyph.setImageDrawable(ui.glyph(entryIcon(kind), ui.purpleText, 22));
        row.addView(glyph, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(36)));
        LinearLayout copy = ui.col();
        copy.setPadding(ui.dp(8), 0, ui.dp(6), 0);
        boolean isWithdrawal = kind.equals("withdrawal_hold") || kind.equals("withdrawal_refund");
        boolean paidCoins = kind.equals("store_paid") || kind.equals("coin_purchase") || kind.equals("live_gift_paid");
        boolean trial = kind.equals("signup_trial") || kind.equals("live_gift_trial")
            || kind.equals("live_gift_received_trial") || kind.equals("store_trial") || kind.equals("admin_trial");
        String defaultTitle = kind.equals("signup_trial") ? "Xu chào mừng"
            : kind.equals("coin_purchase") ? "Nạp xu"
                : (kind.equals("store_trial") || kind.equals("store_paid")) ? "Gói cửa hàng"
                    : kind.equals("admin_trial") ? "Xu được tặng"
                        : kind.equals("live_gift_received_trial") ? "Nhận quà Live"
                            : kind.equals("withdrawal_hold") ? "Yêu cầu rút tiền"
                                : kind.equals("withdrawal_refund") ? "Hoàn tiền yêu cầu rút"
                                    : "Quà Live";
        String customTitle = entry.optString("title");
        copy.addView(ui.text(customTitle.isEmpty() ? defaultTitle : customTitle, 13, ui.ink, true));
        String date = new java.text.SimpleDateFormat("dd/MM · HH:mm", java.util.Locale.getDefault())
            .format(new java.util.Date(entry.optLong("created")));
        String sub = entry.optString("subtitle");
        copy.addView(
            KinnectText.tabular(ui.text(sub.isEmpty() ? date : date + " · " + I18n.t(sub), 11, ui.mutedStrict, false)));
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        final long entryAmount = isWithdrawal ? entry.optLong("netVnd")
            : entry.optLong(trial || paidCoins ? "coins" : "creatorVnd");
        final String amountStr = (entryAmount > 0 ? "+" : "") + number(entryAmount)
            + ((trial || paidCoins) && !isWithdrawal ? " " + I18n.t("xu") : "đ");
        TextView amount = KinnectText.tabular(ui.text(hidden ? "••••" : amountStr, 14, ui.purpleText, true));
        amount.setGravity(Gravity.END);
        LinearLayout.LayoutParams amp = new LinearLayout.LayoutParams(-2, -2);
        amp.leftMargin = ui.dp(8);
        row.addView(amount, amp);
        final String detailTitle = customTitle.isEmpty() ? I18n.t(defaultTitle) : customTitle;
        final String kindNote = isWithdrawal ? "Giao dịch rút tiền VNĐ"
            : trial ? "Xu tặng" : paidCoins ? "Xu mua" : "Thu nhập từ quà xu mua";
        row.setOnClickListener(v -> new Sheet(this)
            .setTitle(I18n.t("Chi tiết giao dịch"))
            .setMessage(detailTitle + "\n" + I18n.t(kindNote) + " · " + amountStr + "\n" + date + "\n\n"
                + I18n.t(trial ? "Xu tặng không quy đổi thành tiền."
                    : "Tỷ lệ chia áp dụng sau phí thanh toán và hoàn tiền."))
            .setPositiveButton(I18n.t("Đóng"), null)
            .show());
        UiMotion.attachTactile(row, 0.98f, true);
        list.addView(row);
        UiMetrics.enforceMinTouchTarget(row);
      }
    }
    if (shown == 0)
      list.addView(ui.empty("gift", "Chưa có giao dịch"));
    page.addView(list);
  }

  private void topUp() {
    if (wallet == null)
      return;
    if (topUpDialog != null && topUpDialog.isShowing())
      return;
    LinearLayout body = ui.col();
    body.addView(KinnectText.tabular(
        ui.badge("1 " + I18n.t("xu") + " = " + number(wallet.optLong("vndPerCoin", 100)) + "đ · Google Play")));
    JSONArray packs = wallet.optJSONArray("coinPacks");
    final String[] selectedSku = { "" };
    final long[] selectedCoins = { 0 };
    final Map<String, LinearLayout> optionCards = new HashMap<>();
    final Map<String, TextView> priceViews = new HashMap<>();
    final Map<String, Long> refPrices = new HashMap<>();
    final TextView note = ui.text("", 12, ui.mutedStrict, false);
    note.setGravity(Gravity.CENTER);
    final Button payButton = ui.action("Thanh toán qua Google Play", "plus", () -> {
    });

    final Runnable syncSelection = () -> {
      int lineCol = WebDesign.LINE[WebTheme.isDark(this) ? 1 : 0];
      for (Map.Entry<String, LinearLayout> e : optionCards.entrySet()) {
        boolean sel = e.getKey().equals(selectedSku[0]);
        GradientDrawable g = ui.round(sel ? ui.soft : ui.card, 16);
        g.setStroke(sel ? ui.dp(2) : Math.max(1, ui.dp(1)), sel ? ui.purpleText : lineCol);
        e.getValue().setBackground(g);
        TextView pv = priceViews.get(e.getKey());
        if (pv != null) {
          String gpPrice = playPrices.get(e.getKey());
          Long ref = refPrices.get(e.getKey());
          pv.setText(gpPrice != null ? gpPrice : (ref != null ? number(ref) + "đ" : ""));
        }
      }
      boolean serverReady = wallet != null
          && (wallet.optBoolean("playBillingReady") || wallet.optBoolean("topUpEnabled"));
      boolean hasPlaySku = !selectedSku[0].isEmpty() && playPrices.containsKey(selectedSku[0]);
      if (!Distribution.PLAY) {
        payButton.setEnabled(false);
        payButton.setBackground(ui.round(ui.soft, 99));
        payButton.setTextColor(ui.mutedStrict);
        payButton.setCompoundDrawablesRelative(ui.glyph("plus", ui.mutedStrict, 20), null, null, null);
        payButton.setText(I18n.t("Dùng bản Google Play để nạp xu"));
        note.setText(I18n.t("Thanh toán Google Play khả dụng trên bản Kinnect tải từ Google Play Store."));
      } else if (selectedSku[0].isEmpty()) {
        payButton.setEnabled(false);
        payButton.setBackground(ui.round(ui.soft, 99));
        payButton.setTextColor(ui.mutedStrict);
        payButton.setCompoundDrawablesRelative(ui.glyph("plus", ui.mutedStrict, 20), null, null, null);
        payButton.setText(I18n.t("Chọn một gói xu"));
        note.setText(I18n.t("Thanh toán an toàn qua Google Play Billing."));
      } else if (serverReady && hasPlaySku) {
        payButton.setEnabled(true);
        GradientDrawable gBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, WebDesign.WALLET_HERO_GRADIENT);
        gBg.setCornerRadius(ui.dp(99));
        payButton.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff), gBg, null));
        payButton.setTextColor(Color.WHITE);
        payButton.setCompoundDrawablesRelative(ui.glyph("plus", Color.WHITE, 20), null, null, null);
        payButton.setText(
            I18n.t("Nạp ") + number(selectedCoins[0]) + " " + I18n.t("xu") + " · " + playPrices.get(selectedSku[0]));
        note.setText(I18n.t("Xác minh tự động bởi Google Play. Xu mua được cộng ngay vào ví."));
      } else {
        payButton.setEnabled(true);
        GradientDrawable gBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, WebDesign.WALLET_HERO_GRADIENT);
        gBg.setCornerRadius(ui.dp(99));
        payButton.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff), gBg, null));
        payButton.setTextColor(Color.WHITE);
        payButton.setCompoundDrawablesRelative(ui.glyph("plus", Color.WHITE, 20), null, null, null);
        payButton.setText(I18n.t("Thanh toán qua Google Play"));
        note.setText(I18n.t(serverReady
            ? "Đang đồng bộ giá gói nạp từ Google Play Store…"
            : "Đang hoàn tất kích hoạt gói sản phẩm trên Google Play Console."));
      }
    };

    payButton.setOnClickListener(v -> {
      if (!Distribution.PLAY)
        return;
      if (selectedSku[0].isEmpty()) {
        Toast.makeText(this, I18n.t("Hãy chọn một gói xu trước."), Toast.LENGTH_SHORT).show();
        return;
      }
      boolean serverReady = wallet != null
          && (wallet.optBoolean("playBillingReady") || wallet.optBoolean("topUpEnabled"));
      if (!serverReady) {
        Toast.makeText(this, I18n.t("Máy chủ đang hoàn tất kết nối Google Play. Vui lòng thử lại sau ít phút."),
            Toast.LENGTH_LONG).show();
        return;
      }
      if (!playPrices.containsKey(selectedSku[0])) {
        connectPlayBilling(wallet, true);
        Toast.makeText(this, I18n.t("Gói nạp này đang chờ kích hoạt SKU trên Google Play Console."), Toast.LENGTH_LONG)
            .show();
        return;
      }
      if (billing != null)
        billing.buy(selectedSku[0]);
    });

    LinearLayout row = null;
    for (int i = 0; packs != null && i < packs.length(); i++) {
      JSONObject pack = packs.optJSONObject(i);
      if (pack == null)
        continue;
      final String sku = pack.optString("playProductId", "kinnect_" + pack.optString("id"));
      final long packCoins = pack.optLong("coins");
      final long refVnd = pack.optLong("referenceVnd");
      if (selectedSku[0].isEmpty()) {
        selectedSku[0] = sku;
        selectedCoins[0] = packCoins;
      }
      if (i % 2 == 0) {
        row = ui.row();
        body.addView(row);
      }
      LinearLayout option = compactCard();
      option.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14));
      TextView coins = KinnectText.tabular(ui.text(number(packCoins) + " " + I18n.t("xu"), 17, ui.purpleText, true));
      coins.setGravity(Gravity.CENTER);
      option.addView(coins);
      TextView price = KinnectText.tabular(ui
          .text(playPrices.containsKey(sku) ? playPrices.get(sku) : (number(refVnd) + "đ"), 13, ui.mutedStrict, false));
      price.setGravity(Gravity.CENTER);
      option.addView(price);
      option.setContentDescription(coins.getText() + " · " + price.getText());
      option.setOnClickListener(v -> {
        selectedSku[0] = sku;
        selectedCoins[0] = packCoins;
        syncSelection.run();
      });
      UiMotion.attachTactile(option, 0.97f, true);
      LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(0, -2, 1);
      slot.setMargins(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6));
      row.addView(option, slot);
      UiMetrics.enforceMinTouchTarget(option);
      optionCards.put(sku, option);
      priceViews.put(sku, price);
      refPrices.put(sku, refVnd);
    }
    if (packs == null || packs.length() == 0)
      body.addView(ui.empty("wallet", "Chưa có gói nạp"));
    ui.add(body, note, 12);
    ui.add(body, payButton, 10);
    UiMetrics.enforceMinTouchTarget(payButton);

    if (Distribution.PLAY) {
      Button restoreBtn = ui.action("Khôi phục giao dịch Google Play", "refresh_cw", () -> {
        if (billing != null) {
          billing.restore();
          Toast.makeText(this, I18n.t("Đang kiểm tra giao dịch Google Play…"), Toast.LENGTH_SHORT).show();
        }
      });
      restoreBtn.setBackground(ui.round(ui.soft, 99));
      restoreBtn.setTextColor(ui.purpleText);
      restoreBtn.setCompoundDrawablesRelative(ui.glyph("refresh_cw", ui.purpleText, 18), null, null, null);
      ui.add(body, restoreBtn, 8);
      UiMetrics.enforceMinTouchTarget(restoreBtn);
    }

    activeTopUpRefresh = syncSelection;
    syncSelection.run();
    connectPlayBilling(wallet);

    ScrollView scroller = new ScrollView(this) {
      @Override
      protected void onMeasure(int w, int h) {
        super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(getResources().getDisplayMetrics().heightPixels * 70 / 100,
            View.MeasureSpec.AT_MOST));
      }
    };
    scroller.addView(body);
    topUpDialog = new Sheet(this).setTitle(I18n.t("Nạp xu · Google Play")).setView(scroller).show();
    topUpDialog.setOnDismissListener(d -> {
      activeTopUpRefresh = null;
      topUpDialog = null;
    });
  }

  private EditText walletField(LinearLayout parent, String hint, int inputType) {
    EditText e = new KinnectInput(this);
    e.setHint(I18n.t(hint));
    e.setTextColor(ui.ink);
    e.setHintTextColor(ui.mutedStrict);
    e.setTextSize(14);
    e.setSingleLine(true);
    e.setInputType(inputType);
    e.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
    GradientDrawable bg = ui.round(ui.soft, 14);
    bg.setStroke(Math.max(1, ui.dp(1)), WebDesign.LINE[WebTheme.isDark(this) ? 1 : 0]);
    e.setBackground(bg);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(ui.dp(48), ui.dpRaw(48)));
    lp.topMargin = ui.dp(8);
    parent.addView(e, lp);
    UiMetrics.enforceMinTouchTarget(e);
    return e;
  }

  private void withdrawSheet() {
    if (wallet == null)
      return;
    if (withdrawDialog != null && withdrawDialog.isShowing())
      return;
    if (!wallet.optBoolean("payoutEnabled", false)) {
      withdrawDialog = new Sheet(this)
          .setTitle(I18n.t("Rút tiền"))
          .setMessage(I18n.t("Tính năng rút tiền hiện chưa hoạt động. Hiện chỉ hỗ trợ nạp xu qua Google Play."))
          .setPositiveButton(I18n.t("Đóng"), null)
          .show();
      withdrawDialog.setOnDismissListener(d -> withdrawDialog = null);
      return;
    }
    final long withdrawable = wallet.optLong("withdrawableVnd", wallet.optLong("earningsVnd"));
    final long minWithdraw = wallet.optLong("minWithdrawalVnd", 50000);
    final long earningsVnd = wallet.optLong("earningsVnd", 0);
    final long purchasedVnd = wallet.optLong("purchasedRefundableVnd", 0);

    LinearLayout body = ui.col();
    LinearLayout summary = compactCard();
    summary.addView(ui.text("Số dư có thể rút", 12, ui.mutedStrict, false));
    summary.addView(KinnectText.tabular(ui.text(number(withdrawable) + "đ", 24, ui.purpleText, true)));
    summary.addView(KinnectText.tabular(ui.text(
        I18n.t("Thu nhập Live: ") + number(earningsVnd) + "đ · " + I18n.t("Xu mua khả dụng: ") + number(purchasedVnd)
            + "đ",
        11, ui.mutedStrict, false)));
    summary.addView(
        ui.text(I18n.t("Xu tặng không rút được. Tối thiểu ") + number(minWithdraw) + "đ.", 11, ui.mutedStrict, false));
    body.addView(summary);

    final EditText amountInput = walletField(body, "Số tiền muốn rút (VNĐ, tối thiểu 50.000)",
        android.text.InputType.TYPE_CLASS_NUMBER);
    HorizontalScrollView quickScroll = new HorizontalScrollView(this);
    quickScroll.setHorizontalScrollBarEnabled(false);
    LinearLayout quickRow = ui.row();
    quickRow.setPadding(0, ui.dp(8), 0, ui.dp(4));
    long[] presets = { 50000, 100000, 500000, withdrawable };
    String[] presetLabels = { "50.000đ", "100.000đ", "500.000đ", I18n.t("Tất cả") };
    for (int i = 0; i < presets.length; i++) {
      final long val = presets[i];
      if (val < minWithdraw && i == 3)
        continue;
      Button chip = ui.action(presetLabels[i], null, () -> amountInput.setText(String.valueOf(val)));
      chip.setTextSize(12);
      chip.setBackground(ui.round(ui.soft, 99));
      chip.setTextColor(ui.purpleText);
      chip.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
      LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, ui.dpRaw(48));
      cp.rightMargin = ui.dp(6);
      quickRow.addView(chip, cp);
    }
    quickScroll.addView(quickRow);
    body.addView(quickScroll);

    final EditText bankInput = walletField(body, "Ngân hàng (VD: Vietcombank, MB Bank, Techcombank)",
        android.text.InputType.TYPE_CLASS_TEXT);
    final EditText accountInput = walletField(body, "Số tài khoản ngân hàng", android.text.InputType.TYPE_CLASS_TEXT);
    final EditText holderInput = walletField(body, "Tên chủ tài khoản (VIẾT HOA KHÔNG DẤU)",
        android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
    final EditText noteInput = walletField(body, "Ghi chú thêm (không bắt buộc)",
        android.text.InputType.TYPE_CLASS_TEXT);

    final TextView errorLabel = ui.text("", 12, WebDesign.DANGER[WebTheme.isDark(this) ? 1 : 0], true);
    errorLabel.setVisibility(View.GONE);
    ui.add(body, errorLabel, 8);

    if (activeWithdrawRequestId == null || activeWithdrawRequestId.isEmpty())
      activeWithdrawRequestId = "wd_" + java.util.UUID.randomUUID().toString().replace("-", "");
    final String requestId = activeWithdrawRequestId;
    final Dialog[] ownDialogRef = { null };
    final Button submitBtn = ui.action(withdrawSubmitting ? "Đang gửi yêu cầu…" : "Gửi yêu cầu rút tiền", "arrow_up_right", () -> {
    });
    if (withdrawSubmitting)
      submitBtn.setEnabled(false);
    submitBtn.setOnClickListener(v -> {
      if (withdrawSubmitting)
        return;
      errorLabel.setVisibility(View.GONE);
      String rawAmt = amountInput.getText().toString().replaceAll("[^0-9]", "");
      long amount;
      try {
        amount = Long.parseLong(rawAmt);
      } catch (Exception e) {
        errorLabel.setText(I18n.t("Vui lòng nhập số tiền rút hợp lệ."));
        errorLabel.setVisibility(View.VISIBLE);
        return;
      }
      if (amount < minWithdraw) {
        errorLabel.setText(I18n.t("Số tiền rút tối thiểu là ") + number(minWithdraw) + "đ.");
        errorLabel.setVisibility(View.VISIBLE);
        return;
      }
      if (amount > withdrawable) {
        errorLabel.setText(I18n.t("Số dư có thể rút chưa đủ. Xu tặng không thể rút."));
        errorLabel.setVisibility(View.VISIBLE);
        return;
      }
      String bank = bankInput.getText().toString().trim();
      String accNum = accountInput.getText().toString().trim();
      String holder = holderInput.getText().toString().trim();
      String note = noteInput.getText().toString().trim();
      if (bank.length() < 2 || accNum.length() < 4 || holder.length() < 2) {
        errorLabel.setText(I18n.t("Vui lòng nhập đầy đủ ngân hàng, số tài khoản và tên chủ tài khoản."));
        errorLabel.setVisibility(View.VISIBLE);
        return;
      }
      withdrawSubmitting = true;
      submitBtn.setEnabled(false);
      submitBtn.setText(I18n.t("Đang gửi yêu cầu…"));
      try {
        JSONObject payload = new JSONObject()
            .put("requestId", requestId)
            .put("amountVnd", amount)
            .put("bankName", bank)
            .put("accountNumber", accNum)
            .put("accountHolder", holder)
            .put("note", note);
        NativeApi.shared.call("POST", "/api/wallet/withdraw", payload, (data, err, status) -> {
          withdrawSubmitting = false;
          if (err == null && data != null)
            activeWithdrawRequestId = "";
          if (closed || isFinishing() || isDestroyed())
            return;
          submitBtn.setEnabled(true);
          submitBtn.setText(I18n.t("Gửi yêu cầu rút tiền"));
          if (err != null || data == null) {
            errorLabel.setText(err != null ? err : I18n.t("Chưa gửi được yêu cầu rút tiền."));
            errorLabel.setVisibility(View.VISIBLE);
            return;
          }
          if (ownDialogRef[0] != null && ownDialogRef[0].isShowing()) {
            try {
              ownDialogRef[0].dismiss();
            } catch (Exception ignored) {
            }
          }
          Toast.makeText(this,
              I18n.t("Đã gửi yêu cầu rút ") + number(amount) + "đ. Số tiền đã được tạm giữ chờ chuyển khoản.",
              Toast.LENGTH_LONG).show();
          if (data.optJSONObject("wallet") != null) {
            draw(data.optJSONObject("wallet"));
          } else {
            load();
          }
        });
      } catch (JSONException ignored) {
        withdrawSubmitting = false;
        submitBtn.setEnabled(true);
        submitBtn.setText(I18n.t("Gửi yêu cầu rút tiền"));
      }
    });
    ui.add(body, submitBtn, 12);
    UiMetrics.enforceMinTouchTarget(submitBtn);

    withdrawDialog = new Sheet(this).setTitle(I18n.t("Rút tiền về ngân hàng")).setView(body).show();
    ownDialogRef[0] = withdrawDialog;
    final Dialog createdDlg = withdrawDialog;
    withdrawDialog.setOnDismissListener(d -> {
      if (withdrawDialog == createdDlg)
        withdrawDialog = null;
    });
  }

  private void cancelWithdrawalRequest(String withdrawalId) {
    new Sheet(this)
        .setTitle(I18n.t("Hủy yêu cầu rút tiền?"))
        .setMessage(I18n.t("Số tiền tạm giữ sẽ được hoàn lại ngay vào số dư ví của bạn."))
        .setPositiveButton(I18n.t("Hủy yêu cầu"), (d, w) -> NativeApi.shared.call(
            "POST",
            "/api/wallet/withdrawals/" + withdrawalId + "/cancel",
            new JSONObject(),
            (data, err, status) -> {
              if (closed || isFinishing() || isDestroyed())
                return;
              if (err != null) {
                Toast.makeText(this, err, Toast.LENGTH_LONG).show();
                return;
              }
              Toast.makeText(this, I18n.t("Đã hủy yêu cầu và hoàn tiền về ví."), Toast.LENGTH_SHORT).show();
              if (data != null && data.optJSONObject("wallet") != null) {
                draw(data.optJSONObject("wallet"));
              } else {
                load();
              }
            }))
        .setNegativeButton(I18n.t("Giữ lại"), null)
        .show();
  }
}

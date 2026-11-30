package app.kinnect.live;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Full native Android multiplayer & Bot game table for all 5 Kinnect games:
 * Cờ Caro, Cờ Vua, Cờ Cá Ngựa, Tiến Lên Miền Bắc, and Phỏm.
 * Zero WebView: all boards, Staunton pieces, velvet card tables, fanned hands,
 * and procedural sound effects are 100% native Android Views & Canvas.
 */
public final class GameActivity extends Activity {
  static final String EXTRA_ACTION = "action";
  static final String EXTRA_GAME_ID = "gameId";
  static final String EXTRA_MODE = "mode";
  static final String EXTRA_CODE = "code";
  static final String EXTRA_MAX_PLAYERS = "maxPlayers";
  static final String EXTRA_OPTIONS = "options";
  static final String EXTRA_BOT_LEVEL = "botLevel";

  private static final int[] SEAT_COLORS = { 0xffef4444, 0xff2563eb, 0xfff59e0b, 0xff16a34a };
  private static final int[] SEAT_DARKS = { 0xff991b1b, 0xff1e3a8a, 0xff92400e, 0xff14532d };
  private static final int[] SEAT_LIGHTS = { 0xffff9494, 0xff7dd3fc, 0xfffef08a, 0xff86efac };
  private static final String[] EMOTES = { "👏", "😂", "🔥", "🌹" };

  private boolean dark;
  private int BG, CARD, INK, MUTED, ACCENT, ACCENT_TEXT, SOFT, WASH, LINE, DANGER, SUCCESS, ONLINE;

  private final Handler main = new Handler(Looper.getMainLooper());
  private NativeSocket socket;
  private GameSoundFx soundFx;
  private LocalBoardGame localMatch;
  private TextView localMatchStatus;
  private boolean wsReady = false;
  private boolean initialSent = false;
  private boolean leaving = false;
  private boolean destroyed = false;
  private long reconnectDelayMs = 1000L;

  private String launchAction = "create";
  private String gameId = "caro";
  private String launchMode = "bot";
  private String currentRoomCode = "";
  private int launchMaxPlayers = 0;
  private JSONObject launchOptions = new JSONObject();
  private String launchBotLevel = "normal";

  private JSONObject room;
  private int mySeat = -1;
  private long turnDeadline = 0L;
  private long lastCountdownSec = -1L;
  private String lastResultKey = "";
  private Dialog activeDialog;
  private String currentAtmosphereKey = "";

  // Sound state-diff tracking (prevents spam on initial room sync)
  private boolean hasSoundBaseline = false;
  private String soundBaselineCode = "";
  private int prevMoveCount = -1;
  private int prevCapturedCount = -1;
  private boolean prevInCheck = false;
  private int prevTurnSeat = -99;
  private int prevDiceVal = -1;
  private String prevTokensSig = "";
  private String prevTrickSig = "";
  private String prevLastDiscard = "";
  private int prevDeckCount = -1;
  private int prevMeldsCount = -1;
  private boolean prevFinished = false;

  // Root sleek chrome views
  private LinearLayout root;
  private LinearLayout topBar;
  private View topDivider;
  private ImageView backIconView;
  private TextView titleView;
  private LinearLayout codePillBox;
  private TextView codePillText;
  private ImageView codeCopyIconView;
  private ImageView soundIconView;
  private FrameLayout soundBtn;
  private ImageView emoteIconView;
  private FrameLayout emoteBtn;
  private FrameLayout resignBtn;
  private LinearLayout finishedBar;
  private TextView finishedSummaryText;
  private TextView emoteToast;
  private FrameLayout stageHost;

  // Persistent per-game board views & tailored ergonomic HUD strips
  private String mountedBoardGameId = "";

  // 1. Caro views
  private CaroBoardView caroView;
  private PlayerStripViews caroOppStrip;
  private PlayerStripViews caroMeStrip;
  private TextView caroRulePill;
  private Button caroZoomBtn;

  // 2. Chess views
  private ChessBoardView chessView;
  private PlayerStripViews chessOppStrip;
  private PlayerStripViews chessMeStrip;
  private CapturedPiecesView chessOppCapView;
  private CapturedPiecesView chessMeCapView;

  // 3. Ludo views
  private LinearLayout ludoRosterBox;
  private LudoBoardView ludoView;
  private DiceView ludoDiceView;
  private Button ludoRollBtn;
  private LinearLayout ludoQuickRow;
  private TextView ludoTurnTitle;
  private TextView ludoHintText;
  private TextView ludoClockText;
  private int lastAnimatedDice = -1;

  // 4. TLMB views (persistent salon canvas + zero-clipping hand canvas)
  private TlmbTableView tlmbTableView;
  private CardHandView tlmbHandView;
  private Button tlmbPassBtn;
  private Button tlmbSortBtn;
  private Button tlmbPlayBtn;

  // 5. Phỏm views (persistent royal jade canvas + zero-clipping hand canvas)
  private PhomTableView phomTableView;
  private CardHandView phomHandView;
  private LinearLayout phomActionsRow;
  private String phomMountedPhase = "";

  // Card game selection state
  private final LinkedHashSet<String> selectedCards = new LinkedHashSet<>();
  private boolean cardSortBySuit = false;
  private String lastHandSignature = "";
  private String chessSelectedSq = "";

  private final Runnable offlineFallback = () -> {
    if (!destroyed && !leaving && localMatch == null && room == null && canStartOffline()) {
      startOfflineMatch();
    }
  };

  private final Runnable localBotTurn = () -> {
    if (!destroyed && !leaving && localMatch != null && localMatch.winner == LocalBoardGame.PLAYING
        && localMatch.turn != 0 && localMatch.bot()) {
      updateOfflineMatch(true);
    }
  };

  private final Runnable reconnectRunnable = new Runnable() {
    @Override
    public void run() {
      if (destroyed || leaving)
        return;
      connectSocket();
    }
  };

  private final Runnable hideEmoteRunnable = new Runnable() {
    @Override
    public void run() {
      if (emoteToast != null) {
        emoteToast.setVisibility(View.GONE);
      }
    }
  };

  private final Runnable timerTick = new Runnable() {
    @Override
    public void run() {
      if (destroyed)
        return;
      if (turnDeadline > 0L && room != null && "playing".equals(room.optString("status"))) {
        long rem = Math.max(0L, (turnDeadline - System.currentTimeMillis() + 999L) / 1000L);
        updateLiveCountdown(rem);
        if (rem > 0) {
          main.postDelayed(this, 450L);
        }
      } else {
        updateLiveCountdown(-1L);
      }
    }
  };

  private final NativeSocket.Events socketEvents = new NativeSocket.Events() {
    @Override
    public void event(JSONObject value) {
      if (destroyed || leaving || localMatch != null || value == null)
        return;
      handleSocketEvent(value);
    }

    @Override
    public void closed() {
      closed(0);
    }

    @Override
    public void closed(int code) {
      if (destroyed || leaving || localMatch != null)
        return;
      wsReady = false;
      if (room == null && (code == 0 || code == 1006 || (code >= 500 && code < 600)) && canStartOffline()) {
        startOfflineMatch();
        return;
      }
      if (code == 401 || code == 4401) {
        toast(I18n.t("Phiên đăng nhập đã hết hạn. Hãy đăng nhập lại."));
        finish();
        return;
      }
      if (room == null) {
        showConnectingStage(I18n.t("Đang kết nối lại máy chủ…"));
      }
      main.removeCallbacks(reconnectRunnable);
      main.postDelayed(reconnectRunnable, reconnectDelayMs);
      reconnectDelayMs = Math.min(reconnectDelayMs * 2L, 6000L);
    }
  };

  static Intent createIntent(Context ctx, String gameId, String mode, int maxPlayers, JSONObject options) {
    Intent i = new Intent(ctx, GameActivity.class);
    i.putExtra(EXTRA_ACTION, "create");
    i.putExtra(EXTRA_GAME_ID, gameId);
    i.putExtra(EXTRA_MODE, mode);
    if (maxPlayers > 0)
      i.putExtra(EXTRA_MAX_PLAYERS, maxPlayers);
    if (options != null && options.length() > 0)
      i.putExtra(EXTRA_OPTIONS, options.toString());
    i.putExtra(EXTRA_BOT_LEVEL, "normal");
    return i;
  }

  static Intent quickIntent(Context ctx, String gameId, JSONObject options) {
    Intent i = new Intent(ctx, GameActivity.class);
    i.putExtra(EXTRA_ACTION, "quick");
    i.putExtra(EXTRA_GAME_ID, gameId);
    if (options != null && options.length() > 0)
      i.putExtra(EXTRA_OPTIONS, options.toString());
    return i;
  }

  static Intent joinIntent(Context ctx, String code) {
    Intent i = new Intent(ctx, GameActivity.class);
    i.putExtra(EXTRA_ACTION, "join");
    i.putExtra(EXTRA_CODE, code == null ? "" : code.trim());
    return i;
  }

  @Override
  protected void attachBaseContext(Context base) {
    super.attachBaseContext(I18n.localized(base));
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    dark = WebTheme.isDark(this);
    int themeId = getResources().getIdentifier(dark ? "Kinnect.App.Dark" : "Kinnect.App.Light", "style",
        getPackageName());
    setTheme(themeId != 0 ? themeId
        : (dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar));
    super.onCreate(savedInstanceState);

    int v = dark ? 1 : 0;
    BG = WebDesign.BG[v];
    CARD = WebDesign.CARD[v];
    INK = WebDesign.INK[v];
    MUTED = WebDesign.MUTED_STRICT[v];
    ACCENT = WebDesign.PURPLE[v];
    ACCENT_TEXT = WebDesign.PURPLE_TEXT_STRICT[v];
    SOFT = WebDesign.SOFT[v];
    WASH = WebDesign.WASH[v];
    LINE = WebDesign.LINE[v];
    DANGER = WebDesign.DANGER[v];
    SUCCESS = WebDesign.SUCCESS[v];
    ONLINE = WebDesign.ONLINE_STRICT[v];

    parseLaunchIntent(getIntent());
    soundFx = new GameSoundFx(this, gameId);
    NativeApi.shared.initialize(this, ServerConfig.DEFAULT_ORIGIN);
    buildChrome();
    applyArenaAtmosphere(gameId, false);
    setContentView(root);

    if (Build.VERSION.SDK_INT >= 33) {
      getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
          android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::confirmBackOrLeave);
    }

    if (isArcadeGame(gameId)) {
      renderLocalBoardGame();
    } else if (canStartOffline() && ("bot".equals(launchMode) || "quick".equals(launchMode)
        || "quick".equals(launchAction) || NativeApi.isFixtureEnabled())) {
      startOfflineMatch();
    } else if (NativeApi.isFixtureEnabled()) {
      renderOfflinePreview();
    } else {
      showConnectingStage(I18n.t("Đang kết nối bàn chơi…"));
      if (canStartOffline())
        main.postDelayed(offlineFallback, 4500L);
      connectSocket();
    }
  }

  private void parseLaunchIntent(Intent intent) {
    if (intent == null)
      return;
    String act = intent.getStringExtra(EXTRA_ACTION);
    if (act != null && !act.isEmpty())
      launchAction = act;
    String gid = intent.getStringExtra(EXTRA_GAME_ID);
    if (gid != null && !gid.isEmpty())
      gameId = gid;
    String mode = intent.getStringExtra(EXTRA_MODE);
    if (mode != null && !mode.isEmpty())
      launchMode = mode;
    String code = intent.getStringExtra(EXTRA_CODE);
    if (code != null && !code.trim().isEmpty()) {
      currentRoomCode = code.trim();
    }
    launchMaxPlayers = intent.getIntExtra(EXTRA_MAX_PLAYERS, 0);
    String optRaw = intent.getStringExtra(EXTRA_OPTIONS);
    if (optRaw != null && !optRaw.isEmpty()) {
      try {
        launchOptions = new JSONObject(optRaw);
      } catch (JSONException ignored) {
        launchOptions = new JSONObject();
      }
    }
    String bot = intent.getStringExtra(EXTRA_BOT_LEVEL);
    if (bot != null && !bot.isEmpty())
      launchBotLevel = bot;
  }

  private void buildChrome() {
    root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(BG);
    if (Build.VERSION.SDK_INT >= 29) {
      root.setForceDarkAllowed(false);
    }
    root.setOnApplyWindowInsetsListener((v, insets) -> {
      if (Build.VERSION.SDK_INT >= 30) {
        android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
        android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
        v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
      } else {
        v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
            insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
      }
      return insets;
    });

    // Sleek compact top HUD bar: ← | Title + #Code pill | Volume | Emote | Resign
    int raw48 = UiMetrics.dpRaw(this, 48);
    topBar = row();
    topBar.setBackgroundColor(CARD);
    topBar.setElevation(dp(2));
    topBar.setPadding(dp(4), 0, dp(6), 0);

    backIconView = icon("arrow_left", 20, INK);
    FrameLayout backBtn = wrapIconButton(backIconView, I18n.t("Quay lại"), this::confirmBackOrLeave);
    topBar.addView(backBtn, new LinearLayout.LayoutParams(raw48, raw48));

    LinearLayout titleRow = row();
    titleRow.setPadding(dp(2), 0, dp(4), 0);
    titleView = text(gameDisplayName(gameId), 16, INK, true);
    titleView.setSingleLine(true);
    titleView.setEllipsize(TextUtils.TruncateAt.END);
    titleRow.addView(titleView, new LinearLayout.LayoutParams(-2, -2));

    codePillBox = row();
    codePillBox.setPadding(dp(8), dp(3), dp(8), dp(3));
    codePillBox.setBackground(pressable(SOFT, 999));
    codePillText = KinnectText.tabular(text(
        currentRoomCode.isEmpty() ? I18n.t("Đang tạo…") : "#" + currentRoomCode,
        11, ACCENT_TEXT, true));
    codePillBox.addView(codePillText);
    codeCopyIconView = icon("copy", 11, ACCENT_TEXT);
    LinearLayout.LayoutParams cip = new LinearLayout.LayoutParams(dp(11), dp(11));
    cip.leftMargin = dp(4);
    codePillBox.addView(codeCopyIconView, cip);
    codePillBox.setOnClickListener(v -> onRoomCodeTapped());
    LinearLayout.LayoutParams crp = new LinearLayout.LayoutParams(-2, -2);
    crp.leftMargin = dp(8);
    titleRow.addView(codePillBox, crp);
    topBar.addView(titleRow, new LinearLayout.LayoutParams(0, -2, 1f));

    // Sound Mute/Unmute speaker toggle (volume_2 / volume_x verified in
    // ic_web_*.xml)
    soundIconView = icon("volume_2", 20, ACCENT_TEXT);
    soundBtn = wrapIconButton(soundIconView, I18n.t("Bật / tắt âm thanh"), () -> {
      if (soundFx != null) {
        boolean on = soundFx.toggleEnabled();
        refreshSoundButtonIcon();
        toast(on ? I18n.t("Đã bật âm thanh") : I18n.t("Đã tắt âm thanh"));
      }
    });
    topBar.addView(soundBtn, new LinearLayout.LayoutParams(raw48, raw48));

    emoteIconView = icon("smile", 20, ACCENT_TEXT);
    emoteBtn = wrapIconButton(emoteIconView, I18n.t("Biểu cảm"), this::openEmoteSheet);
    topBar.addView(emoteBtn, new LinearLayout.LayoutParams(raw48, raw48));

    ImageView flagIc = icon("flag", 20, DANGER);
    resignBtn = wrapIconButton(flagIc, I18n.t("Đầu hàng"), this::confirmResign);
    resignBtn.setVisibility(View.GONE);
    topBar.addView(resignBtn, new LinearLayout.LayoutParams(raw48, raw48));

    root.addView(topBar, new LinearLayout.LayoutParams(-1, UiMetrics.dpRaw(this, 56)));

    topDivider = new View(this);
    topDivider.setBackgroundColor(LINE);
    root.addView(topDivider, new LinearLayout.LayoutParams(-1, 1));

    // Compact post-game bar (only shown when finished so players can reopen result
    // sheet)
    finishedBar = row();
    finishedBar.setPadding(dp(12), dp(8), dp(12), dp(8));
    finishedBar.setBackground(round(SOFT, 14, ACCENT));
    finishedSummaryText = text("", 13, ACCENT_TEXT, true);
    finishedSummaryText.setSingleLine(true);
    finishedSummaryText.setEllipsize(TextUtils.TruncateAt.END);
    finishedBar.addView(finishedSummaryText, new LinearLayout.LayoutParams(0, -2, 1f));
    TextView openResChip = text(I18n.t("Kết quả"), 12, Color.WHITE, true);
    openResChip.setPadding(dp(10), dp(4), dp(10), dp(4));
    openResChip.setBackground(round(ACCENT, 999, 0));
    finishedBar.addView(openResChip);
    finishedBar.setOnClickListener(v -> {
      if (room != null)
        showResultSheet(room);
    });
    finishedBar.setVisibility(View.GONE);
    LinearLayout.LayoutParams fbp = new LinearLayout.LayoutParams(-1, -2);
    fbp.setMargins(dp(12), dp(6), dp(12), dp(2));
    root.addView(finishedBar, fbp);

    // Main stage host (overlay holds bespoke per-game stage + floating emote toast)
    FrameLayout stageWrap = new FrameLayout(this);
    stageHost = new FrameLayout(this);
    stageWrap.addView(stageHost, new FrameLayout.LayoutParams(-1, -1));

    emoteToast = text("", 15, Color.WHITE, true);
    emoteToast.setPadding(dp(14), dp(8), dp(14), dp(8));
    emoteToast.setBackground(round(0xe21d1636, 999, 0x66fbbf24));
    emoteToast.setElevation(dp(8));
    emoteToast.setVisibility(View.GONE);
    FrameLayout.LayoutParams ep = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    ep.topMargin = dp(8);
    stageWrap.addView(emoteToast, ep);

    root.addView(stageWrap, new LinearLayout.LayoutParams(-1, 0, 1f));
    refreshSoundButtonIcon();
  }

  private boolean isSalonCardGame(String gid) {
    return "tlmb".equals(gid) || "phom".equals(gid);
  }

  /**
   * Adapts the entire Activity backdrop & header smoothly:
   * TLMB & Phỏm immerse the user in a rich dark espresso-emerald / jade-slate
   * salon
   * (zero stark white frame pasted around the velvet table!).
   */
  private void applyArenaAtmosphere(String gid, boolean activeGame) {
    boolean salon = activeGame && isSalonCardGame(gid);
    String key = (salon ? ("salon:" + gid) : ("std:" + dark));
    if (key.equals(currentAtmosphereKey)) {
      return;
    }
    currentAtmosphereKey = key;

    if (salon) {
      boolean isPhom = "phom".equals(gid);
      int bgCol = isPhom ? 0xff091517 : 0xff0b1511;
      int barCol = isPhom ? 0xff0f2023 : 0xff11201a;
      int divCol = isPhom ? 0xff1c363a : 0xff1d382c;
      int pillBg = isPhom ? 0x332dd4bf : 0x3334d399;
      int goldInk = 0xfff3d478;

      root.setBackgroundColor(bgCol);
      topBar.setBackgroundColor(barCol);
      topDivider.setBackgroundColor(divCol);
      titleView.setTextColor(0xfff8f5ec);
      backIconView.setColorFilter(0xfff8f5ec);
      codePillBox.setBackground(pressable(pillBg, 999));
      codePillText.setTextColor(goldInk);
      codeCopyIconView.setColorFilter(goldInk);
      emoteIconView.setColorFilter(goldInk);
      UiMetrics.styleSystemBars(this, barCol, bgCol, false);
    } else {
      root.setBackgroundColor(BG);
      topBar.setBackgroundColor(CARD);
      topDivider.setBackgroundColor(LINE);
      titleView.setTextColor(INK);
      backIconView.setColorFilter(INK);
      codePillBox.setBackground(pressable(SOFT, 999));
      codePillText.setTextColor(ACCENT_TEXT);
      codeCopyIconView.setColorFilter(ACCENT_TEXT);
      emoteIconView.setColorFilter(ACCENT_TEXT);
      UiMetrics.styleSystemBars(this, CARD, BG, !dark);
    }
    refreshSoundButtonIcon();
  }

  private void refreshSoundButtonIcon() {
    if (soundIconView == null)
      return;
    boolean on = soundFx == null || soundFx.isEnabled();
    boolean salon = currentAtmosphereKey.startsWith("salon:");
    Drawable d = on ? WebIcons.load(this, "volume_2") : WebIcons.load(this, "volume_x");
    int tint = on ? (salon ? 0xfff3d478 : ACCENT_TEXT) : (salon ? 0x88cbd5e1 : MUTED);
    d.setTint(tint);
    soundIconView.setImageDrawable(d);
    soundIconView.clearColorFilter();
    if (soundBtn != null) {
      soundBtn.setContentDescription(on ? I18n.t("Tắt âm thanh") : I18n.t("Bật âm thanh"));
    }
  }

  private void connectSocket() {
    if (destroyed || leaving || localMatch != null)
      return;
    if (socket != null) {
      try {
        socket.close();
      } catch (Exception ignored) {
      }
      socket = null;
    }
    String origin = NativeApi.shared.origin();
    if (NativeApi.shared.cookieFor(origin).isEmpty()) {
      if (canStartOffline())
        startOfflineMatch();
      else
        showErrorStage(I18n.t("Vui lòng đăng nhập Kinnect để vào bàn chơi."));
      return;
    }
    socket = new NativeSocket(origin, socketEvents);
  }

  private void sendWs(JSONObject payload) {
    if (socket != null && payload != null) {
      socket.send(payload);
    }
  }

  private void sendInitialCommand() {
    if ("join".equals(launchAction) && !currentRoomCode.isEmpty()) {
      sendWs(NativeSocket.json("type", "game-join", "code", currentRoomCode));
    } else if ("quick".equals(launchAction)) {
      JSONObject msg = NativeSocket.json("type", "game-quick", "gameId", gameId);
      if (launchOptions != null && launchOptions.length() > 0) {
        try {
          msg.put("options", launchOptions);
        } catch (JSONException ignored) {
        }
      }
      sendWs(msg);
    } else {
      JSONObject msg = NativeSocket.json("type", "game-create", "gameId", gameId, "mode", launchMode,
          "botLevel", launchBotLevel);
      try {
        if (launchMaxPlayers > 0)
          msg.put("maxPlayers", launchMaxPlayers);
        if (launchOptions != null && launchOptions.length() > 0)
          msg.put("options", launchOptions);
      } catch (JSONException ignored) {
      }
      sendWs(msg);
    }
  }

  private void sendAction(JSONObject action) {
    if (action == null)
      return;
    if (localMatch != null) {
      if (localMatch.turn == 0 && localMatch.winner == LocalBoardGame.PLAYING && localMatch.act(action)) {
        updateOfflineMatch(true);
      }
      return;
    }
    if (!currentRoomCode.isEmpty()) {
      sendWs(NativeSocket.json("type", "game-action", "code", currentRoomCode, "action", action));
    }
  }

  private void handleSocketEvent(JSONObject msg) {
    String type = msg.optString("type");
    if ("welcome".equals(type)) {
      wsReady = true;
      reconnectDelayMs = 1000L;
      if (!currentRoomCode.isEmpty() && initialSent) {
        sendWs(NativeSocket.json("type", "game-sync", "code", currentRoomCode));
      } else {
        initialSent = true;
        sendInitialCommand();
      }
      return;
    }
    if ("game-state".equals(type)) {
      JSONObject nextRoom = msg.optJSONObject("room");
      if (nextRoom != null) {
        applyRoomState(nextRoom);
      }
      return;
    }
    if ("game-emote".equals(type)) {
      String name = msg.optString("name", "");
      String emote = msg.optString("emote", "");
      if (!emote.isEmpty()) {
        if (soundFx != null)
          soundFx.emote();
        showFloatingEmote(name.isEmpty() ? emote : (name + " " + emote));
      }
      return;
    }
    if ("game-left".equals(type)) {
      if (!leaving) {
        toast(I18n.t("Bạn đã rời bàn chơi."));
      }
      leaving = true;
      finish();
      return;
    }
    if ("game-error".equals(type)) {
      String err = msg.optString("message", I18n.t("Không thể thực hiện thao tác lúc này."));
      toast(err);
      if (room == null) {
        main.removeCallbacks(offlineFallback);
        showErrorStage(err);
      }
    }
  }

  private void applyRoomState(JSONObject nextRoom) {
    main.removeCallbacks(offlineFallback);
    this.room = nextRoom;
    String code = nextRoom.optString("code", "");
    if (!code.isEmpty())
      currentRoomCode = code;
    String gid = nextRoom.optString("gameId", gameId);
    if (!gid.isEmpty())
      gameId = gid;
    mySeat = nextRoom.optInt("mySeat", -1);
    turnDeadline = nextRoom.optLong("turnDeadline", 0L);

    String gName = nextRoom.optString("gameName", gameDisplayName(gameId));
    titleView.setText(I18n.t(gName));
    codePillText.setText(currentRoomCode.isEmpty() ? "" : "#" + currentRoomCode);

    String status = nextRoom.optString("status", "waiting");
    JSONObject state = nextRoom.optJSONObject("state");
    boolean finished = "finished".equals(status) || (state != null && state.optBoolean("finished"));
    boolean activeBoard = !"waiting".equals(status) && state != null;

    applyArenaAtmosphere(gameId, activeBoard);

    boolean canResign = "playing".equals(status) && !finished
        && ("caro".equals(gameId) || "chess".equals(gameId) || "ludo".equals(gameId));
    resignBtn.setVisibility(canResign ? View.VISIBLE : View.GONE);

    // Compact post-game reopen bar only when finished
    if (finished) {
      JSONObject res = nextRoom.optJSONObject("result");
      String summary = res != null && !res.optString("summary").isEmpty()
          ? res.optString("summary")
          : I18n.t("Ván đấu đã kết thúc · Chạm để xem kết quả");
      finishedSummaryText.setText(summary);
      finishedBar.setVisibility(View.VISIBLE);
    } else {
      finishedBar.setVisibility(View.GONE);
    }

    // Trigger low-latency procedural SFX on genuine state diffs (never on first
    // sync!)
    triggerStateDiffSounds(nextRoom, state, finished);

    if ("waiting".equals(status)) {
      mountedBoardGameId = "";
      lastResultKey = "";
      renderWaitingRoom(nextRoom);
    } else if (state != null) {
      renderActiveBoard(nextRoom, state);
    }

    main.removeCallbacks(timerTick);
    if (turnDeadline > 0L && "playing".equals(status) && !finished) {
      main.post(timerTick);
    } else {
      updateLiveCountdown(-1L);
    }

    if (finished) {
      JSONObject res = nextRoom.optJSONObject("result");
      String key = currentRoomCode + ":"
          + (res != null ? res.toString() : state != null ? state.optString("winnerSeat") : "end");
      if (!key.equals(lastResultKey)) {
        lastResultKey = key;
        main.postDelayed(() -> {
          if (!destroyed && !isFinishing() && room != null) {
            showResultSheet(room);
          }
        }, 560L);
      }
    } else {
      lastResultKey = "";
    }
  }

  private void triggerStateDiffSounds(JSONObject r, JSONObject st, boolean finished) {
    if (soundFx == null || st == null) {
      return;
    }
    int moveCount = st.optInt("moveCount", 0);
    int turnSeat = parseTurnSeat(st);
    boolean inCheck = st.optBoolean("inCheck");
    int dice = st.isNull("dice") ? 0 : st.optInt("dice", 0);
    int capCount = 0;
    JSONObject cap = st.optJSONObject("captured");
    if (cap != null) {
      JSONArray cw = cap.optJSONArray("w");
      JSONArray cb = cap.optJSONArray("b");
      capCount = (cw != null ? cw.length() : 0) + (cb != null ? cb.length() : 0);
    }
    JSONArray tokArr = st.optJSONArray("tokens");
    String tokensSig = tokArr != null ? tokArr.toString() : "";
    JSONObject trick = st.optJSONObject("currentTrick");
    String trickSig = trick != null ? trick.toString() : "";
    JSONObject ld = st.optJSONObject("lastDiscard");
    String lastDisc = ld != null ? (ld.optInt("seat", -1) + ":" + ld.optString("card", "")) : "";
    int deckCount = st.optInt("deckCount", -1);
    int meldsCount = countAllMelds(st.optJSONArray("melds"));
    String evKind = extractEventKind(st);

    if (!hasSoundBaseline || !currentRoomCode.equals(soundBaselineCode)) {
      hasSoundBaseline = true;
      soundBaselineCode = currentRoomCode;
      prevMoveCount = moveCount;
      prevCapturedCount = capCount;
      prevInCheck = inCheck;
      prevTurnSeat = turnSeat;
      prevDiceVal = dice;
      prevTokensSig = tokensSig;
      prevTrickSig = trickSig;
      prevLastDiscard = lastDisc;
      prevDeckCount = deckCount;
      prevMeldsCount = meldsCount;
      prevFinished = finished;
      return;
    }

    boolean playedPriority = false;
    if (finished && !prevFinished) {
      if (didIWin(r, st)) {
        soundFx.win();
      } else {
        soundFx.lose();
      }
      playedPriority = true;
    } else if ("caro".equals(gameId)) {
      if (moveCount > prevMoveCount) {
        soundFx.stone();
      }
    } else if ("chess".equals(gameId)) {
      if (inCheck && !prevInCheck) {
        soundFx.check();
        playedPriority = true;
      } else if (capCount > prevCapturedCount) {
        soundFx.chessCapture();
      } else if (moveCount > prevMoveCount) {
        soundFx.chessMove();
      }
    } else if ("ludo".equals(gameId)) {
      if ("kick".equals(evKind) && !tokensSig.equals(prevTokensSig)) {
        soundFx.ludoKick();
        playedPriority = true;
      } else if (dice > 0 && dice != prevDiceVal) {
        soundFx.dice();
      } else if (!tokensSig.equals(prevTokensSig)) {
        soundFx.ludoStep();
      }
    } else if ("tlmb".equals(gameId)) {
      String comboRaw = extractComboRaw(trick);
      if (!trickSig.equals(prevTrickSig) && !trickSig.isEmpty()) {
        if ("chop".equals(evKind) || "quad".equals(comboRaw)) {
          soundFx.special();
          playedPriority = true;
        } else {
          soundFx.cardPlay();
        }
      }
    } else if ("phom".equals(gameId)) {
      if (meldsCount > prevMeldsCount || "eat".equals(evKind) || "meld".equals(evKind) || "u".equals(evKind)) {
        if (meldsCount > prevMeldsCount || !lastDisc.equals(prevLastDiscard) || deckCount != prevDeckCount) {
          soundFx.special();
          playedPriority = true;
        }
      } else if (deckCount != prevDeckCount || !lastDisc.equals(prevLastDiscard)) {
        soundFx.cardPlay();
      }
    }

    // Soft warm bell cue when turn transitions to the player
    if (!playedPriority && !finished && turnSeat == mySeat && prevTurnSeat != mySeat && prevTurnSeat != -99) {
      soundFx.turn();
    }

    prevMoveCount = moveCount;
    prevCapturedCount = capCount;
    prevInCheck = inCheck;
    prevTurnSeat = turnSeat;
    prevDiceVal = dice;
    prevTokensSig = tokensSig;
    prevTrickSig = trickSig;
    prevLastDiscard = lastDisc;
    prevDeckCount = deckCount;
    prevMeldsCount = meldsCount;
    prevFinished = finished;
  }

  private void updateLiveCountdown(long remSec) {
    lastCountdownSec = remSec;
    String txt = remSec >= 0 ? (remSec + "s") : "";
    int turnSeat = (room != null && room.optJSONObject("state") != null)
        ? parseTurnSeat(room.optJSONObject("state"))
        : -1;
    boolean urgent = remSec >= 0 && remSec <= 8;

    if ("caro".equals(mountedBoardGameId) && caroOppStrip != null && caroMeStrip != null) {
      updateStripClock(caroOppStrip, turnSeat != mySeat && remSec >= 0, txt, urgent);
      updateStripClock(caroMeStrip, turnSeat == mySeat && remSec >= 0, txt, urgent);
    } else if ("chess".equals(mountedBoardGameId) && chessOppStrip != null && chessMeStrip != null) {
      updateStripClock(chessOppStrip, turnSeat != mySeat && remSec >= 0, txt, urgent);
      updateStripClock(chessMeStrip, turnSeat == mySeat && remSec >= 0, txt, urgent);
    } else if ("ludo".equals(mountedBoardGameId) && ludoClockText != null) {
      if (remSec >= 0) {
        ludoClockText.setText(txt);
        ludoClockText.setTextColor(urgent ? DANGER : ACCENT_TEXT);
        ludoClockText.setVisibility(View.VISIBLE);
      } else {
        ludoClockText.setVisibility(View.GONE);
      }
    } else if ("tlmb".equals(mountedBoardGameId) && tlmbTableView != null) {
      tlmbTableView.setCountdownSec(remSec);
    } else if ("phom".equals(mountedBoardGameId) && phomTableView != null) {
      phomTableView.setCountdownSec(remSec);
    }
  }

  private void updateStripClock(PlayerStripViews sv, boolean show, String txt, boolean urgent) {
    if (sv == null || sv.clockText == null)
      return;
    if (show) {
      sv.clockText.setText(txt);
      sv.clockText.setTextColor(urgent ? Color.WHITE : ACCENT_TEXT);
      sv.clockText.setBackground(round(urgent ? DANGER : SOFT, 999, 0));
      sv.clockText.setVisibility(View.VISIBLE);
    } else {
      sv.clockText.setVisibility(View.GONE);
    }
  }

  // ==================== WAITING ROOM ====================

  private void renderWaitingRoom(JSONObject r) {
    stageHost.removeAllViews();
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    LinearLayout box = col();
    box.setPadding(dp(18), dp(14), dp(18), dp(24));
    box.setGravity(Gravity.CENTER_HORIZONTAL);

    LinearLayout card = col();
    card.setPadding(dp(20), dp(20), dp(20), dp(20));
    card.setBackground(round(CARD, 24, LINE));
    card.setElevation(dp(2));

    GameHubArt art = new GameHubArt(this, gameId);
    LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-1, dp(112));
    ap.bottomMargin = dp(14);
    card.addView(art, ap);

    TextView h = text(I18n.t("Phòng chờ") + " · " + I18n.t(r.optString("gameName", gameDisplayName(gameId))),
        18, INK, true);
    h.setGravity(Gravity.CENTER);
    card.addView(h, new LinearLayout.LayoutParams(-1, -2));

    LinearLayout codeBox = col();
    codeBox.setGravity(Gravity.CENTER);
    codeBox.setPadding(dp(16), dp(12), dp(16), dp(12));
    codeBox.setBackground(pressable(SOFT, 16));
    codeBox.setOnClickListener(v -> copyRoomCode());
    codeBox.addView(text(I18n.t("MÃ BÀN (CHẠM ĐỂ SAO CHÉP)"), 11, MUTED, true));
    TextView bigCode = KinnectText.tabular(text(currentRoomCode, 28, ACCENT_TEXT, true));
    bigCode.setLetterSpacing(0.14f);
    codeBox.addView(bigCode);
    LinearLayout.LayoutParams cbp = new LinearLayout.LayoutParams(-1, -2);
    cbp.setMargins(0, dp(12), 0, dp(14));
    card.addView(codeBox, cbp);
    UiMetrics.enforceMinTouchTarget(codeBox, 48);

    JSONArray seats = r.optJSONArray("seats");
    int seatCount = 0;
    if (seats != null) {
      for (int i = 0; i < seats.length(); i++) {
        JSONObject s = seats.optJSONObject(i);
        if (s != null && (!s.optString("name").isEmpty() || !s.optString("userId").isEmpty()
            || s.optBoolean("isBot") || s.optBoolean("bot"))) {
          seatCount++;
        }
      }
    }
    int hostSeat = r.optInt("hostSeat", 0);
    int minPlayers = Math.max(2, r.optInt("minPlayers", 2));
    int defaultMax = ("caro".equals(gameId) || "chess".equals(gameId)) ? 2 : Math.max(seatCount, 4);
    int maxPlayers = r.optInt("maxPlayers", defaultMax);
    JSONObject opts = r.optJSONObject("options");
    if (maxPlayers <= 0 && opts != null && opts.optInt("maxPlayers") > 0) {
      maxPlayers = opts.optInt("maxPlayers");
    }
    if (maxPlayers < minPlayers)
      maxPlayers = defaultMax;

    TextView listTitle = text(I18n.t("Người chơi trong bàn") + " (" + seatCount + "/" + maxPlayers + ")", 13, MUTED,
        true);
    listTitle.setPadding(0, 0, 0, dp(6));
    card.addView(listTitle);

    for (int i = 0; i < Math.max(seatCount, maxPlayers); i++) {
      JSONObject s = seats != null && i < seats.length() ? seats.optJSONObject(i) : null;
      LinearLayout seatRow = row();
      seatRow.setPadding(dp(12), dp(10), dp(12), dp(10));
      seatRow.setBackground(round(WASH, 14, LINE));
      ImageView ic = icon(s != null ? "circle_check" : "clock", 18, s != null ? ONLINE : MUTED);
      seatRow.addView(ic, new LinearLayout.LayoutParams(dp(18), dp(18)));
      String label;
      if (s != null) {
        label = s.optString("name", I18n.t("Người chơi ") + (i + 1));
        if (s.optInt("seat", i) == mySeat)
          label += " (" + I18n.t("Bạn") + ")";
        if (s.optInt("seat", i) == hostSeat)
          label += " · " + I18n.t("Chủ bàn");
      } else {
        label = I18n.t("Đang chờ người chơi…");
      }
      TextView tv = text(label, 14, s != null ? INK : MUTED, s != null);
      tv.setPadding(dp(10), 0, 0, 0);
      seatRow.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));
      LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
      rp.bottomMargin = dp(6);
      card.addView(seatRow, rp);
    }

    boolean isHost = mySeat == hostSeat;
    Button inviteBtn = tonalPill(I18n.t("Mời bạn bè"), this::openInviteSheet);
    card.addView(inviteBtn, pillParams(dp(10), dp(6)));

    if (isHost) {
      Button fillBotsBtn = tonalPill(I18n.t("Thêm Bot & Chơi ngay"),
          () -> sendWs(NativeSocket.json("type", "game-fill-bots", "code", currentRoomCode)));
      card.addView(fillBotsBtn, pillParams(0, dp(6)));

      Button startBtn = primaryPill(I18n.t("Bắt đầu"),
          () -> sendWs(NativeSocket.json("type", "game-start", "code", currentRoomCode)));
      startBtn.setEnabled(seatCount >= minPlayers);
      startBtn.setAlpha(seatCount >= minPlayers ? 1f : 0.45f);
      card.addView(startBtn, pillParams(0, dp(4)));
    } else {
      TextView waitNote = text(I18n.t("Đang chờ chủ bàn bắt đầu ván đấu…"), 13, MUTED, false);
      waitNote.setGravity(Gravity.CENTER);
      waitNote.setPadding(0, dp(10), 0, dp(4));
      card.addView(waitNote, new LinearLayout.LayoutParams(-1, -2));
    }

    box.addView(card, new LinearLayout.LayoutParams(-1, -2));
    scroll.addView(box);
    stageHost.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
  }

  private void renderActiveBoard(JSONObject r, JSONObject state) {
    switch (gameId) {
      case "caro":
        renderCaroStage(r, state);
        break;
      case "chess":
        renderChessStage(r, state);
        break;
      case "ludo":
        renderLudoStage(r, state);
        break;
      case "tlmb":
        renderTlmbStage(r, state);
        break;
      case "phom":
        renderPhomStage(r, state);
        break;
      default:
        renderCaroStage(r, state);
        break;
    }
  }

  // ==================== TIGHT 1:1 BOARD ARENA LAYOUT ====================

  /**
   * Ergonomic pro-board container (Chess.com / Lichess standard):
   * hugs top player strip, exact 1:1 square board, optional quick bar, and bottom
   * player strip
   * tightly with balanced margins and ZERO giant empty white padding boxes!
   */
  private final class BoardArenaLayout extends ViewGroup {
    private final View topView;
    private final View boardView;
    private final View auxView;
    private final View bottomView;
    private final float boardAspect;
    private final int gapPx;
    private final int padH;
    private final int padV;

    BoardArenaLayout(Context ctx, View topView, View boardView, View auxView, View bottomView) {
      this(ctx, topView, boardView, auxView, bottomView, 1f);
    }

    BoardArenaLayout(Context ctx, View topView, View boardView, View auxView, View bottomView, float boardAspect) {
      super(ctx);
      this.boardAspect = boardAspect;
      this.topView = topView;
      this.boardView = boardView;
      this.auxView = auxView;
      this.bottomView = bottomView;
      this.gapPx = dp(8);
      this.padH = dp(10);
      this.padV = dp(6);
      if (topView != null)
        addView(topView);
      if (boardView != null)
        addView(boardView);
      if (auxView != null)
        addView(auxView);
      if (bottomView != null)
        addView(bottomView);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
      int totalW = MeasureSpec.getSize(widthMeasureSpec);
      int totalH = MeasureSpec.getSize(heightMeasureSpec);
      int availW = Math.max(0, totalW - padH * 2);
      int wExact = MeasureSpec.makeMeasureSpec(availW, MeasureSpec.EXACTLY);
      int hAtMost = MeasureSpec.makeMeasureSpec(Math.max(0, totalH), MeasureSpec.AT_MOST);

      int usedH = padV * 2;
      if (topView != null && topView.getVisibility() != View.GONE) {
        topView.measure(wExact, hAtMost);
        usedH += topView.getMeasuredHeight() + gapPx;
      }
      if (auxView != null && auxView.getVisibility() != View.GONE) {
        auxView.measure(wExact, hAtMost);
        usedH += auxView.getMeasuredHeight() + gapPx;
      }
      if (bottomView != null && bottomView.getVisibility() != View.GONE) {
        bottomView.measure(wExact, hAtMost);
        usedH += bottomView.getMeasuredHeight() + gapPx;
      }

      int availBoardH = Math.max(dp(180), totalH - usedH);
      int boardWidth = Math.max(0, Math.min(availW, Math.round(availBoardH * boardAspect)));
      if (boardView != null) {
        int width = MeasureSpec.makeMeasureSpec(boardWidth, MeasureSpec.EXACTLY);
        int height = MeasureSpec.makeMeasureSpec(Math.round(boardWidth / boardAspect), MeasureSpec.EXACTLY);
        boardView.measure(width, height);
      }
      setMeasuredDimension(totalW, totalH);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
      int w = r - l;
      int h = b - t;
      int contentH = 0;
      if (topView != null && topView.getVisibility() != View.GONE) {
        contentH += topView.getMeasuredHeight() + gapPx;
      }
      if (boardView != null) {
        contentH += boardView.getMeasuredHeight();
      }
      if (auxView != null && auxView.getVisibility() != View.GONE) {
        contentH += gapPx + auxView.getMeasuredHeight();
      }
      if (bottomView != null && bottomView.getVisibility() != View.GONE) {
        contentH += gapPx + bottomView.getMeasuredHeight();
      }

      int y = Math.max(padV, (h - contentH) / 2);
      if (topView != null && topView.getVisibility() != View.GONE) {
        int th = topView.getMeasuredHeight();
        topView.layout(padH, y, w - padH, y + th);
        y += th + gapPx;
      }
      if (boardView != null) {
        int bw = boardView.getMeasuredWidth();
        int bh = boardView.getMeasuredHeight();
        int bx = (w - bw) / 2;
        boardView.layout(bx, y, bx + bw, y + bh);
        y += bh;
      }
      if (auxView != null && auxView.getVisibility() != View.GONE) {
        y += gapPx;
        int ah = auxView.getMeasuredHeight();
        auxView.layout(padH, y, w - padH, y + ah);
        y += ah;
      }
      if (bottomView != null && bottomView.getVisibility() != View.GONE) {
        y += gapPx;
        int bh = bottomView.getMeasuredHeight();
        bottomView.layout(padH, y, w - padH, y + bh);
      }
    }
  }

  private static final class PlayerStripViews {
    LinearLayout root;
    View badgeView;
    TextView nameText;
    TextView subText;
    TextView statusPill;
    TextView clockText;
  }

  private PlayerStripViews buildPlayerStrip(View badgeView, View extraMiddle, View trailingControl) {
    PlayerStripViews sv = new PlayerStripViews();
    sv.root = row();
    sv.root.setPadding(dp(11), dp(8), dp(11), dp(8));
    sv.root.setBackground(round(CARD, 16, LINE));
    sv.root.setElevation(dp(1));
    sv.badgeView = badgeView;
    if (badgeView != null) {
      sv.root.addView(badgeView, new LinearLayout.LayoutParams(dp(34), dp(34)));
    }

    LinearLayout info = col();
    info.setPadding(dp(9), 0, dp(6), 0);
    LinearLayout topLine = row();
    sv.nameText = text("", 14, INK, true);
    sv.nameText.setSingleLine(true);
    sv.nameText.setEllipsize(TextUtils.TruncateAt.END);
    topLine.addView(sv.nameText, new LinearLayout.LayoutParams(-2, -2));

    sv.statusPill = text("", 10, Color.WHITE, true);
    sv.statusPill.setPadding(dp(7), dp(2), dp(7), dp(2));
    sv.statusPill.setVisibility(View.GONE);
    LinearLayout.LayoutParams spp = new LinearLayout.LayoutParams(-2, -2);
    spp.leftMargin = dp(6);
    topLine.addView(sv.statusPill, spp);
    info.addView(topLine);

    if (extraMiddle != null) {
      info.addView(extraMiddle, new LinearLayout.LayoutParams(-1, -2));
    } else {
      sv.subText = KinnectText.tabular(text("", 11, MUTED, false));
      sv.subText.setSingleLine(true);
      sv.subText.setEllipsize(TextUtils.TruncateAt.END);
      info.addView(sv.subText);
    }
    sv.root.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

    sv.clockText = KinnectText.tabular(text("", 12, ACCENT_TEXT, true));
    sv.clockText.setPadding(dp(9), dp(4), dp(9), dp(4));
    sv.clockText.setBackground(round(SOFT, 999, 0));
    sv.clockText.setVisibility(View.GONE);
    sv.root.addView(sv.clockText);

    if (trailingControl != null) {
      LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-2, UiMetrics.dpRaw(this, 40));
      tp.leftMargin = dp(6);
      sv.root.addView(trailingControl, tp);
    }
    return sv;
  }

  private void stylePlayerStripActive(PlayerStripViews sv, boolean active, int accentBorder) {
    if (sv == null || sv.root == null)
      return;
    GradientDrawable bg = round(active ? SOFT : CARD, 16, active ? accentBorder : LINE);
    if (active) {
      bg.setStroke(dp(2), accentBorder);
    }
    sv.root.setBackground(bg);
  }

  // ==================== 1. CỜ CARO ====================

  private void renderCaroStage(JSONObject r, JSONObject state) {
    if (!"caro".equals(mountedBoardGameId) || caroView == null) {
      mountedBoardGameId = "caro";
      stageHost.removeAllViews();

      int oppSeat = mySeat == 0 ? 1 : 0;
      CaroBadgeView oppBadge = new CaroBadgeView(this, oppSeat == 0 ? 1 : 2);
      caroOppStrip = buildPlayerStrip(oppBadge, null, null);

      caroView = new CaroBoardView(this);
      caroView.setListener((rowIdx, colIdx) -> {
        if (room == null)
          return;
        JSONObject st = room.optJSONObject("state");
        if (st == null || st.optBoolean("finished") || parseTurnSeat(st) != mySeat)
          return;
        UiMotion.hapticTap(caroView);
        sendAction(NativeSocket.json("kind", "place", "r", rowIdx, "c", colIdx));
      });

      caroZoomBtn = compactTonalPill(I18n.t("1.6×"), () -> {
        if (caroView != null) {
          boolean zoomed = caroView.toggleZoom();
          caroZoomBtn.setText(zoomed ? I18n.t("1×") : I18n.t("1.6×"));
        }
      });
      CaroBadgeView meBadge = new CaroBadgeView(this, mySeat == 1 ? 2 : 1);
      caroMeStrip = buildPlayerStrip(meBadge, null, caroZoomBtn);

      BoardArenaLayout arena = new BoardArenaLayout(this, caroOppStrip.root, caroView, null, caroMeStrip.root);
      stageHost.addView(arena, new FrameLayout.LayoutParams(-1, -1));
    }

    caroView.updateState(state, mySeat);
    int oppSeat = mySeat == 0 ? 1 : 0;
    int turnSeat = parseTurnSeat(state);
    boolean finished = state.optBoolean("finished");
    boolean oppTurn = !finished && turnSeat == oppSeat;
    boolean myTurn = !finished && turnSeat == mySeat;

    if (caroOppStrip.badgeView instanceof CaroBadgeView) {
      ((CaroBadgeView) caroOppStrip.badgeView).setPlayer(oppSeat == 0 ? 1 : 2);
    }
    if (caroMeStrip.badgeView instanceof CaroBadgeView) {
      ((CaroBadgeView) caroMeStrip.badgeView).setPlayer(mySeat == 1 ? 2 : 1);
    }

    int moves = state.optInt("moveCount", 0);
    boolean block2 = state.optBoolean("blockTwoEnds", true);

    caroOppStrip.nameText.setText(seatDisplayLabel(r, oppSeat, false));
    caroOppStrip.subText.setText((oppSeat == 0 ? I18n.t("Quân X") : I18n.t("Quân O"))
        + " · " + (oppTurn ? I18n.t("Đang suy nghĩ…") : (I18n.t("Nước đi: ") + moves)));
    stylePlayerStripActive(caroOppStrip, oppTurn, oppSeat == 0 ? 0xff7c3aed : 0xffe11d74);

    caroMeStrip.nameText.setText(I18n.t("Bạn"));
    caroMeStrip.subText.setText((mySeat == 1 ? I18n.t("Quân O") : I18n.t("Quân X"))
        + " · " + (block2 ? I18n.t("Chặn 2 đầu") : I18n.t("Tự do")));
    if (myTurn) {
      caroMeStrip.statusPill.setText(I18n.t("Lượt của bạn"));
      caroMeStrip.statusPill.setBackground(round(ONLINE, 999, 0));
      caroMeStrip.statusPill.setVisibility(View.VISIBLE);
    } else {
      caroMeStrip.statusPill.setVisibility(View.GONE);
    }
    stylePlayerStripActive(caroMeStrip, myTurn, ONLINE);
  }

  private final class CaroBadgeView extends View {
    private int player;
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);

    CaroBadgeView(Context ctx, int player) {
      super(ctx);
      this.player = player;
    }

    void setPlayer(int p) {
      if (this.player != p) {
        this.player = p;
        invalidate();
      }
    }

    @Override
    protected void onDraw(Canvas canvas) {
      int w = getWidth();
      int h = getHeight();
      if (w <= 0 || h <= 0)
        return;
      float s = Math.min(w, h);
      pFill.setColor(dark ? 0xff261d40 : 0xfff8ecd3);
      canvas.drawCircle(w * 0.5f, h * 0.5f, s * 0.48f, pFill);
      GameArtPrimitives.drawCaroStone(canvas, w * 0.5f, h * 0.5f, s * 0.82f, player, dark);
    }
  }

  private final class CaroBoardView extends View {
    private int boardSize = 15;
    private int[][] cells = new int[15][15];
    private int lastR = -1, lastC = -1;
    private final List<int[]> winLine = new ArrayList<>();
    private boolean canPlace = false;
    private boolean zoomed = false;
    private float panX = 0f, panY = 0f;
    private float downX, downY, lastTouchX, lastTouchY;
    private boolean dragging = false;
    private int cursorR = 7, cursorC = 7;
    private CaroTapListener listener;
    private android.view.accessibility.AccessibilityNodeProvider a11yProvider;

    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF outerRect = new RectF();
    private final RectF gridRect = new RectF();
    private final Path clipWell = new Path();

    CaroBoardView(Context ctx) {
      super(ctx);
      setFocusable(true);
      pStroke.setStyle(Paint.Style.STROKE);
      pStroke.setStrokeCap(Paint.Cap.ROUND);
      pStroke.setStrokeJoin(Paint.Join.ROUND);
      pText.setTextAlign(Paint.Align.CENTER);
      pText.setTypeface(ApprovedTypography.font(ctx, Typeface.BOLD));
    }

    void setListener(CaroTapListener l) {
      this.listener = l;
    }

    boolean toggleZoom() {
      zoomed = !zoomed;
      panX = 0f;
      panY = 0f;
      invalidate();
      return zoomed;
    }

    void updateState(JSONObject st, int seat) {
      boardSize = Math.max(5, st.optInt("size", 15));
      if (cells.length != boardSize) {
        cells = new int[boardSize][boardSize];
      }
      JSONArray rows = st.optJSONArray("board");
      boolean hasNeg = false;
      if (rows != null) {
        for (int r = 0; r < boardSize && r < rows.length(); r++) {
          JSONArray row = rows.optJSONArray(r);
          if (row == null)
            continue;
          for (int c = 0; c < boardSize && c < row.length(); c++) {
            if (!row.isNull(c) && row.optInt(c, 0) < 0) {
              hasNeg = true;
              break;
            }
          }
          if (hasNeg)
            break;
        }
        for (int r = 0; r < boardSize; r++) {
          JSONArray row = rows.optJSONArray(r);
          for (int c = 0; c < boardSize; c++) {
            if (row == null || c >= row.length() || row.isNull(c)) {
              cells[r][c] = 0;
            } else {
              String sVal = row.optString(c, "");
              if ("X".equalsIgnoreCase(sVal)) {
                cells[r][c] = 1;
              } else if ("O".equalsIgnoreCase(sVal)) {
                cells[r][c] = 2;
              } else {
                int raw = row.optInt(c, hasNeg ? -1 : 0);
                cells[r][c] = hasNeg ? (raw < 0 ? 0 : raw + 1) : raw;
              }
            }
          }
        }
      }
      JSONObject lm = st.optJSONObject("lastMove");
      if (lm != null) {
        lastR = lm.optInt("r", -1);
        lastC = lm.optInt("c", -1);
      } else {
        lastR = -1;
        lastC = -1;
      }
      winLine.clear();
      JSONArray wl = st.optJSONArray("winLine");
      if (wl != null) {
        for (int i = 0; i < wl.length(); i++) {
          JSONObject pt = wl.optJSONObject(i);
          if (pt != null) {
            winLine.add(new int[] { pt.optInt("r"), pt.optInt("c") });
          }
        }
      }
      canPlace = !st.optBoolean("finished") && parseTurnSeat(st) == seat;
      invalidate();
    }

    private float computeMetrics(float framePad) {
      int w = getWidth();
      int h = getHeight();
      float base = Math.min(w, h) - dp(2);
      outerRect.set((w - base) * 0.5f, (h - base) * 0.5f, (w + base) * 0.5f, (h + base) * 0.5f);
      float coordBand = dp(13f);
      float innerLeft = outerRect.left + framePad;
      float innerTop = outerRect.top + framePad;
      float innerSize = outerRect.width() - framePad * 2f;

      float baseGrid = innerSize - coordBand - dp(4f);
      float gridSize = zoomed ? baseGrid * 1.6f : baseGrid;
      float maxPan = Math.max(0f, (gridSize - baseGrid) * 0.5f + dp(8));
      panX = Math.max(-maxPan, Math.min(maxPan, panX));
      panY = Math.max(-maxPan, Math.min(maxPan, panY));

      float gx = innerLeft + coordBand + (baseGrid - gridSize) * 0.5f + panX;
      float gy = innerTop + coordBand + (baseGrid - gridSize) * 0.5f + panY;
      gridRect.set(gx, gy, gx + gridSize, gy + gridSize);
      return gridSize / boardSize;
    }

    @Override
    protected void onDraw(Canvas canvas) {
      super.onDraw(canvas);
      int w = getWidth();
      int h = getHeight();
      if (w <= 0 || h <= 0)
        return;

      float base = Math.min(w, h) - dp(2);
      outerRect.set((w - base) * 0.5f, (h - base) * 0.5f, (w + base) * 0.5f, (h + base) * 0.5f);
      float framePad = GameArtPrimitives.drawWoodBoardFrame(canvas, outerRect, dp(14), dark);
      float cell = computeMetrics(framePad);

      // Clip interior playing well cleanly so zooming/panning never bleeds over the
      // wood frame
      RectF well = new RectF(outerRect.left + framePad, outerRect.top + framePad,
          outerRect.right - framePad, outerRect.bottom - framePad);
      int save = canvas.save();
      clipWell.reset();
      clipWell.addRoundRect(well, dp(9), dp(9), Path.Direction.CW);
      canvas.clipPath(clipWell);

      // Coordinate ticks: A-O across top, 1-15 along left
      pText.setTextSize(Math.min(dp(8.5f), cell * 0.40f));
      pText.setColor(dark ? 0x99c4b5fd : 0xaa6b4423);
      Paint.FontMetrics fm = pText.getFontMetrics();
      for (int i = 0; i < boardSize; i++) {
        String colLbl = String.valueOf((char) ('A' + i));
        canvas.drawText(colLbl, gridRect.left + (i + 0.5f) * cell,
            gridRect.top - dp(3.5f), pText);
        String rowLbl = String.valueOf(i + 1);
        canvas.drawText(rowLbl, gridRect.left - dp(6.5f),
            gridRect.top + (i + 0.5f) * cell - (fm.ascent + fm.descent) * 0.5f, pText);
      }

      // Crisp Hinoki / Obsidian grid lines
      pStroke.setColor(dark ? 0x664d3d7d : 0x667c5329);
      pStroke.setStrokeWidth(Math.max(1f, dp(0.9f)));
      for (int i = 0; i <= boardSize; i++) {
        float x = gridRect.left + i * cell;
        float y = gridRect.top + i * cell;
        canvas.drawLine(x, gridRect.top, x, gridRect.bottom, pStroke);
        canvas.drawLine(gridRect.left, y, gridRect.right, y, pStroke);
      }

      // Outer grid accent border
      pStroke.setColor(dark ? 0xaa6f58b5 : 0x99704620);
      pStroke.setStrokeWidth(dp(1.4f));
      canvas.drawRect(gridRect, pStroke);

      // Traditional 5 star guide points (hoshi)
      if (boardSize == 15) {
        pFill.setColor(dark ? 0xff7c66b8 : 0xff7a5026);
        int[][] stars = { { 3, 3 }, { 3, 11 }, { 7, 7 }, { 11, 3 }, { 11, 11 } };
        for (int[] s : stars) {
          canvas.drawCircle(gridRect.left + (s[1] + 0.5f) * cell,
              gridRect.top + (s[0] + 0.5f) * cell, Math.max(dp(2.2f), cell * 0.11f), pFill);
        }
      }

      // Last move glow + golden corner brackets
      if (lastR >= 0 && lastR < boardSize && lastC >= 0 && lastC < boardSize) {
        float lx = gridRect.left + lastC * cell;
        float ly = gridRect.top + lastR * cell;
        pFill.setColor(dark ? 0x38fbbf24 : 0x33f59e0b);
        canvas.drawRect(lx + 1, ly + 1, lx + cell - 1, ly + cell - 1, pFill);
        GameArtPrimitives.drawCornerBrackets(canvas, lx, ly, cell, 0xfff59e0b, Math.max(dp(1.6f), cell * 0.09f));
      }

      // Keyboard focus cursor highlight
      if (isFocused() && cursorR >= 0 && cursorR < boardSize && cursorC >= 0 && cursorC < boardSize) {
        float fx = gridRect.left + cursorC * cell;
        float fy = gridRect.top + cursorR * cell;
        GameArtPrimitives.drawCornerBrackets(canvas, fx, fy, cell, dark ? 0xffa78bfa : 0xff5b21b6,
            Math.max(dp(1.8f), cell * 0.1f));
      }

      // Sculpted dimensional X & O stones
      for (int r = 0; r < boardSize; r++) {
        for (int c = 0; c < boardSize; c++) {
          int v = cells[r][c];
          if (v == 0)
            continue;
          float cx = gridRect.left + (c + 0.5f) * cell;
          float cy = gridRect.top + (r + 0.5f) * cell;
          GameArtPrimitives.drawCaroStone(canvas, cx, cy, cell, v, dark);
        }
      }

      // Luminous triple-layer golden win-line beam + sparkles
      if (winLine.size() >= 2) {
        int[] first = winLine.get(0);
        int[] last = winLine.get(winLine.size() - 1);
        float x1 = gridRect.left + (first[1] + 0.5f) * cell;
        float y1 = gridRect.top + (first[0] + 0.5f) * cell;
        float x2 = gridRect.left + (last[1] + 0.5f) * cell;
        float y2 = gridRect.top + (last[0] + 0.5f) * cell;
        pStroke.setColor(0x55fbbf24);
        pStroke.setStrokeWidth(Math.max(dp(8f), cell * 0.42f));
        canvas.drawLine(x1, y1, x2, y2, pStroke);
        pStroke.setColor(0xfffbbf24);
        pStroke.setStrokeWidth(Math.max(dp(3.5f), cell * 0.18f));
        canvas.drawLine(x1, y1, x2, y2, pStroke);
        pStroke.setColor(0xf0fffbeb);
        pStroke.setStrokeWidth(Math.max(dp(1.3f), cell * 0.07f));
        canvas.drawLine(x1, y1, x2, y2, pStroke);

        GameArtPrimitives.drawSparkle(canvas, x1, y1, cell * 0.34f, 0xfffef08a);
        GameArtPrimitives.drawSparkle(canvas, x2, y2, cell * 0.34f, 0xfffef08a);
        GameArtPrimitives.drawSparkle(canvas, (x1 + x2) * 0.5f, (y1 + y2) * 0.5f, cell * 0.28f, 0xffffffff);
      }

      canvas.restoreToCount(save);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
      int act = ev.getActionMasked();
      if (act == MotionEvent.ACTION_DOWN) {
        downX = lastTouchX = ev.getX();
        downY = lastTouchY = ev.getY();
        dragging = false;
        return true;
      }
      if (act == MotionEvent.ACTION_MOVE) {
        float dx = ev.getX() - lastTouchX;
        float dy = ev.getY() - lastTouchY;
        if (zoomed && (Math.hypot(ev.getX() - downX, ev.getY() - downY) > dp(8))) {
          dragging = true;
        }
        if (dragging) {
          panX += dx;
          panY += dy;
          lastTouchX = ev.getX();
          lastTouchY = ev.getY();
          invalidate();
        }
        return true;
      }
      if (act == MotionEvent.ACTION_UP) {
        if (!dragging && canPlace && listener != null) {
          float base = Math.min(getWidth(), getHeight()) - dp(2);
          float framePad = Math.max(4f, Math.min(base * 0.042f, 22f));
          float cell = computeMetrics(framePad);
          float tx = ev.getX();
          float ty = ev.getY();
          if (gridRect.contains(tx, ty)) {
            int c = (int) ((tx - gridRect.left) / cell);
            int r = (int) ((ty - gridRect.top) / cell);
            if (r >= 0 && r < boardSize && c >= 0 && c < boardSize) {
              cursorR = r;
              cursorC = c;
              if (cells[r][c] == 0) {
                listener.onPlace(r, c);
              }
            }
          }
        }
        return true;
      }
      return super.onTouchEvent(ev);
    }

    @Override
    public boolean onKeyDown(int keyCode, android.view.KeyEvent event) {
      if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP && cursorR > 0) {
        cursorR--;
        announceCell(cursorR, cursorC);
        invalidate();
        return true;
      }
      if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN && cursorR < boardSize - 1) {
        cursorR++;
        announceCell(cursorR, cursorC);
        invalidate();
        return true;
      }
      if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT && cursorC > 0) {
        cursorC--;
        announceCell(cursorR, cursorC);
        invalidate();
        return true;
      }
      if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && cursorC < boardSize - 1) {
        cursorC++;
        announceCell(cursorR, cursorC);
        invalidate();
        return true;
      }
      if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER
          || keyCode == android.view.KeyEvent.KEYCODE_ENTER
          || keyCode == android.view.KeyEvent.KEYCODE_SPACE) {
        if (canPlace && listener != null && cursorR >= 0 && cursorR < boardSize
            && cursorC >= 0 && cursorC < boardSize && cells[cursorR][cursorC] == 0) {
          listener.onPlace(cursorR, cursorC);
        }
        return true;
      }
      return super.onKeyDown(keyCode, event);
    }

    private String cellLabel(int r, int c) {
      char col = (char) ('A' + c);
      int v = (r >= 0 && r < boardSize && c >= 0 && c < boardSize) ? cells[r][c] : 0;
      String state = v == 1 ? I18n.t("Quân X") : (v == 2 ? I18n.t("Quân O") : I18n.t("Ô trống"));
      return I18n.t("Hàng") + " " + (r + 1) + " " + I18n.t("cột") + " " + col + ", " + state;
    }

    private void announceCell(int r, int c) {
      announceForAccessibility(cellLabel(r, c));
    }

    @Override
    public android.view.accessibility.AccessibilityNodeProvider getAccessibilityNodeProvider() {
      if (a11yProvider == null) {
        a11yProvider = new android.view.accessibility.AccessibilityNodeProvider() {
          @Override
          public android.view.accessibility.AccessibilityNodeInfo createAccessibilityNodeInfo(int virtualViewId) {
            android.view.accessibility.AccessibilityNodeInfo info;
            if (virtualViewId == android.view.accessibility.AccessibilityNodeProvider.HOST_VIEW_ID) {
              info = android.view.accessibility.AccessibilityNodeInfo.obtain(CaroBoardView.this);
              onInitializeAccessibilityNodeInfo(info);
              for (int r = 0; r < boardSize; r++) {
                for (int c = 0; c < boardSize; c++) {
                  info.addChild(CaroBoardView.this, r * boardSize + c);
                }
              }
              return info;
            }
            int total = boardSize * boardSize;
            if (virtualViewId < 0 || virtualViewId >= total)
              return null;
            int r = virtualViewId / boardSize;
            int c = virtualViewId % boardSize;
            info = android.view.accessibility.AccessibilityNodeInfo.obtain(CaroBoardView.this, virtualViewId);
            info.setParent(CaroBoardView.this);
            info.setClassName(android.widget.Button.class.getName());
            info.setPackageName(getContext().getPackageName());
            info.setContentDescription(cellLabel(r, c));
            info.setEnabled(canPlace && cells[r][c] == 0);
            info.setClickable(canPlace && cells[r][c] == 0);
            if (canPlace && cells[r][c] == 0) {
              info.addAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
            }
            float base = Math.min(getWidth(), getHeight()) - dp(2);
            float framePad = Math.max(4f, Math.min(base * 0.042f, 22f));
            float cell = computeMetrics(framePad);
            int[] loc = new int[2];
            getLocationOnScreen(loc);
            android.graphics.Rect localBounds = new android.graphics.Rect(
                Math.round(gridRect.left + c * cell),
                Math.round(gridRect.top + r * cell),
                Math.round(gridRect.left + (c + 1) * cell),
                Math.round(gridRect.top + (r + 1) * cell));
            info.setBoundsInParent(localBounds);
            android.graphics.Rect screenBounds = new android.graphics.Rect(localBounds);
            screenBounds.offset(loc[0], loc[1]);
            info.setBoundsInScreen(screenBounds);
            return info;
          }

          @Override
          public boolean performAction(int virtualViewId, int action, Bundle arguments) {
            if (virtualViewId == android.view.accessibility.AccessibilityNodeProvider.HOST_VIEW_ID) {
              return CaroBoardView.this.performAccessibilityAction(action, arguments);
            }
            int total = boardSize * boardSize;
            if (virtualViewId < 0 || virtualViewId >= total)
              return false;
            int r = virtualViewId / boardSize;
            int c = virtualViewId % boardSize;
            if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
                && canPlace && listener != null && cells[r][c] == 0) {
              cursorR = r;
              cursorC = c;
              listener.onPlace(r, c);
              return true;
            }
            return false;
          }
        };
      }
      return a11yProvider;
    }
  }

  private interface CaroTapListener {
    void onPlace(int r, int c);
  }

  // ==================== 2. CỜ VUA ====================

  private void renderChessStage(JSONObject r, JSONObject state) {
    if (!"chess".equals(mountedBoardGameId) || chessView == null) {
      mountedBoardGameId = "chess";
      chessSelectedSq = "";
      stageHost.removeAllViews();

      boolean flipped = mySeat == 1;
      ChessBadgeView oppBadge = new ChessBadgeView(this, flipped ? "wK" : "bK");
      chessOppCapView = new CapturedPiecesView(this);
      chessOppStrip = buildPlayerStrip(oppBadge, chessOppCapView, null);

      chessView = new ChessBoardView(this);
      chessView.setListener(this::onChessSquareTap);

      ChessBadgeView meBadge = new ChessBadgeView(this, flipped ? "bK" : "wK");
      chessMeCapView = new CapturedPiecesView(this);
      chessMeStrip = buildPlayerStrip(meBadge, chessMeCapView, null);

      BoardArenaLayout arena = new BoardArenaLayout(this, chessOppStrip.root, chessView, null, chessMeStrip.root);
      stageHost.addView(arena, new FrameLayout.LayoutParams(-1, -1));
    }

    chessView.updateState(state, mySeat, chessSelectedSq);
    boolean flipped = mySeat == 1;
    int oppSeat = flipped ? 0 : 1;
    int turnSeat = parseTurnSeat(state);
    boolean finished = state.optBoolean("finished");
    boolean inCheck = state.optBoolean("inCheck");

    if (chessOppStrip.badgeView instanceof ChessBadgeView) {
      ((ChessBadgeView) chessOppStrip.badgeView).setPiece(flipped ? "wK" : "bK");
    }
    if (chessMeStrip.badgeView instanceof ChessBadgeView) {
      ((ChessBadgeView) chessMeStrip.badgeView).setPiece(flipped ? "bK" : "wK");
    }

    chessOppStrip.nameText.setText(seatDisplayLabel(r, oppSeat, false));
    chessMeStrip.nameText.setText(I18n.t("Bạn") + " · " + (flipped ? I18n.t("Đen") : I18n.t("Trắng")));

    boolean oppTurn = !finished && turnSeat == oppSeat;
    boolean myTurn = !finished && turnSeat == mySeat;

    if (oppTurn && inCheck) {
      chessOppStrip.statusPill.setText(I18n.t("Chiếu!"));
      chessOppStrip.statusPill.setBackground(round(DANGER, 999, 0));
      chessOppStrip.statusPill.setVisibility(View.VISIBLE);
    } else {
      chessOppStrip.statusPill.setVisibility(View.GONE);
    }
    if (myTurn && inCheck) {
      chessMeStrip.statusPill.setText(I18n.t("Bị chiếu!"));
      chessMeStrip.statusPill.setBackground(round(DANGER, 999, 0));
      chessMeStrip.statusPill.setVisibility(View.VISIBLE);
    } else if (myTurn) {
      chessMeStrip.statusPill.setText(I18n.t("Lượt của bạn"));
      chessMeStrip.statusPill.setBackground(round(ONLINE, 999, 0));
      chessMeStrip.statusPill.setVisibility(View.VISIBLE);
    } else {
      chessMeStrip.statusPill.setVisibility(View.GONE);
    }

    stylePlayerStripActive(chessOppStrip, oppTurn, inCheck && oppTurn ? DANGER : ACCENT);
    stylePlayerStripActive(chessMeStrip, myTurn, inCheck && myTurn ? DANGER : ONLINE);

    JSONObject cap = state.optJSONObject("captured");
    List<String> wCap = normalizeCapturedList(cap != null ? cap.optJSONArray("w") : null, "b");
    List<String> bCap = normalizeCapturedList(cap != null ? cap.optJSONArray("b") : null, "w");
    chessOppCapView.setPieces(flipped ? wCap : bCap);
    chessMeCapView.setPieces(flipped ? bCap : wCap);
  }

  private static List<String> normalizeCapturedList(JSONArray arr, String defaultColorPrefix) {
    List<String> out = new ArrayList<>();
    if (arr == null)
      return out;
    for (int i = 0; i < arr.length(); i++) {
      String c = arr.optString(i, "").trim();
      if (c.isEmpty())
        continue;
      if (c.length() == 1) {
        out.add(defaultColorPrefix + c.toUpperCase(Locale.ROOT));
      } else {
        out.add(c);
      }
    }
    return out;
  }

  private final class ChessBadgeView extends View {
    private String piece;
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);

    ChessBadgeView(Context ctx, String piece) {
      super(ctx);
      this.piece = piece;
    }

    void setPiece(String p) {
      if (p != null && !p.equals(this.piece)) {
        this.piece = p;
        invalidate();
      }
    }

    @Override
    protected void onDraw(Canvas canvas) {
      int w = getWidth();
      int h = getHeight();
      if (w <= 0 || h <= 0)
        return;
      float s = Math.min(w, h);
      boolean isWhite = piece != null && piece.startsWith("w");
      pFill.setColor(isWhite ? 0xff6e5b9a : 0xffe8dfd0);
      canvas.drawCircle(w * 0.5f, h * 0.5f, s * 0.48f, pFill);
      GameArtPrimitives.drawChessPiece(canvas, piece, w * 0.5f, h * 0.52f, s * 0.86f);
    }
  }

  /**
   * Renders captured chess pieces as sleek mini sculpted Staunton vector
   * silhouettes.
   */
  private final class CapturedPiecesView extends View {
    private final List<String> pieces = new ArrayList<>();
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);

    CapturedPiecesView(Context ctx) {
      super(ctx);
      pText.setTypeface(ApprovedTypography.font(ctx, Typeface.NORMAL));
      pText.setTextSize(dp(11));
      pText.setColor(MUTED);
    }

    void setPieces(List<String> list) {
      pieces.clear();
      if (list != null)
        pieces.addAll(list);
      invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
      setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(20));
    }

    @Override
    protected void onDraw(Canvas canvas) {
      int w = getWidth();
      int h = getHeight();
      if (w <= 0 || h <= 0)
        return;
      if (pieces.isEmpty()) {
        Paint.FontMetrics fm = pText.getFontMetrics();
        canvas.drawText(I18n.t("Chưa ăn quân"), 0f, h * 0.5f - (fm.ascent + fm.descent) * 0.5f, pText);
        return;
      }
      float ps = Math.min(h * 0.96f, dp(19));
      float step = Math.min(ps * 0.72f, pieces.size() > 1 ? (w - ps) / (float) (pieces.size() - 1) : ps);
      for (int i = 0; i < pieces.size(); i++) {
        float cx = ps * 0.5f + i * step;
        GameArtPrimitives.drawChessPiece(canvas, pieces.get(i), cx, h * 0.52f, ps);
      }
    }
  }

  private void onChessSquareTap(String sq) {
    if (room == null || chessView == null)
      return;
    JSONObject state = room.optJSONObject("state");
    if (state == null || state.optBoolean("finished") || parseTurnSeat(state) != mySeat)
      return;
    Map<String, List<String>> legal = parseChessLegalMoves(state.optJSONObject("legalMoves"));

    if (!chessSelectedSq.isEmpty()) {
      List<String> targets = legal.get(chessSelectedSq);
      if (targets != null && containsTargetSquare(targets, sq)) {
        String piece = chessView.pieceAt(chessSelectedSq);
        boolean isPawnPromo = ("wP".equals(piece) && sq.endsWith("8")) || ("bP".equals(piece) && sq.endsWith("1"));
        final String fromSq = chessSelectedSq;
        chessSelectedSq = "";
        chessView.setSelectedSq("");
        UiMotion.hapticTap(chessView);
        if (isPawnPromo && localMatch == null) {
          openPromotionSheet(fromSq, sq);
        } else {
          sendAction(NativeSocket.json("kind", "move", "from", fromSq, "to", sq));
        }
        return;
      }
    }

    if (legal.containsKey(sq) && !legal.get(sq).isEmpty()) {
      chessSelectedSq = sq;
      UiMotion.hapticTick(chessView);
      if (soundFx != null)
        soundFx.cardSelect();
    } else {
      chessSelectedSq = "";
    }
    chessView.setSelectedSq(chessSelectedSq);
  }

  private void openPromotionSheet(final String fromSq, final String toSq) {
    final String[] codes = { "q", "r", "b", "n" };
    CharSequence[] labels = {
        I18n.t("Hậu"),
        I18n.t("Xe"),
        I18n.t("Tượng"),
        I18n.t("Mã")
    };
    dismissActiveDialog();
    activeDialog = new Sheet(this)
        .setTitle(I18n.t("Phong cấp quân Tốt"))
        .setItems(labels, (d, which) -> sendAction(
            NativeSocket.json("kind", "move", "from", fromSq, "to", toSq, "promotion", codes[which])))
        .setNegativeButton(I18n.t("Hủy"), null)
        .show();
  }

  private static boolean containsTargetSquare(List<String> targets, String sq) {
    for (String t : targets) {
      if (t.equals(sq) || (t.length() >= 2 && t.substring(0, 2).equals(sq)))
        return true;
    }
    return false;
  }

  private static Map<String, List<String>> parseChessLegalMoves(JSONObject obj) {
    Map<String, List<String>> out = new HashMap<>();
    if (obj == null)
      return out;
    Iterator<String> keys = obj.keys();
    while (keys.hasNext()) {
      String from = keys.next();
      JSONArray arr = obj.optJSONArray(from);
      if (arr == null)
        continue;
      List<String> list = new ArrayList<>();
      for (int i = 0; i < arr.length(); i++) {
        String s = arr.optString(i, "");
        if (!s.isEmpty())
          list.add(s);
      }
      out.put(from, list);
    }
    return out;
  }

  private interface ChessTapListener {
    void onSquareTap(String sq);
  }

  private final class ChessBoardView extends View {
    private final String[][] board = new String[8][8];
    private Map<String, List<String>> legalMoves = new HashMap<>();
    private String selectedSq = "";
    private String lastFrom = "", lastTo = "";
    private boolean inCheck = false;
    private int turnSeat = 0;
    private boolean flipped = false;
    private ChessTapListener listener;

    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF outerRect = new RectF();
    private final RectF gridRect = new RectF();
    private final Path clipBoard = new Path();

    ChessBoardView(Context ctx) {
      super(ctx);
      pStroke.setStyle(Paint.Style.STROKE);
      pText.setTextAlign(Paint.Align.CENTER);
      pText.setTypeface(ApprovedTypography.font(ctx, Typeface.BOLD));
    }

    void setListener(ChessTapListener l) {
      this.listener = l;
    }

    void setSelectedSq(String sq) {
      this.selectedSq = sq == null ? "" : sq;
      invalidate();
    }

    String pieceAt(String sq) {
      if (sq == null || sq.length() < 2)
        return "";
      int c = sq.charAt(0) - 'a';
      int r = 8 - (sq.charAt(1) - '0');
      if (r < 0 || r >= 8 || c < 0 || c >= 8)
        return "";
      return board[r][c] == null ? "" : board[r][c];
    }

    void updateState(JSONObject st, int seat, String sel) {
      this.flipped = seat == 1;
      this.turnSeat = parseTurnSeat(st);
      this.inCheck = st.optBoolean("inCheck");
      this.legalMoves = parseChessLegalMoves(st.optJSONObject("legalMoves"));
      if (sel != null && legalMoves.containsKey(sel)) {
        this.selectedSq = sel;
      } else {
        this.selectedSq = "";
      }
      JSONArray rows = st.optJSONArray("board");
      for (int r = 0; r < 8; r++) {
        JSONArray row = rows != null ? rows.optJSONArray(r) : null;
        for (int c = 0; c < 8; c++) {
          board[r][c] = (row == null || row.isNull(c)) ? "" : row.optString(c, "");
        }
      }
      JSONObject lm = st.optJSONObject("lastMove");
      lastFrom = lm != null ? lm.optString("from", "") : "";
      lastTo = lm != null ? lm.optString("to", "") : "";
      invalidate();
    }

    private String sqName(int r, int c) {
      return "" + (char) ('a' + c) + (8 - r);
    }

    @Override
    protected void onDraw(Canvas canvas) {
      super.onDraw(canvas);
      int w = getWidth();
      int h = getHeight();
      if (w <= 0 || h <= 0)
        return;

      float base = Math.min(w, h) - dp(2);
      outerRect.set((w - base) * 0.5f, (h - base) * 0.5f, (w + base) * 0.5f, (h + base) * 0.5f);
      float framePad = GameArtPrimitives.drawWoodBoardFrame(canvas, outerRect, dp(14), dark);

      float boardLeft = outerRect.left + framePad;
      float boardTop = outerRect.top + framePad;
      float boardSize = outerRect.width() - framePad * 2f;
      float cell = boardSize / 8f;
      gridRect.set(boardLeft, boardTop, boardLeft + boardSize, boardTop + boardSize);

      List<String> targets = legalMoves.get(selectedSq);
      Set<String> targetSquares = new HashSet<>();
      if (targets != null) {
        for (String t : targets) {
          if (t.length() >= 2)
            targetSquares.add(t.substring(0, 2));
        }
      }

      int lightSq = dark ? 0xffd7cee6 : 0xfff4ebdc;
      int darkSq = dark ? 0xff5a4684 : 0xff6e5b9a;

      int save = canvas.save();
      clipBoard.reset();
      clipBoard.addRoundRect(gridRect, dp(6), dp(6), Path.Direction.CW);
      canvas.clipPath(clipBoard);

      for (int dr = 0; dr < 8; dr++) {
        for (int dc = 0; dc < 8; dc++) {
          int r = flipped ? 7 - dr : dr;
          int c = flipped ? 7 - dc : dc;
          String sq = sqName(r, c);
          float x = boardLeft + dc * cell;
          float y = boardTop + dr * cell;

          boolean isLight = ((r + c) & 1) == 0;
          pFill.setShader(null);
          pFill.setColor(isLight ? lightSq : darkSq);
          canvas.drawRect(x, y, x + cell, y + cell, pFill);

          // Warm amber last-move highlight
          if (sq.equals(lastFrom) || sq.equals(lastTo)) {
            pFill.setColor(0x5ef59e0b);
            canvas.drawRect(x, y, x + cell, y + cell, pFill);
          }

          // Amethyst selected-square highlight
          if (sq.equals(selectedSq)) {
            pFill.setColor(0x5c7c3aed);
            canvas.drawRect(x, y, x + cell, y + cell, pFill);
            pStroke.setColor(0xffc4b5fd);
            pStroke.setStrokeWidth(dp(2.2f));
            canvas.drawRect(x + dp(1.2f), y + dp(1.2f), x + cell - dp(1.2f), y + cell - dp(1.2f), pStroke);
          }

          // Radial crimson danger glow under King in check
          String piece = board[r][c];
          if (inCheck && ((turnSeat == 0 && "wK".equals(piece)) || (turnSeat == 1 && "bK".equals(piece)))) {
            pFill.setAlpha(255);
            pFill.setShader(new RadialGradient(
                x + cell * 0.5f, y + cell * 0.5f, cell * 0.55f,
                new int[] { 0xeeef4444, 0xaa991b1b, 0x00991b1b },
                new float[] { 0f, 0.55f, 1f }, Shader.TileMode.CLAMP));
            canvas.drawRect(x, y, x + cell, y + cell, pFill);
            pFill.setShader(null);
          }

          // Subtle coordinate labels on board edge corners
          pText.setTextSize(cell * 0.19f);
          if (dc == 0) {
            pText.setTextAlign(Paint.Align.LEFT);
            pText.setColor(isLight ? 0xbb5a4684 : 0xccfff8eb);
            canvas.drawText(String.valueOf(8 - r), x + dp(2.2f), y + cell * 0.24f, pText);
          }
          if (dr == 7) {
            pText.setTextAlign(Paint.Align.RIGHT);
            pText.setColor(isLight ? 0xbb5a4684 : 0xccfff8eb);
            canvas.drawText(String.valueOf((char) ('a' + c)), x + cell - dp(2.2f), y + cell - dp(2.2f), pText);
          }

          // Bespoke sculpted Staunton Tournament vector piece (ZERO Unicode glyphs!)
          if (piece != null && !piece.isEmpty()) {
            GameArtPrimitives.drawChessPiece(canvas, piece, x + cell * 0.5f, y + cell * 0.5f, cell);
          }

          // Translucent legal-move dot & capture corner brackets
          if (targetSquares.contains(sq)) {
            if (piece != null && !piece.isEmpty()) {
              GameArtPrimitives.drawCornerBrackets(canvas, x, y, cell, 0xff22c55e, Math.max(dp(2.4f), cell * 0.085f));
            } else {
              pFill.setColor(0x3810b981);
              canvas.drawCircle(x + cell * 0.5f, y + cell * 0.5f, cell * 0.23f, pFill);
              pFill.setColor(0xb810b981);
              canvas.drawCircle(x + cell * 0.5f, y + cell * 0.5f, cell * 0.145f, pFill);
            }
          }
        }
      }

      canvas.restoreToCount(save);

      // Gold hairline around playing grid
      pStroke.setColor(0x66e8c468);
      pStroke.setStrokeWidth(dp(1.1f));
      canvas.drawRoundRect(gridRect, dp(6), dp(6), pStroke);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
      if (ev.getActionMasked() == MotionEvent.ACTION_UP && listener != null) {
        if (gridRect.contains(ev.getX(), ev.getY())) {
          float cell = gridRect.width() / 8f;
          int dc = Math.max(0, Math.min(7, (int) ((ev.getX() - gridRect.left) / cell)));
          int dr = Math.max(0, Math.min(7, (int) ((ev.getY() - gridRect.top) / cell)));
          int r = flipped ? 7 - dr : dr;
          int c = flipped ? 7 - dc : dc;
          listener.onSquareTap(sqName(r, c));
        }
        return true;
      }
      return ev.getActionMasked() == MotionEvent.ACTION_DOWN || super.onTouchEvent(ev);
    }
  }

  // ==================== 3. CỜ CÁ NGỰA ====================

  private void renderLudoStage(JSONObject r, JSONObject state) {
    if (!"ludo".equals(mountedBoardGameId) || ludoView == null) {
      mountedBoardGameId = "ludo";
      lastAnimatedDice = -1;
      stageHost.removeAllViews();

      // Spacious 2-per-row color-coded player roster (zero ugly name truncation!)
      ludoRosterBox = col();

      ludoView = new LudoBoardView(this);
      ludoView.setListener(tokenIdx -> {
        UiMotion.hapticTap(ludoView);
        sendAction(NativeSocket.json("kind", "move", "token", tokenIdx));
      });

      ludoQuickRow = row();
      ludoQuickRow.setGravity(Gravity.CENTER);
      ludoQuickRow.setVisibility(View.GONE);

      // Clean Bottom Dice Dock: 3D beveled die + concise turn/event status + bold
      // Roll button
      LinearLayout controls = row();
      controls.setPadding(dp(12), dp(9), dp(12), dp(9));
      controls.setBackground(round(CARD, 18, LINE));
      controls.setElevation(dp(2));

      ludoDiceView = new DiceView(this);
      controls.addView(ludoDiceView, new LinearLayout.LayoutParams(dp(54), dp(54)));

      LinearLayout mid = col();
      mid.setPadding(dp(10), 0, dp(8), 0);
      LinearLayout statusRow = row();
      ludoTurnTitle = text("", 14, INK, true);
      ludoTurnTitle.setSingleLine(true);
      ludoTurnTitle.setEllipsize(TextUtils.TruncateAt.END);
      statusRow.addView(ludoTurnTitle, new LinearLayout.LayoutParams(0, -2, 1f));

      ludoClockText = KinnectText.tabular(text("", 11, ACCENT_TEXT, true));
      ludoClockText.setPadding(dp(7), dp(2), dp(7), dp(2));
      ludoClockText.setBackground(round(SOFT, 999, 0));
      ludoClockText.setVisibility(View.GONE);
      LinearLayout.LayoutParams lcp = new LinearLayout.LayoutParams(-2, -2);
      lcp.leftMargin = dp(6);
      statusRow.addView(ludoClockText, lcp);
      mid.addView(statusRow, new LinearLayout.LayoutParams(-1, -2));

      ludoHintText = text(I18n.t("Tung xúc xắc để bắt đầu"), 12, MUTED, false);
      ludoHintText.setMaxLines(2);
      ludoHintText.setEllipsize(TextUtils.TruncateAt.END);
      ludoHintText.setPadding(0, dp(2), 0, 0);
      mid.addView(ludoHintText);
      controls.addView(mid, new LinearLayout.LayoutParams(0, -2, 1f));

      ludoRollBtn = primaryPill(I18n.t("Tung"), () -> {
        UiMotion.hapticTap(ludoRollBtn);
        sendAction(NativeSocket.json("kind", "roll"));
      });
      controls.addView(ludoRollBtn, new LinearLayout.LayoutParams(-2, UiMetrics.dpRaw(this, 48)));

      BoardArenaLayout arena = new BoardArenaLayout(this, ludoRosterBox, ludoView, ludoQuickRow, controls);
      stageHost.addView(arena, new FrameLayout.LayoutParams(-1, -1));
    }

    renderLudoRoster(r, state);
    ludoView.updateState(state, mySeat);

    int dice = state.isNull("dice") ? 0 : state.optInt("dice", 0);
    boolean animate = dice > 0 && dice != lastAnimatedDice;
    lastAnimatedDice = dice;
    ludoDiceView.setValue(dice, animate);

    int turnSeat = parseTurnSeat(state);
    boolean finished = state.optBoolean("finished");
    boolean isMyTurn = !finished && turnSeat == mySeat;
    String phase = state.optString("phase", "roll");
    boolean canRoll = isMyTurn && "roll".equals(phase);
    ludoRollBtn.setEnabled(canRoll);
    ludoRollBtn.setAlpha(canRoll ? 1f : 0.42f);
    ludoRollBtn.setText(I18n.t("Tung xúc xắc"));

    String lastEv = formatLastEvent(state);
    JSONArray movable = state.optJSONArray("movableTokens");
    ludoQuickRow.removeAllViews();

    if (finished) {
      ludoTurnTitle.setText(I18n.t("Ván đấu kết thúc"));
      ludoTurnTitle.setTextColor(ACCENT_TEXT);
      ludoHintText.setText(lastEv.isEmpty() ? I18n.t("Chạm thanh kết quả để xem bảng xếp hạng") : lastEv);
      ludoQuickRow.setVisibility(View.GONE);
    } else if (isMyTurn && "move".equals(phase) && movable != null && movable.length() > 0) {
      ludoTurnTitle.setText(I18n.t("Lượt của bạn") + " · " + I18n.t("Đổ ") + dice);
      ludoTurnTitle.setTextColor(ONLINE);
      ludoHintText.setText(I18n.t("Chạm ngựa phát sáng trên bàn hoặc chọn nhanh"));
      ludoQuickRow.setVisibility(View.VISIBLE);
      for (int i = 0; i < movable.length(); i++) {
        final int tIdx = movable.optInt(i, -1);
        if (tIdx < 0)
          continue;
        Button b = compactTonalPill(I18n.t("Ngựa ") + (tIdx + 1),
            () -> sendAction(NativeSocket.json("kind", "move", "token", tIdx)));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, UiMetrics.dpRaw(this, 42));
        bp.setMargins(dp(4), 0, dp(4), 0);
        ludoQuickRow.addView(b, bp);
      }
    } else {
      ludoQuickRow.setVisibility(View.GONE);
      if (canRoll) {
        ludoTurnTitle.setText(I18n.t("Lượt của bạn"));
        ludoTurnTitle.setTextColor(ONLINE);
        String rule = "6only".equals(state.optString("exitRule")) ? I18n.t("Đổ 6 để ra quân")
            : I18n.t("Đổ 1 hoặc 6 để ra quân");
        ludoHintText.setText(state.optBoolean("extraTurn")
            ? I18n.t("Đổ 6! Được tung thêm lượt")
            : (!lastEv.isEmpty() ? lastEv + " · " + rule : rule));
      } else {
        String who = seatDisplayLabel(r, turnSeat, true);
        ludoTurnTitle.setText(I18n.t("Lượt ") + who);
        ludoTurnTitle.setTextColor(INK);
        if (!lastEv.isEmpty()) {
          ludoHintText.setText(lastEv + (dice > 0 ? (" · " + I18n.t("Xúc xắc ") + dice) : ""));
        } else if (dice > 0) {
          ludoHintText.setText(I18n.t("Vừa tung được ") + dice);
        } else {
          ludoHintText.setText(I18n.t("Đang chờ tung xúc xắc…"));
        }
      }
    }
  }

  private void renderLudoRoster(JSONObject r, JSONObject state) {
    if (ludoRosterBox == null)
      return;
    ludoRosterBox.removeAllViews();
    JSONArray seats = r.optJSONArray("seats");
    if (seats == null || seats.length() == 0)
      return;

    int activeTurn = state != null ? parseTurnSeat(state) : -1;
    boolean finished = state != null && state.optBoolean("finished");
    JSONArray tokensArr = state != null ? state.optJSONArray("tokens") : null;

    int count = seats.length();
    for (int i = 0; i < count; i += 2) {
      LinearLayout line = row();
      for (int j = 0; j < 2; j++) {
        int idx = i + j;
        if (idx >= count) {
          if (count > 2) {
            View spacer = new View(this);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, 1, 1f);
            sp.leftMargin = dp(6);
            line.addView(spacer, sp);
          }
          continue;
        }
        JSONObject s = seats.optJSONObject(idx);
        if (s == null)
          continue;
        int si = s.optInt("seat", idx);
        int colIdx = Math.abs(si) % SEAT_COLORS.length;
        int sCol = SEAT_COLORS[colIdx];
        boolean isTurn = !finished && si == activeTurn;

        LinearLayout pill = row();
        pill.setPadding(dp(9), dp(6), dp(9), dp(6));
        GradientDrawable bg = round(isTurn ? SOFT : CARD, 13, isTurn ? sCol : LINE);
        if (isTurn)
          bg.setStroke(dp(2), sCol);
        pill.setBackground(bg);

        View dot = new View(this);
        GradientDrawable dBg = new GradientDrawable();
        dBg.setShape(GradientDrawable.OVAL);
        dBg.setColor(sCol);
        dBg.setStroke(dp(1.5f), Color.WHITE);
        dot.setBackground(dBg);
        pill.addView(dot, new LinearLayout.LayoutParams(dp(14), dp(14)));

        String label = seatDisplayLabel(r, si, true);
        TextView nm = text(label, 12, isTurn ? INK : (si == mySeat ? INK : MUTED), isTurn || si == mySeat);
        nm.setSingleLine(true);
        nm.setEllipsize(TextUtils.TruncateAt.END);
        nm.setPadding(dp(7), 0, dp(4), 0);
        pill.addView(nm, new LinearLayout.LayoutParams(0, -2, 1f));

        int home = 0;
        JSONArray myToks = tokensArr != null && si < tokensArr.length() ? tokensArr.optJSONArray(si) : null;
        if (myToks != null) {
          for (int t = 0; t < myToks.length(); t++) {
            if (myToks.optInt(t, -1) >= 56)
              home++;
          }
        }
        TextView prog = KinnectText.tabular(text(home + "/4", 11, sCol, true));
        prog.setPadding(dp(6), dp(2), dp(6), dp(2));
        prog.setBackground(round((sCol & 0x00ffffff) | 0x20000000, 999, 0));
        pill.addView(prog);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        if (j == 1)
          lp.leftMargin = dp(6);
        line.addView(pill, lp);
      }
      LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
      if (i > 0)
        rlp.topMargin = dp(5);
      ludoRosterBox.addView(line, rlp);
    }
  }

  private interface LudoTapListener {
    void onTokenTap(int tokenIndex);
  }

  private final class LudoBoardView extends View {
    private final int[][] RING = {
        { 6, 0 }, { 6, 1 }, { 6, 2 }, { 6, 3 }, { 6, 4 }, { 6, 5 }, { 6, 6 }, { 5, 6 }, { 4, 6 }, { 3, 6 }, { 2, 6 },
        { 1, 6 }, { 0, 6 }, { 0, 7 },
        { 0, 8 }, { 1, 8 }, { 2, 8 }, { 3, 8 }, { 4, 8 }, { 5, 8 }, { 6, 8 }, { 6, 9 }, { 6, 10 }, { 6, 11 }, { 6, 12 },
        { 6, 13 }, { 6, 14 }, { 7, 14 },
        { 8, 14 }, { 8, 13 }, { 8, 12 }, { 8, 11 }, { 8, 10 }, { 8, 9 }, { 8, 8 }, { 9, 8 }, { 10, 8 }, { 11, 8 },
        { 12, 8 }, { 13, 8 }, { 14, 8 }, { 14, 7 },
        { 14, 6 }, { 13, 6 }, { 12, 6 }, { 11, 6 }, { 10, 6 }, { 9, 6 }, { 8, 6 }, { 8, 5 }, { 8, 4 }, { 8, 3 },
        { 8, 2 }, { 8, 1 }, { 8, 0 }, { 7, 0 }
    };
    private final int[][][] HOME_COLS = {
        { { 7, 1 }, { 7, 2 }, { 7, 3 }, { 7, 4 }, { 7, 5 }, { 7, 6 } },
        { { 1, 7 }, { 2, 7 }, { 3, 7 }, { 4, 7 }, { 5, 7 }, { 6, 7 } },
        { { 7, 13 }, { 7, 12 }, { 7, 11 }, { 7, 10 }, { 7, 9 }, { 7, 8 } },
        { { 13, 7 }, { 12, 7 }, { 11, 7 }, { 10, 7 }, { 9, 7 }, { 8, 7 } }
    };
    private final float[][][] YARD_SLOTS = {
        { { 1.85f, 1.85f }, { 1.85f, 4.15f }, { 4.15f, 1.85f }, { 4.15f, 4.15f } },
        { { 1.85f, 10.85f }, { 1.85f, 13.15f }, { 4.15f, 10.85f }, { 4.15f, 13.15f } },
        { { 10.85f, 10.85f }, { 10.85f, 13.15f }, { 13.15f, 10.85f }, { 13.15f, 13.15f } },
        { { 10.85f, 1.85f }, { 10.85f, 4.15f }, { 13.15f, 1.85f }, { 13.15f, 4.15f } }
    };

    private int seatCount = 4;
    private int[][] tokens = new int[4][4];
    private int[][] globalPos = new int[4][4];
    private final Set<Integer> movable = new HashSet<>();
    private final float[][] myTokenScreen = new float[4][2];
    private int mySeatLocal = 0;
    private boolean canMoveNow = false;
    private LudoTapListener listener;

    private float pulse = 0f;
    private ValueAnimator pulseAnim;

    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF outerRect = new RectF();
    private final RectF temp = new RectF();
    private final Path triPath = new Path();

    LudoBoardView(Context ctx) {
      super(ctx);
      pStroke.setStyle(Paint.Style.STROKE);
      pStroke.setStrokeCap(Paint.Cap.ROUND);
      pStroke.setStrokeJoin(Paint.Join.ROUND);
      pText.setTextAlign(Paint.Align.CENTER);
      pText.setTypeface(ApprovedTypography.font(ctx, Typeface.BOLD));
      for (int s = 0; s < 4; s++) {
        Arrays.fill(tokens[s], -1);
        Arrays.fill(globalPos[s], -1);
      }
    }

    void setListener(LudoTapListener l) {
      this.listener = l;
    }

    void updateState(JSONObject st, int seat) {
      this.mySeatLocal = seat;
      JSONArray tArr = st.optJSONArray("tokens");
      JSONArray gArr = st.optJSONArray("globalPos");
      seatCount = tArr != null ? Math.min(4, Math.max(2, tArr.length())) : 4;
      for (int s = 0; s < 4; s++) {
        JSONArray stRow = (tArr != null && s < tArr.length()) ? tArr.optJSONArray(s) : null;
        JSONArray sgRow = (gArr != null && s < gArr.length()) ? gArr.optJSONArray(s) : null;
        for (int t = 0; t < 4; t++) {
          tokens[s][t] = stRow != null ? stRow.optInt(t, -1) : -1;
          globalPos[s][t] = sgRow != null ? sgRow.optInt(t, -1) : -1;
        }
      }
      movable.clear();
      JSONArray mArr = st.optJSONArray("movableTokens");
      if (mArr != null) {
        for (int i = 0; i < mArr.length(); i++) {
          movable.add(mArr.optInt(i, -1));
        }
      }
      canMoveNow = !st.optBoolean("finished") && parseTurnSeat(st) == seat
          && "move".equals(st.optString("phase")) && !movable.isEmpty();
      updatePulseAnimator();
      invalidate();
    }

    private void updatePulseAnimator() {
      if (canMoveNow && UiMotion.enabled(getContext()) && isAttachedToWindow()) {
        if (pulseAnim == null) {
          pulseAnim = ValueAnimator.ofFloat(0f, 1f);
          pulseAnim.setDuration(720L);
          pulseAnim.setRepeatCount(ValueAnimator.INFINITE);
          pulseAnim.setRepeatMode(ValueAnimator.REVERSE);
          pulseAnim.addUpdateListener(a -> {
            pulse = (Float) a.getAnimatedValue();
            postInvalidateOnAnimation();
          });
          pulseAnim.start();
        }
      } else if (pulseAnim != null) {
        pulseAnim.cancel();
        pulseAnim = null;
        pulse = 0f;
      }
    }

    @Override
    protected void onAttachedToWindow() {
      super.onAttachedToWindow();
      updatePulseAnimator();
    }

    @Override
    protected void onDetachedFromWindow() {
      if (pulseAnim != null) {
        pulseAnim.cancel();
        pulseAnim = null;
      }
      super.onDetachedFromWindow();
    }

    private float[] tokenGridCoord(int s, int t) {
      int rel = tokens[s][t];
      int gp = globalPos[s][t];
      if (rel < 0 && gp < 0) {
        return new float[] { YARD_SLOTS[s][t][0], YARD_SLOTS[s][t][1] };
      }
      if (rel >= 56) {
        int step = Math.min(5, Math.max(0, rel - 56));
        return new float[] { HOME_COLS[s][step][0] + 0.5f, HOME_COLS[s][step][1] + 0.5f };
      }
      if (gp >= 100) {
        int step = Math.min(5, Math.max(0, (gp % 10) - 1));
        return new float[] { HOME_COLS[s][step][0] + 0.5f, HOME_COLS[s][step][1] + 0.5f };
      }
      int idx = (gp >= 0 && gp < 56) ? gp : ((s * 14 + Math.max(0, rel)) % 56);
      return new float[] { RING[idx][0] + 0.5f, RING[idx][1] + 0.5f };
    }

    @Override
    protected void onDraw(Canvas canvas) {
      super.onDraw(canvas);
      int w = getWidth();
      int h = getHeight();
      if (w <= 0 || h <= 0)
        return;

      float base = Math.min(w, h) - dp(2);
      outerRect.set((w - base) * 0.5f, (h - base) * 0.5f, (w + base) * 0.5f, (h + base) * 0.5f);
      float framePad = GameArtPrimitives.drawWoodBoardFrame(canvas, outerRect, dp(16), dark);

      float left = outerRect.left + framePad + dp(2);
      float top = outerRect.top + framePad + dp(2);
      float size = outerRect.width() - (framePad + dp(2)) * 2f;
      float cell = size / 15f;

      // Warm cream arena plate inside frame
      temp.set(left - dp(1.5f), top - dp(1.5f), left + size + dp(1.5f), top + size + dp(1.5f));
      pFill.setShader(null);
      pFill.setColor(dark ? 0xff1c1633 : 0xfffffcf5);
      canvas.drawRoundRect(temp, dp(9), dp(9), pFill);

      // 4 glossy recessed colored yards (6x6 corners)
      int[][] yardOrigins = { { 0, 0 }, { 0, 9 }, { 9, 9 }, { 9, 0 } };
      for (int s = 0; s < 4; s++) {
        float yx = left + yardOrigins[s][1] * cell;
        float yy = top + yardOrigins[s][0] * cell;
        temp.set(yx + dp(1.8f), yy + dp(1.8f), yx + 6 * cell - dp(1.8f), yy + 6 * cell - dp(1.8f));
        boolean activeSeat = s < seatCount;
        pFill.setShader(new LinearGradient(
            temp.left, temp.top, temp.right, temp.bottom,
            SEAT_COLORS[s], SEAT_DARKS[s], Shader.TileMode.CLAMP));
        pFill.setAlpha(activeSeat ? 245 : 90);
        canvas.drawRoundRect(temp, dp(10), dp(10), pFill);
        pFill.setShader(null);
        pFill.setAlpha(255);

        // Recessed inner parking tray
        temp.inset(cell * 0.66f, cell * 0.66f);
        pFill.setColor(dark ? 0xff161129 : 0xfffffdf8);
        canvas.drawRoundRect(temp, dp(8), dp(8), pFill);
        pStroke.setColor((SEAT_COLORS[s] & 0x00ffffff) | 0x44000000);
        pStroke.setStrokeWidth(dp(1.2f));
        canvas.drawRoundRect(temp, dp(8), dp(8), pStroke);

        // 4 shadowed parking rings
        for (int t = 0; t < 4; t++) {
          float sx = left + YARD_SLOTS[s][t][1] * cell;
          float sy = top + YARD_SLOTS[s][t][0] * cell;
          pFill.setColor((SEAT_COLORS[s] & 0x00ffffff) | 0x26000000);
          canvas.drawCircle(sx, sy, cell * 0.56f, pFill);
          pStroke.setColor((SEAT_COLORS[s] & 0x00ffffff) | 0x66000000);
          pStroke.setStrokeWidth(dp(1.1f));
          canvas.drawCircle(sx, sy, cell * 0.56f, pStroke);
        }
      }

      // Outer 56 beveled track cells + directional start arrows
      float[] arrowAngles = { 0f, 90f, 180f, 270f };
      for (int i = 0; i < RING.length; i++) {
        int r = RING[i][0];
        int c = RING[i][1];
        float x = left + c * cell;
        float y = top + r * cell;
        boolean isStart = (i % 14 == 0);
        int startSeat = i / 14;
        temp.set(x + 1f, y + 1f, x + cell - 1f, y + cell - 1f);
        if (isStart) {
          pFill.setColor((SEAT_COLORS[startSeat] & 0x00ffffff) | 0x66000000);
        } else {
          pFill.setColor(dark ? 0xff282046 : 0xfff6f0e4);
        }
        canvas.drawRoundRect(temp, dp(3), dp(3), pFill);
        pStroke.setColor(dark ? 0xff3d3163 : 0xffdfd4c2);
        pStroke.setStrokeWidth(Math.max(0.8f, dp(0.8f)));
        canvas.drawRoundRect(temp, dp(3), dp(3), pStroke);

        if (isStart) {
          drawTrackArrow(canvas, x + cell * 0.5f, y + cell * 0.5f, cell * 0.30f,
              arrowAngles[startSeat], SEAT_DARKS[startSeat]);
        }
      }

      // 4 beveled 6-step home stairs
      for (int s = 0; s < 4; s++) {
        for (int step = 0; step < 6; step++) {
          int r = HOME_COLS[s][step][0];
          int c = HOME_COLS[s][step][1];
          float x = left + c * cell;
          float y = top + r * cell;
          temp.set(x + 1.2f, y + 1.2f, x + cell - 1.2f, y + cell - 1.2f);
          pFill.setShader(new LinearGradient(temp.left, temp.top, temp.right, temp.bottom,
              SEAT_COLORS[s], SEAT_DARKS[s], Shader.TileMode.CLAMP));
          pFill.setAlpha(210);
          canvas.drawRoundRect(temp, dp(3.5f), dp(3.5f), pFill);
          pFill.setShader(null);
          pFill.setAlpha(255);

          pStroke.setColor(0x55ffffff);
          pStroke.setStrokeWidth(dp(0.8f));
          canvas.drawRoundRect(temp, dp(3.5f), dp(3.5f), pStroke);

          pText.setColor(Color.WHITE);
          pText.setTextSize(cell * 0.44f);
          Paint.FontMetrics fm = pText.getFontMetrics();
          canvas.drawText(String.valueOf(step + 1), x + cell * 0.5f,
              y + cell * 0.5f - (fm.ascent + fm.descent) * 0.5f, pText);
        }
      }

      // 4-triangle golden-star center finish crest at (6..9, 6..9) center cell (7,7)
      float cLeft = left + 6.95f * cell;
      float cTop = top + 6.95f * cell;
      float cRight = left + 8.05f * cell;
      float cBot = top + 8.05f * cell;
      float cx = left + 7.5f * cell;
      float cy = top + 7.5f * cell;
      drawCenterTriangle(canvas, cLeft, cTop, cLeft, cBot, cx, cy, SEAT_COLORS[0]);
      drawCenterTriangle(canvas, cLeft, cTop, cRight, cTop, cx, cy, SEAT_COLORS[1]);
      drawCenterTriangle(canvas, cRight, cTop, cRight, cBot, cx, cy, SEAT_COLORS[2]);
      drawCenterTriangle(canvas, cLeft, cBot, cRight, cBot, cx, cy, SEAT_COLORS[3]);

      pFill.setAlpha(255);
      pFill.setShader(new RadialGradient(cx - cell * 0.1f, cy - cell * 0.1f, cell * 0.65f,
          0xfffef08a, 0xffd97706, Shader.TileMode.CLAMP));
      canvas.drawCircle(cx, cy, cell * 0.54f, pFill);
      pFill.setShader(null);
      pStroke.setColor(0xffffffff);
      pStroke.setStrokeWidth(dp(1.2f));
      canvas.drawCircle(cx, cy, cell * 0.54f, pStroke);
      GameArtPrimitives.drawStar(canvas, cx, cy, cell * 0.36f, 0xff451a03, 0xfffef08a);

      // Group tokens sharing the same grid cell so overlapping horses fan neatly
      Map<String, List<int[]>> stacks = new HashMap<>();
      for (int s = 0; s < seatCount; s++) {
        for (int t = 0; t < 4; t++) {
          float[] gc = tokenGridCoord(s, t);
          String key = Math.round(gc[0] * 10) + ":" + Math.round(gc[1] * 10);
          List<int[]> bucket = stacks.get(key);
          if (bucket == null) {
            bucket = new ArrayList<>();
            stacks.put(key, bucket);
          }
          bucket.add(new int[] { s, t });
        }
      }

      // Draw all sculpted 3D pawns (draw non-movable first so glowing movable horses
      // sit on top!)
      for (int pass = 0; pass < 2; pass++) {
        for (int s = 0; s < seatCount; s++) {
          for (int t = 0; t < 4; t++) {
            boolean isMovable = canMoveNow && s == mySeatLocal && movable.contains(t);
            if ((pass == 0 && isMovable) || (pass == 1 && !isMovable))
              continue;

            float[] gc = tokenGridCoord(s, t);
            String key = Math.round(gc[0] * 10) + ":" + Math.round(gc[1] * 10);
            List<int[]> bucket = stacks.get(key);
            int posInBucket = 0;
            if (bucket != null) {
              for (int k = 0; k < bucket.size(); k++) {
                if (bucket.get(k)[0] == s && bucket.get(k)[1] == t) {
                  posInBucket = k;
                  break;
                }
              }
            }
            float offX = 0f, offY = 0f;
            if (bucket != null && bucket.size() > 1) {
              float d = cell * 0.22f;
              float angle = (float) (2.0 * Math.PI * posInBucket / bucket.size());
              offX = (float) Math.cos(angle) * d;
              offY = (float) Math.sin(angle) * d;
            }

            float px = left + gc[1] * cell + offX;
            float py = top + gc[0] * cell + offY;
            if (s == mySeatLocal) {
              myTokenScreen[t][0] = px;
              myTokenScreen[t][1] = py;
            }

            float rTok = cell * (isMovable ? 0.44f : 0.39f);
            GameArtPrimitives.drawLudoPawn(canvas, px, py, rTok,
                SEAT_COLORS[s], SEAT_DARKS[s], SEAT_LIGHTS[s],
                String.valueOf(t + 1), isMovable, pulse);
          }
        }
      }
    }

    private void drawCenterTriangle(Canvas canvas, float x1, float y1, float x2, float y2,
        float cx, float cy, int color) {
      triPath.reset();
      triPath.moveTo(x1, y1);
      triPath.lineTo(x2, y2);
      triPath.lineTo(cx, cy);
      triPath.close();
      pFill.setShader(null);
      pFill.setColor(color);
      canvas.drawPath(triPath, pFill);
    }

    private void drawTrackArrow(Canvas canvas, float cx, float cy, float r, float angleDeg, int color) {
      int save = canvas.save();
      canvas.rotate(angleDeg, cx, cy);
      triPath.reset();
      triPath.moveTo(cx + r, cy);
      triPath.lineTo(cx - r * 0.65f, cy - r * 0.72f);
      triPath.lineTo(cx - r * 0.30f, cy);
      triPath.lineTo(cx - r * 0.65f, cy + r * 0.72f);
      triPath.close();
      pFill.setShader(null);
      pFill.setColor(color);
      canvas.drawPath(triPath, pFill);
      canvas.restoreToCount(save);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
      if (ev.getActionMasked() == MotionEvent.ACTION_UP && canMoveNow && listener != null) {
        float tx = ev.getX();
        float ty = ev.getY();
        int bestToken = -1;
        float bestDist = dp(40);
        for (Integer t : movable) {
          if (t < 0 || t >= 4)
            continue;
          float d = (float) Math.hypot(tx - myTokenScreen[t][0], ty - myTokenScreen[t][1]);
          if (d < bestDist) {
            bestDist = d;
            bestToken = t;
          }
        }
        if (bestToken >= 0) {
          listener.onTokenTap(bestToken);
        }
        return true;
      }
      return ev.getActionMasked() == MotionEvent.ACTION_DOWN || super.onTouchEvent(ev);
    }
  }

  private final class DiceView extends View {
    private int value = 0;
    private final RectF box = new RectF();
    private final float density;

    DiceView(Context ctx) {
      super(ctx);
      this.density = ctx.getResources().getDisplayMetrics().density;
    }

    void setValue(int next, boolean animate) {
      this.value = next;
      if (animate && UiMotion.enabled(getContext())) {
        setRotation(-38f);
        setScaleX(0.76f);
        setScaleY(0.76f);
        setTranslationY(-dp(6));
        animate().rotation(0f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(320L).setInterpolator(new OvershootInterpolator(1.3f)).start();
      }
      invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
      super.onDraw(canvas);
      int w = getWidth();
      int h = getHeight();
      if (w <= 0 || h <= 0)
        return;
      float s = Math.min(w, h) - dp(5);
      float l = (w - s) * 0.5f;
      float t = (h - s) * 0.5f;
      box.set(l, t, l + s, t + s);
      GameArtPrimitives.drawBeveledDice(canvas, box, value, density);
    }
  }

  // ==================== 4. TIẾN LÊN MIỀN BẮC (LUXURY SALON) ====================

  private void renderTlmbStage(final JSONObject r, final JSONObject state) {
    if (!"tlmb".equals(mountedBoardGameId) || tlmbTableView == null || tlmbHandView == null) {
      mountedBoardGameId = "tlmb";
      stageHost.removeAllViews();

      LinearLayout rootCol = col();
      rootCol.setPadding(dp(8), dp(4), dp(8), dp(8));

      tlmbTableView = new TlmbTableView(this);
      rootCol.addView(tlmbTableView, new LinearLayout.LayoutParams(-1, 0, 1f));

      tlmbHandView = new CardHandView(this);
      tlmbHandView.setListener(() -> {
        if (room != null && room.optJSONObject("state") != null) {
          updateTlmbActionButtons(room.optJSONObject("state"));
        }
      });
      LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, dp(112));
      hlp.topMargin = dp(4);
      rootCol.addView(tlmbHandView, hlp);

      LinearLayout actions = row();
      actions.setPadding(dp(2), dp(6), dp(2), 0);

      tlmbPassBtn = salonTonalPill(I18n.t("Bỏ lượt"), () -> {
        selectedCards.clear();
        if (tlmbHandView != null)
          tlmbHandView.invalidate();
        sendAction(NativeSocket.json("kind", "pass"));
      });
      tlmbSortBtn = salonTonalPill(I18n.t("Xếp bài"), () -> {
        cardSortBySuit = !cardSortBySuit;
        if (soundFx != null)
          soundFx.cardSelect();
        if (room != null && room.optJSONObject("state") != null) {
          renderTlmbStage(room, room.optJSONObject("state"));
        }
      });
      tlmbPlayBtn = salonPrimaryPill(I18n.t("Đánh bài"), () -> {
        if (selectedCards.isEmpty())
          return;
        JSONArray cardsJson = new JSONArray();
        for (String c : selectedCards)
          cardsJson.put(c);
        selectedCards.clear();
        if (tlmbHandView != null)
          tlmbHandView.invalidate();
        sendAction(NativeSocket.json("kind", "play", "cards", cardsJson));
      });

      actions.addView(tlmbPassBtn, weightedActionLp(0, dp(4)));
      actions.addView(tlmbSortBtn, weightedActionLp(dp(4), dp(4)));
      actions.addView(tlmbPlayBtn, weightedActionLp(dp(4), 0));
      rootCol.addView(actions, new LinearLayout.LayoutParams(-1, -2));

      stageHost.addView(rootCol, new FrameLayout.LayoutParams(-1, -1));
    }

    List<String> hand = jsonToStringList(state.optJSONArray("myHand"));
    pruneSelectionAgainstHand(hand);
    sortHandCards(hand, null);

    tlmbTableView.update(r, state, mySeat, lastCountdownSec);
    tlmbHandView.updateHand(hand, null, null, false);
    updateTlmbActionButtons(state);
  }

  private void updateTlmbActionButtons(JSONObject state) {
    if (tlmbPassBtn == null || tlmbPlayBtn == null || state == null)
      return;
    boolean isMyTurn = !state.optBoolean("finished") && parseTurnSeat(state) == mySeat;
    JSONObject trick = state.optJSONObject("currentTrick");
    boolean canPass = isMyTurn && trick != null && trick.optInt("seat", -1) != mySeat
        && trick.optJSONArray("cards") != null && trick.optJSONArray("cards").length() > 0;
    boolean canPlay = isMyTurn && !selectedCards.isEmpty();

    tlmbPassBtn.setEnabled(canPass);
    tlmbPassBtn.setAlpha(canPass ? 1f : 0.38f);
    tlmbPlayBtn.setEnabled(canPlay);
    tlmbPlayBtn.setAlpha(canPlay ? 1f : 0.38f);
  }

  private static final class OppSeatInfo {
    final int seat;
    final String name;
    final int cardCount;
    final boolean isTurn;
    final boolean passed;
    final int finishRank; // 1..4 or 0
    final List<String> discards;
    final List<MeldTarget> melds;

    OppSeatInfo(int seat, String name, int cardCount, boolean isTurn, boolean passed,
        int finishRank, List<String> discards, List<MeldTarget> melds) {
      this.seat = seat;
      this.name = name;
      this.cardCount = cardCount;
      this.isTurn = isTurn;
      this.passed = passed;
      this.finishRank = finishRank;
      this.discards = discards;
      this.melds = melds;
    }
  }

  private List<OppSeatInfo> buildOrderedOpponents(JSONObject r, JSONObject state) {
    List<OppSeatInfo> out = new ArrayList<>();
    JSONArray seats = r != null ? r.optJSONArray("seats") : null;
    if (seats == null || seats.length() == 0)
      return out;
    int n = seats.length();
    int turnSeat = parseTurnSeat(state);
    boolean finished = state != null && state.optBoolean("finished");
    JSONArray handCounts = state != null ? state.optJSONArray("handCounts") : null;
    Set<Integer> passedSet = parsePassedSeats(state);
    List<Integer> finishOrder = jsonToIntList(state != null ? state.optJSONArray("seatFinishedOrder") : null);
    JSONArray discardsAll = state != null ? state.optJSONArray("discards") : null;
    JSONArray meldsAll = state != null ? state.optJSONArray("melds") : null;

    int start = mySeat >= 0 ? mySeat : 0;
    for (int offset = 1; offset < n; offset++) {
      int targetSeat = (start + offset) % n;
      JSONObject seatObj = null;
      for (int i = 0; i < n; i++) {
        JSONObject cand = seats.optJSONObject(i);
        if (cand != null && cand.optInt("seat", i) == targetSeat) {
          seatObj = cand;
          break;
        }
      }
      if (seatObj == null)
        continue;
      String name = seatObj.optString("name", I18n.t("Người chơi ") + (targetSeat + 1));
      int cnt = handCounts != null && targetSeat < handCounts.length() ? handCounts.optInt(targetSeat, 0) : 0;
      int rankIdx = finishOrder.indexOf(targetSeat);
      List<String> disc = discardsAll != null && targetSeat < discardsAll.length()
          ? jsonToStringList(discardsAll.optJSONArray(targetSeat))
          : Collections.<String>emptyList();
      List<MeldTarget> seatMelds = new ArrayList<>();
      if (meldsAll != null && targetSeat < meldsAll.length()) {
        JSONArray sm = meldsAll.optJSONArray(targetSeat);
        if (sm != null) {
          for (int m = 0; m < sm.length(); m++) {
            JSONArray cArr = sm.optJSONArray(m);
            if (cArr == null) {
              JSONObject mObj = sm.optJSONObject(m);
              if (mObj != null)
                cArr = mObj.optJSONArray("cards");
            }
            List<String> cards = jsonToStringList(cArr);
            if (!cards.isEmpty()) {
              seatMelds.add(new MeldTarget(targetSeat, m, name, cards));
            }
          }
        }
      }
      out.add(new OppSeatInfo(targetSeat, name, cnt, !finished && turnSeat == targetSeat,
          passedSet.contains(targetSeat), rankIdx >= 0 ? rankIdx + 1 : 0, disc, seatMelds));
    }
    return out;
  }

  /**
   * Bespoke emerald casino velvet table for Tiến Lên Miền Bắc:
   * positions opponents cleanly around the felt (Left, Top, Right) with patterned
   * card-back stacks,
   * renders fanned center trick cards with natural tilt & golden combo pills.
   */
  private final class TlmbTableView extends View {
    private final float density;
    private List<OppSeatInfo> opponents = new ArrayList<>();
    private final List<String> trickCards = new ArrayList<>();
    private String trickCaption = "";
    private String emptyHint = "";
    private String eventBanner = "";
    private boolean isMyTurn = false;
    private boolean finished = false;
    private String waitingName = "";
    private long countdownSec = -1L;

    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tableRect = new RectF();
    private final RectF tmp = new RectF();

    TlmbTableView(Context ctx) {
      super(ctx);
      this.density = ctx.getResources().getDisplayMetrics().density;
      pStroke.setStyle(Paint.Style.STROKE);
      pText.setTypeface(ApprovedTypography.font(ctx, Typeface.BOLD));
      pText.setTextAlign(Paint.Align.CENTER);
    }

    void setCountdownSec(long sec) {
      if (this.countdownSec != sec) {
        this.countdownSec = sec;
        invalidate();
      }
    }

    void update(JSONObject r, JSONObject st, int seat, long sec) {
      this.countdownSec = sec;
      this.opponents = buildOrderedOpponents(r, st);
      int turnSeat = parseTurnSeat(st);
      this.finished = st.optBoolean("finished");
      this.isMyTurn = !finished && turnSeat == seat;
      this.waitingName = seatName(r, turnSeat);

      trickCards.clear();
      JSONObject trick = st.optJSONObject("currentTrick");
      if (trick != null && trick.optJSONArray("cards") != null && trick.optJSONArray("cards").length() > 0) {
        trickCards.addAll(jsonToStringList(trick.optJSONArray("cards")));
        String who = seatName(r, trick.optInt("seat", -1));
        String combo = extractComboLabel(trick);
        trickCaption = combo.isEmpty() ? who : (who + " · " + combo);
      } else {
        trickCaption = "";
      }
      boolean must3S = st.optBoolean("mustInclude3S");
      emptyHint = must3S ? I18n.t("Lượt đầu · Phải đánh có 3♠") : I18n.t("Vòng mới · Đánh bộ bài bất kỳ");
      eventBanner = formatLastEvent(st);
      invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
      super.onDraw(canvas);
      int w = getWidth();
      int h = getHeight();
      if (w <= 0 || h <= 0)
        return;

      tableRect.set(dp(2), dp(2), w - dp(2), h - dp(2));
      float rail = GameArtPrimitives.drawVelvetTable(canvas, tableRect, dp(22), 0xff15754a, 0xff072b1b);

      float innerL = tableRect.left + rail + dp(10);
      float innerT = tableRect.top + rail + dp(8);
      float innerR = tableRect.right - rail - dp(10);
      float innerB = tableRect.bottom - rail - dp(8);
      float cx = (innerL + innerR) * 0.5f;

      // 1. Position opponents AROUND the velvet table (Left, Top, Right — zero
      // stacked clutter!)
      int oppN = opponents.size();
      if (oppN == 1) {
        drawTlmbOpponent(canvas, opponents.get(0), cx, innerT + dp(26), innerL, innerR, false);
      } else if (oppN == 2) {
        drawTlmbOpponent(canvas, opponents.get(0), innerL + (innerR - innerL) * 0.26f, innerT + dp(28), innerL, innerR,
            true);
        drawTlmbOpponent(canvas, opponents.get(1), innerL + (innerR - innerL) * 0.74f, innerT + dp(28), innerL, innerR,
            true);
      } else if (oppN >= 3) {
        float sideY = innerT + (innerB - innerT) * 0.28f;
        drawTlmbOpponent(canvas, opponents.get(0), innerL + dp(47), sideY, innerL, innerR, true);
        drawTlmbOpponent(canvas, opponents.get(1), cx, innerT + dp(24), innerL, innerR, false);
        drawTlmbOpponent(canvas, opponents.get(2), innerR - dp(47), sideY, innerL, innerR, true);
      }

      // 2. Center Played Trick with generous breathing room below side opponent fans
      float centerY = innerT + (innerB - innerT) * (oppN >= 3 ? 0.62f : 0.54f);
      if (!trickCards.isEmpty()) {
        // Antique-gold combo caption pill above fanned cards
        if (!trickCaption.isEmpty()) {
          drawFeltPill(canvas, cx, centerY - dp(54), trickCaption, 0xcc13241c, 0xfffde68a, 0x77fbbf24, dp(11.5f));
        }

        int n = trickCards.size();
        float cardH = Math.min(dp(82), (innerB - innerT) * 0.27f);
        float cardW = cardH * 0.70f;
        float maxFanW = (innerR - innerL) * 0.84f;
        float idealStep = cardW * 0.54f;
        float step = n > 1 ? Math.min(idealStep, Math.max(dp(16), (maxFanW - cardW) / (n - 1))) : 0f;
        float totalW = cardW + (n - 1) * step;
        float startX = cx - totalW * 0.5f;

        for (int i = 0; i < n; i++) {
          float cardCx = startX + i * step + cardW * 0.5f;
          float frac = n > 1 ? ((i / (float) (n - 1)) - 0.5f) * 2f : 0f;
          float tilt = frac * Math.min(6f, n * 1.6f);
          float arcY = Math.abs(frac) * dp(3.5f);
          int save = canvas.save();
          canvas.rotate(tilt, cardCx, centerY + arcY);
          tmp.set(cardCx - cardW * 0.5f, centerY - cardH * 0.5f + arcY,
              cardCx + cardW * 0.5f, centerY + cardH * 0.5f + arcY);
          GameArtPrimitives.drawPlayingCard(canvas, tmp, trickCards.get(i), false, false, false, density);
          canvas.restoreToCount(save);
        }
      } else {
        drawFeltPill(canvas, cx, centerY, emptyHint, 0x55041a10, 0xe8f3f4f6, 0x44f5d888, dp(12.5f));
      }

      // Radiant gold event banner (e.g., "Chặt heo!")
      if (!eventBanner.isEmpty()) {
        drawFeltPill(canvas, cx, centerY + dp(52), eventBanner, 0xfffbbf24, 0xff231407, 0x99ffffff, dp(11.5f));
      }

      // 3. Clean bottom-felt turn status + live countdown pill
      String turnMsg;
      int pillBg;
      int pillInk;
      int pillBorder;
      if (finished) {
        turnMsg = I18n.t("Ván đấu kết thúc");
        pillBg = 0xaa1c1638;
        pillInk = 0xfffde68a;
        pillBorder = 0x88fbbf24;
      } else if (isMyTurn) {
        turnMsg = I18n.t("Lượt của bạn") + (countdownSec >= 0 ? (" · " + countdownSec + "s") : "");
        pillBg = 0xd914532d;
        pillInk = 0xffffffff;
        pillBorder = 0xdd4ade80;
      } else {
        turnMsg = I18n.t("Lượt ") + waitingName + (countdownSec >= 0 ? (" · " + countdownSec + "s") : "");
        pillBg = 0x80041910;
        pillInk = 0xd9e2e8f0;
        pillBorder = 0x38ffffff;
      }
      drawFeltPill(canvas, cx, innerB - dp(15), turnMsg, pillBg, pillInk, pillBorder, dp(11.5f));
    }

    private void drawTlmbOpponent(Canvas canvas, OppSeatInfo opp, float rawCx, float cy,
        float innerL, float innerR, boolean flank) {
      String title = opp.name;
      pText.setTextSize(dp(11.2f));
      float textW = pText.measureText(title);
      float maxPlaque = flank ? dp(94) : dp(124);
      float plaqueW = Math.min(maxPlaque, Math.max(dp(74), textW + dp(28)));
      float plaqueH = dp(24);
      float cx = Math.max(innerL + plaqueW * 0.5f + dp(2), Math.min(innerR - plaqueW * 0.5f - dp(2), rawCx));
      tmp.set(cx - plaqueW * 0.5f, cy - plaqueH * 0.5f, cx + plaqueW * 0.5f, cy + plaqueH * 0.5f);

      if (opp.isTurn) {
        RectF glow = new RectF(tmp);
        glow.inset(-dp(2.5f), -dp(2.5f));
        pFill.setColor(0x48fbbf24);
        canvas.drawRoundRect(glow, dp(14), dp(14), pFill);
      }
      pFill.setColor(opp.isTurn ? 0xe0251c08 : 0xb0061b12);
      canvas.drawRoundRect(tmp, dp(12), dp(12), pFill);
      pStroke.setColor(opp.isTurn ? 0xfffbbf24 : 0x48ffffff);
      pStroke.setStrokeWidth(opp.isTurn ? dp(1.8f) : dp(1f));
      canvas.drawRoundRect(tmp, dp(12), dp(12), pStroke);

      // Tiny avatar initial circle on left of plaque
      float avR = dp(8.5f);
      float avX = tmp.left + dp(12);
      pFill.setColor(SEAT_COLORS[Math.abs(opp.seat) % SEAT_COLORS.length]);
      canvas.drawCircle(avX, cy, avR, pFill);
      pText.setTextSize(dp(9.5f));
      pText.setColor(Color.WHITE);
      Paint.FontMetrics fmAv = pText.getFontMetrics();
      String initial = title.isEmpty() ? "P" : title.substring(0, 1).toUpperCase(Locale.ROOT);
      canvas.drawText(initial, avX, cy - (fmAv.ascent + fmAv.descent) * 0.5f, pText);

      // Name text
      pText.setTextSize(dp(11));
      pText.setColor(opp.isTurn ? 0xfffef08a : Color.WHITE);
      Paint.FontMetrics fm = pText.getFontMetrics();
      String clipped = TextUtils.ellipsize(title, new android.text.TextPaint(pText), plaqueW - dp(26),
          TextUtils.TruncateAt.END).toString();
      canvas.drawText(clipped, (avX + avR + tmp.right - dp(4)) * 0.5f,
          cy - (fm.ascent + fm.descent) * 0.5f, pText);

      // Mini fanned patterned card-back stack directly below plaque + count badge
      float stackCy = cy + dp(28);
      int visualCards = Math.max(0, Math.min(5, opp.cardCount));
      float cw = dp(22);
      float ch = dp(31);
      if (visualCards > 0) {
        for (int i = 0; i < visualCards; i++) {
          float frac = visualCards > 1 ? ((i / (float) (visualCards - 1)) - 0.5f) * 2f : 0f;
          float sx = cx + frac * dp(11);
          int save = canvas.save();
          canvas.rotate(frac * 14f, sx, stackCy);
          tmp.set(sx - cw * 0.5f, stackCy - ch * 0.5f, sx + cw * 0.5f, stackCy + ch * 0.5f);
          GameArtPrimitives.drawCardBack(canvas, tmp, 0xff43238a, density);
          canvas.restoreToCount(save);
        }
        // Crisp card count pill overlaid cleanly on fan
        drawFeltPill(canvas, cx, stackCy + dp(2), String.valueOf(opp.cardCount),
            0xe016102b, 0xfffef08a, 0x99fbbf24, dp(10.5f));
      }

      if (opp.finishRank > 0) {
        drawFeltPill(canvas, cx, stackCy + dp(22), I18n.t("Về #") + opp.finishRank,
            0xe0d97706, 0xff1e1304, 0x99fef08a, dp(9.5f));
      } else if (opp.passed) {
        drawFeltPill(canvas, cx, stackCy + dp(22), I18n.t("Bỏ lượt"),
            0xcc374151, 0xffe5e7eb, 0x55ffffff, dp(9.5f));
      }
    }

    private void drawFeltPill(Canvas canvas, float cx, float cy, String label,
        int bgCol, int textCol, int borderCol, float textPx) {
      pText.setTextSize(textPx);
      float tw = pText.measureText(label);
      float pw = tw + dp(20);
      float ph = textPx + dp(10);
      tmp.set(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f);
      pFill.setColor(bgCol);
      canvas.drawRoundRect(tmp, ph * 0.5f, ph * 0.5f, pFill);
      if (borderCol != 0) {
        pStroke.setColor(borderCol);
        pStroke.setStrokeWidth(dp(1.1f));
        canvas.drawRoundRect(tmp, ph * 0.5f, ph * 0.5f, pStroke);
      }
      pText.setColor(textCol);
      Paint.FontMetrics fm = pText.getFontMetrics();
      canvas.drawText(label, cx, cy - (fm.ascent + fm.descent) * 0.5f, pText);
    }
  }

  // ==================== 5. PHỎM (ROYAL JADE SALON) ====================

  private void renderPhomStage(final JSONObject r, final JSONObject state) {
    final String phase = state.optString("phase", "draw_or_eat");
    final boolean canEat = state.optBoolean("canEat");
    final boolean isMyTurn = !state.optBoolean("finished") && parseTurnSeat(state) == mySeat;
    final JSONArray suggestedMelds = state.optJSONArray("suggestedMelds");
    final List<MeldTarget> allMeldTargets = collectMeldTargets(r, state.optJSONArray("melds"));

    final Set<String> suggestedSet = new HashSet<>();
    if (suggestedMelds != null) {
      for (int i = 0; i < suggestedMelds.length(); i++) {
        JSONArray m = suggestedMelds.optJSONArray(i);
        if (m == null)
          continue;
        for (int j = 0; j < m.length(); j++)
          suggestedSet.add(m.optString(j, ""));
      }
    }
    final Set<String> myEaten = new HashSet<>();
    JSONArray eatenAll = state.optJSONArray("eaten");
    if (eatenAll != null && mySeat >= 0 && mySeat < eatenAll.length()) {
      JSONArray mine = eatenAll.optJSONArray(mySeat);
      if (mine != null) {
        for (int i = 0; i < mine.length(); i++)
          myEaten.add(mine.optString(i, ""));
      }
    }

    if (!"phom".equals(mountedBoardGameId) || phomTableView == null || phomHandView == null) {
      mountedBoardGameId = "phom";
      phomMountedPhase = "";
      stageHost.removeAllViews();

      LinearLayout rootCol = col();
      rootCol.setPadding(dp(8), dp(4), dp(8), dp(8));

      phomTableView = new PhomTableView(this);
      phomTableView.setListener(new PhomTableListener() {
        @Override
        public void onDrawDeck() {
          UiMotion.hapticTap(phomTableView);
          sendAction(NativeSocket.json("kind", "draw"));
        }

        @Override
        public void onEatDiscard() {
          UiMotion.hapticTap(phomTableView);
          sendAction(NativeSocket.json("kind", "eat"));
        }

        @Override
        public void onTapMeld(MeldTarget target) {
          if (selectedCards.size() == 1 && target != null) {
            String card = selectedCards.iterator().next();
            selectedCards.clear();
            if (phomHandView != null)
              phomHandView.invalidate();
            UiMotion.hapticTap(phomTableView);
            sendAction(NativeSocket.json("kind", "send", "card", card,
                "targetSeat", target.seat, "meldIndex", target.meldIndex));
          }
        }
      });
      rootCol.addView(phomTableView, new LinearLayout.LayoutParams(-1, 0, 1f));

      phomHandView = new CardHandView(this);
      phomHandView.setListener(() -> {
        if (room != null && room.optJSONObject("state") != null) {
          rebuildPhomActionBar(room, room.optJSONObject("state"));
        }
      });
      LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, dp(112));
      hlp.topMargin = dp(4);
      rootCol.addView(phomHandView, hlp);

      phomActionsRow = row();
      phomActionsRow.setPadding(dp(2), dp(6), dp(2), 0);
      rootCol.addView(phomActionsRow, new LinearLayout.LayoutParams(-1, -2));

      stageHost.addView(rootCol, new FrameLayout.LayoutParams(-1, -1));
    }

    List<String> hand = jsonToStringList(state.optJSONArray("myHand"));
    pruneSelectionAgainstHand(hand);
    sortHandCards(hand, suggestedSet);

    phomTableView.update(r, state, mySeat, lastCountdownSec, allMeldTargets);
    phomHandView.updateHand(hand, suggestedSet, myEaten, "discard".equals(phase));
    rebuildPhomActionBar(r, state);
  }

  private void rebuildPhomActionBar(final JSONObject r, final JSONObject state) {
    if (phomActionsRow == null || state == null)
      return;
    final String phase = state.optString("phase", "draw_or_eat");
    final boolean canEat = state.optBoolean("canEat");
    final boolean isMyTurn = !state.optBoolean("finished") && parseTurnSeat(state) == mySeat;
    final JSONArray suggestedMelds = state.optJSONArray("suggestedMelds");
    final List<MeldTarget> allMeldTargets = collectMeldTargets(r, state.optJSONArray("melds"));

    phomActionsRow.removeAllViews();
    if ("draw_or_eat".equals(phase)) {
      Button drawBtn = salonPrimaryPill(I18n.t("Bốc nọc"), () -> sendAction(NativeSocket.json("kind", "draw")));
      drawBtn.setEnabled(isMyTurn);
      drawBtn.setAlpha(isMyTurn ? 1f : 0.38f);

      Button eatBtn = salonTonalPill(I18n.t("Ăn bài"), () -> sendAction(NativeSocket.json("kind", "eat")));
      eatBtn.setEnabled(isMyTurn && canEat);
      eatBtn.setAlpha(isMyTurn && canEat ? 1f : 0.38f);

      Button sortBtn = salonTonalPill(I18n.t("Xếp bài"), () -> {
        cardSortBySuit = !cardSortBySuit;
        if (soundFx != null)
          soundFx.cardSelect();
        renderPhomStage(r, state);
      });

      phomActionsRow.addView(drawBtn, weightedActionLp(0, dp(4)));
      phomActionsRow.addView(eatBtn, weightedActionLp(dp(4), dp(4)));
      phomActionsRow.addView(sortBtn, weightedActionLp(dp(4), 0));
    } else if ("discard".equals(phase)) {
      Button sortBtn = salonTonalPill(I18n.t("Xếp bài"), () -> {
        cardSortBySuit = !cardSortBySuit;
        if (soundFx != null)
          soundFx.cardSelect();
        renderPhomStage(r, state);
      });

      Button discBtn = salonPrimaryPill(I18n.t("Đánh lá chọn"), () -> {
        if (selectedCards.size() != 1)
          return;
        String card = selectedCards.iterator().next();
        selectedCards.clear();
        if (phomHandView != null)
          phomHandView.invalidate();
        sendAction(NativeSocket.json("kind", "discard", "card", card));
      });
      boolean canDisc = isMyTurn && selectedCards.size() == 1;
      discBtn.setEnabled(canDisc);
      discBtn.setAlpha(canDisc ? 1f : 0.38f);

      phomActionsRow.addView(sortBtn, weightedActionLp(0, dp(4)));
      phomActionsRow.addView(discBtn, weightedActionLp(dp(4), 0));
    } else {
      Button meldBtn = salonPrimaryPill(I18n.t("Hạ phỏm"), () -> {
        JSONObject act = NativeSocket.json("kind", "meld");
        try {
          if (selectedCards.size() >= 3) {
            JSONArray one = new JSONArray();
            for (String c : selectedCards)
              one.put(c);
            JSONArray wrapArr = new JSONArray();
            wrapArr.put(one);
            act.put("melds", wrapArr);
            selectedCards.clear();
            if (phomHandView != null)
              phomHandView.invalidate();
          } else if (suggestedMelds != null && suggestedMelds.length() > 0) {
            act.put("melds", suggestedMelds);
          } else {
            act.put("melds", JSONObject.NULL);
          }
        } catch (JSONException ignored) {
        }
        sendAction(act);
      });
      boolean canMeld = isMyTurn
          && (selectedCards.size() >= 3 || (suggestedMelds != null && suggestedMelds.length() > 0));
      meldBtn.setEnabled(canMeld);
      meldBtn.setAlpha(canMeld ? 1f : 0.38f);

      Button sendBtn = salonTonalPill(I18n.t("Gửi bài"), () -> {
        if (selectedCards.size() != 1 || allMeldTargets.isEmpty())
          return;
        String card = selectedCards.iterator().next();
        if (allMeldTargets.size() == 1) {
          MeldTarget mt = allMeldTargets.get(0);
          selectedCards.clear();
          if (phomHandView != null)
            phomHandView.invalidate();
          sendAction(NativeSocket.json("kind", "send", "card", card,
              "targetSeat", mt.seat, "meldIndex", mt.meldIndex));
        } else {
          openSendMeldTargetSheet(card, allMeldTargets);
        }
      });
      boolean canSend = isMyTurn && selectedCards.size() == 1 && !allMeldTargets.isEmpty();
      sendBtn.setEnabled(canSend);
      sendBtn.setAlpha(canSend ? 1f : 0.38f);

      Button doneBtn = salonTonalPill(I18n.t("Xong lượt"), () -> {
        selectedCards.clear();
        if (phomHandView != null)
          phomHandView.invalidate();
        sendAction(NativeSocket.json("kind", "finish_turn"));
      });
      doneBtn.setEnabled(isMyTurn);
      doneBtn.setAlpha(isMyTurn ? 1f : 0.38f);

      phomActionsRow.addView(meldBtn, weightedActionLp(0, dp(3)));
      phomActionsRow.addView(sendBtn, weightedActionLp(dp(3), dp(3)));
      phomActionsRow.addView(doneBtn, weightedActionLp(dp(3), 0));
    }
  }

  private interface PhomTableListener {
    void onDrawDeck();

    void onEatDiscard();

    void onTapMeld(MeldTarget target);
  }

  private static final class MeldHitbox {
    final RectF rect;
    final MeldTarget target;

    MeldHitbox(RectF rect, MeldTarget target) {
      this.rect = rect;
      this.target = target;
    }
  }

  /**
   * Bespoke royal jade salon table for Phỏm:
   * opponents around the table with actual crisp mini playing cards for their
   * discards & melds,
   * dead-center 3D stacked Nọc card-back pile (tappable to draw) + glowing Bài
   * rác discard pile
   * with pulsing emerald "ĂN!" ring when edible.
   */
  private final class PhomTableView extends View {
    private final float density;
    private List<OppSeatInfo> opponents = new ArrayList<>();
    private final List<String> myDiscards = new ArrayList<>();
    private final List<MeldTarget> myMelds = new ArrayList<>();
    private final List<MeldHitbox> meldHitboxes = new ArrayList<>();
    private String phase = "draw_or_eat";
    private int roundNum = 1;
    private int deckCount = 0;
    private String lastDiscardCard = "";
    private boolean canEat = false;
    private boolean isMyTurn = false;
    private boolean finished = false;
    private long countdownSec = -1L;
    private PhomTableListener listener;

    private float pulse = 0f;
    private ValueAnimator pulseAnim;

    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tableRect = new RectF();
    private final RectF deckHitRect = new RectF();
    private final RectF eatHitRect = new RectF();
    private final RectF tmp = new RectF();

    PhomTableView(Context ctx) {
      super(ctx);
      this.density = ctx.getResources().getDisplayMetrics().density;
      pStroke.setStyle(Paint.Style.STROKE);
      pText.setTypeface(ApprovedTypography.font(ctx, Typeface.BOLD));
      pText.setTextAlign(Paint.Align.CENTER);
    }

    void setListener(PhomTableListener l) {
      this.listener = l;
    }

    void setCountdownSec(long sec) {
      if (this.countdownSec != sec) {
        this.countdownSec = sec;
        invalidate();
      }
    }

    void update(JSONObject r, JSONObject st, int seat, long sec, List<MeldTarget> allMelds) {
      this.countdownSec = sec;
      this.opponents = buildOrderedOpponents(r, st);
      this.phase = st.optString("phase", "draw_or_eat");
      this.roundNum = st.optInt("round", 1);
      this.deckCount = st.optInt("deckCount", 0);
      this.canEat = st.optBoolean("canEat");
      this.finished = st.optBoolean("finished");
      this.isMyTurn = !finished && parseTurnSeat(st) == seat;

      JSONObject ld = st.optJSONObject("lastDiscard");
      this.lastDiscardCard = ld != null ? ld.optString("card", "") : "";

      myDiscards.clear();
      JSONArray discsAll = st.optJSONArray("discards");
      if (discsAll != null && seat >= 0 && seat < discsAll.length()) {
        myDiscards.addAll(jsonToStringList(discsAll.optJSONArray(seat)));
      }
      myMelds.clear();
      if (allMelds != null) {
        for (MeldTarget mt : allMelds) {
          if (mt.seat == seat)
            myMelds.add(mt);
        }
      }
      updatePulse();
      invalidate();
    }

    private void updatePulse() {
      boolean shouldPulse = isMyTurn && "draw_or_eat".equals(phase) && UiMotion.enabled(getContext())
          && isAttachedToWindow();
      if (shouldPulse) {
        if (pulseAnim == null) {
          pulseAnim = ValueAnimator.ofFloat(0f, 1f);
          pulseAnim.setDuration(850L);
          pulseAnim.setRepeatCount(ValueAnimator.INFINITE);
          pulseAnim.setRepeatMode(ValueAnimator.REVERSE);
          pulseAnim.addUpdateListener(a -> {
            pulse = (Float) a.getAnimatedValue();
            postInvalidateOnAnimation();
          });
          pulseAnim.start();
        }
      } else if (pulseAnim != null) {
        pulseAnim.cancel();
        pulseAnim = null;
        pulse = 0f;
      }
    }

    @Override
    protected void onAttachedToWindow() {
      super.onAttachedToWindow();
      updatePulse();
    }

    @Override
    protected void onDetachedFromWindow() {
      if (pulseAnim != null) {
        pulseAnim.cancel();
        pulseAnim = null;
      }
      super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
      super.onDraw(canvas);
      int w = getWidth();
      int h = getHeight();
      if (w <= 0 || h <= 0)
        return;

      meldHitboxes.clear();
      tableRect.set(dp(2), dp(2), w - dp(2), h - dp(2));
      float rail = GameArtPrimitives.drawVelvetTable(canvas, tableRect, dp(22), 0xff0f6d66, 0xff06292b);

      float innerL = tableRect.left + rail + dp(10);
      float innerT = tableRect.top + rail + dp(8);
      float innerR = tableRect.right - rail - dp(10);
      float innerB = tableRect.bottom - rail - dp(8);
      float cx = (innerL + innerR) * 0.5f;

      // 1. Top status rail inside felt: Vòng X/4 pill (left) + concise phase prompt
      // (center) + countdown (right)
      drawFeltBadge(canvas, innerL + dp(34), innerT + dp(12), I18n.t("Vòng ") + roundNum + "/4",
          0xfffbbf24, 0xff231407, 0, dp(10.5f));
      String shortPhase = finished ? I18n.t("Kết thúc")
          : isMyTurn
              ? ("draw_or_eat".equals(phase) ? (canEat ? I18n.t("Ăn bài / Bốc nọc") : I18n.t("Bốc nọc"))
                  : "discard".equals(phase) ? I18n.t("Đánh 1 lá rác")
                      : I18n.t("Hạ phỏm / Gửi bài"))
              : I18n.t("Chờ đối thủ…");
      drawFeltBadge(canvas, cx, innerT + dp(12), shortPhase,
          isMyTurn ? 0xcc0f4c45 : 0x7704191b, isMyTurn ? 0xfffef08a : 0xd0e2e8f0,
          isMyTurn ? 0x8834d399 : 0x33ffffff, dp(10.2f));
      if (countdownSec >= 0 && !finished) {
        boolean urgent = countdownSec <= 8;
        drawFeltBadge(canvas, innerR - dp(24), innerT + dp(12), countdownSec + "s",
            urgent ? 0xffdc2626 : 0xb0041c1e, Color.WHITE, urgent ? 0x99ffffff : 0x555eead4, dp(10.5f));
      }

      // 2. Position opponents AROUND the royal jade table (Top, Left, Right)
      int oppN = opponents.size();
      if (oppN == 1) {
        drawPhomOpponent(canvas, opponents.get(0), cx, innerT + dp(40), innerL, innerR, false);
      } else if (oppN == 2) {
        drawPhomOpponent(canvas, opponents.get(0), innerL + (innerR - innerL) * 0.25f, innerT + dp(40), innerL, innerR,
            true);
        drawPhomOpponent(canvas, opponents.get(1), innerL + (innerR - innerL) * 0.75f, innerT + dp(40), innerL, innerR,
            true);
      } else if (oppN >= 3) {
        float sideY = innerT + (innerB - innerT) * 0.30f;
        drawPhomOpponent(canvas, opponents.get(0), innerL + dp(49), sideY, innerL, innerR, true);
        drawPhomOpponent(canvas, opponents.get(1), cx, innerT + dp(38), innerL, innerR, false);
        drawPhomOpponent(canvas, opponents.get(2), innerR - dp(49), sideY, innerL, innerR, true);
      }

      // 3. Dead-center 3D stacked Nọc Deck + Glowing Bài rác Pile with clear spacing
      // below flanks
      float centerY = innerT + (innerB - innerT) * (oppN >= 3 ? 0.61f : 0.56f);
      float cardH = Math.min(dp(78), (innerB - innerT) * 0.26f);
      float cardW = cardH * 0.70f;
      float pairGap = dp(20);

      // Left of center: 3D Stacked Nọc Deck
      float deckCx = cx - cardW * 0.5f - pairGap * 0.5f;
      deckHitRect.set(deckCx - cardW * 0.5f - dp(4), centerY - cardH * 0.5f - dp(4),
          deckCx + cardW * 0.5f + dp(4), centerY + cardH * 0.5f + dp(14));

      boolean canDrawNow = isMyTurn && "draw_or_eat".equals(phase);
      if (canDrawNow) {
        tmp.set(deckCx - cardW * 0.5f - dp(4 + pulse * 3f), centerY - cardH * 0.5f - dp(4 + pulse * 3f),
            deckCx + cardW * 0.5f + dp(4 + pulse * 3f), centerY + cardH * 0.5f + dp(4 + pulse * 3f));
        pFill.setColor(0x38fbbf24);
        canvas.drawRoundRect(tmp, dp(10), dp(10), pFill);
      }
      int stackLayers = deckCount > 0 ? Math.min(4, Math.max(1, (deckCount + 5) / 6)) : 0;
      if (stackLayers > 0) {
        for (int k = stackLayers - 1; k >= 0; k--) {
          float ox = -k * dp(1.8f);
          float oy = k * dp(2.0f);
          tmp.set(deckCx - cardW * 0.5f + ox, centerY - cardH * 0.5f + oy,
              deckCx + cardW * 0.5f + ox, centerY + cardH * 0.5f + oy);
          GameArtPrimitives.drawCardBack(canvas, tmp, 0xff43238a, density);
        }
        drawFeltBadge(canvas, deckCx, centerY + dp(2), String.valueOf(deckCount),
            0xe016102b, 0xfffef08a, 0x99fbbf24, dp(12.5f));
      } else {
        drawEmptyCardSlot(canvas, deckCx, centerY, cardW, cardH, "0");
      }
      pText.setTextSize(dp(10.5f));
      pText.setColor(canDrawNow ? 0xfffde047 : 0xccffffff);
      canvas.drawText(canDrawNow ? I18n.t("Bốc nọc") : I18n.t("Nọc"), deckCx, centerY + cardH * 0.5f + dp(14), pText);

      // Right of center: Bài rác (Last Discard) Pile
      float discCx = cx + cardW * 0.5f + pairGap * 0.5f;
      eatHitRect.set(discCx - cardW * 0.5f - dp(4), centerY - cardH * 0.5f - dp(4),
          discCx + cardW * 0.5f + dp(4), centerY + cardH * 0.5f + dp(14));
      boolean canEatNow = isMyTurn && "draw_or_eat".equals(phase) && canEat && !lastDiscardCard.isEmpty();

      if (!lastDiscardCard.isEmpty()) {
        if (canEatNow) {
          tmp.set(discCx - cardW * 0.5f - dp(5 + pulse * 3.5f), centerY - cardH * 0.5f - dp(5 + pulse * 3.5f),
              discCx + cardW * 0.5f + dp(5 + pulse * 3.5f), centerY + cardH * 0.5f + dp(5 + pulse * 3.5f));
          pFill.setColor(0x4a34d399);
          canvas.drawRoundRect(tmp, dp(11), dp(11), pFill);
          pStroke.setColor(0xff34d399);
          pStroke.setStrokeWidth(dp(2f));
          canvas.drawRoundRect(tmp, dp(11), dp(11), pStroke);
        }
        tmp.set(discCx - cardW * 0.5f, centerY - cardH * 0.5f, discCx + cardW * 0.5f, centerY + cardH * 0.5f);
        GameArtPrimitives.drawPlayingCard(canvas, tmp, lastDiscardCard, false, canEatNow, false, density);
        if (canEatNow) {
          drawFeltBadge(canvas, discCx, centerY - cardH * 0.5f - dp(6), I18n.t("ĂN!"),
              0xff10b981, Color.WHITE, 0xbbffffff, dp(10.5f));
        }
      } else {
        drawEmptyCardSlot(canvas, discCx, centerY, cardW, cardH, "");
      }
      pText.setTextSize(dp(10.5f));
      pText.setColor(canEatNow ? 0xff6ee7b7 : 0xccffffff);
      canvas.drawText(canEatNow ? I18n.t("Chạm để Ăn!") : I18n.t("Bài rác"), discCx, centerY + cardH * 0.5f + dp(14),
          pText);

      // 4. Bottom strip inside felt: My discards + My revealed melds + turn/phase
      // guidance
      float myRowY = innerB - dp(26);
      if (!myDiscards.isEmpty() || !myMelds.isEmpty()) {
        float xCur = innerL + dp(4);
        if (!myDiscards.isEmpty()) {
          pText.setTextAlign(Paint.Align.LEFT);
          pText.setTextSize(dp(9.5f));
          pText.setColor(0xbbffffff);
          canvas.drawText(I18n.t("Rác:"), xCur, myRowY + dp(4), pText);
          pText.setTextAlign(Paint.Align.CENTER);
          xCur += dp(26);
          float mw = dp(24);
          float mh = dp(34);
          for (int i = 0; i < myDiscards.size(); i++) {
            tmp.set(xCur, myRowY - mh * 0.5f, xCur + mw, myRowY + mh * 0.5f);
            GameArtPrimitives.drawPlayingCard(canvas, tmp, myDiscards.get(i), false, false, false, density);
            xCur += mw * 0.72f;
          }
          xCur += dp(10);
        }
        for (MeldTarget mt : myMelds) {
          xCur = drawMiniMeldGroup(canvas, mt, xCur, myRowY, dp(23), dp(32));
          xCur += dp(8);
        }
      } else {
        String phaseMsg = isMyTurn
            ? ("draw_or_eat".equals(phase)
                ? (canEat ? I18n.t("Lượt của bạn · Ăn bài hoặc Bốc nọc") : I18n.t("Lượt của bạn · Chạm Nọc để bốc"))
                : "discard".equals(phase) ? I18n.t("Lượt của bạn · Chọn 1 lá rác để đánh")
                    : I18n.t("Hạ phỏm · Chạm phỏm trên bàn để gửi bài"))
            : I18n.t("Đang chờ lượt đối thủ…");
        drawFeltBadge(canvas, cx, innerB - dp(15), phaseMsg,
            isMyTurn ? 0xcc0f4c45 : 0x8004191b, isMyTurn ? 0xfffef08a : 0xd0e2e8f0,
            isMyTurn ? 0x8834d399 : 0x33ffffff, dp(11f));
      }
    }

    private void drawPhomOpponent(Canvas canvas, OppSeatInfo opp, float rawCx, float cy,
        float innerL, float innerR, boolean flank) {
      String label = opp.name + " (" + opp.cardCount + ")";
      pText.setTextSize(dp(10.5f));
      float tw = pText.measureText(label);
      float maxPw = flank ? dp(96) : dp(126);
      float pw = Math.min(maxPw, Math.max(dp(74), tw + dp(18)));
      float ph = dp(22);
      float cx = Math.max(innerL + pw * 0.5f + dp(2), Math.min(innerR - pw * 0.5f - dp(2), rawCx));
      tmp.set(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f);

      if (opp.isTurn) {
        RectF glow = new RectF(tmp);
        glow.inset(-dp(2.5f), -dp(2.5f));
        pFill.setColor(0x48fbbf24);
        canvas.drawRoundRect(glow, dp(13), dp(13), pFill);
      }
      pFill.setColor(opp.isTurn ? 0xe0261b08 : 0xb0041c1e);
      canvas.drawRoundRect(tmp, dp(11), dp(11), pFill);
      pStroke.setColor(opp.isTurn ? 0xfffbbf24 : 0x445eead4);
      pStroke.setStrokeWidth(opp.isTurn ? dp(1.8f) : dp(1f));
      canvas.drawRoundRect(tmp, dp(11), dp(11), pStroke);

      pText.setColor(opp.isTurn ? 0xfffef08a : Color.WHITE);
      Paint.FontMetrics fm = pText.getFontMetrics();
      String clipped = TextUtils.ellipsize(label, new android.text.TextPaint(pText), pw - dp(12),
          TextUtils.TruncateAt.END).toString();
      canvas.drawText(clipped, cx, cy - (fm.ascent + fm.descent) * 0.5f, pText);

      // Actual crisp mini visual playing cards for opponent's discards (NOT plain
      // text "—")
      float rowY = cy + dp(28);
      float mw = dp(24);
      float mh = dp(34);
      if (!opp.discards.isEmpty()) {
        int n = Math.min(4, opp.discards.size());
        float step = Math.min(mw * 0.78f, dp(20));
        float totalW = mw + (n - 1) * step;
        float sx = cx - totalW * 0.5f;
        for (int i = 0; i < n; i++) {
          tmp.set(sx + i * step, rowY - mh * 0.5f, sx + i * step + mw, rowY + mh * 0.5f);
          GameArtPrimitives.drawPlayingCard(canvas, tmp, opp.discards.get(i), false, false, false, density);
        }
      } else {
        drawEmptyCardSlot(canvas, cx, rowY, mw, mh, "");
      }

      // Any revealed melds right beneath opponent's discard row (tappable for Gửi
      // bài!)
      if (!opp.melds.isEmpty()) {
        float meldY = rowY + dp(34);
        float mW = dp(21);
        float mH = dp(30);
        float estTotal = 0f;
        for (int i = 0; i < opp.melds.size(); i++) {
          estTotal += mW + Math.max(0, opp.melds.get(i).cards.size() - 1) * (mW * 0.62f) + (i > 0 ? dp(6) : 0);
        }
        float mx = cx - estTotal * 0.5f;
        for (MeldTarget mt : opp.melds) {
          mx = drawMiniMeldGroup(canvas, mt, mx, meldY, mW, mH);
          mx += dp(6);
        }
      }
    }

    private float drawMiniMeldGroup(Canvas canvas, MeldTarget mt, float startX, float cy, float mw, float mh) {
      float step = mw * 0.62f;
      int n = mt.cards.size();
      float groupW = mw + Math.max(0, n - 1) * step;
      RectF hit = new RectF(startX - dp(3), cy - mh * 0.5f - dp(3),
          startX + groupW + dp(3), cy + mh * 0.5f + dp(3));
      pFill.setColor(0x33fbbf24);
      canvas.drawRoundRect(hit, dp(6), dp(6), pFill);
      pStroke.setColor(0x99fbbf24);
      pStroke.setStrokeWidth(dp(1.1f));
      canvas.drawRoundRect(hit, dp(6), dp(6), pStroke);
      for (int i = 0; i < n; i++) {
        tmp.set(startX + i * step, cy - mh * 0.5f, startX + i * step + mw, cy + mh * 0.5f);
        GameArtPrimitives.drawPlayingCard(canvas, tmp, mt.cards.get(i), false, false, false, density);
      }
      meldHitboxes.add(new MeldHitbox(hit, mt));
      return startX + groupW;
    }

    private void drawEmptyCardSlot(Canvas canvas, float cx, float cy, float cw, float ch, String caption) {
      tmp.set(cx - cw * 0.5f, cy - ch * 0.5f, cx + cw * 0.5f, cy + ch * 0.5f);
      pFill.setColor(0x28000000);
      canvas.drawRoundRect(tmp, dp(6), dp(6), pFill);
      pStroke.setColor(0x40f5d888);
      pStroke.setStrokeWidth(dp(1.1f));
      canvas.drawRoundRect(tmp, dp(6), dp(6), pStroke);
      if (caption != null && !caption.isEmpty()) {
        pText.setTextSize(dp(12));
        pText.setColor(0x77ffffff);
        Paint.FontMetrics fm = pText.getFontMetrics();
        canvas.drawText(caption, cx, cy - (fm.ascent + fm.descent) * 0.5f, pText);
      }
    }

    private void drawFeltBadge(Canvas canvas, float cx, float cy, String label,
        int bgCol, int textCol, int borderCol, float textPx) {
      pText.setTextSize(textPx);
      float tw = pText.measureText(label);
      float pw = tw + dp(16);
      float ph = textPx + dp(8);
      tmp.set(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f);
      pFill.setColor(bgCol);
      canvas.drawRoundRect(tmp, ph * 0.5f, ph * 0.5f, pFill);
      if (borderCol != 0) {
        pStroke.setColor(borderCol);
        pStroke.setStrokeWidth(dp(1f));
        canvas.drawRoundRect(tmp, ph * 0.5f, ph * 0.5f, pStroke);
      }
      pText.setColor(textCol);
      Paint.FontMetrics fm = pText.getFontMetrics();
      canvas.drawText(label, cx, cy - (fm.ascent + fm.descent) * 0.5f, pText);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
      if (ev.getActionMasked() == MotionEvent.ACTION_UP && listener != null) {
        float tx = ev.getX();
        float ty = ev.getY();
        if (isMyTurn && "draw_or_eat".equals(phase)) {
          if (deckHitRect.contains(tx, ty)) {
            listener.onDrawDeck();
            return true;
          }
          if (canEat && !lastDiscardCard.isEmpty() && eatHitRect.contains(tx, ty)) {
            listener.onEatDiscard();
            return true;
          }
        }
        if (isMyTurn && "meld_send".equals(phase) && selectedCards.size() == 1) {
          for (MeldHitbox hb : meldHitboxes) {
            if (hb.rect.contains(tx, ty)) {
              listener.onTapMeld(hb.target);
              return true;
            }
          }
        }
        return true;
      }
      return ev.getActionMasked() == MotionEvent.ACTION_DOWN || super.onTouchEvent(ev);
    }
  }

  // ==================== BESPOKE ZERO-CLIPPING CANVAS CARD HAND
  // ====================

  /**
   * Native Canvas playing card hand that calculates exact overlap so ALL 13 TLMB
   * cards
   * or 10 Phỏm cards fit 100% cleanly inside screen width with ZERO right-edge
   * clipping,
   * smooth 16dp selection lift animation, plus tap AND horizontal drag-select!
   */
  private final class CardHandView extends View {
    private final float density;
    private final List<String> cards = new ArrayList<>();
    private final Set<String> goldenSet = new HashSet<>();
    private final Set<String> eatenSet = new HashSet<>();
    private final Map<String, Float> liftAnimMap = new HashMap<>();
    private boolean singleSelect = false;
    private Runnable onSelectionChanged;

    // Geometry cache for exact hit-testing
    private float startX = 0f;
    private float cardStep = 0f;
    private float cardW = 0f;
    private float cardH = 0f;
    private float baseTop = 0f;
    private float liftMaxPx = 0f;

    // Horizontal drag-select state
    private int dragLastIdx = -1;
    private boolean dragTargetSelected = true;

    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF cardRect = new RectF();

    CardHandView(Context ctx) {
      super(ctx);
      this.density = ctx.getResources().getDisplayMetrics().density;
      this.liftMaxPx = dp(16);
      pText.setTypeface(ApprovedTypography.font(ctx, Typeface.BOLD));
      pText.setTextAlign(Paint.Align.CENTER);
      pText.setTextSize(dp(13));
      pText.setColor(0xb8e2e8f0);
    }

    void setListener(Runnable l) {
      this.onSelectionChanged = l;
    }

    void updateHand(List<String> nextCards, Set<String> gold, Set<String> eaten, boolean singleSel) {
      this.cards.clear();
      if (nextCards != null)
        this.cards.addAll(nextCards);
      this.goldenSet.clear();
      if (gold != null)
        this.goldenSet.addAll(gold);
      this.eatenSet.clear();
      if (eaten != null)
        this.eatenSet.addAll(eaten);
      this.singleSelect = singleSel;
      invalidate();
    }

    private void computeMetrics(int w, int h) {
      float padX = dp(6);
      float padBot = dp(5);
      liftMaxPx = dp(16);
      cardH = Math.max(dp(64), h - liftMaxPx - padBot);
      cardW = Math.min(dp(68), Math.max(dp(48), cardH * 0.68f));
      baseTop = h - padBot - cardH;

      int n = cards.size();
      if (n <= 1) {
        cardStep = 0f;
        startX = (w - cardW) * 0.5f;
        return;
      }
      float availW = Math.max(cardW, w - padX * 2f);
      float idealStep = cardW * 0.64f;
      float fitStep = (availW - cardW) / (float) (n - 1);
      cardStep = Math.max(dp(12), Math.min(idealStep, fitStep));
      float totalW = cardW + (n - 1) * cardStep;
      startX = (w - totalW) * 0.5f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
      super.onDraw(canvas);
      int w = getWidth();
      int h = getHeight();
      if (w <= 0 || h <= 0)
        return;

      if (cards.isEmpty()) {
        Paint.FontMetrics fm = pText.getFontMetrics();
        canvas.drawText(I18n.t("Đã hết bài trên tay"), w * 0.5f, h * 0.55f - (fm.ascent + fm.descent) * 0.5f, pText);
        return;
      }

      computeMetrics(w, h);
      boolean animateMotion = UiMotion.enabled(getContext());
      boolean needsAnotherFrame = false;

      for (int i = 0; i < cards.size(); i++) {
        String code = cards.get(i);
        boolean sel = selectedCards.contains(code);
        boolean gold = goldenSet.contains(code);
        boolean eaten = eatenSet.contains(code);

        float target = sel ? 1f : 0f;
        Float curObj = liftAnimMap.get(code);
        float cur = curObj != null ? curObj : target;
        if (animateMotion && Math.abs(target - cur) > 0.02f) {
          cur += (target - cur) * 0.34f;
          needsAnotherFrame = true;
        } else {
          cur = target;
        }
        liftAnimMap.put(code, cur);

        float x = startX + i * cardStep;
        float y = baseTop - cur * liftMaxPx;
        cardRect.set(x, y, x + cardW, y + cardH);
        GameArtPrimitives.drawPlayingCard(canvas, cardRect, code, sel, gold, eaten, density);
      }

      if (needsAnotherFrame) {
        postInvalidateOnAnimation();
      }
    }

    private int hitTestCard(float x, float y) {
      int n = cards.size();
      if (n == 0)
        return -1;
      // Check from rightmost (topmost z-order) down to 0
      for (int i = n - 1; i >= 0; i--) {
        String code = cards.get(i);
        float lift = selectedCards.contains(code) ? liftMaxPx : 0f;
        float l = startX + i * cardStep;
        float r = l + cardW;
        float t = baseTop - lift - dp(4);
        float b = baseTop + cardH + dp(6);
        if (x >= l && x <= r && y >= t && y <= b) {
          return i;
        }
      }
      return -1;
    }

    private int hitTestHorizontal(float x) {
      int n = cards.size();
      if (n == 0)
        return -1;
      for (int i = n - 1; i >= 0; i--) {
        float l = startX + i * cardStep;
        float r = (i == n - 1) ? (l + cardW) : (startX + (i + 1) * cardStep);
        if (x >= l && x <= r)
          return i;
      }
      return -1;
    }

    private void applyCardSelection(int idx, boolean desiredState) {
      if (idx < 0 || idx >= cards.size())
        return;
      String code = cards.get(idx);
      boolean changed = false;
      if (singleSelect) {
        if (desiredState) {
          if (!selectedCards.contains(code) || selectedCards.size() != 1) {
            selectedCards.clear();
            selectedCards.add(code);
            changed = true;
          }
        } else if (selectedCards.remove(code)) {
          changed = true;
        }
      } else {
        if (desiredState) {
          changed = selectedCards.add(code);
        } else {
          changed = selectedCards.remove(code);
        }
      }
      if (changed) {
        UiMotion.hapticTick(this);
        if (soundFx != null)
          soundFx.cardSelect();
        invalidate();
        if (onSelectionChanged != null) {
          onSelectionChanged.run();
        }
      }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
      int act = ev.getActionMasked();
      if (act == MotionEvent.ACTION_DOWN) {
        int hit = hitTestCard(ev.getX(), ev.getY());
        if (hit >= 0) {
          dragLastIdx = hit;
          String code = cards.get(hit);
          dragTargetSelected = !selectedCards.contains(code);
          applyCardSelection(hit, dragTargetSelected);
          getParent().requestDisallowInterceptTouchEvent(true);
          return true;
        }
        return false;
      }
      if (act == MotionEvent.ACTION_MOVE && dragLastIdx >= 0) {
        int hit = hitTestHorizontal(ev.getX());
        if (hit >= 0 && hit != dragLastIdx) {
          dragLastIdx = hit;
          applyCardSelection(hit, singleSelect ? true : dragTargetSelected);
        }
        return true;
      }
      if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
        dragLastIdx = -1;
        return true;
      }
      return super.onTouchEvent(ev);
    }
  }

  private static final class MeldTarget {
    final int seat;
    final int meldIndex;
    final String ownerName;
    final List<String> cards;

    MeldTarget(int seat, int meldIndex, String ownerName, List<String> cards) {
      this.seat = seat;
      this.meldIndex = meldIndex;
      this.ownerName = ownerName;
      this.cards = cards;
    }
  }

  private List<MeldTarget> collectMeldTargets(JSONObject r, JSONArray meldsAll) {
    List<MeldTarget> out = new ArrayList<>();
    if (meldsAll == null)
      return out;
    for (int s = 0; s < meldsAll.length(); s++) {
      JSONArray seatMelds = meldsAll.optJSONArray(s);
      if (seatMelds == null)
        continue;
      String owner = seatName(r, s);
      for (int m = 0; m < seatMelds.length(); m++) {
        JSONArray cardsArr = seatMelds.optJSONArray(m);
        if (cardsArr == null) {
          JSONObject obj = seatMelds.optJSONObject(m);
          if (obj != null)
            cardsArr = obj.optJSONArray("cards");
        }
        List<String> cards = jsonToStringList(cardsArr);
        if (!cards.isEmpty()) {
          out.add(new MeldTarget(s, m, owner, cards));
        }
      }
    }
    return out;
  }

  private void openSendMeldTargetSheet(final String card, final List<MeldTarget> targets) {
    CharSequence[] items = new CharSequence[targets.size()];
    for (int i = 0; i < targets.size(); i++) {
      MeldTarget mt = targets.get(i);
      StringBuilder sb = new StringBuilder(mt.ownerName).append(": ");
      for (int j = 0; j < mt.cards.size(); j++) {
        if (j > 0)
          sb.append(' ');
        sb.append(prettyCard(mt.cards.get(j)));
      }
      items[i] = sb.toString();
    }
    dismissActiveDialog();
    activeDialog = new Sheet(this)
        .setTitle(I18n.t("Chọn phỏm để gửi ") + prettyCard(card))
        .setItems(items, (d, which) -> {
          MeldTarget mt = targets.get(which);
          selectedCards.clear();
          if (phomHandView != null)
            phomHandView.invalidate();
          sendAction(NativeSocket.json("kind", "send", "card", card,
              "targetSeat", mt.seat, "meldIndex", mt.meldIndex));
        })
        .setNegativeButton(I18n.t("Hủy"), null)
        .show();
  }

  // ==================== DIALOGS, EMOTES, INVITE & RESULT ====================

  private void onRoomCodeTapped() {
    if (currentRoomCode.isEmpty())
      return;
    copyRoomCode();
    openInviteSheet();
  }

  private void copyRoomCode() {
    if (currentRoomCode.isEmpty())
      return;
    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
    if (cm != null) {
      cm.setPrimaryClip(ClipData.newPlainText("Kinnect Room", currentRoomCode));
    }
    toast(I18n.t("Đã sao chép mã bàn: ") + currentRoomCode);
  }

  private void openEmoteSheet() {
    if (currentRoomCode.isEmpty())
      return;
    LinearLayout box = row();
    box.setGravity(Gravity.CENTER);
    box.setPadding(0, dp(4), 0, dp(8));
    final Dialog[] holder = new Dialog[1];
    for (final String em : EMOTES) {
      Button b = new KinnectButton(this);
      b.setText(em);
      b.setTextSize(26);
      b.setBackground(pressable(WASH, 18));
      b.setOnClickListener(v -> {
        sendWs(NativeSocket.json("type", "game-emote", "code", currentRoomCode, "emote", em));
        if (holder[0] != null)
          holder[0].dismiss();
      });
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(58), 1f);
      lp.setMargins(dp(4), 0, dp(4), 0);
      box.addView(b, lp);
      UiMetrics.enforceMinTouchTarget(b, 48);
    }
    dismissActiveDialog();
    holder[0] = new Sheet(this)
        .setTitle(I18n.t("Gửi biểu cảm"))
        .setView(box)
        .setNegativeButton(I18n.t("Đóng"), null)
        .show();
    activeDialog = holder[0];
  }

  private void showFloatingEmote(String label) {
    if (emoteToast == null)
      return;
    emoteToast.setText(label);
    emoteToast.setVisibility(View.VISIBLE);
    main.removeCallbacks(hideEmoteRunnable);
    main.postDelayed(hideEmoteRunnable, 2200L);
  }

  private void openInviteSheet() {
    if (currentRoomCode.isEmpty())
      return;
    LinearLayout body = col();

    LinearLayout quickRow = row();
    Button copyBtn = tonalPill(I18n.t("Sao chép mã"), this::copyRoomCode);
    Button shareBtn = primaryPill(I18n.t("Chia sẻ lời mời"), () -> {
      Intent share = new Intent(Intent.ACTION_SEND);
      share.setType("text/plain");
      share.putExtra(Intent.EXTRA_TEXT,
          I18n.t("Vào chơi ") + gameDisplayName(gameId) + I18n.t(" cùng mình trên Kinnect! Mã bàn: ")
              + currentRoomCode);
      try {
        startActivity(Intent.createChooser(share, I18n.t("Mời bạn bè")));
      } catch (Exception ignored) {
      }
    });
    quickRow.addView(copyBtn, weightedActionLp(0, dp(4)));
    quickRow.addView(shareBtn, weightedActionLp(dp(4), 0));
    body.addView(quickRow, new LinearLayout.LayoutParams(-1, -2));

    TextView friendsHdr = text(I18n.t("Mời trực tiếp bạn bè Kinnect"), 13, MUTED, true);
    friendsHdr.setPadding(0, dp(14), 0, dp(6));
    body.addView(friendsHdr);

    final LinearLayout friendsList = col();
    friendsList.addView(text(I18n.t("Đang tải danh sách bạn bè…"), 13, MUTED, false));
    body.addView(friendsList);

    NativeApi.shared.call("GET", "/api/friends", null, (data, error, status) -> {
      if (destroyed || isFinishing())
        return;
      friendsList.removeAllViews();
      JSONArray arr = data != null
          ? (data.optJSONArray("friends") != null ? data.optJSONArray("friends") : data.optJSONArray("users"))
          : null;
      if (arr == null || arr.length() == 0) {
        friendsList.addView(text(I18n.t("Chưa có bạn bè trực tuyến. Hãy gửi mã bàn cho bạn nhé!"), 13, MUTED, false));
        return;
      }
      int limit = Math.min(arr.length(), 12);
      for (int i = 0; i < limit; i++) {
        JSONObject f = arr.optJSONObject(i);
        if (f == null)
          continue;
        final String uid = f.optString("id");
        final String fname = f.optString("name", f.optString("username", I18n.t("Bạn bè")));
        LinearLayout fr = row();
        fr.setPadding(dp(10), dp(8), dp(10), dp(8));
        fr.setBackground(round(WASH, 14, LINE));
        ImageView av = icon("user_plus", 18, ACCENT_TEXT);
        fr.addView(av, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView nm = text(fname, 14, INK, true);
        nm.setPadding(dp(10), 0, dp(8), 0);
        fr.addView(nm, new LinearLayout.LayoutParams(0, -2, 1f));
        final Button inv = tonalPill(I18n.t("Mời"), null);
        inv.setOnClickListener(v -> {
          inv.setEnabled(false);
          inv.setText(I18n.t("Đã mời"));
          NativeApi.shared.call("POST", "/api/games/rooms/" + currentRoomCode + "/invite",
              NativeSocket.json("targetUserId", uid), (d2, e2, s2) -> {
                if (!destroyed && e2 != null)
                  toast(e2);
              });
        });
        fr.addView(inv, new LinearLayout.LayoutParams(-2, UiMetrics.dpRaw(this, 48)));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
        flp.bottomMargin = dp(6);
        friendsList.addView(fr, flp);
      }
    });

    dismissActiveDialog();
    activeDialog = new Sheet(this)
        .setTitle(I18n.t("Mời bạn bè") + " · #" + currentRoomCode)
        .setView(body)
        .setNegativeButton(I18n.t("Đóng"), null)
        .show();
  }

  private boolean didIWin(JSONObject r, JSONObject st) {
    JSONObject res = r != null ? r.optJSONObject("result") : null;
    if (res != null) {
      JSONArray winners = res.optJSONArray("winnerSeats");
      if (winners != null) {
        for (int i = 0; i < winners.length(); i++) {
          if (winners.optInt(i, -99) == mySeat)
            return true;
        }
      }
    } else if (st != null && st.optInt("winnerSeat", -99) == mySeat) {
      return true;
    }
    return false;
  }

  private void showResultSheet(JSONObject r) {
    JSONObject res = r.optJSONObject("result");
    JSONObject st = r.optJSONObject("state");
    boolean isDraw = res != null && res.optBoolean("draw");
    boolean iWon = didIWin(r, st);

    String headline = isDraw ? I18n.t("Hòa trận!") : (iWon ? I18n.t("Chiến thắng!") : I18n.t("Kết thúc ván đấu"));
    String summary = res != null && !res.optString("summary").isEmpty()
        ? res.optString("summary")
        : I18n.t("Ván đấu đã hoàn tất.");

    LinearLayout body = col();

    LinearLayout hero = col();
    hero.setGravity(Gravity.CENTER);
    hero.setPadding(dp(16), dp(14), dp(16), dp(14));
    GradientDrawable hBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
        iWon ? new int[] { 0xff5b21b6, 0xff7c3aed }
            : new int[] { dark ? 0xff2b2348 : 0xffe9e4f5, dark ? 0xff1e1738 : 0xfff3effb });
    hBg.setCornerRadius(dp(18));
    hero.setBackground(hBg);
    ImageView crownIc = icon(iWon ? "crown" : "sparkles", 30, iWon ? 0xfffbbf24 : ACCENT_TEXT);
    hero.addView(crownIc, new LinearLayout.LayoutParams(dp(30), dp(30)));
    TextView hTitle = text(headline, 20, iWon ? Color.WHITE : INK, true);
    hTitle.setPadding(0, dp(6), 0, dp(2));
    hero.addView(hTitle);
    TextView hSub = text(summary, 13, iWon ? 0xe6ffffff : MUTED, false);
    hSub.setGravity(Gravity.CENTER);
    hero.addView(hSub);
    LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
    hp.bottomMargin = dp(12);
    body.addView(hero, hp);

    JSONArray rankings = res != null ? res.optJSONArray("rankings") : null;
    JSONObject eloChanges = res != null ? res.optJSONObject("eloChanges") : null;
    JSONArray scores = st != null ? st.optJSONArray("scores") : null;
    if (rankings != null && rankings.length() > 0) {
      for (int i = 0; i < rankings.length(); i++) {
        Object rawEntry = rankings.opt(i);
        int seatIdx;
        String name;
        int eloDelta = 0;
        int eloAfter = 0;
        String detail = "";
        if (rawEntry instanceof JSONObject) {
          JSONObject rk = (JSONObject) rawEntry;
          seatIdx = rk.optInt("seat", i);
          name = rk.optString("name", seatName(r, seatIdx));
          eloDelta = rk.optInt("eloDelta", rk.optInt("delta", 0));
          eloAfter = rk.optInt("elo", 0);
          detail = rk.optString("label", rk.optString("detail", ""));
          if (detail.isEmpty() && rk.has("score")) {
            detail = rk.optInt("score") + " " + I18n.t("điểm");
          }
        } else {
          seatIdx = rankings.optInt(i, i);
          name = seatName(r, seatIdx);
        }
        if (eloChanges != null) {
          JSONObject ec = eloChanges.optJSONObject(String.valueOf(seatIdx));
          if (ec != null) {
            eloDelta = ec.optInt("delta", eloDelta);
            eloAfter = ec.optInt("after", eloAfter);
          }
        }
        if (detail.isEmpty() && scores != null && seatIdx >= 0 && seatIdx < scores.length()
            && !scores.isNull(seatIdx)) {
          detail = scores.optInt(seatIdx) + " " + I18n.t("điểm");
        }
        if (seatIdx == mySeat && !name.contains(I18n.t("Bạn"))) {
          name += " (" + I18n.t("Bạn") + ")";
        }

        LinearLayout rr = row();
        rr.setPadding(dp(12), dp(9), dp(12), dp(9));
        rr.setBackground(round(seatIdx == mySeat ? SOFT : WASH, 14, LINE));
        TextView pos = KinnectText.tabular(text("#" + (i + 1), 13, i == 0 ? 0xfff59e0b : MUTED, true));
        rr.addView(pos, new LinearLayout.LayoutParams(dp(28), -2));
        LinearLayout info = col();
        info.addView(text(name, 14, INK, true));
        if (!detail.isEmpty())
          info.addView(text(detail, 11, MUTED, false));
        rr.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        String eloStr = eloDelta != 0
            ? ((eloDelta > 0 ? "+" : "") + eloDelta + " Elo")
            : (eloAfter > 0 ? (eloAfter + " Elo") : "");
        if (!eloStr.isEmpty()) {
          TextView ev = KinnectText.tabular(text(eloStr, 13,
              eloDelta > 0 ? ONLINE : (eloDelta < 0 ? DANGER : ACCENT_TEXT), true));
          rr.addView(ev);
        }
        LinearLayout.LayoutParams rrp = new LinearLayout.LayoutParams(-1, -2);
        rrp.bottomMargin = dp(6);
        body.addView(rr, rrp);
      }
    }

    TextView foot = text(I18n.t("Điểm Elo đã được cập nhật · Không cá cược tiền thật."), 12, MUTED, false);
    foot.setGravity(Gravity.CENTER);
    foot.setPadding(0, dp(4), 0, dp(4));
    body.addView(foot, new LinearLayout.LayoutParams(-1, -2));

    dismissActiveDialog();
    activeDialog = new Sheet(this)
        .setTitle(I18n.t(r.optString("gameName", gameDisplayName(gameId))))
        .setView(body)
        .setPositiveButton(I18n.t("Chơi lại"), (d, w) -> {
          selectedCards.clear();
          chessSelectedSq = "";
          sendWs(NativeSocket.json("type", "game-rematch", "code", currentRoomCode));
        })
        .setNegativeButton(I18n.t("Về sảnh"), (d, w) -> leaveAndFinish())
        .show();
  }

  private void confirmResign() {
    dismissActiveDialog();
    activeDialog = new Sheet(this)
        .setTitle(I18n.t("Đầu hàng ván này?"))
        .setMessage(I18n.t("Đối thủ sẽ thắng ván hiện tại và điểm Elo sẽ được cập nhật."))
        .setPositiveButton(I18n.t("Đầu hàng"), (d, w) -> sendAction(NativeSocket.json("kind", "resign")))
        .setNegativeButton(I18n.t("Tiếp tục chơi"), null)
        .show();
  }

  private void confirmBackOrLeave() {
    if (localMatch == null && room != null && "playing".equals(room.optString("status"))) {
      JSONObject st = room.optJSONObject("state");
      if (st == null || !st.optBoolean("finished")) {
        dismissActiveDialog();
        activeDialog = new Sheet(this)
            .setTitle(I18n.t("Rời bàn chơi?"))
            .setMessage(I18n.t("Ván đấu đang diễn ra. Rời bàn lúc này có thể bị tính thua."))
            .setPositiveButton(I18n.t("Rời bàn"), (d, w) -> leaveAndFinish())
            .setNegativeButton(I18n.t("Ở lại"), null)
            .show();
        return;
      }
    }
    leaveAndFinish();
  }

  private void leaveAndFinish() {
    leaving = true;
    if (!currentRoomCode.isEmpty()) {
      sendWs(NativeSocket.json("type", "game-leave", "code", currentRoomCode));
    } else {
      sendWs(NativeSocket.json("type", "game-leave"));
    }
    finish();
  }

  private void showConnectingStage(String msg) {
    mountedBoardGameId = "";
    stageHost.removeAllViews();
    LinearLayout box = col();
    box.setGravity(Gravity.CENTER);
    box.setPadding(dp(24), dp(24), dp(24), dp(24));
    GameHubArt art = new GameHubArt(this, gameId);
    LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(dp(188), dp(116));
    ap.bottomMargin = dp(16);
    box.addView(art, ap);
    TextView tv = text(msg, 15, INK, true);
    tv.setGravity(Gravity.CENTER);
    box.addView(tv);
    stageHost.addView(box, new FrameLayout.LayoutParams(-1, -1));
  }

  private void showErrorStage(String err) {
    mountedBoardGameId = "";
    stageHost.removeAllViews();
    LinearLayout box = col();
    box.setGravity(Gravity.CENTER);
    box.setPadding(dp(24), dp(24), dp(24), dp(24));
    TextView tv = text(err, 15, INK, true);
    tv.setGravity(Gravity.CENTER);
    tv.setPadding(0, 0, 0, dp(16));
    box.addView(tv);
    Button retry = primaryPill(I18n.t("Thử lại"), () -> {
      initialSent = false;
      showConnectingStage(I18n.t("Đang kết nối lại…"));
      connectSocket();
    });
    box.addView(retry, new LinearLayout.LayoutParams(dp(200), UiMetrics.dpRaw(this, 48)));
    Button back = tonalPill(I18n.t("Về sảnh"), this::finish);
    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(200), UiMetrics.dpRaw(this, 48));
    bp.topMargin = dp(8);
    box.addView(back, bp);
    stageHost.addView(box, new FrameLayout.LayoutParams(-1, -1));
  }

  private void renderOfflinePreview() {
    titleView.setText(gameDisplayName(gameId));
    codePillText.setText("#DEMO");
    showConnectingStage(I18n.t("Đang ở chế độ xem trước ngoại tuyến."));
  }

  @Override
  @SuppressWarnings("deprecation")
  public void onBackPressed() {
    confirmBackOrLeave();
  }

  @Override
  protected void onDestroy() {
    destroyed = true;
    main.removeCallbacks(offlineFallback);
    main.removeCallbacks(localBotTurn);
    main.removeCallbacks(reconnectRunnable);
    main.removeCallbacks(hideEmoteRunnable);
    main.removeCallbacks(timerTick);
    dismissActiveDialog();
    if (soundFx != null) {
      soundFx.release();
      soundFx = null;
    }
    if (socket != null) {
      if (!leaving && wsReady && !currentRoomCode.isEmpty()) {
        try {
          socket.send(NativeSocket.json("type", "game-leave", "code", currentRoomCode));
        } catch (Exception ignored) {
        }
      }
      try {
        socket.close();
      } catch (Exception ignored) {
      }
      socket = null;
    }
    super.onDestroy();
  }

  private void dismissActiveDialog() {
    if (activeDialog != null) {
      try {
        if (activeDialog.isShowing())
          activeDialog.dismiss();
      } catch (Exception ignored) {
      }
      activeDialog = null;
    }
  }

  // ==================== HELPERS ====================

  private int parseTurnSeat(JSONObject state) {
    if (state == null)
      return -1;
    Object raw = state.opt("turn");
    if (raw instanceof Number)
      return ((Number) raw).intValue();
    if (raw instanceof String) {
      String s = ((String) raw).trim().toLowerCase(Locale.ROOT);
      if ("w".equals(s) || "white".equals(s))
        return 0;
      if ("b".equals(s) || "black".equals(s))
        return 1;
      try {
        return Integer.parseInt(s);
      } catch (Exception ignored) {
      }
    }
    return -1;
  }

  private Set<Integer> parsePassedSeats(JSONObject state) {
    Set<Integer> out = new HashSet<>();
    if (state == null)
      return out;
    JSONArray arr = state.optJSONArray("passedSeats");
    if (arr == null)
      return out;
    for (int i = 0; i < arr.length(); i++) {
      Object item = arr.opt(i);
      if (item instanceof Boolean) {
        if ((Boolean) item)
          out.add(i);
      } else if (item instanceof Number) {
        out.add(((Number) item).intValue());
      }
    }
    return out;
  }

  private String extractEventKind(JSONObject state) {
    if (state == null || state.isNull("lastEvent"))
      return "";
    Object raw = state.opt("lastEvent");
    if (raw instanceof JSONObject) {
      return ((JSONObject) raw).optString("kind", "").trim().toLowerCase(Locale.ROOT);
    }
    return "";
  }

  private String formatLastEvent(JSONObject state) {
    if (state == null || state.isNull("lastEvent"))
      return "";
    Object raw = state.opt("lastEvent");
    if (raw instanceof String)
      return ((String) raw).trim();
    if (raw instanceof JSONObject) {
      JSONObject ev = (JSONObject) raw;
      String direct = ev.optString("message", ev.optString("label", "")).trim();
      if (!direct.isEmpty())
        return direct;
      String kind = ev.optString("kind", "").trim();
      switch (kind) {
        case "chop":
          return I18n.t("Chặt heo!");
        case "kick":
          return I18n.t("Đá ngựa đối thủ!");
        case "exit":
          return I18n.t("Ra quân!");
        case "home":
          return I18n.t("Lên chuồng đích!");
        case "no_move":
          return I18n.t("Không có nước đi");
        case "u":
          return I18n.t("Ù Phỏm!");
        case "eat":
          return I18n.t("Ăn bài!");
        case "meld":
          return I18n.t("Hạ phỏm!");
        case "send":
          return I18n.t("Gửi bài!");
        case "pass":
          return I18n.t("Bỏ lượt");
        case "forfeit":
        case "resign":
          return I18n.t("Xin thua");
        default:
          return "";
      }
    }
    return "";
  }

  private String extractComboRaw(JSONObject trick) {
    if (trick == null || trick.isNull("combo"))
      return "";
    Object c = trick.opt("combo");
    if (c instanceof String)
      return ((String) c).toLowerCase(Locale.ROOT);
    if (c instanceof JSONObject) {
      JSONObject obj = (JSONObject) c;
      return obj.optString("type", obj.optString("name", obj.optString("label", ""))).toLowerCase(Locale.ROOT);
    }
    return "";
  }

  private String extractComboLabel(JSONObject trick) {
    if (trick == null || trick.isNull("combo"))
      return "";
    Object c = trick.opt("combo");
    String raw = "";
    if (c instanceof String) {
      raw = (String) c;
    } else if (c instanceof JSONObject) {
      JSONObject obj = (JSONObject) c;
      raw = obj.optString("label", obj.optString("name", obj.optString("type", "")));
    }
    switch (raw.toLowerCase(Locale.ROOT)) {
      case "single":
        return I18n.t("Đánh lẻ");
      case "pair":
        return I18n.t("Đôi");
      case "triple":
        return I18n.t("Sám cô");
      case "straight":
        return I18n.t("Sảnh");
      case "quad":
        return I18n.t("Tứ quý!");
      default:
        return raw;
    }
  }

  private static int countAllMelds(JSONArray meldsAll) {
    if (meldsAll == null)
      return 0;
    int total = 0;
    for (int s = 0; s < meldsAll.length(); s++) {
      JSONArray sm = meldsAll.optJSONArray(s);
      if (sm != null)
        total += sm.length();
    }
    return total;
  }

  private void pruneSelectionAgainstHand(List<String> hand) {
    StringBuilder sig = new StringBuilder();
    for (String c : hand)
      sig.append(c).append(',');
    String nextSig = sig.toString();
    if (!nextSig.equals(lastHandSignature)) {
      lastHandSignature = nextSig;
      selectedCards.retainAll(new HashSet<>(hand));
    }
  }

  private void sortHandCards(List<String> hand, final Set<String> prioritySet) {
    Collections.sort(hand, new Comparator<String>() {
      @Override
      public int compare(String a, String b) {
        if (prioritySet != null && !prioritySet.isEmpty()) {
          boolean pa = prioritySet.contains(a);
          boolean pb = prioritySet.contains(b);
          if (pa != pb)
            return pa ? -1 : 1;
        }
        int ra = cardRankOrder(a, "phom".equals(gameId));
        int rb = cardRankOrder(b, "phom".equals(gameId));
        int sa = cardSuitOrder(a);
        int sb = cardSuitOrder(b);
        if (cardSortBySuit) {
          return sa != sb ? Integer.compare(sa, sb) : Integer.compare(ra, rb);
        }
        return ra != rb ? Integer.compare(ra, rb) : Integer.compare(sa, sb);
      }
    });
  }

  private static int cardRankOrder(String card, boolean phomOrder) {
    if (card == null || card.length() < 2)
      return 0;
    String r = card.substring(0, card.length() - 1).toUpperCase(Locale.ROOT);
    String[] order = phomOrder
        ? new String[] { "A", "2", "3", "4", "5", "6", "7", "8", "9", "10", "J", "Q", "K" }
        : new String[] { "3", "4", "5", "6", "7", "8", "9", "10", "J", "Q", "K", "A", "2" };
    for (int i = 0; i < order.length; i++) {
      if (order[i].equals(r))
        return i;
    }
    return 0;
  }

  private static int cardSuitOrder(String card) {
    if (card == null || card.isEmpty())
      return 0;
    char s = Character.toUpperCase(card.charAt(card.length() - 1));
    if (s == 'S')
      return 0;
    if (s == 'C')
      return 1;
    if (s == 'D')
      return 2;
    return 3;
  }

  private static String prettyCard(String code) {
    if (code == null || code.length() < 2)
      return code == null ? "" : code;
    String r = code.substring(0, code.length() - 1).toUpperCase(Locale.ROOT);
    char s = Character.toUpperCase(code.charAt(code.length() - 1));
    String sym = s == 'H' ? "♥" : s == 'D' ? "♦" : s == 'C' ? "♣" : "♠";
    return r + sym;
  }

  private static List<String> jsonToStringList(JSONArray arr) {
    List<String> out = new ArrayList<>();
    if (arr == null)
      return out;
    for (int i = 0; i < arr.length(); i++) {
      String s = arr.optString(i, "");
      if (!s.isEmpty())
        out.add(s);
    }
    return out;
  }

  private static List<Integer> jsonToIntList(JSONArray arr) {
    List<Integer> out = new ArrayList<>();
    if (arr == null)
      return out;
    for (int i = 0; i < arr.length(); i++) {
      out.add(arr.optInt(i, -1));
    }
    return out;
  }

  private String seatName(JSONObject r, int seat) {
    if (seat == mySeat)
      return I18n.t("Bạn");
    JSONArray seats = r != null ? r.optJSONArray("seats") : null;
    if (seats != null) {
      for (int i = 0; i < seats.length(); i++) {
        JSONObject s = seats.optJSONObject(i);
        if (s != null && s.optInt("seat", i) == seat) {
          return s.optString("name", I18n.t("Người chơi ") + (seat + 1));
        }
      }
    }
    return I18n.t("Người chơi ") + (seat + 1);
  }

  private String seatDisplayLabel(JSONObject r, int seat, boolean compact) {
    if (seat == mySeat)
      return I18n.t("Bạn");
    JSONArray seats = r != null ? r.optJSONArray("seats") : null;
    if (seats != null) {
      for (int i = 0; i < seats.length(); i++) {
        JSONObject s = seats.optJSONObject(i);
        if (s != null && s.optInt("seat", i) == seat) {
          String nm = s.optString("name", I18n.t("Người chơi ") + (seat + 1));
          boolean isBot = s.optBoolean("isBot") || s.optBoolean("bot");
          if (!compact && isBot && !nm.toLowerCase(Locale.ROOT).contains("bot")) {
            return nm + " · Bot";
          }
          return nm;
        }
      }
    }
    return I18n.t("Người chơi ") + (seat + 1);
  }

  static String gameDisplayName(String id) {
    if ("chess".equals(id))
      return I18n.t("Cờ Vua");
    if ("ludo".equals(id))
      return I18n.t("Cờ Cá Ngựa");
    if ("othello".equals(id))
      return I18n.t("Cờ Lật");
    if ("connect4".equals(id))
      return I18n.t("Nối 4");
    if ("g2048".equals(id))
      return "2048";
    if ("mines".equals(id))
      return I18n.t("Dò Mìn");
    if ("snake".equals(id))
      return I18n.t("Rắn Săn Mồi");
    if ("coganh".equals(id))
      return gameText("Cờ Gánh", "Co Ganh");
    if ("oanquan".equals(id))
      return gameText("Ô Ăn Quan", "O An Quan");
    if ("hex".equals(id))
      return gameText("Lục Giác", "Hex Territory");
    return I18n.t("Cờ Caro");
  }

  static boolean isArcadeGame(String id) {
    return "othello".equals(id) || "connect4".equals(id) || "g2048".equals(id)
        || "mines".equals(id) || "snake".equals(id)
        || "coganh".equals(id) || "oanquan".equals(id) || "hex".equals(id);
  }

  static boolean hasOfflineBot(String id) {
    return "caro".equals(id) || "chess".equals(id) || "ludo".equals(id);
  }

  private boolean canStartOffline() {
    return !"join".equals(launchAction) && hasOfflineBot(gameId);
  }

  private void startOfflineMatch() {
    main.removeCallbacks(offlineFallback);
    main.removeCallbacks(localBotTurn);
    main.removeCallbacks(reconnectRunnable);
    if ("chess".equals(gameId)) {
      localMatch = new LocalBoardGame.Chess();
    } else if ("ludo".equals(gameId)) {
      int players = launchMaxPlayers > 0 ? launchMaxPlayers : launchOptions.optInt("maxPlayers", 4);
      localMatch = new LocalBoardGame.Ludo(Math.max(2, Math.min(4, players)),
          "6only".equals(launchOptions.optString("exitRule")), new Random());
    } else {
      localMatch = new LocalBoardGame.Caro(launchOptions.optBoolean("blockTwoEnds", true));
    }
    if (socket != null) {
      socket.close();
      socket = null;
    }
    wsReady = false;
    currentRoomCode = "";
    codePillBox.setVisibility(View.GONE);
    emoteBtn.setVisibility(View.GONE);
    resignBtn.setVisibility(View.GONE);
    finishedBar.setVisibility(View.GONE);
    mySeat = 0;
    chessSelectedSq = "";
    lastAnimatedDice = -1;
    if (localMatchStatus == null) {
      LinearLayout controls = row();
      controls.setPadding(dp(12), dp(4), dp(12), dp(8));
      localMatchStatus = text("", 13, INK, true);
      controls.addView(localMatchStatus, new LinearLayout.LayoutParams(0, -2, 1f));
      controls.addView(tonalPill(I18n.t("Ván mới"), this::startOfflineMatch));
      root.addView(controls, new LinearLayout.LayoutParams(-1, -2));
    }
    updateOfflineMatch(false);
  }

  private void updateOfflineMatch(boolean playCue) {
    JSONObject state = localMatch.snapshot();
    boolean finished = localMatch.winner != LocalBoardGame.PLAYING;
    JSONArray seats = new JSONArray();
    for (int i = 0; i < localMatch.players; i++) {
      seats.put(NativeSocket.json("seat", i, "name", i == 0 ? I18n.t("Bạn") : "Bot " + i, "isBot", i > 0));
    }
    room = NativeSocket.json("state", state, "seats", seats, "status", finished ? "finished" : "playing");
    if (playCue) {
      if ("dice".equals(localMatch.cue))
        lastAnimatedDice = -1;
      if (soundFx != null) {
        switch (localMatch.cue) {
          case "stone":
            soundFx.stone();
            break;
          case "chessMove":
            soundFx.chessMove();
            break;
          case "chessCapture":
            soundFx.chessCapture();
            break;
          case "dice":
            soundFx.dice();
            break;
          case "ludoStep":
            soundFx.ludoStep();
            break;
          case "ludoKick":
            soundFx.ludoKick();
            break;
          default:
            break;
        }
        if (finished && localMatch.winner == 0)
          soundFx.win();
        else if (finished && localMatch.winner > 0)
          soundFx.lose();
        else if (state.optBoolean("inCheck"))
          soundFx.check();
      }
    }
    String status;
    if (finished) {
      status = localMatch.winner == 0 ? I18n.t("Bạn thắng!")
          : localMatch.winner < 0 ? I18n.t("Hòa!") : I18n.t("Bot thắng!");
    } else {
      status = localMatch.turn == 0 ? I18n.t("Lượt của bạn") : I18n.t("Bot đang nghĩ…");
    }
    if (!finished && "chess".equals(gameId) && state.optJSONObject("lastMove") == null) {
      status = gameText("Bắt vua đối thủ để thắng", "Capture the opposing king to win");
    }
    localMatchStatus.setText(I18n.t("Ngoại tuyến") + " · " + status);
    renderActiveBoard(room, state);

    main.removeCallbacks(localBotTurn);
    if (!finished && localMatch.turn != 0) {
      main.postDelayed(localBotTurn, "ludo".equals(gameId) ? 650L : 450L);
    }
  }

  interface LocalTwoPlayerBoard {
    void setTwoPlayer(boolean twoPlayer);

    void reset();
  }

  private void attachTwoPlayerModeToggle(LinearLayout actions, Button restart, LocalTwoPlayerBoard gameView) {
    boolean[] twoP = { false };
    Button modeBtn = tonalPill(gameText("Chế độ: Đấu Bot", "Mode: vs Bot"), null);
    modeBtn.setOnClickListener(v -> {
      twoP[0] = !twoP[0];
      gameView.setTwoPlayer(twoP[0]);
      modeBtn.setText(twoP[0] ? gameText("Chế độ: 2 người", "Mode: 2 Players")
          : gameText("Chế độ: Đấu Bot", "Mode: vs Bot"));
    });
    restart.setOnClickListener(v -> gameView.reset());
    restart.setLayoutParams(weightedActionLp(0, dp(4)));
    actions.addView(modeBtn, weightedActionLp(dp(4), 0));
  }

  private void renderLocalBoardGame() {
    stageHost.removeAllViews();
    codePillBox.setVisibility(View.GONE);
    emoteBtn.setVisibility(View.GONE);
    resignBtn.setVisibility(View.GONE);
    finishedBar.setVisibility(View.GONE);

    TextView info = text("", 14, INK, true);
    info.setGravity(Gravity.CENTER);

    LinearLayout actions = row();
    actions.setGravity(Gravity.CENTER);
    Button restart = tonalPill(I18n.t("Ván mới"), this::renderLocalBoardGame);
    actions.addView(restart, new LinearLayout.LayoutParams(-2, UiMetrics.dpRaw(this, 48)));

    View board;
    switch (gameId) {
      case "othello":
        board = new OthelloBoardView(this, info);
        break;
      case "connect4":
        board = new Connect4BoardView(this, info);
        break;
      case "g2048":
        board = new Game2048View(this, info);
        break;
      case "coganh": {
        CoGanhBoardView cg = new CoGanhBoardView(this, info, soundFx);
        attachTwoPlayerModeToggle(actions, restart, cg);
        board = cg;
        break;
      }
      case "oanquan": {
        OAnQuanBoardView oaq = new OAnQuanBoardView(this, info, soundFx);
        attachTwoPlayerModeToggle(actions, restart, oaq);
        board = oaq;
        break;
      }
      case "hex": {
        HexTerritoryBoardView hx = new HexTerritoryBoardView(this, info, soundFx);
        attachTwoPlayerModeToggle(actions, restart, hx);
        board = hx;
        break;
      }
      case "mines":
        boolean[] flagMode = { false };
        Button flagButton = tonalPill(I18n.t("Mở ô"), null);
        flagButton.setOnClickListener(v -> {
          flagMode[0] = !flagMode[0];
          flagButton.setText(I18n.t(flagMode[0] ? "Cắm cờ" : "Mở ô"));
        });
        restart.setLayoutParams(weightedActionLp(0, dp(4)));
        actions.addView(flagButton, weightedActionLp(dp(4), 0));
        board = new MinesweeperView(this, info, flagMode);
        break;
      default:
        board = new SnakeBoardView(this, info);
        break;
    }
    float aspect = "oanquan".equals(gameId) ? 1.24f
        : ("connect4".equals(gameId) ? 7.7f / 6.9f : 1f);
    BoardArenaLayout arena = new BoardArenaLayout(this, info, board, null, actions, aspect);
    stageHost.addView(arena, new FrameLayout.LayoutParams(-1, -1));
  }

  static String gameText(String vietnamese, String english) {
    return "en".equals(I18n.current()) ? english : vietnamese;
  }

  private static String arcadeScore(int score, int best) {
    return gameText("Điểm", "Score") + " " + score + " · " + gameText("Kỷ lục", "Best") + " " + best;
  }

  private static float animationProgress(long start, long now, long duration, boolean enabled) {
    return enabled ? Math.max(0f, Math.min(1f, (now - start) / (float) duration)) : 1f;
  }

  private static int mixColor(int from, int to, float fraction) {
    return Color.rgb(
        Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * fraction),
        Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * fraction),
        Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * fraction));
  }

  private final class Game2048View extends View {
    private final int[][] grid = new int[4][4];
    private final TextView info;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final GameArtPrimitives.ArcadeArt art = new GameArtPrimitives.ArcadeArt();
    private final Random random = new Random();
    private final long[][] pop = new long[4][4];
    private final boolean motion;
    private int score = 0, best = 0;
    private boolean over = false;
    private float downX, downY;

    Game2048View(Context ctx, TextView info) {
      super(ctx);
      this.info = info;
      motion = UiMotion.enabled(ctx);
      best = ctx.getSharedPreferences("kinnect_games", 0).getInt("best_2048", 0);
      spawn();
      spawn();
      updateInfo();
    }

    private void spawn() {
      List<int[]> empty = new ArrayList<>();
      for (int r = 0; r < 4; r++)
        for (int c = 0; c < 4; c++)
          if (grid[r][c] == 0)
            empty.add(new int[] { r, c });
      if (empty.isEmpty())
        return;
      int[] pick = empty.get(random.nextInt(empty.size()));
      grid[pick[0]][pick[1]] = random.nextFloat() < 0.9f ? 2 : 4;
      pop[pick[0]][pick[1]] = android.os.SystemClock.uptimeMillis();
    }

    private boolean canMove() {
      for (int r = 0; r < 4; r++)
        for (int c = 0; c < 4; c++) {
          if (grid[r][c] == 0)
            return true;
          if (r < 3 && grid[r][c] == grid[r + 1][c])
            return true;
          if (c < 3 && grid[r][c] == grid[r][c + 1])
            return true;
        }
      return false;
    }

    private void updateInfo() {
      if (score > best) {
        best = score;
        getContext().getSharedPreferences("kinnect_games", 0).edit().putInt("best_2048", best).apply();
      }
      info.setText((over ? gameText("Hết nước đi!", "No moves left!") + " · " : "") + arcadeScore(score, best));
    }

    private boolean move(int dir) { // 0=left,1=right,2=up,3=down
      boolean moved = false;
      int largestMerge = 0;
      long now = android.os.SystemClock.uptimeMillis();
      long[][] nextPop = new long[4][4];
      for (int i = 0; i < 4; i++) {
        int[] line = new int[4];
        for (int j = 0; j < 4; j++) {
          int r = dir < 2 ? i : (dir == 2 ? j : 3 - j);
          int c = dir >= 2 ? i : (dir == 0 ? j : 3 - j);
          line[j] = grid[r][c];
        }
        int[] res = new int[4];
        int k = 0;
        for (int j = 0; j < 4; j++) {
          if (line[j] == 0)
            continue;
          if (k > 0 && res[k - 1] == line[j]) {
            res[k - 1] *= 2;
            score += res[k - 1];
            largestMerge = Math.max(largestMerge, res[k - 1]);
            moved = true;
            // prevent double merge
            res[k - 1] = -res[k - 1];
          } else {
            res[k++] = line[j];
          }
        }
        for (int j = 0; j < 4; j++) {
          int r = dir < 2 ? i : (dir == 2 ? j : 3 - j);
          int c = dir >= 2 ? i : (dir == 0 ? j : 3 - j);
          int value = Math.abs(res[j]);
          if (grid[r][c] != value)
            moved = true;
          if (res[j] < 0)
            nextPop[r][c] = now;
          grid[r][c] = value;
        }
      }
      if (moved) {
        for (int r = 0; r < 4; r++)
          System.arraycopy(nextPop[r], 0, pop[r], 0, 4);
        spawn();
        if (soundFx != null) {
          if (largestMerge > 0)
            soundFx.tileMerge(largestMerge);
          else
            soundFx.tileSlide();
        }
        over = !canMove();
        if (over && soundFx != null)
          soundFx.lose();
        updateInfo();
        invalidate();
      }
      return moved;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
      if (over)
        return true;
      if (e.getAction() == MotionEvent.ACTION_DOWN) {
        downX = e.getX();
        downY = e.getY();
        return true;
      }
      if (e.getAction() == MotionEvent.ACTION_UP) {
        float dx = e.getX() - downX, dy = e.getY() - downY;
        if (Math.max(Math.abs(dx), Math.abs(dy)) < dp(24))
          return true;
        if (Math.abs(dx) > Math.abs(dy))
          move(dx > 0 ? 1 : 0);
        else
          move(dy > 0 ? 3 : 2);
      }
      return true;
    }

    private int tileColor(int v) {
      switch (v) {
        case 0:
          return 0xffcdc1b4;
        case 2:
          return 0xffeee4da;
        case 4:
          return 0xffede0c8;
        case 8:
          return 0xfff2b179;
        case 16:
          return 0xfff59563;
        case 32:
          return 0xfff67c5f;
        case 64:
          return 0xfff65e3b;
        case 128:
          return 0xffedcf72;
        case 256:
          return 0xffedcc61;
        case 512:
          return 0xffedc850;
        case 1024:
          return 0xffedc53f;
        default:
          return 0xffedc22e;
      }
    }

    @Override
    protected void onDraw(Canvas canvas) {
      float s = Math.min(getWidth(), getHeight()), gap = s * 0.03f, cell = (s - 5 * gap) / 4f;
      if (s <= 0f)
        return;
      art.face(canvas, 0f, 0f, s, s * .985f, dp(18), 0xff776280, 0xff35243f, 0x88ffe2f2, .015f);
      p.setTextAlign(Paint.Align.CENTER);
      p.setTypeface(Typeface.DEFAULT_BOLD);
      long now = android.os.SystemClock.uptimeMillis();
      boolean animating = false;
      for (int r = 0; r < 4; r++) {
        for (int c = 0; c < 4; c++) {
          float x = gap + c * (cell + gap), y = gap + r * (cell + gap);
          art.face(canvas, x, y, cell, cell, dp(9), 0xff483852, 0xff6a5472, 0x467f6a8b, 0f);
          int v = grid[r][c];
          if (v == 0)
            continue;
          int save = canvas.save();
          float t = pop[r][c] == 0L ? 1f : animationProgress(pop[r][c], now, 210L, motion);
          if (t < 1f) {
            animating = true;
            float scale = .64f + .36f * t + .23f * (float) Math.sin(Math.PI * t);
            canvas.scale(scale, scale, x + cell / 2f, y + cell / 2f);
          }
          int base = tileColor(v);
          art.face(canvas, x, y, cell, cell * .96f, dp(9),
              mixColor(base, Color.WHITE, .28f), base, 0x9cfff6e9, .044f);
          p.setColor(v <= 4 ? 0xff59463e : 0xff412734);
          p.setTextSize(cell * (v >= 10000 ? .23f : v >= 1000 ? .30f : v >= 100 ? .36f : .44f));
          float baseline = y + cell * .48f - (p.ascent() + p.descent()) / 2f;
          canvas.drawText(String.valueOf(v), x + cell / 2f, baseline, p);
          canvas.restoreToCount(save);
        }
      }
      if (animating)
        postInvalidateOnAnimation();
    }
  }

  private final class MinesweeperView extends View {
    private final int N = 9, MINES = 10;
    private final boolean[][] mine = new boolean[N][N], open = new boolean[N][N], flag = new boolean[N][N];
    private final int[][] adj = new int[N][N];
    private final TextView info;
    private final boolean[] flagMode;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final GameArtPrimitives.ArcadeArt art = new GameArtPrimitives.ArcadeArt();
    private final boolean motion;
    private final int[] numberColors = { 0, 0xff184eba, 0xff146b45, 0xffb02038, 0xff6d31ad,
        0xff8b4208, 0xff0d6870, 0xff222438, 0xff44546c };
    private int impactR, impactC;
    private long outcomeTime;
    private boolean initialized = false, over = false, won = false;

    MinesweeperView(Context ctx, TextView info, boolean[] flagMode) {
      super(ctx);
      this.info = info;
      this.flagMode = flagMode;
      motion = UiMotion.enabled(ctx);
      p.setTextAlign(Paint.Align.CENTER);
      p.setTypeface(Typeface.DEFAULT_BOLD);
      updateInfo();
    }

    private void placeMines(int safeR, int safeC) {
      initialized = true;
      Random rnd = new Random();
      int placed = 0;
      while (placed < MINES) {
        int r = rnd.nextInt(N), c = rnd.nextInt(N);
        if (mine[r][c] || (Math.abs(r - safeR) <= 1 && Math.abs(c - safeC) <= 1))
          continue;
        mine[r][c] = true;
        placed++;
      }
      for (int r = 0; r < N; r++)
        for (int c = 0; c < N; c++) {
          if (mine[r][c])
            continue;
          int cnt = 0;
          for (int dr = -1; dr <= 1; dr++)
            for (int dc = -1; dc <= 1; dc++) {
              int nr = r + dr, nc = c + dc;
              if (nr >= 0 && nr < N && nc >= 0 && nc < N && mine[nr][nc])
                cnt++;
            }
          adj[r][c] = cnt;
        }
    }

    private void reveal(int r, int c) {
      if (r < 0 || r >= N || c < 0 || c >= N || open[r][c] || flag[r][c])
        return;
      open[r][c] = true;
      if (mine[r][c]) {
        over = true;
        won = false;
        return;
      }
      if (adj[r][c] == 0) {
        for (int dr = -1; dr <= 1; dr++)
          for (int dc = -1; dc <= 1; dc++)
            reveal(r + dr, c + dc);
      }
    }

    private void checkWin() {
      int opened = 0;
      for (int r = 0; r < N; r++)
        for (int c = 0; c < N; c++)
          if (open[r][c])
            opened++;
      if (!over && opened == N * N - MINES) {
        over = true;
        won = true;
      }
    }

    private void updateInfo() {
      int flags = 0;
      for (int r = 0; r < N; r++)
        for (int c = 0; c < N; c++)
          if (flag[r][c])
            flags++;
      if (over)
        info.setText(won ? I18n.t("Bạn thắng!") : gameText("Trúng mìn! Thử lại nhé.", "Mine hit! Try again."));
      else
        info.setText("💣 " + (MINES - flags));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
      if (e.getAction() != MotionEvent.ACTION_UP || over)
        return true;
      float pad = dp(5);
      float cell = (Math.min(getWidth(), getHeight()) - 2 * pad) / N;
      if (cell <= 0f)
        return true;
      int c = (int) Math.floor((e.getX() - pad) / cell);
      int r = (int) Math.floor((e.getY() - pad) / cell);
      if (r < 0 || r >= N || c < 0 || c >= N || open[r][c])
        return true;
      if (flagMode[0]) {
        flag[r][c] = !flag[r][c];
        if (soundFx != null)
          soundFx.mineFlag();
      } else {
        if (flag[r][c])
          return true;
        if (!initialized)
          placeMines(r, c);
        reveal(r, c);
        checkWin();
        if (over) {
          impactR = r;
          impactC = c;
          outcomeTime = android.os.SystemClock.uptimeMillis();
        }
        if (soundFx != null) {
          if (won)
            soundFx.win();
          else if (over)
            soundFx.mineBoom();
          else
            soundFx.mineReveal();
        }
      }
      updateInfo();
      invalidate();
      return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
      float size = Math.min(getWidth(), getHeight()), pad = dp(5);
      float cell = (size - 2 * pad) / N, gap = cell * .043f;
      if (cell <= 0f)
        return;
      float t = over ? animationProgress(outcomeTime, android.os.SystemClock.uptimeMillis(), won ? 850L : 490L,
          motion) : 1f;
      int restore = canvas.save();
      canvas.clipRect(0f, 0f, size, size);
      if (over && !won && t < 1f) {
        canvas.translate(dp(4) * (1 - t) * (float) Math.sin(t * 9 * Math.PI), 0f);
      }
      art.face(canvas, 0f, 0f, size, size, dp(13), 0xff3a4a6c, 0xff101c33, 0x90accef7, 0f);
      for (int r = 0; r < N; r++) {
        for (int c = 0; c < N; c++) {
          float x = pad + c * cell + gap, y = pad + r * cell + gap, width = cell - 2 * gap;
          float cx = x + width / 2, cy = y + width / 2;
          boolean showMine = over && !won && mine[r][c];
          if (showMine) {
            boolean impact = r == impactR && c == impactC;
            art.face(canvas, x, y, width, width, dp(4), impact ? 0xffffb27c : 0xffd49bab,
                impact ? 0xffe4425c : 0xffa878a1, 0x92ffe0c7, 0f);
            art.mine(canvas, cx, cy, width, impact);
          } else if (open[r][c]) {
            art.face(canvas, x, y, width, width, dp(4), won ? 0xffabd9c7 : 0xffb0c0db,
                won ? 0xffdef7e2 : 0xffedf3ff, 0x8049576e, 0f);
            if (won && t < 1f) {
              float wave = Math.max(0f, 1f - 4f * Math.abs(t - (r + c) / 21f));
              p.setColor(0x00e7ffac | (Math.round(wave * 190) << 24));
              canvas.drawRoundRect(x, y, x + width, y + width, dp(4), dp(4), p);
            }
            if (adj[r][c] > 0) {
              p.setColor(numberColors[adj[r][c]]);
              p.setTextSize(width * .56f);
              canvas.drawText(String.valueOf(adj[r][c]), cx, cy - (p.ascent() + p.descent()) / 2f, p);
            }
          } else {
            art.face(canvas, x, y, width, width * .94f, dp(4), 0xff899ec2, 0xff3b527d, 0xaecde5ff, .06f);
            if (flag[r][c] || (won && mine[r][c]))
              art.flag(canvas, cx, cy, width);
          }
        }
      }
      if (over && !won && t < 1f) {
        float x = pad + (impactC + .5f) * cell, y = pad + (impactR + .5f) * cell;
        int alpha = Math.round(235 * (1 - t));
        p.setColor(0x00ffd892 | (alpha << 24));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(cell * .055f * (1 - t) + 1f);
        canvas.drawCircle(x, y, cell * (.28f + t * 2.6f), p);
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 12; i++) {
          double a = i * Math.PI / 6;
          float radius = cell * (.4f + t * (1.8f + (i % 3) * .38f));
          canvas.drawCircle(x + (float) Math.cos(a) * radius, y + (float) Math.sin(a) * radius,
              cell * .09f * (1 - t), p);
        }
      }
      canvas.restoreToCount(restore);
      if (t < 1f)
        postInvalidateOnAnimation();
    }
  }

  private final class SnakeBoardView extends View {
    private final int N = 16;
    private final List<int[]> snake = new ArrayList<>();
    private final List<int[]> previous = new ArrayList<>();
    private final int[] food = new int[2];
    private final int[] eaten = new int[2];
    private final Random random = new Random();
    private final TextView info;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final GameArtPrimitives.ArcadeArt art = new GameArtPrimitives.ArcadeArt();
    private final boolean motion;
    private int dir = 1, nextDir = 1, score = 0, best = 0; // 0=up,1=right,2=down,3=left
    private boolean started, over, won;
    private long stepTime, eatTime, crashTime;
    private float downX, downY;
    private final Runnable tick = new Runnable() {
      @Override
      public void run() {
        if (over || !isAttachedToWindow())
          return;
        step();
        if (!over)
          postDelayed(this, interval());
      }
    };

    SnakeBoardView(Context ctx, TextView info) {
      super(ctx);
      this.info = info;
      motion = UiMotion.enabled(ctx);
      best = ctx.getSharedPreferences("kinnect_games", 0).getInt("best_snake", 0);
      snake.add(new int[] { 8, 8 });
      snake.add(new int[] { 8, 7 });
      snake.add(new int[] { 8, 6 });
      spawnFood();
      updateInfo();
    }

    private long interval() {
      return Math.max(95, 190 - score);
    }

    private void spawnFood() {
      boolean[] occupied = new boolean[N * N];
      for (int[] point : snake)
        occupied[point[0] * N + point[1]] = true;
      int pick = random.nextInt(N * N - snake.size());
      for (int i = 0; i < occupied.length; i++) {
        if (!occupied[i] && pick-- == 0) {
          food[0] = i / N;
          food[1] = i % N;
          return;
        }
      }
    }

    private void updateInfo() {
      if (score > best) {
        best = score;
        getContext().getSharedPreferences("kinnect_games", 0).edit().putInt("best_snake", best).apply();
      }
      String status = over ? (won ? I18n.t("Bạn thắng!") : gameText("Thua rồi!", "Game over!"))
          : !started ? gameText("Vuốt để bắt đầu", "Swipe to start") : "";
      info.setText((status.isEmpty() ? "" : status + " · ") + arcadeScore(score, best));
    }

    private void step() {
      dir = nextDir;
      int[] h = snake.get(0);
      int nr = h[0] + (dir == 0 ? -1 : dir == 2 ? 1 : 0);
      int nc = h[1] + (dir == 3 ? -1 : dir == 1 ? 1 : 0);
      if (nr < 0 || nr >= N || nc < 0 || nc >= N) {
        crash();
        return;
      }
      for (int i = 0; i < snake.size() - 1; i++) {
        if (snake.get(i)[0] == nr && snake.get(i)[1] == nc) {
          crash();
          return;
        }
      }
      previous.clear();
      previous.addAll(snake);
      stepTime = android.os.SystemClock.uptimeMillis();
      snake.add(0, new int[] { nr, nc });
      if (nr == food[0] && nc == food[1]) {
        score += 10;
        eaten[0] = nr;
        eaten[1] = nc;
        eatTime = stepTime;
        if (soundFx != null)
          soundFx.snakeEat();
        if (snake.size() == N * N) {
          won = over = true;
          if (soundFx != null)
            soundFx.win();
        } else {
          spawnFood();
        }
        updateInfo();
      } else {
        snake.remove(snake.size() - 1);
      }
      invalidate();
    }

    private void crash() {
      over = true;
      crashTime = android.os.SystemClock.uptimeMillis();
      if (soundFx != null)
        soundFx.snakeCrash();
      updateInfo();
      invalidate();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
      super.onWindowVisibilityChanged(visibility);
      removeCallbacks(tick);
      if (visibility == VISIBLE && started && !over)
        postDelayed(tick, interval());
    }

    @Override
    protected void onDetachedFromWindow() {
      removeCallbacks(tick);
      super.onDetachedFromWindow();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
      if (over)
        return true;
      if (e.getAction() == MotionEvent.ACTION_DOWN) {
        downX = e.getX();
        downY = e.getY();
        return true;
      }
      if (e.getAction() == MotionEvent.ACTION_UP) {
        float dx = e.getX() - downX, dy = e.getY() - downY;
        if (Math.max(Math.abs(dx), Math.abs(dy)) < dp(18))
          return true;
        int candidate = Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? 1 : 3) : (dy > 0 ? 2 : 0);
        if ((dir + 2) % 4 == candidate)
          return true;
        nextDir = candidate;
        if (!started) {
          started = true;
          updateInfo();
          tick.run();
        }
      }
      return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
      float s = Math.min(getWidth(), getHeight()), pad = dp(4), cell = (s - 2 * pad) / N;
      if (cell <= 0f)
        return;
      long now = android.os.SystemClock.uptimeMillis();
      float pulse = motion ? .5f + .5f * (float) Math.sin((now % 1500L) * Math.PI / 750) : .5f;
      art.face(canvas, 0f, 0f, s, s, dp(14), 0xff23664f, 0xff082720, 0xa28de6b8, 0f);
      p.setStyle(Paint.Style.FILL);
      p.setColor(0x222fa772);
      for (int r = 0; r < N; r++)
        for (int c = r % 2; c < N; c += 2) {
          float x = pad + c * cell, y = pad + r * cell;
          canvas.drawRoundRect(x + 1, y + 1, x + cell - 1, y + cell - 1, cell * .16f, cell * .16f, p);
        }
      if (!won)
        art.apple(canvas, pad + (food[1] + .5f) * cell, pad + (food[0] + .5f) * cell, cell, pulse);
      float t = previous.isEmpty() ? 1f : animationProgress(stepTime, now, Math.min(interval(), 120L), motion);
      float lastX = 0f, lastY = 0f;
      p.setStrokeCap(Paint.Cap.ROUND);
      for (int i = snake.size() - 1; i >= 0; i--) {
        int[] point = snake.get(i);
        int[] old = previous.isEmpty() ? point : previous.get(Math.min(i, previous.size() - 1));
        float x = pad + (old[1] + (point[1] - old[1]) * t + .5f) * cell;
        float y = pad + (old[0] + (point[0] - old[0]) * t + .5f) * cell;
        float tone = 1f - i / (float) snake.size();
        float width = cell * (.52f + tone * .35f);
        if (i < snake.size() - 1) {
          p.setColor(mixColor(0xff166b55, 0xff65db77, tone));
          p.setStrokeWidth(width * .88f);
          canvas.drawLine(lastX, lastY, x, y, p);
        }
        int band = Math.round(tone * 10);
        float shade = band / 10f;
        art.face(canvas, x - width / 2, y - width / 2, width, width, width * .40f,
            mixColor(0xff52a178, 0xffbdff95, shade), mixColor(0xff105741, 0xff43c36b, shade),
            0x6acaffb1, .08f);
        if (i == 0)
          drawEyes(canvas, x, y, width);
        lastX = x;
        lastY = y;
      }
      float eat = animationProgress(eatTime, now, 330L, motion);
      if (eatTime > 0L && eat < 1f) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.5f));
        p.setColor(0x00deff9d | (Math.round(210 * (1 - eat)) << 24));
        canvas.drawCircle(pad + (eaten[1] + .5f) * cell, pad + (eaten[0] + .5f) * cell,
            cell * (.38f + eat * .95f), p);
        p.setStyle(Paint.Style.FILL);
      }
      float hit = animationProgress(crashTime, now, 380L, motion);
      if (crashTime > 0L && hit < 1f) {
        p.setColor(0x00ff486d | (Math.round(110 * (1 - hit)) << 24));
        canvas.drawRoundRect(0f, 0f, s, s, dp(14), dp(14), p);
      }
      if (motion && isShown() && getWindowVisibility() == VISIBLE) {
        if (t < 1f || hit < 1f || eat < 1f)
          postInvalidateOnAnimation();
        else if (!over)
          postInvalidateDelayed(33L);
      }
    }

    private void drawEyes(Canvas canvas, float x, float y, float width) {
      int save = canvas.save();
      canvas.rotate(dir * 90f, x, y);
      for (int side = -1; side <= 1; side += 2) {
        float eye = x + side * width * .20f;
        p.setColor(0xfff1ffdf);
        canvas.drawCircle(eye, y - width * .18f, width * .11f, p);
        p.setColor(0xff13372a);
        canvas.drawCircle(eye, y - width * .22f, width * .066f, p);
      }
      canvas.restoreToCount(save);
    }
  }

  private final class OthelloBoardView extends View {
    private final int[][] board = new int[8][8]; // 1 = Black (Player), 2 = White (Bot)
    private final TextView info;
    private final boolean motion;
    private final Runnable botTurn = this::botMove;
    private final boolean[][] legal = new boolean[8][8];
    private static final float BOARD_SPAN = 8.98f;
    private long flipTime, flipped;
    private int placed = -1;
    private int turn = 1;
    private boolean over = false;
    private final int[][] dirs = { { -1, -1 }, { -1, 0 }, { -1, 1 }, { 0, -1 }, { 0, 1 }, { 1, -1 }, { 1, 0 },
        { 1, 1 } };

    OthelloBoardView(Context ctx, TextView info) {
      super(ctx);
      this.info = info;
      motion = UiMotion.enabled(ctx);
      board[3][3] = 2;
      board[3][4] = 1;
      board[4][3] = 1;
      board[4][4] = 2;
      cacheLegalMoves();
      updateInfo();
    }

    private List<int[]> flips(int r, int c, int who) {
      List<int[]> res = new ArrayList<>();
      if (board[r][c] != 0)
        return res;
      int opp = who == 1 ? 2 : 1;
      for (int[] d : dirs) {
        List<int[]> line = new ArrayList<>();
        int nr = r + d[0], nc = c + d[1];
        while (nr >= 0 && nr < 8 && nc >= 0 && nc < 8 && board[nr][nc] == opp) {
          line.add(new int[] { nr, nc });
          nr += d[0];
          nc += d[1];
        }
        if (!line.isEmpty() && nr >= 0 && nr < 8 && nc >= 0 && nc < 8 && board[nr][nc] == who) {
          res.addAll(line);
        }
      }
      return res;
    }

    private boolean hasMove(int who) {
      for (int r = 0; r < 8; r++)
        for (int c = 0; c < 8; c++)
          if (!flips(r, c, who).isEmpty())
            return true;
      return false;
    }

    private void updateInfo() {
      int b = 0, w = 0;
      for (int r = 0; r < 8; r++)
        for (int c = 0; c < 8; c++) {
          if (board[r][c] == 1)
            b++;
          else if (board[r][c] == 2)
            w++;
        }
      if (over) {
        String msg = b > w ? I18n.t("Bạn thắng!") : w > b ? I18n.t("Bot thắng!") : I18n.t("Hòa!");
        info.setText(msg + "  (" + b + " - " + w + ")");
        if (soundFx != null && b != w) {
          if (b > w)
            soundFx.win();
          else
            soundFx.lose();
        }
      } else {
        info.setText((turn == 1 ? I18n.t("Lượt bạn (Đen)") : I18n.t("Bot đang nghĩ…")) + "  ·  " + b + " - " + w);
      }
    }

    private void checkTurn() {
      if (!hasMove(turn)) {
        int other = 3 - turn;
        if (hasMove(other))
          turn = other;
        else
          over = true;
      }
      cacheLegalMoves();
      updateInfo();
      if (!over && turn == 2)
        postDelayed(botTurn, 450L);
      invalidate();
    }

    private void cacheLegalMoves() {
      for (int r = 0; r < 8; r++)
        for (int c = 0; c < 8; c++) {
          legal[r][c] = !over && turn == 1 && !flips(r, c, 1).isEmpty();
        }
    }

    private void playMove(int r, int c, List<int[]> captured) {
      board[r][c] = turn;
      placed = r * 8 + c;
      flipped = 0L;
      for (int[] square : captured) {
        board[square[0]][square[1]] = turn;
        flipped |= 1L << (square[0] * 8 + square[1]);
      }
      flipTime = android.os.SystemClock.uptimeMillis();
      if (soundFx != null) {
        soundFx.stone();
        soundFx.stoneFlip();
      }
      turn = 3 - turn;
      checkTurn();
    }

    private void botMove() {
      if (over || turn != 2 || !isAttachedToWindow())
        return;
      int br = -1, bc = -1, bestScore = Integer.MIN_VALUE;
      for (int r = 0; r < 8; r++) {
        for (int c = 0; c < 8; c++) {
          List<int[]> f = flips(r, c, 2);
          if (f.isEmpty())
            continue;
          int score = f.size();
          if ((r == 0 || r == 7) && (c == 0 || c == 7))
            score += 30;
          else if (r == 0 || r == 7 || c == 0 || c == 7)
            score += 6;
          if (score > bestScore) {
            bestScore = score;
            br = r;
            bc = c;
          }
        }
      }
      if (br >= 0)
        playMove(br, bc, flips(br, bc, 2));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
      if (e.getAction() != MotionEvent.ACTION_UP || over || turn != 1
          || (motion && android.os.SystemClock.uptimeMillis() - flipTime < 290L))
        return true;
      float cell = Math.min(getWidth(), getHeight()) / BOARD_SPAN;
      if (cell <= 0f)
        return true;
      float left = (getWidth() - 8f * cell) / 2f, top = (getHeight() - 8f * cell) / 2f;
      int c = (int) Math.floor((e.getX() - left) / cell), r = (int) Math.floor((e.getY() - top) / cell);
      if (r < 0 || r >= 8 || c < 0 || c >= 8)
        return true;
      List<int[]> f = flips(r, c, 1);
      if (f.isEmpty())
        return true;
      playMove(r, c, f);
      return true;
    }

    @Override
    protected void onAttachedToWindow() {
      super.onAttachedToWindow();
      if (!over && turn == 2)
        postDelayed(botTurn, 450L);
    }

    @Override
    protected void onDetachedFromWindow() {
      removeCallbacks(botTurn);
      super.onDetachedFromWindow();
    }

    private final GameArtPrimitives.BoardArt boardArt = new GameArtPrimitives.BoardArt();
    private final GameArtPrimitives.BoardArt.Cells artCells = (r, c) -> board[r][c];
    private final GameArtPrimitives.BoardArt.LegalMoves artLegalMoves = (r, c) -> legal[r][c];

    @Override
    protected void onDraw(Canvas canvas) {
      super.onDraw(canvas);
      float cell = Math.min(getWidth(), getHeight()) / BOARD_SPAN;
      float left = (getWidth() - 8f * cell) / 2f, top = (getHeight() - 8f * cell) / 2f;
      long now = android.os.SystemClock.uptimeMillis();
      float t = animationProgress(flipTime, now, 290L, motion);
      float pulse = motion ? (float) (.5 - .5 * Math.cos(2 * Math.PI * (now % 1600L) / 1600)) : .5f;
      boolean hasMarker = boardArt.drawOthello(canvas, left, top, cell, artCells,
          t < 1f ? null : artLegalMoves, pulse, placed, flipped, t);
      if (motion && (hasMarker || t < 1f) && isShown() && getWindowVisibility() == VISIBLE) {
        postInvalidateOnAnimation();
      }
    }
  }

  private final class Connect4BoardView extends View {
    private final int[][] board = new int[6][7]; // 1 = Red (Player), 2 = Yellow (Bot)
    private final TextView info;
    private final boolean motion;
    private final Runnable botTurn = this::botMove;
    private final Runnable landed = this::onDiscLanded;
    private int fallingRow = -1, fallingCol = -1;
    private long dropTime, dropDuration;
    private boolean dropping;
    private int turn = 1;
    private boolean over = false;
    private String resultMsg = "";

    Connect4BoardView(Context ctx, TextView info) {
      super(ctx);
      this.info = info;
      motion = UiMotion.enabled(ctx);
      info.setText(I18n.t("Lượt bạn (Đỏ) · Chạm cột để thả"));
    }

    private int dropRow(int col) {
      for (int r = 5; r >= 0; r--)
        if (board[r][col] == 0)
          return r;
      return -1;
    }

    private boolean checkWin(int who) {
      int[][] dirs = { { 0, 1 }, { 1, 0 }, { 1, 1 }, { 1, -1 } };
      for (int r = 0; r < 6; r++) {
        for (int c = 0; c < 7; c++) {
          if (board[r][c] != who)
            continue;
          for (int[] d : dirs) {
            int cnt = 1;
            for (int k = 1; k < 4; k++) {
              int nr = r + d[0] * k, nc = c + d[1] * k;
              if (nr >= 0 && nr < 6 && nc >= 0 && nc < 7 && board[nr][nc] == who)
                cnt++;
              else
                break;
            }
            if (cnt == 4)
              return true;
          }
        }
      }
      return false;
    }

    private boolean isFull() {
      for (int c = 0; c < 7; c++)
        if (board[0][c] == 0)
          return false;
      return true;
    }

    private void botMove() {
      if (over || turn != 2)
        return;
      int chosen = -1;
      for (int who : new int[] { 2, 1 }) {
        for (int c = 0; c < 7 && chosen < 0; c++) {
          int r = dropRow(c);
          if (r >= 0) {
            board[r][c] = who;
            if (checkWin(who))
              chosen = c;
            board[r][c] = 0;
          }
        }
      }
      if (chosen < 0) {
        for (int c : new int[] { 3, 2, 4, 1, 5, 0, 6 }) {
          if (dropRow(c) >= 0) {
            chosen = c;
            break;
          }
        }
      }
      if (chosen >= 0)
        placeDisc(dropRow(chosen), chosen);
    }

    private void placeDisc(int row, int col) {
      board[row][col] = turn;
      fallingRow = row;
      fallingCol = col;
      dropTime = android.os.SystemClock.uptimeMillis();
      dropDuration = 175L + row * 30L;
      dropping = true;
      invalidate();
      if (motion)
        postDelayed(landed, dropDuration);
      else
        onDiscLanded();
    }

    private void onDiscLanded() {
      dropping = false;
      if (soundFx != null)
        soundFx.discDrop();
      if (checkWin(turn)) {
        over = true;
        resultMsg = turn == 1 ? I18n.t("Bạn thắng!") : I18n.t("Bot thắng!");
        if (soundFx != null) {
          if (turn == 1)
            soundFx.win();
          else
            soundFx.lose();
        }
      } else if (isFull()) {
        over = true;
        resultMsg = I18n.t("Hòa!");
      } else {
        turn = 3 - turn;
      }
      info.setText(over ? resultMsg
          : turn == 1 ? I18n.t("Lượt bạn (Đỏ) · Chạm cột để thả")
              : I18n.t("Bot đang nghĩ…"));
      invalidate();
      if (!over && turn == 2)
        postDelayed(botTurn, 400L);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
      if (e.getAction() != MotionEvent.ACTION_UP || over || turn != 1 || dropping)
        return true;
      float cell = discCell();
      if (cell <= 0f)
        return true;
      float left = (getWidth() - 7f * cell) / 2f;
      int col = (int) Math.floor((e.getX() - left) / cell);
      if (col < 0 || col >= 7)
        return true;
      int r = dropRow(col);
      if (r < 0)
        return true;
      placeDisc(r, col);
      return true;
    }

    @Override
    protected void onAttachedToWindow() {
      super.onAttachedToWindow();
      if (dropping) {
        long remaining = dropTime + dropDuration - android.os.SystemClock.uptimeMillis();
        postDelayed(landed, Math.max(0L, remaining));
      } else if (!over && turn == 2) {
        postDelayed(botTurn, 400L);
      }
    }

    @Override
    protected void onDetachedFromWindow() {
      removeCallbacks(landed);
      removeCallbacks(botTurn);
      super.onDetachedFromWindow();
    }

    private final GameArtPrimitives.BoardArt boardArt = new GameArtPrimitives.BoardArt();
    private final GameArtPrimitives.BoardArt.Cells artCells = (r, c) -> board[r][c];

    private float discCell() {
      return Math.min(getWidth() / 7.7f, getHeight() / 6.9f);
    }

    @Override
    protected void onDraw(Canvas canvas) {
      super.onDraw(canvas);
      float cell = discCell();
      float left = (getWidth() - 7f * cell) / 2f;
      float top = (getHeight() - 6f * cell) / 2f;
      float t = dropping ? animationProgress(dropTime, android.os.SystemClock.uptimeMillis(), dropDuration, motion)
          : 1f;
      boardArt.drawConnect4(canvas, left, top, cell, artCells, fallingRow, fallingCol, t);
      if (t < 1f)
        postInvalidateOnAnimation();
    }
  }

  private int dp(float v) {
    return Math.round(v * getResources().getDisplayMetrics().density * WebDesign.UI_SCALE);
  }

  private LinearLayout col() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    return l;
  }

  private LinearLayout row() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.HORIZONTAL);
    l.setGravity(Gravity.CENTER_VERTICAL);
    return l;
  }

  private TextView text(String s, int sizeSp, int color, boolean bold) {
    TextView tv = new KinnectText(this);
    tv.setText(s);
    tv.setTextSize(sizeSp);
    tv.setTextColor(color);
    tv.setTypeface(ApprovedTypography.font(this, bold ? Typeface.BOLD : Typeface.NORMAL));
    return tv;
  }

  private ImageView icon(String name, int sizeDp, int tint) {
    ImageView iv = new ImageView(this);
    Drawable d = WebIcons.load(this, name);
    d.setTint(tint);
    iv.setImageDrawable(d);
    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
    return iv;
  }

  private FrameLayout wrapIconButton(ImageView iv, String desc, Runnable action) {
    FrameLayout btn = new FrameLayout(this);
    btn.setBackground(new RippleDrawable(
        ColorStateList.valueOf((ACCENT & 0x00ffffff) | 0x2c000000), null, round(Color.BLACK, 999, 0)));
    btn.addView(iv, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
    btn.setContentDescription(desc);
    btn.setOnClickListener(v -> action.run());
    UiMetrics.enforceMinTouchTarget(btn, 48);
    UiMotion.attachTactile(btn, 0.94f, true);
    return btn;
  }

  private GradientDrawable round(int fill, int radiusDp, int stroke) {
    GradientDrawable g = new GradientDrawable();
    g.setColor(fill);
    g.setCornerRadius(dp(radiusDp));
    if (stroke != 0) {
      g.setStroke(Math.max(1, dp(1)), stroke);
    }
    return g;
  }

  private Drawable pressable(int fill, int radiusDp) {
    return new RippleDrawable(
        ColorStateList.valueOf((ACCENT & 0x00ffffff) | 0x28000000),
        round(fill, radiusDp, 0),
        round(Color.BLACK, radiusDp, 0));
  }

  private Button primaryPill(String label, Runnable action) {
    Button b = new KinnectButton(this);
    b.setText(label);
    b.setTextColor(Color.WHITE);
    b.setTextSize(14);
    b.setPadding(dp(16), 0, dp(16), 0);
    GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, WebDesign.HERO_GRADIENT);
    g.setCornerRadius(dp(999));
    b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), g, null));
    b.setStateListAnimator(null);
    if (action != null)
      b.setOnClickListener(v -> action.run());
    UiMotion.attachTactile(b, 0.97f, true);
    UiMetrics.enforceMinTouchTarget(b, 48);
    return b;
  }

  private Button tonalPill(String label, Runnable action) {
    Button b = new KinnectButton(this);
    b.setText(label);
    b.setTextColor(INK);
    b.setTextSize(14);
    b.setPadding(dp(14), 0, dp(14), 0);
    GradientDrawable g = round(SOFT, 999, LINE);
    b.setBackground(new RippleDrawable(ColorStateList.valueOf((ACCENT & 0x00ffffff) | 0x28000000),
        g, round(Color.BLACK, 999, 0)));
    b.setStateListAnimator(null);
    if (action != null)
      b.setOnClickListener(v -> action.run());
    UiMotion.attachTactile(b, 0.97f, true);
    UiMetrics.enforceMinTouchTarget(b, 48);
    return b;
  }

  private Button compactTonalPill(String label, Runnable action) {
    Button b = new KinnectButton(this);
    b.setText(label);
    b.setTextColor(ACCENT_TEXT);
    b.setTextSize(12);
    b.setPadding(dp(12), 0, dp(12), 0);
    GradientDrawable g = round(SOFT, 999, LINE);
    b.setBackground(new RippleDrawable(ColorStateList.valueOf((ACCENT & 0x00ffffff) | 0x28000000),
        g, round(Color.BLACK, 999, 0)));
    b.setStateListAnimator(null);
    if (action != null)
      b.setOnClickListener(v -> action.run());
    UiMotion.attachTactile(b, 0.96f, true);
    return b;
  }

  private Button salonPrimaryPill(String label, Runnable action) {
    Button b = new KinnectButton(this);
    b.setText(label);
    b.setTextColor(0xff1e1304);
    b.setTextSize(14);
    b.setTypeface(ApprovedTypography.font(this, Typeface.BOLD));
    b.setPadding(dp(14), 0, dp(14), 0);
    GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
        new int[] { 0xfffcd34d, 0xfff59e0b });
    g.setCornerRadius(dp(999));
    b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), g, null));
    b.setStateListAnimator(null);
    if (action != null)
      b.setOnClickListener(v -> action.run());
    UiMotion.attachTactile(b, 0.97f, true);
    UiMetrics.enforceMinTouchTarget(b, 48);
    return b;
  }

  private Button salonTonalPill(String label, Runnable action) {
    Button b = new KinnectButton(this);
    b.setText(label);
    b.setTextColor(0xfff1f5f9);
    b.setTextSize(14);
    b.setTypeface(ApprovedTypography.font(this, Typeface.BOLD));
    b.setPadding(dp(12), 0, dp(12), 0);
    GradientDrawable g = round(0xff192c27, 999, 0x44f3d478);
    b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x28ffffff), g, round(Color.BLACK, 999, 0)));
    b.setStateListAnimator(null);
    if (action != null)
      b.setOnClickListener(v -> action.run());
    UiMotion.attachTactile(b, 0.97f, true);
    UiMetrics.enforceMinTouchTarget(b, 48);
    return b;
  }

  private LinearLayout.LayoutParams pillParams(int topMargin, int bottomMargin) {
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, UiMetrics.dpRaw(this, 48));
    lp.topMargin = topMargin;
    lp.bottomMargin = bottomMargin;
    return lp;
  }

  private LinearLayout.LayoutParams weightedActionLp(int left, int right) {
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiMetrics.dpRaw(this, 48), 1f);
    lp.leftMargin = left;
    lp.rightMargin = right;
    return lp;
  }

  private void toast(String msg) {
    if (!destroyed && msg != null && !msg.isEmpty()) {
      Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
  }
}

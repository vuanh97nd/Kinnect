package app.kinnect.live;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.widget.Button;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

final class GardenCanvasView extends View {
  interface Listener {
    void onSlot(GardenModels.Slot slot);
    void onBug(GardenModels.Slot slot);
    void onChooseSlot();
    void onAirship();
    void onLockedTier(GardenModels.CloudTier tier);
    void onClearSelection();
    void onTick();
  }

  private static final int FARM_ACCENT = 0xff32644a;
  private static final int SKY_ACCENT = 0xff544487;
  private static final int INK = 0xff263441;
  private static final int WHITE = 0xfffffdf9;
  private static final int COLUMNS = 2;
  private static final int FARM_BED_COLUMNS = 3;
  private static final int SKY_TIER_COLUMNS = 4;
  private static final int STATION_ROW_HEIGHT = 126;
  private static final int BED_ROW_HEIGHT = 132;
  private static final int SKY_ROW_HEIGHT = 152;
  private static final int SKY_ROW_TOP = 46;
  private static final int TIER_SPACING = 12;
  private static final int SKY_BOTTOM_INSET = 44;
  private static final int SKY_POT_FOOT = 18;
  private static final long POP_MS = 280, PARTICLE_MS = 460, REWARD_MS = 850;
  private static final int DUST = 0, WATER = 1, STAR = 2, BUG = 3;
  private static final String EMPTY_BOARD = "Chưa có chỗ trồng";
  private final float density, countdownTextSize;
  private final int touchSlop;
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
  private final Path shape = new Path();
  private final Path leafShape = leafShape();
  private final Path dropShape = dropShape();
  private final Rect viewport = new Rect();
  private final Rect revealBounds = new Rect();
  private final Rect sceneViewport = new Rect();
  private final RectF sceneBounds = new RectF();
  private final RectF spriteBounds = new RectF();
  private final RectF airshipBounds = new RectF();
  private final RectF lockedTierBounds = new RectF();
  private final Rect stalkBase = new Rect();
  private final Rect stalkMiddle = new Rect();
  private final Rect stalkTip = new Rect();
  private final Shader selectionGlow = new RadialGradient(0, 0, 1,
      new int[] {0xffffedac, 0xd9ffcc58, 0x00eb9b22}, new float[] {0, .62f, 1},
      Shader.TileMode.CLAMP);
  private final Shader beamFade = new LinearGradient(0, 0, 0, .50f,
      0xfffff4be, 0x00fff4be, Shader.TileMode.CLAMP);
  private final Shader silverGlow = new RadialGradient(0, -11, 43,
      0xfff9ffff, 0x00e7f6ff, Shader.TileMode.CLAMP);
  private final Shader harvestGlow = new RadialGradient(0, 0, 1,
      0x94ffe38a, 0x00ffd050, Shader.TileMode.CLAMP);
  private final Shader waterGlow = new RadialGradient(0, 0, 14,
      0xcaffffff, 0x00ffffff, Shader.TileMode.CLAMP);
  private final List<Cell> cells = new ArrayList<>();
  private final List<Tier> tiers = new ArrayList<>();
  private final Particle[] particles = new Particle[48];
  private final Reward[] rewards = new Reward[4];
  private final GardenModels.ServerClock clock;
  private final Listener listener;
  private final Bitmap farmWorld, skyWorld, barn, kitchen, bed, cloudTier, beetle;
  private final Bitmap beanstalk, airship;
  private final Bitmap[] pots;
  private final Map<String, Bitmap> crops = new HashMap<>();
  private final Runnable countdownTicker = this::tick;
  private final Runnable frameTicker = this::frame;
  private final ViewTreeObserver.OnScrollChangedListener scrollListener = this::updateViewport;
  private final ViewTreeObserver.OnGlobalLayoutListener layoutListener = this::updateViewport;
  private Shader farmSky, cloudSky;
  private GardenModels.Snapshot current;
  private GardenModels.CloudTier lockedTier;
  private String lockedTierLabel;
  private float airshipTop, beanstalkTop;
  private long frameTime = SystemClock.uptimeMillis();
  private float downX, downY;
  private Cell touched;
  private int stationCount, bedCount, stationRows, bedRows;
  private int contentInsetTop, contentInsetBottom;
  private int selectedId, accent = FARM_ACCENT, nextParticle, nextReward;
  private boolean sky, active, attached, visible, framePending, reducedMotion, touchedBug, moved;
  private boolean touchedAirship, revealSelectionOnLayout;
  private GardenModels.CloudTier touchedTier;

  private static final class Particle {
    long started;
    float x, y, vx, vy;
    int kind;
  }

  private static final class Reward {
    long started;
    float x, y;
    String label;
  }

  private static final class Cell {
    final GardenModels.Slot slot;
    final RectF bounds = new RectF();
    final boolean crop, watered, bug;
    final int potStyle;
    final Bitmap cropArt;
    String countdown = "";
    float progress;
    long lastSeconds = -1, popStarted;
    int stage;

    Cell(GardenModels.Slot slot, Bitmap cropArt) {
      this.slot = slot;
      this.cropArt = cropArt;
      crop = slot.isCrop();
      watered = crop && slot.job != null && slot.job.wateredAtMs != null;
      bug = crop && slot.job != null && slot.job.hasBug;
      String material = slot.pot == null ? "" : slot.pot.quality;
      potStyle = potStyle(material);
    }
  }

  private static final class Tier {
    final String title;
    final int first, count;
    final RectF bounds = new RectF();

    Tier(int number, int first, int count) {
      title = "Tầng mây " + number;
      this.first = first;
      this.count = count;
    }
  }

  static final class Grid {
    private final float left, top, cellWidth, rowHeight, gap;
    private final int columns;

    Grid(float left, float right, float top, float rowHeight, float gap, int columns) {
      this.left = left;
      this.top = top;
      this.rowHeight = rowHeight;
      this.gap = gap;
      this.columns = columns;
      cellWidth = Math.max(0f, (right - left - (columns - 1) * gap) / columns);
    }

    float left(int index) { return left + index % columns * (cellWidth + gap); }
    float right(int index) { return left(index) + cellWidth; }
    float top(int index) { return top + index / columns * rowHeight; }
    float bottom(int index) { return top(index) + rowHeight - gap; }
  }

  GardenCanvasView(Context context, GardenModels.ServerClock clock, Listener listener,
      Function<String, Bitmap> loadArt) {
    super(context);
    this.clock = clock;
    this.listener = listener;
    for (int i = 0; i < particles.length; i++) particles[i] = new Particle();
    for (int i = 0; i < rewards.length; i++) rewards[i] = new Reward();
    density = getResources().getDisplayMetrics().density;
    countdownTextSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
        11, getResources().getDisplayMetrics());
    farmWorld = loadArt.apply("garden_farm_world");
    skyWorld = loadArt.apply("garden_sky_world");
    barn = loadArt.apply("garden_farm_barn");
    kitchen = loadArt.apply("garden_farm_kitchen");
    bed = loadArt.apply("garden_farm_bed");
    cloudTier = loadArt.apply("garden_sky_cloud_tier");
    beetle = loadArt.apply("garden_bug_sprite");
    beanstalk = loadArt.apply("garden_beanstalk");
    airship = loadArt.apply("garden_airship");
    if (beanstalk != null) {
      int width = beanstalk.getWidth();
      int height = beanstalk.getHeight();
      int upperJoin = Math.round(height * .30f);
      int lowerJoin = Math.round(height * .72f);
      stalkBase.set(0, upperJoin, width, height);
      stalkMiddle.set(0, upperJoin, width, lowerJoin);
      stalkTip.set(0, 0, width, upperJoin);
    }
    for (String crop : new String[] {"radish", "carrot", "corn", "wheat", "tomato",
        "strawberry", "pumpkin", "watermelon", "cloudberry", "sunflower", "rose",
        "lavender", "lotus", "starflower"}) {
      crops.put(crop, loadArt.apply("garden_crop_" + crop));
    }
    pots = new Bitmap[] {loadArt.apply("garden_pot_terracotta"), loadArt.apply("garden_pot_ceramic"),
        loadArt.apply("garden_pot_silver"), loadArt.apply("garden_pot_jade"),
        loadArt.apply("garden_pot_golden")};
    touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    textPaint.setTypeface(Typeface.DEFAULT_BOLD);
    stroke.setStyle(Paint.Style.STROKE);
    stroke.setStrokeCap(Paint.Cap.ROUND);
    stroke.setStrokeJoin(Paint.Join.ROUND);
    setFocusable(true);
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
  }

  Bitmap cropArt(String cropId) {
    return crops.get(cropId);
  }

  Bitmap potArt(String quality) {
    return pots[potStyle(quality)];
  }

  static int potStyle(String quality) {
    switch (quality) {
      case "golden_paradise": return 4;
      case "jade": return 3;
      case "silver_cloud": return 2;
      case "ceramic": return 1;
      default: return 0;
    }
  }

  void show(GardenModels.Snapshot snapshot, int selectedId) {
    this.selectedId = selectedId;
    if (snapshot == current) {
      invalidate();
      return;
    }
    current = snapshot;
    touched = null;
    touchedTier = null;
    touchedAirship = false;
    airshipBounds.setEmpty();
    lockedTierBounds.setEmpty();
    sky = snapshot != null && GardenModels.SKY.equals(snapshot.gameId);
    lockedTier = sky ? firstLockedTier(snapshot.cloudTiers) : null;
    lockedTierLabel = lockedTier == null ? null : lockedTier.name + " · " + lockedTier.costGold + " vàng";
    updateSceneBounds();
    accent = sky ? SKY_ACCENT : FARM_ACCENT;
    cells.clear();
    tiers.clear();
    stationCount = bedCount = stationRows = bedRows = 0;
    if (snapshot == null) {
      clearFeedback();
      setClickable(false);
      setContentDescription(null);
      requestLayout();
      tick();
      return;
    }
    if (sky) {
      Map<Integer, List<GardenModels.Slot>> grouped = new TreeMap<>();
      for (GardenModels.Slot slot : snapshot.slots) {
        if (tierIsLocked(snapshot.cloudTiers, slot.tier)) continue;
        grouped.computeIfAbsent(slot.tier, key -> new ArrayList<>()).add(slot);
      }
      for (Map.Entry<Integer, List<GardenModels.Slot>> entry : grouped.entrySet()) {
        List<GardenModels.Slot> slots = entry.getValue();
        tiers.add(new Tier(entry.getKey(), cells.size(), slots.size()));
        for (GardenModels.Slot slot : slots) addCell(slot);
      }
    } else {
      for (GardenModels.Slot slot : snapshot.boardSlots) {
        if (!slot.isCrop()) addCell(slot);
      }
      stationCount = cells.size();
      for (GardenModels.Slot slot : snapshot.boardSlots) {
        if (slot.isCrop()) addCell(slot);
      }
      bedCount = cells.size() - stationCount;
      stationRows = rowCount(stationCount, COLUMNS);
      bedRows = rowCount(bedCount, FARM_BED_COLUMNS);
    }
    setClickable(sky || !cells.isEmpty());
    setContentDescription(cells.isEmpty() && !sky ? EMPTY_BOARD
        : GardenModels.title(snapshot.gameId) + ", " + cells.size()
            + (sky ? " chậu. Mở danh sách chậu và điểm đến." : " ô. Mở danh sách ô."));
    layoutBoard(getWidth());
    requestLayout();
    tick();
  }

  static GardenModels.CloudTier firstLockedTier(List<GardenModels.CloudTier> cloudTiers) {
    for (GardenModels.CloudTier tier : cloudTiers) {
      if (!tier.unlocked) return tier;
    }
    return null;
  }

  static boolean tierIsLocked(List<GardenModels.CloudTier> cloudTiers, int number) {
    for (GardenModels.CloudTier tier : cloudTiers) {
      if (tier.number == number) return !tier.unlocked;
    }
    return false;
  }

  @Override public CharSequence getAccessibilityClassName() {
    return isClickable() ? Button.class.getName() : super.getAccessibilityClassName();
  }

  @Override public boolean performClick() {
    if (!isEnabled() || !isClickable()) return super.performClick();
    super.performClick();
    listener.onChooseSlot();
    return true;
  }

  private void addCell(GardenModels.Slot slot) {
    cells.add(new Cell(slot, slot.job == null ? null : crops.get(slot.job.cropId)));
  }

  void select(int id) {
    selectedId = id;
    if (id == 0) {
      invalidate();
      return;
    }
    Cell cell = findCell(id);
    if (cell != null && isRunning() && !reducedMotion) {
      frameTime = cell.popStarted = SystemClock.uptimeMillis();
      updateAnimation();
    }
    invalidate();
  }

  void reveal(int id) {
    Cell cell = findCell(id);
    if (cell == null) return;
    cell.bounds.roundOut(revealBounds);
    revealBounds.top = Math.max(0, revealBounds.top - contentInsetTop);
    revealBounds.bottom = Math.min(getHeight(), revealBounds.bottom + contentInsetBottom);
    requestRectangleOnScreen(revealBounds, true);
  }

  private Cell findCell(int id) {
    for (int i = 0; i < cells.size(); i++) {
      Cell cell = cells.get(i);
      if (cell.slot.id == id) return cell;
    }
    return null;
  }

  void actionFeedback(int id, String action, String label) {
    if (!isRunning() || current == null || !getLocalVisibleRect(viewport)) return;
    int kind;
    switch (action) {
      case "water":
      case "water_friend": kind = WATER; break;
      case "catch-bug":
      case "catch_bug_friend": kind = BUG; break;
      case "plant":
      case "feed_animal":
      case "start_craft": kind = DUST; break;
      default: kind = STAR; break;
    }
    Cell cell = findCell(id);
    if (cell == null && label == null) return;
    frameTime = SystemClock.uptimeMillis();
    float x = cell == null ? viewport.exactCenterX() : cell.bounds.centerX();
    float y = cell == null ? viewport.exactCenterY() : illustrationBase(cell);
    if (kind == BUG && cell != null) {
      float scale = illustrationScale(cell);
      float scaleY = cellScale(cell);
      x += beetleX(cell.slot.id * 317) * scale / scaleY;
      float centerY = cell.bounds.centerY();
      y = centerY + (y - centerY + (plantOffset(cell) + beetleY(cell.slot.id * 317)) * scale) * scaleY;
    }
    if (!reducedMotion) {
      if (cell != null) cell.popStarted = frameTime;
      spawnParticles(kind, x, y);
    }
    if (label != null) {
      Reward reward = rewards[nextReward];
      nextReward = (nextReward + 1) % rewards.length;
      reward.x = Math.max(viewport.left + dp(44), Math.min(viewport.right - dp(44), x));
      reward.y = Math.max(viewport.top + dp(48), Math.min(viewport.bottom - dp(6), y - dp(10)));
      reward.label = label;
      reward.started = frameTime;
    }
    invalidate();
    updateAnimation();
  }

  private void spawnParticles(int kind, float x, float y) {
    for (int i = 0; i < 8; i++) {
      Particle particle = particles[nextParticle];
      nextParticle = (nextParticle + 1) % particles.length;
      particle.started = frameTime;
      particle.x = x;
      particle.y = y;
      particle.kind = kind;
      float angle = (float) ((i + .5f) * Math.PI / 8);
      float speed = dp(30 + (i % 3) * 9);
      particle.vx = speed * (float) Math.cos(angle);
      particle.vy = -speed * (float) Math.sin(angle);
    }
  }

  boolean isReducedMotion() {
    return reducedMotion;
  }

  void setReducedMotion(boolean reduce) {
    reducedMotion = reduce;
    clearFeedback();
    frameTime = reduce ? 0 : SystemClock.uptimeMillis();
    invalidate();
    updateAnimation();
  }

  private void clearFeedback() {
    for (Particle particle : particles) particle.started = 0;
    for (Reward reward : rewards) reward.label = null;
    for (int i = 0; i < cells.size(); i++) cells.get(i).popStarted = 0;
  }

  void setActive(boolean active) {
    this.active = active;
    if (isRunning()) tick();
    else stopTickers();
  }

  @Override protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    attached = true;
    getViewTreeObserver().addOnScrollChangedListener(scrollListener);
    getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
    if (isRunning()) tick();
  }

  @Override protected void onDetachedFromWindow() {
    attached = false;
    touched = null;
    getViewTreeObserver().removeOnScrollChangedListener(scrollListener);
    getViewTreeObserver().removeOnGlobalLayoutListener(layoutListener);
    stopTickers();
    super.onDetachedFromWindow();
  }

  @Override public void onVisibilityAggregated(boolean isVisible) {
    super.onVisibilityAggregated(isVisible);
    visible = isVisible;
    if (isRunning()) tick();
    else stopTickers();
  }

  private boolean isRunning() {
    return active && attached && visible;
  }

  private void stopTickers() {
    removeCallbacks(countdownTicker);
    stopAnimation();
    clearFeedback();
  }

  private void stopAnimation() {
    if (!framePending) return;
    removeCallbacks(frameTicker);
    framePending = false;
  }

  private void updateAnimation() {
    if (isRunning() && current != null && (!reducedMotion || hasReward())
        && getLocalVisibleRect(viewport)) {
      if (!framePending) {
        framePending = true;
        postOnAnimation(frameTicker);
      }
    } else {
      stopAnimation();
    }
  }

  private void frame() {
    framePending = false;
    if (!isRunning() || current == null || !getLocalVisibleRect(viewport)) return;
    frameTime = SystemClock.uptimeMillis();
    for (Reward reward : rewards) {
      if (reward.label != null && frameTime - reward.started >= REWARD_MS) reward.label = null;
    }
    invalidate();
    updateAnimation();
  }

  private boolean hasReward() {
    for (Reward reward : rewards) {
      if (reward.label != null) return true;
    }
    return false;
  }

  private void tick() {
    removeCallbacks(countdownTicker);
    long now = clock.nowMs();
    boolean counting = false;
    for (int i = 0; i < cells.size(); i++) {
      Cell cell = cells.get(i);
      GardenModels.Job job = cell.slot.job;
      if (job == null) continue;
      long remaining = Math.max(0, job.readyAtMs - now);
      counting |= remaining > 0;
      long seconds = remaining / 1000 + (remaining % 1000 == 0 ? 0 : 1);
      if (seconds != cell.lastSeconds) {
        cell.lastSeconds = seconds;
        cell.countdown = seconds == 0 ? "" : timeLabel(seconds);
      }
      long duration = job.readyAtMs - job.plantedAtMs;
      cell.progress = duration <= 0 ? 1f : 1f - Math.min(1f, (float) remaining / duration);
      if (cell.crop) cell.stage = growthStage(now, job.plantedAtMs, job.readyAtMs);
    }
    invalidate();
    if (isRunning()) {
      // The action bar uses the same server clock as the board.
      listener.onTick();
      if (counting) postDelayed(countdownTicker, 250);
    }
    updateAnimation();
  }

  static int growthStage(long now, long plantedAt, long readyAt) {
    if (now >= readyAt) return 3;
    if (now <= plantedAt) return 0;
    long duration = readyAt - plantedAt;
    long elapsed = now - plantedAt;
    long third = duration / 3;
    // Each stage starts at the first whole millisecond at or above its threshold.
    if (elapsed >= duration - third) return 2;
    return elapsed >= third + (duration % 3 == 0 ? 0 : 1) ? 1 : 0;
  }

  static String timeLabel(long seconds) {
    long minutes = seconds / 60;
    long part = seconds % 60;
    return minutes + (part < 10 ? ":0" : ":") + part;
  }

  static float squashScale(float progress) {
    if (progress <= 0 || progress >= 1) return 1f;
    float remaining = 1f - progress;
    return 1f - .16f * remaining * remaining * (float) Math.sin(progress * 2 * Math.PI);
  }

  static float rewardRise(float progress) {
    float remaining = 1f - Math.max(0f, Math.min(1f, progress));
    return 1f - remaining * remaining;
  }

  private static int rowCount(int count, int columns) {
    return (count + columns - 1) / columns;
  }

  private float dp(float value) {
    return density * value;
  }

  static float farmBoardTop(float viewHeight, float density) {
    return Math.max(260f * density, viewHeight * 0.39f);
  }

  static float skyBoardTop(float viewHeight, float density) {
    return Math.max(180f * density, viewHeight * 0.25f);
  }

  static float airshipTop(float viewHeight, float density, float hudBottom) {
    return Math.max(viewHeight * .17f, hudBottom + 3f * density);
  }

  static float airshipSize(float viewWidth, float density) {
    return Math.min(viewWidth * .33f, 114f * density);
  }

  static float airshipCenterX(float viewWidth, float density) {
    float size = airshipSize(viewWidth, density);
    return viewWidth - Math.max(64f * density, size * .66f);
  }

  static float skyCloudWidth(float viewWidth) {
    return viewWidth * 0.96f;
  }

  static float skyCloudBottom(float potFoot, float cloudHeight) {
    // The front edge of the painted platform is 42% down the cloud sprite.
    return potFoot + cloudHeight * .58f;
  }

  static Grid farmBedGrid(float width, float top, float density) {
    float gap = 8f * density;
    return new Grid(gap, width - gap, top, BED_ROW_HEIGHT * density, gap, FARM_BED_COLUMNS);
  }

  static Grid skyPotGrid(float left, float right, float top, float density) {
    float inset = (right - left) * .055f;
    return new Grid(left + inset, right - inset, top, SKY_ROW_HEIGHT * density,
        Math.min(4f * density, inset), SKY_TIER_COLUMNS);
  }

  void setContentInsets(int topPx, int bottomPx) {
    if (topPx == contentInsetTop && bottomPx == contentInsetBottom) return;
    revealSelectionOnLayout |= bottomPx > contentInsetBottom && selectedId != 0;
    contentInsetTop = topPx;
    contentInsetBottom = bottomPx;
    layoutBoard(getWidth());
    requestLayout();
    invalidate();
  }

  private float viewportHeight() {
    return getParent() instanceof View && ((View) getParent()).getHeight() > 0
        ? ((View) getParent()).getHeight() : getResources().getDisplayMetrics().heightPixels;
  }

  private float boardTop(int width) {
    float height = viewportHeight();
    if (!sky) return Math.max(contentInsetTop, farmBoardTop(height, density));
    return Math.max(skyBoardTop(height, density),
        airshipTop(height, density, contentInsetTop) + airshipSize(width, density) - dp(42));
  }

  private float bedOffset() {
    return dp(stationRows * STATION_ROW_HEIGHT + (stationRows > 0 ? 8 : 0));
  }

  @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
    int width = MeasureSpec.getSize(widthMeasureSpec);
    layoutBoard(width);
    float top = boardTop(width);
    float bottom = top + dp(42);
    if (!sky && !cells.isEmpty()) {
      bottom = top + bedOffset() + dp(bedRows * BED_ROW_HEIGHT);
    } else if (lockedTier != null) {
      bottom = lockedTierBounds.bottom;
    } else if (!tiers.isEmpty()) {
      bottom = tierVisualBottom(tiers.get(tiers.size() - 1));
    }
    int height = (int) Math.ceil(bottom + Math.max(dp(96), contentInsetBottom));
    setMeasuredDimension(width, resolveSize(height, heightMeasureSpec));
  }

  @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
    farmSky = new LinearGradient(0, 0, 0, dp(196),
        0xffffcf86, 0xffdcebb8, Shader.TileMode.CLAMP);
    cloudSky = new LinearGradient(0, 0, 0, Math.max(dp(320), h),
        0xff3269b4, 0xff92c4ec, Shader.TileMode.CLAMP);
  }

  @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
    super.onLayout(changed, left, top, right, bottom);
    layoutBoard(right - left);
    if (revealSelectionOnLayout) {
      revealSelectionOnLayout = false;
      reveal(selectedId);
    }
    updateViewport();
  }

  private void updateViewport() {
    updateSceneBounds();
    updateAnimation();
  }

  private void updateSceneBounds() {
    Bitmap world = sky ? skyWorld : farmWorld;
    if (!getLocalVisibleRect(sceneViewport)) sceneViewport.set(0, 0, getWidth(), getHeight());
    if (world == null) return;
    float scale = centerCropScale(world.getWidth(), world.getHeight(),
        sceneViewport.width(), sceneViewport.height());
    float halfWidth = world.getWidth() * scale / 2;
    float halfHeight = world.getHeight() * scale / 2;
    float x = sceneViewport.exactCenterX();
    float y = sceneViewport.exactCenterY();
    float left = x - halfWidth, top = y - halfHeight;
    float right = x + halfWidth, bottom = y + halfHeight;
    if (sceneBounds.left == left && sceneBounds.top == top
        && sceneBounds.right == right && sceneBounds.bottom == bottom) return;
    sceneBounds.set(left, top, right, bottom);
    invalidate();
  }

  static float centerCropScale(int sourceWidth, int sourceHeight, int width, int height) {
    return Math.max((float) width / sourceWidth, (float) height / sourceHeight);
  }

  private void layoutBoard(int width) {
    float y = boardTop(width);
    if (!sky) {
      Grid stations = new Grid(dp(8), width - dp(8), y, dp(STATION_ROW_HEIGHT), dp(8), COLUMNS);
      placeCells(stations, 0, stationCount);
      placeCells(farmBedGrid(width, y + bedOffset(), density), stationCount, bedCount);
      return;
    }
    airshipTop = airshipTop(viewportHeight(), density, contentInsetTop);
    beanstalkTop = y - dp(32);
    float tierWidth = Math.min(skyCloudWidth(width), dp(460));
    float tierLeft = (width - tierWidth) * .5f;
    float tierRight = tierLeft + tierWidth;
    float top = y;
    for (int i = 0; i < tiers.size(); i++) {
      Tier tier = tiers.get(i);
      Grid grid = skyPotGrid(tierLeft, tierRight, top + dp(SKY_ROW_TOP), density);
      placeCells(grid, tier.first, tier.count);
      tier.bounds.set(tierLeft, top, tierRight, grid.bottom(tier.count - 1) + dp(8));
      top = tierVisualBottom(tier) + dp(TIER_SPACING);
    }
    if (lockedTier != null) {
      float lockedWidth = Math.min(dp(224), width * .67f);
      float left = Math.max(dp(8), width * .44f - lockedWidth * .5f);
      float height = cloudTier == null ? dp(104) : lockedWidth * cloudTier.getHeight() / cloudTier.getWidth();
      top = Math.max(top, y + dp(40));
      lockedTierBounds.set(left, top, left + lockedWidth, top + height);
    }
  }

  private void placeCells(Grid grid, int first, int count) {
    for (int i = 0; i < count; i++) {
      Cell cell = cells.get(first + i);
      cell.bounds.set(grid.left(i), grid.top(i), grid.right(i), grid.bottom(i));
    }
  }

  @Override protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    Bitmap world = sky ? skyWorld : farmWorld;
    if (world != null) {
      canvas.drawBitmap(world, null, sceneBounds, bitmapPaint);
    } else {
      paint.setColor(WHITE);
      paint.setShader(sky ? cloudSky : farmSky);
      canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
      paint.setShader(null);
      drawLandscape(canvas);
    }
    drawAmbient(canvas);
    if (current == null) return;
    if (sky) {
      drawBeanstalk(canvas);
      if (lockedTier != null) drawLockedTier(canvas);
      for (int i = 0; i < tiers.size(); i++) drawTier(canvas, tiers.get(i));
    } else {
      drawFarmPath(canvas);
    }
    if (cells.isEmpty() && lockedTier == null) {
      float top = boardTop(getWidth());
      round(canvas, dp(8), top, getWidth() - dp(8), top + dp(35), dp(14), WHITE);
      label(canvas, EMPTY_BOARD, dp(20), top + dp(23), 15, accent);
    }
    for (int i = 0; i < cells.size(); i++) {
      Cell cell = cells.get(i);
      if (cell.bounds.bottom >= sceneViewport.top && cell.bounds.top <= sceneViewport.bottom) {
        drawCell(canvas, cell);
      }
    }
    if (sky) drawAirship(canvas);
    drawButterflies(canvas);
    drawFeedback(canvas);
  }

  private void drawAmbient(Canvas canvas) {
    float width = getWidth();
    float top = sceneViewport.top;
    float height = viewportHeight();
    int save = canvas.save();
    canvas.translate(0, top);
    canvas.scale(width, height);
    paint.setShader(beamFade);
    for (int i = 0; i < 3; i++) {
      float x = .49f + .23f * i;
      float drift = wave(7800, i * 1100);
      paint.setAlpha(21 + (int) (7 * drift));
      shape.rewind();
      shape.moveTo(x, 0);
      shape.lineTo(x + .045f, 0);
      shape.lineTo(x - .16f + .012f * drift, .50f);
      shape.lineTo(x - .32f, .50f);
      shape.close();
      canvas.drawPath(shape, paint);
    }
    paint.setShader(null);
    canvas.restoreToCount(save);
    for (int i = 0; i < 12; i++) {
      double angle = 2 * Math.PI * phase(7300 + i * 270, i * 691);
      float x = width * ((i * 37 % 100) / 100f + .035f * (float) Math.sin(angle));
      float y = top + height * (.12f + (i * 23 % 67) / 100f + .027f * (float) Math.cos(angle));
      int alpha = 100 + (int) (48 * Math.cos(angle));
      circle(canvas, x, y, dp(1.1f + (i % 3) * .35f), (alpha << 24) | 0x00fff4be);
    }
  }

  private void drawLandscape(Canvas canvas) {
    int save = canvas.save();
    canvas.scale(density, density);
    float width = getWidth() / density;
    float height = getHeight() / density;
    if (sky) {
      circle(canvas, width * .77f, 34, 27, 0x35c8f1ff);
      circle(canvas, width * .77f, 34, 16, 0x99eafdff);
      driftingCloud(canvas, width, 28, 1, 51000, 17000, 0xccf0faff);
      driftingCloud(canvas, width, 65, 1.2f, 63000, 43000, 0xffd6efff);
      for (int i = 0; i < tiers.size(); i++) {
        float y = tiers.get(i).bounds.bottom / density;
        driftingCloud(canvas, width, y + 12, .85f, 47000, 9000 * i, 0x99e7f6ff);
      }
    } else {
      circle(canvas, width * .78f, 31, 25, 0x66fff0b3);
      circle(canvas, width * .78f, 31, 15, 0xfffff5c6);
      driftingCloud(canvas, width, 27, .72f, 46000, 11000, 0xfffff4dc);
      driftingCloud(canvas, width, 43, .45f, 59000, 41000, 0xfffff9e9);
      shape.rewind();
      shape.moveTo(0, 69);
      shape.cubicTo(width * .22f, 31, width * .34f, 57, width * .57f, 65);
      shape.quadTo(width * .84f, 35, width, 64);
      shape.lineTo(width, height);
      shape.lineTo(0, height);
      shape.close();
      fillPath(canvas, shape, 0xffa9c575);
      shape.rewind();
      shape.moveTo(0, 84);
      shape.cubicTo(width * .28f, 54, width * .44f, 101, width, 75);
      shape.lineTo(width, height);
      shape.lineTo(0, height);
      shape.close();
      fillPath(canvas, shape, 0xffd3e7a7);
      drawFence(canvas, width);
    }
    canvas.restoreToCount(save);
  }

  private void driftingCloud(Canvas canvas, float width, float y, float scale, int period,
      int offset, int color) {
    float x = -66 + (width + 132) * phase(period, offset);
    cloud(canvas, x, y, scale, color);
  }

  private void cloud(Canvas canvas, float x, float y, float scale, int color) {
    oval(canvas, x - 49 * scale, y - 7 * scale, x + 49 * scale, y + 11 * scale, color);
    circle(canvas, x - 30 * scale, y - 4 * scale, 12 * scale, color);
    circle(canvas, x - 9 * scale, y - 10 * scale, 18 * scale, color);
    circle(canvas, x + 19 * scale, y - 5 * scale, 15 * scale, color);
  }

  private void drawFence(Canvas canvas, float width) {
    line(canvas, 0, 79, width, 79, 4, 0xffae784e);
    line(canvas, 0, 86, width, 86, 3, 0xffbc895d);
    for (float x = 13; x < width; x += 31) {
      shape.rewind();
      shape.moveTo(x - 3, 91);
      shape.lineTo(x - 3, 74);
      shape.lineTo(x, 70);
      shape.lineTo(x + 3, 74);
      shape.lineTo(x + 3, 91);
      shape.close();
      fillPath(canvas, shape, 0xff8c583d);
      line(canvas, x - 1, 75, x - 1, 88, 1, 0xffd6aa75);
    }
  }

  private void drawBeanstalk(Canvas canvas) {
    float x = getWidth() * .34f;
    float width = Math.min(getWidth() * .51f, dp(210));
    float bottom = getHeight();
    if (beanstalk == null) {
      drawVectorBeanstalk(canvas, x, width, bottom);
      return;
    }
    float scale = width / beanstalk.getWidth();
    float middle = stalkMiddle.height() * scale;
    if (middle <= 0) return;
    float naturalTop = bottom - beanstalk.getHeight() * scale;
    int pairs = Math.max(0, (int) Math.ceil((naturalTop - beanstalkTop) / (2 * middle)));
    float left = x - width / 2;
    bottom = drawStalkSection(canvas, stalkBase, left, bottom, width, scale, false);
    // Mirror consecutive strips so both ends of each repeat meet the same source pixels.
    for (int i = 0; i < pairs; i++) {
      bottom = drawStalkSection(canvas, stalkMiddle, left, bottom, width, scale, true);
      bottom = drawStalkSection(canvas, stalkMiddle, left, bottom, width, scale, false);
    }
    drawStalkSection(canvas, stalkTip, left, bottom, width, scale, false);
  }

  private float drawStalkSection(Canvas canvas, Rect source, float left, float bottom,
      float width, float scale, boolean mirror) {
    float top = bottom - source.height() * scale;
    if (bottom >= sceneViewport.top && top <= sceneViewport.bottom) {
      spriteBounds.set(left, top, left + width, bottom);
      int save = canvas.save();
      if (mirror) canvas.scale(1, -1, left, (top + bottom) * .5f);
      canvas.drawBitmap(beanstalk, source, spriteBounds, bitmapPaint);
      canvas.restoreToCount(save);
    }
    return top;
  }

  private void drawVectorBeanstalk(Canvas canvas, float x, float width, float bottom) {
    float trunk = width * .14f;
    line(canvas, x, beanstalkTop + trunk, x, bottom, trunk * 2, 0xff2e6649);
    line(canvas, x - trunk * .32f, beanstalkTop + trunk, x - trunk * .32f, bottom,
        trunk * .46f, 0xff57964c);
    float step = dp(76);
    for (float y = bottom; y > beanstalkTop; y -= step) {
      shape.rewind();
      shape.moveTo(x - trunk, y);
      shape.cubicTo(x - trunk * 2, y - step * .52f, x + trunk * 2, y - step * .25f,
          x + trunk, y - step);
      stroke.setColor(0xff8fc557);
      stroke.setStrokeWidth(dp(5));
      canvas.drawPath(shape, stroke);
      leaf(canvas, x - trunk, y - step * .32f, width * .3f, -148, 0xff46a057);
      leaf(canvas, x + trunk, y - step * .72f, width * .3f, -28, 0xff6eb250);
    }
  }

  private void drawAirship(Canvas canvas) {
    float size = airshipSize(getWidth(), density);
    float x = airshipCenterX(getWidth(), density) + dp(3) * wave(6800, 600);
    float y = airshipTop + dp(3) * wave(4600, 150);
    airshipBounds.set(x - size * .36f, y, x + size * .36f, y + size);
    if (airship != null) {
      spriteBounds.set(x - size / 2, y, x + size / 2, y + size);
      canvas.drawBitmap(airship, null, spriteBounds, bitmapPaint);
      return;
    }
    int save = canvas.save();
    canvas.translate(x, y);
    canvas.scale(size / 100f, size / 100f);
    line(canvas, -20, 48, -14, 87, 1.7f, 0xff895030);
    line(canvas, 20, 48, 14, 87, 1.7f, 0xff895030);
    oval(canvas, -36, 3, 36, 65, 0xff933b33);
    oval(canvas, -34, 4, 34, 62, 0xffdb5a44);
    oval(canvas, -23, 5, -6, 60, 0xffffe6ac);
    oval(canvas, 6, 5, 23, 60, 0xffffe6ac);
    oval(canvas, -21, 11, -13, 29, 0xaafffff0);
    round(canvas, -21, 76, 21, 94, 6, 0xffb06a37);
    round(canvas, -23, 75, 23, 81, 3, 0xfff3bc72);
    round(canvas, -5, 69, 8, 79, 2, 0xffffe1a4);
    line(canvas, -15, 85, 15, 85, 1, 0xffe1a368);
    canvas.restoreToCount(save);
  }

  private void drawLockedTier(Canvas canvas) {
    RectF area = lockedTierBounds;
    float x = area.centerX();
    float y = area.top + area.height() * .38f;
    if (cloudTier != null) {
      bitmapPaint.setAlpha(175);
      canvas.drawBitmap(cloudTier, null, area, bitmapPaint);
      bitmapPaint.setAlpha(255);
    } else {
      cloud(canvas, x, y + dp(15), area.width() / 100f, 0xbbe3f2fb);
      round(canvas, area.left + dp(8), y - dp(5), area.right - dp(8), y + dp(23),
          dp(14), 0xcefffae6);
    }
    drawPadlock(canvas, x, y - dp(11));
    textPaint.setTextSize(dp(12));
    float half = textPaint.measureText(lockedTierLabel) / 2;
    labelPlate(canvas, lockedTierLabel, x - half, y + dp(25), 12);
  }

  private void drawPadlock(Canvas canvas, float x, float y) {
    int save = canvas.save();
    canvas.translate(x, y);
    canvas.scale(density, density);
    stroke.setColor(0xff955222);
    stroke.setStrokeWidth(5);
    canvas.drawArc(-8, -17, 8, 2, 180, 180, false, stroke);
    stroke.setColor(0xffffd577);
    stroke.setStrokeWidth(2.5f);
    canvas.drawArc(-8, -17, 8, 2, 180, 180, false, stroke);
    round(canvas, -14, -8, 14, 15, 5, 0xff915425);
    round(canvas, -13, -8, 13, 12, 4, 0xffe5a440);
    round(canvas, -11, -7, 11, 1, 4, 0xffffdf84);
    circle(canvas, 0, 2, 3, 0xff75441f);
    round(canvas, -1.4f, 2, 1.4f, 8, 1, 0xff75441f);
    canvas.restoreToCount(save);
  }

  private void drawFarmPath(Canvas canvas) {
    if (stationRows == 0 || bedRows == 0) return;
    float x = getWidth() * .50f;
    float y = boardTop(getWidth()) + bedOffset() - dp(44);
    for (int i = 0; i < 5; i++) {
      float stepX = x + dp(9) * (float) Math.sin(i * .92f);
      float stepY = y + i * dp(14);
      float radius = dp(10 + i);
      oval(canvas, stepX - radius, stepY, stepX + radius, stepY + dp(8), 0x65584b30);
      oval(canvas, stepX - radius, stepY - dp(3), stepX + radius, stepY + dp(5), 0xffb99067);
      oval(canvas, stepX - radius + dp(2), stepY - dp(3), stepX + radius - dp(2),
          stepY + dp(3), 0xffefd3a3);
    }
    int save = canvas.save();
    canvas.translate(x - dp(39), y + dp(12));
    canvas.scale(density, density);
    canvas.rotate(-5);
    oval(canvas, -8, 12, 11, 17, 0x65584b30);
    round(canvas, -2, -14, 3, 15, 2, 0xff7c4828);
    line(canvas, 0, -10, 0, 13, 1, 0xffb87a47);
    round(canvas, -16, -22, 17, -8, 3, 0xff814b2b);
    round(canvas, -15, -22, 16, -11, 2, 0xffcb8b52);
    line(canvas, -13, -21, 14, -21, 1, 0xfff9cc8f);
    line(canvas, -5, -16, 7, -16, 1.6f, 0xffffebba);
    line(canvas, 4, -19, 7, -16, 1.4f, 0xffffebba);
    line(canvas, 4, -13, 7, -16, 1.4f, 0xffffebba);
    canvas.restoreToCount(save);
  }

  private void drawButterflies(Canvas canvas) {
    float width = getWidth();
    float y = boardTop(getWidth()) + (sky ? dp(120) : bedOffset() + dp(32));
    drawButterfly(canvas, width * .20f, y, 440, 0xffffbc4e, 0xffffe59b);
    drawButterfly(canvas, width * .75f, y + dp(42), 2800, 0xffed81a6, 0xffffc9dc);
  }

  private void drawButterfly(Canvas canvas, float x, float y, int offset, int wing, int light) {
    int save = canvas.save();
    canvas.translate(x + dp(24) * wave(5800, offset), y + dp(12) * wave(3700, offset));
    canvas.scale(density, density);
    canvas.rotate(12 * wave(5100, offset));
    float span = 2.2f + 5.6f * Math.abs(wave(460, offset));
    for (int side = -1; side <= 1; side += 2) {
      int wingSave = canvas.save();
      canvas.scale(side, 1);
      oval(canvas, 0, -5.7f, span, 1.8f, 0xc66e3b31);
      oval(canvas, .3f, -5.4f, span - .4f, 1.2f, wing);
      oval(canvas, .4f, -.6f, span * .74f, 4, wing);
      circle(canvas, span * .69f, -2.6f, .8f, light);
      canvas.restoreToCount(wingSave);
    }
    line(canvas, 0, -3, 0, 4, 1.25f, 0xff643c2b);
    canvas.restoreToCount(save);
  }

  private float tierVisualBottom(Tier tier) {
    if (cloudTier == null) return tier.bounds.bottom;
    int lastRow = (tier.count - 1) / SKY_TIER_COLUMNS * SKY_TIER_COLUMNS;
    float bottom = cloudRowBottom(cells.get(tier.first + lastRow), cloudHeight(tier));
    return Math.max(bottom, tier.bounds.bottom);
  }

  private float cloudHeight(Tier tier) {
    return tier.bounds.width() * cloudTier.getHeight() / cloudTier.getWidth();
  }

  private float cloudRowBottom(Cell first, float height) {
    float potFoot = illustrationBase(first) + SKY_POT_FOOT * illustrationScale(first);
    return skyCloudBottom(potFoot, height);
  }

  private void drawTier(Canvas canvas, Tier tier) {
    RectF area = tier.bounds;
    if (cloudTier != null) {
      float height = cloudHeight(tier);
      for (int i = 0; i < tier.count; i += SKY_TIER_COLUMNS) {
        float cloudBottom = cloudRowBottom(cells.get(tier.first + i), height);
        if (cloudBottom < sceneViewport.top || cloudBottom - height > sceneViewport.bottom) continue;
        spriteBounds.set(area.left, cloudBottom - height, area.right, cloudBottom);
        canvas.drawBitmap(cloudTier, null, spriteBounds, bitmapPaint);
      }
    } else {
      for (int i = 0; i < tier.count; i += SKY_TIER_COLUMNS) {
        Cell first = cells.get(tier.first + i);
        float foot = illustrationBase(first) + SKY_POT_FOOT * illustrationScale(first);
        round(canvas, area.left, foot - dp(14), area.right, foot + dp(26), dp(19), 0xffedf7ff);
        for (float x = area.left + dp(18); x < area.right - dp(10); x += dp(28)) {
          circle(canvas, x, foot + dp(19), dp(14), 0xffd7eaf9);
        }
        round(canvas, area.left + dp(4), foot - dp(16), area.right - dp(4),
            foot + dp(5), dp(10), 0xfffff7e5);
      }
    }
    labelPlate(canvas, tier.title, area.left + dp(15), area.top + dp(32), 15);
  }

  private void drawCell(Canvas canvas, Cell cell) {
    RectF area = cell.bounds;
    if (area.width() <= dp(18)) return;
    int save = canvas.save();
    float scaleY = cellScale(cell);
    if (scaleY != 1f) canvas.scale(1f / scaleY, scaleY, area.centerX(), area.centerY());
    drawIllustration(canvas, cell);
    canvas.restoreToCount(save);
    if (cell.slot.job != null && !isReady(cell)) drawCountdown(canvas, cell);
  }

  private static boolean isReady(Cell cell) {
    return (cell.crop && cell.stage == 3) || (!cell.crop && cell.progress >= 1f);
  }

  private void drawCountdown(Canvas canvas, Cell cell) {
    float center = cell.bounds.centerX();
    float barBottom = cell.bounds.bottom;
    float barHeight = dp(3.5f);
    float barTop = barBottom - barHeight;
    float pillBottom = barTop - dp(2);
    textPaint.setTextSize(countdownTextSize);
    float pillTop = pillBottom - Math.max(dp(16), textPaint.descent() - textPaint.ascent() + dp(2));
    float textWidth = textPaint.measureText(cell.countdown);
    float maxHalfWidth = cell.bounds.width() * .46f;
    float horizontalPadding = Math.min(dp(7), maxHalfWidth * .25f);
    float halfWidth = Math.min(maxHalfWidth, Math.max(dp(19), textWidth / 2 + horizontalPadding));
    textPaint.setTextScaleX(Math.min(1f, 2 * (halfWidth - horizontalPadding) / Math.max(1f, textWidth)));
    round(canvas, center - halfWidth, pillTop, center + halfWidth, pillBottom,
        dp(9), sky ? 0xb81c3254 : 0xb8241911);
    textPaint.setTextAlign(Paint.Align.CENTER);
    textPaint.setColor(0xffffffff);
    float baseline = (pillTop + pillBottom - textPaint.ascent() - textPaint.descent()) * .5f;
    canvas.drawText(cell.countdown, center, baseline, textPaint);
    textPaint.setTextScaleX(1f);
    textPaint.setTextAlign(Paint.Align.LEFT);
    float left = center - halfWidth, right = center + halfWidth;
    round(canvas, left, barTop, right, barBottom, barHeight / 2, 0x55ffffff);
    if (cell.progress > 0) {
      round(canvas, left, barTop, left + (right - left) * cell.progress, barBottom,
          barHeight / 2, cell.crop ? 0xff66bb6a : 0xffffca28);
    }
  }

  private float cellScale(Cell cell) {
    return cell.popStarted == 0 ? 1f : squashScale((float) (frameTime - cell.popStarted) / POP_MS);
  }

  private float illustrationBase(Cell cell) {
    return cell.bounds.bottom - dp(sky ? SKY_BOTTOM_INSET : cell.crop ? 40 : 26);
  }

  private float illustrationScale(Cell cell) {
    if (cell.crop) return cropIllustrationScale(sky, cell.bounds.width(), density);
    return Math.max(.5f, Math.min(density * 1.1f, (cell.bounds.width() - dp(12)) / 148f));
  }

  static float cropIllustrationScale(boolean sky, float cellWidth, float density) {
    float availableWidth = Math.max(0f, cellWidth - (sky ? 4f : 10f) * density);
    // Leave room for water cues and the widest squash animation.
    return Math.min(density * (sky ? 1.05f : .90f), availableWidth / (sky ? 96f : 144f));
  }

  private float plantOffset(Cell cell) {
    if (!sky) return plantOffset(false, bed != null);
    if (cell.potStyle == 3 && pots[3] != null) return -42f;
    return plantOffset(true, pots[cell.potStyle] != null);
  }

  static float plantOffset(boolean sky, boolean paintedContainer) {
    // Anchor to the soil at the horizontal center of each container.
    if (sky) return paintedContainer ? -38f : -15f;
    return paintedContainer ? -34f : -8f;
  }

  private void drawIllustration(Canvas canvas, Cell cell) {
    int save = canvas.save();
    canvas.translate(cell.bounds.centerX(), illustrationBase(cell));
    float scale = illustrationScale(cell);
    canvas.scale(scale, scale);
    if (cell.slot.id == selectedId) drawSelectionGlow(canvas);
    int offset = cell.slot.id * 317;
    if (cell.crop) {
      if (sky) {
        oval(canvas, -44, 10, 44, 24, 0x273b598a);
        oval(canvas, -33, 13, 33, 21, 0x2227416b);
        Bitmap pot = pots[cell.potStyle];
        if (pot != null) {
          // The two luxury sprites have transparent padding below the painted foot.
          float bottom = SKY_POT_FOOT + (cell.potStyle == 4 ? 6 : cell.potStyle == 3 ? 2 : 0);
          drawSprite(canvas, pot, 0, bottom, 92, 86);
        } else {
          int potSave = canvas.save();
          canvas.scale(1.4f, 1f);
          drawPot(canvas, cell.potStyle);
          canvas.restoreToCount(potSave);
        }
      } else {
        oval(canvas, -58, 4, 58, 19, 0x381e3014);
        oval(canvas, -46, 7, 46, 17, 0x2415220e);
        if (bed != null) drawSprite(canvas, bed, 0, 16, 122, 82);
        else {
          int bedSave = canvas.save();
          canvas.scale(1.45f, 1f);
          drawBed(canvas);
          canvas.restoreToCount(bedSave);
        }
      }
      if (cell.slot.job == null) {
        drawPlantMarker(canvas, plantOffset(cell), offset);
      } else {
        canvas.translate(0, plantOffset(cell));
        drawPlant(canvas, cell, offset);
      }
    } else {
      oval(canvas, -52, 4, 52, 18, 0x381e3014);
      oval(canvas, -40, 7, 40, 16, 0x2415220e);
      if ("animal".equals(cell.slot.kind)) {
        if (barn != null) drawSprite(canvas, barn, 0, 14, 104, 94);
        else drawCoop(canvas);
      } else {
        if (kitchen != null) drawSprite(canvas, kitchen, 0, 14, 104, 94);
        else drawKitchen(canvas, offset);
      }
      if (isReady(cell)) drawReadyGlow(canvas, -66, offset);
    }
    canvas.restoreToCount(save);
  }

  private void drawPlantMarker(Canvas canvas, float y, int offset) {
    float pulse = reducedMotion ? 0 : wave(2200, offset);
    int glow = 54 + (int) (24 * pulse);
    int cross = 224 + (int) (27 * pulse);
    circle(canvas, 0, y, 14 + pulse, (glow << 24) | 0x00ffe082);
    circle(canvas, 0, y, 9, (glow << 24) | 0x00fff4be);
    line(canvas, -4.5f, y, 4.5f, y, 2, (cross << 24) | 0x00fff6d5);
    line(canvas, 0, y - 4.5f, 0, y + 4.5f, 2, (cross << 24) | 0x00fff6d5);
  }

  private void drawReadyGlow(Canvas canvas, float y, int offset) {
    float pulse = reducedMotion ? 0 : wave(2100, offset);
    circle(canvas, 0, y, 20 + pulse * 2, 0x38ffd54f);
    circle(canvas, 0, y, 11 + pulse, 0x55ffe082);
    sparkle(canvas, -17, y - 1 - pulse * 3, 4 + pulse, 0xffffd54f);
    sparkle(canvas, 15, y - 6 + pulse * 3, 4.5f - pulse, 0xffffedab);
    sparkle(canvas, 2, y - 15, 3 + pulse * .5f, 0xfffff5cc);
  }

  private void drawSprite(Canvas canvas, Bitmap bitmap, float x, float bottom,
      float maxWidth, float maxHeight) {
    float scale = Math.min(maxWidth / bitmap.getWidth(), maxHeight / bitmap.getHeight());
    float halfWidth = bitmap.getWidth() * scale / 2;
    spriteBounds.set(x - halfWidth, bottom - bitmap.getHeight() * scale, x + halfWidth, bottom);
    canvas.drawBitmap(bitmap, null, spriteBounds, bitmapPaint);
  }

  private void drawSelectionGlow(Canvas canvas) {
    int save = canvas.save();
    canvas.translate(0, sky ? 16 : 12);
    canvas.scale(sky ? 52 : 58, sky ? 12 : 11);
    paint.setColor(WHITE);
    paint.setShader(selectionGlow);
    canvas.drawCircle(0, 0, 1, paint);
    paint.setShader(null);
    canvas.restoreToCount(save);
  }

  private void drawBed(Canvas canvas) {
    oval(canvas, -47, -2, 48, 18, 0x3363743a);
    round(canvas, -43, -10, 43, 12, 6, 0xff865138);
    round(canvas, -43, -12, 43, 7, 6, 0xffcd9563);
    round(canvas, -37, -9, 37, 4, 4, 0xff754b38);
    line(canvas, -33, -4, 33, -4, 1.4f, 0xffaa7552);
    line(canvas, -34, 8, 34, 8, 1, 0xffb67d51);
    circle(canvas, -40, 8, 1.2f, 0xffefbc81);
    circle(canvas, 40, 8, 1.2f, 0xffefbc81);
  }

  private void drawPot(Canvas canvas, int style) {
    if (style == 2) {
      paint.setColor(WHITE);
      paint.setShader(silverGlow);
      canvas.drawCircle(0, -11, 43, paint);
      paint.setShader(null);
      sparkle(canvas, -36, -22, 4, 0xfff7ffff);
      sparkle(canvas, 35, -14, 3, 0xffffffff);
    }
    oval(canvas, -35, 5, 35, 17, 0x33526f9e);
    shape.rewind();
    shape.moveTo(-30, -15);
    shape.lineTo(-23, 4);
    shape.quadTo(-19, 13, 0, 13);
    shape.quadTo(19, 13, 23, 4);
    shape.lineTo(30, -15);
    shape.close();
    int body = style == 2 ? 0xffafc8e2 : style == 1 ? 0xff509486 : 0xffbd6441;
    int rim = style == 2 ? 0xffe5f3ff : style == 1 ? 0xffa6d9b7 : 0xffecab78;
    fillPath(canvas, shape, body);
    oval(canvas, -32, -22, 32, -8, rim);
    oval(canvas, -26, -19, 26, -11, style == 2 ? 0xff566587 : 0xff704936);
    if (style == 1) {
      line(canvas, -16, 3, 16, 3, 1, 0xffbdebd1);
      leaf(canvas, -11, 3, 12, -70, 0xffbdebd1);
      leaf(canvas, 4, 3, 12, -48, 0xffbdebd1);
    } else if (style == 2) {
      line(canvas, -18, 5, -8, 7, 1.5f, 0xffe5f3ff);
      sparkle(canvas, 9, 1, 5, 0xfff7ffff);
    } else {
      line(canvas, -19, 3, 19, 3, 1.5f, 0xffea9a66);
      line(canvas, -14, 7, 14, 7, 1, 0xffe78959);
    }
  }

  private void drawPlant(Canvas canvas, Cell cell, int offset) {
    boolean ripe = cell.stage == 3;
    float sway = reducedMotion ? 0 : wave(3200, offset);
    if (ripe) {
      int glowSave = canvas.save();
      canvas.translate(0, -28);
      canvas.scale(45 + 2 * sway, 37 + 2 * sway);
      paint.setColor(WHITE);
      paint.setShader(harvestGlow);
      canvas.drawCircle(0, 0, 1, paint);
      paint.setShader(null);
      canvas.restoreToCount(glowSave);
    } else {
      oval(canvas, -15, -3, 15, 4, 0x70402217);
      oval(canvas, -12, -4, 12, 2, 0xff62402a);
      oval(canvas, -8, -4, 7, -1, 0xff96623c);
    }
    int save = canvas.save();
    canvas.rotate(sway * (ripe ? 2f : 4f));
    if (ripe && cell.cropArt != null) {
      drawSprite(canvas, cell.cropArt, 0, 5, sky ? 76 : 68, sky ? 68 : 62);
    } else if (cell.stage == 0) {
      shoot(canvas, 0, 0, -9, -14, 12, -152, 0xff14994d);
      shoot(canvas, 0, 0, 7, -18, 14, -36, 0xff63da59);
      circle(canvas, 0, -6, 1.2f, 0xffa4ec75);
    } else {
      shoot(canvas, -1, 0, -9, -15, 14, -157, 0xff399b51);
      shoot(canvas, 1, 0, 8, -17, 15, -25, 0xff66c766);
      shoot(canvas, 0, 0, 0, -23, 13, -102, 0xff78cd65);
      if (cell.stage > 1) {
        shoot(canvas, -2, 0, -14, -10, 12, -159, 0xff54ad50);
        shoot(canvas, 1, 0, 13, -12, 12, -14, 0xff85cf61);
        shoot(canvas, 2, -7, 9, -26, 10, -51, 0xff479d5a);
        if (ripe) drawFruit(canvas, cell.slot.job.cropId);
        else {
          circle(canvas, -9, -19, 3, 0xfff0b975);
          circle(canvas, -10, -20, 1.3f, 0xffffe5a7);
          drawBlossom(canvas, 8, -31);
        }
      }
    }
    canvas.restoreToCount(save);
    if (ripe) {
      sparkle(canvas, -33, -36 - 3 * sway, 4, 0xffffd54f);
      sparkle(canvas, 29, -47 + 3 * sway, 5, 0xffffedab);
      sparkle(canvas, -10, -56, 3 + .5f * sway, 0xfffff5cc);
    } else if (cell.watered) {
      drawDew(canvas, cell.stage, offset);
    } else {
      drawWaterBadge(canvas, offset);
    }
    if (cell.bug) drawBeetle(canvas, offset);
  }

  private void shoot(Canvas canvas, float x, float y, float tipX, float tipY,
      float length, float angle, int color) {
    shape.rewind();
    shape.moveTo(x, y);
    shape.quadTo(x, tipY * .72f, tipX, tipY);
    stroke.setColor(0xff337c40);
    stroke.setStrokeWidth(2);
    canvas.drawPath(shape, stroke);
    leaf(canvas, tipX - tipX * .28f, tipY + 2, length, angle, color);
  }

  private void drawFruit(Canvas canvas, String cropId) {
    switch (cropId) {
      case "carrot":
        shape.rewind();
        shape.moveTo(-14, -16);
        shape.quadTo(-8, -22, 5, -16);
        shape.quadTo(9, -12, -2, -1);
        shape.quadTo(-5, 2, -7, -2);
        shape.quadTo(-17, -13, -14, -16);
        shape.close();
        fillPath(canvas, shape, 0xffee812e);
        line(canvas, -12, -12, -7, -11, 1.3f, 0xffffc177);
        line(canvas, -5, -7, -1, -8, 1.3f, 0xffb75024);
        break;
      case "radish":
        oval(canvas, -12, -21, 12, -3, 0xffca4162);
        oval(canvas, -7, -19, 1, -15, 0xfff78ba2);
        shape.rewind();
        shape.moveTo(-8, -8);
        shape.quadTo(0, -5, 8, -8);
        shape.quadTo(5, -2, 0, -2);
        shape.quadTo(0, 1, -4, 2);
        shape.quadTo(-2, -1, -3, -3);
        shape.quadTo(-7, -4, -8, -8);
        shape.close();
        fillPath(canvas, shape, 0xffffe9e1);
        break;
      case "corn":
        oval(canvas, -9, -36, 9, -9, 0xffe9a229);
        for (int row = 0; row < 4; row++) {
          for (int column = -1; column <= 1; column++) {
            circle(canvas, column * 4, -31 + row * 4, 1.8f, 0xffffda64);
          }
        }
        leaf(canvas, 0, -3, 25, -118, 0xff438a56);
        leaf(canvas, 0, -3, 25, -61, 0xff74aa57);
        break;
      case "cloudberry":
        drawBlossom(canvas, 11, -30);
        circle(canvas, -6, -24, 7, 0xff98a6ec);
        circle(canvas, 1, -24, 8, 0xff8497e2);
        circle(canvas, -2, -17, 7, 0xff667cc8);
        circle(canvas, 4, -19, 5, 0xff758bd6);
        circle(canvas, -8, -26, 2, 0xffe5eaff);
        circle(canvas, 1, -27, 2, 0xffe5eaff);
        break;
      default:
        circle(canvas, 1, -23, 8, 0xffe2a944);
        break;
    }
  }

  private void drawBlossom(Canvas canvas, float x, float y) {
    circle(canvas, x, y - 4, 4, 0xfffdf7ff);
    circle(canvas, x + 4, y - 1, 4, 0xffeee4ff);
    circle(canvas, x - 4, y - 1, 4, 0xffeee4ff);
    circle(canvas, x + 3, y + 4, 3.5f, 0xfffdf7ff);
    circle(canvas, x - 3, y + 4, 3.5f, 0xfffdf7ff);
    circle(canvas, x, y, 2.6f, 0xffd6a447);
  }

  private void drawWaterBadge(Canvas canvas, int offset) {
    int save = canvas.save();
    float bob = reducedMotion ? 0 : 2.5f * wave(2400, offset);
    canvas.translate(42, -48 + bob);
    paint.setColor(WHITE);
    paint.setShader(waterGlow);
    canvas.drawCircle(0, 0, 14, paint);
    paint.setShader(null);
    circle(canvas, 0, 1, 9.6f, 0x537ebee4);
    circle(canvas, 0, 0, 9, 0xfff6fcff);
    canvas.scale(1.48f, 1.48f);
    fillPath(canvas, dropShape, 0xff2b9df4);
    oval(canvas, -1.9f, -1, -.5f, 1.3f, 0xffdcf7ff);
    canvas.restoreToCount(save);
  }

  private void drawDew(Canvas canvas, int stage, int offset) {
    for (int i = 0; i < 2; i++) {
      float pulse = reducedMotion ? 0 : wave(2200, offset + i * 720);
      float x = i == 0 ? -14 - stage * 4 : 15 + stage * 3;
      float y = -16 - stage * 4 + i * 4;
      circle(canvas, x, y, 3.5f + pulse * .5f, 0x8b67caff);
      sparkle(canvas, x, y, 2.8f + pulse * .55f, 0xffe7faff);
    }
  }

  private void drawBeetle(Canvas canvas, int offset) {
    int save = canvas.save();
    canvas.translate(beetleX(offset), beetleY(offset));
    circle(canvas, 0, 0, 10, 0xcafff5e4);
    canvas.rotate(25 * wave(2600, offset + 650));
    if (beetle != null) {
      drawSprite(canvas, beetle, 0, 12, 24, 24);
      canvas.restoreToCount(save);
      return;
    }
    float wings = 1.5f + Math.abs(wave(210, offset)) * 3.4f;
    oval(canvas, -5 - wings, -4, -1, 1, 0xaceeffff);
    oval(canvas, 1, -4, 5 + wings, 1, 0xaceeffff);
    oval(canvas, -4, -3, 4, 5, 0xff773c62);
    circle(canvas, 0, -4, 2.2f, INK);
    line(canvas, 0, -1, 0, 4, 1, 0xff4d273f);
    circle(canvas, -2, 1, .8f, 0xffefabaf);
    circle(canvas, 2, 2, .8f, 0xffefabaf);
    canvas.restoreToCount(save);
  }

  private float beetleX(int offset) {
    return 28 + 8 * wave(2600, offset);
  }

  private float beetleY(int offset) {
    return -25 + 4 * wave(1300, offset);
  }

  private boolean hitBug(Cell cell, float x, float y) {
    if (!sky || !cell.bug) return false;
    float scaleY = cellScale(cell);
    float centerX = cell.bounds.centerX();
    float centerY = cell.bounds.centerY();
    float scale = illustrationScale(cell);
    int offset = cell.slot.id * 317;
    float bugX = centerX + beetleX(offset) * scale / scaleY;
    float bugY = centerY + (illustrationBase(cell) - centerY
        + (plantOffset(cell) + beetleY(offset)) * scale) * scaleY;
    float dx = x - bugX;
    float dy = y - bugY;
    return dx * dx + dy * dy <= dp(22) * dp(22);
  }

  private void drawCoop(Canvas canvas) {
    oval(canvas, -49, 1, 48, 16, 0x3363743a);
    round(canvas, -30, -27, 24, 8, 3, 0xffeac087);
    for (int y = -19; y < 8; y += 8) {
      line(canvas, -28, y, 22, y, 1, 0xffc78d59);
    }
    roof(canvas, -34, -25, -4, -50, 28, 0xffa84036);
    line(canvas, -33, -25, -4, -48, 2, 0xffdb6752);
    round(canvas, -13, -19, 6, 8, 6, 0xff744a38);
    round(canvas, -13, 4, 6, 9, 1, 0xffc28a5a);
    oval(canvas, 21, -1, 44, 10, 0xfffff6e0);
    circle(canvas, 38, -5, 6, 0xfffff6e0);
    circle(canvas, 37, -11, 2.2f, 0xffc64e46);
    circle(canvas, 40, -6, 1, INK);
    line(canvas, 42, -4, 46, -3, 2, 0xffd7963f);
    line(canvas, 32, 9, 32, 12, 1.2f, 0xff9c6538);
    line(canvas, 37, 9, 37, 12, 1.2f, 0xff9c6538);
  }

  private void drawKitchen(Canvas canvas, int offset) {
    oval(canvas, -47, 1, 47, 16, 0x3363743a);
    for (int i = 0; i < 3; i++) {
      float rise = phase(3800, offset + i * 1260);
      float x = 16 + 17 * rise + 4 * wave(2800, offset + i * 700);
      float radius = 3 + rise * 5;
      int alpha = (int) (165 * (1 - rise));
      oval(canvas, x - radius, -42 - 14 * rise - radius * .6f, x + radius,
          -42 - 14 * rise + radius * .6f, (alpha << 24) | 0x009d987f);
    }
    round(canvas, 10, -42, 22, -22, 2, 0xffa7654b);
    round(canvas, 8, -43, 24, -39, 2, 0xff815043);
    round(canvas, -29, -22, 29, 8, 4, 0xffd59067);
    roof(canvas, -33, -20, -8, -36, 33, 0xff657563);
    round(canvas, -12, -15, 12, 7, 8, 0xff5b4942);
    circle(canvas, 1, 2, 4.5f, 0xffed8757);
    circle(canvas, 2, 3, 2.5f, 0xffffd383);
    line(canvas, -27, -6, -17, -6, 1, 0xffa7654b);
    line(canvas, 17, -6, 27, -6, 1, 0xffa7654b);
  }

  private void roof(Canvas canvas, float left, float base, float peakX, float peakY, float right,
      int color) {
    shape.rewind();
    shape.moveTo(left, base);
    shape.lineTo(peakX, peakY);
    shape.lineTo(right, base);
    shape.close();
    fillPath(canvas, shape, color);
  }

  private static Path leafShape() {
    Path path = new Path();
    path.moveTo(0, 0);
    path.cubicTo(.20f, -.45f, .72f, -.46f, 1, 0);
    path.cubicTo(.64f, .30f, .24f, .35f, 0, 0);
    path.close();
    return path;
  }

  private static Path dropShape() {
    Path path = new Path();
    path.moveTo(0, -5);
    path.cubicTo(-1.5f, -2, -3, -1, -3, 1);
    path.cubicTo(-3, 5, 3, 5, 3, 1);
    path.cubicTo(3, -1, 1.5f, -2, 0, -5);
    path.close();
    return path;
  }

  private void leaf(Canvas canvas, float x, float y, float length, float angle, int color) {
    int save = canvas.save();
    canvas.translate(x, y);
    canvas.rotate(angle);
    canvas.scale(length, length);
    fillPath(canvas, leafShape, color);
    line(canvas, .16f, 0, .76f, -.035f, .045f, 0x66e8f6a5);
    canvas.restoreToCount(save);
  }

  private void sparkle(Canvas canvas, float x, float y, float radius, int color) {
    line(canvas, x - radius * .65f, y, x + radius * .65f, y, 1.2f, color);
    line(canvas, x, y - radius, x, y + radius, 1.2f, color);
  }

  private void fillPath(Canvas canvas, Path path, int color) {
    paint.setColor(color);
    canvas.drawPath(path, paint);
  }

  private void circle(Canvas canvas, float x, float y, float radius, int color) {
    paint.setColor(color);
    canvas.drawCircle(x, y, radius, paint);
  }

  private void oval(Canvas canvas, float left, float top, float right, float bottom, int color) {
    paint.setColor(color);
    canvas.drawOval(left, top, right, bottom, paint);
  }

  private void round(Canvas canvas, float left, float top, float right, float bottom, float radius,
      int color) {
    paint.setColor(color);
    canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint);
  }

  private void line(Canvas canvas, float x1, float y1, float x2, float y2, float width, int color) {
    stroke.setColor(color);
    stroke.setStrokeWidth(width);
    canvas.drawLine(x1, y1, x2, y2, stroke);
  }

  private float phase(int period, int offset) {
    return (float) Math.floorMod((reducedMotion ? 0 : frameTime) + offset, (long) period) / period;
  }

  private float wave(int period, int offset) {
    return (float) Math.sin(2 * Math.PI * phase(period, offset));
  }

  private void drawFeedback(Canvas canvas) {
    for (int i = 0; i < particles.length; i++) {
      Particle particle = particles[i];
      if (particle.started == 0) continue;
      long elapsed = frameTime - particle.started;
      if (elapsed >= PARTICLE_MS) continue;
      float time = elapsed / 1000f;
      int alpha = (int) (255 * (1f - (float) elapsed / PARTICLE_MS));
      float x = particle.x + particle.vx * time;
      float y = particle.y + particle.vy * time + dp(72) * time * time;
      switch (particle.kind) {
        case WATER:
          int save = canvas.save();
          canvas.translate(x, y);
          canvas.scale(density, density);
          fillPath(canvas, dropShape, (alpha << 24) | 0x00298fd1);
          canvas.restoreToCount(save);
          break;
        case DUST:
          circle(canvas, x, y, dp(2.7f), (alpha << 24) | 0x00ad704d);
          break;
        case BUG:
          sparkle(canvas, x, y, dp(5), (alpha << 24) | 0x00bc5381);
          break;
        default:
          sparkle(canvas, x, y, dp(5), (alpha << 24) | 0x00cf8e16);
          break;
      }
    }
    textPaint.setTextAlign(Paint.Align.CENTER);
    for (int i = 0; i < rewards.length; i++) {
      Reward reward = rewards[i];
      if (reward.label == null) continue;
      float progress = (float) (frameTime - reward.started) / REWARD_MS;
      float y = reward.y - (reducedMotion ? 0 : dp(36) * rewardRise(progress));
      int alpha = (int) (255 * Math.min(1f, 2f * (1f - progress)));
      textPaint.setTextSize(dp(15));
      float halfWidth = textPaint.measureText(reward.label) / 2 + dp(8);
      round(canvas, reward.x - halfWidth, y - dp(17), reward.x + halfWidth, y + dp(5),
          dp(10), (alpha << 24) | 0x00283e37);
      label(canvas, reward.label, reward.x, y, 15, (alpha << 24) | 0x00fff0b7);
    }
    textPaint.setTextAlign(Paint.Align.LEFT);
  }

  private void label(Canvas canvas, String text, float x, float y, int size, int color) {
    textPaint.setColor(color);
    textPaint.setTextSize(dp(size));
    canvas.drawText(text, x, y, textPaint);
  }

  private void labelPlate(Canvas canvas, String text, float x, float y, int size) {
    textPaint.setTextSize(dp(size));
    float right = x + textPaint.measureText(text) + dp(7);
    float left = x - dp(7), top = y - dp(size + 3), bottom = y + dp(5), radius = dp(12);
    round(canvas, left, top + dp(2), right, bottom + dp(2), radius, 0x48754e35);
    round(canvas, left, top, right, bottom, radius, 0xffc99252);
    float rim = dp(1);
    round(canvas, left + rim, top + rim, right - rim, bottom - rim, radius - rim, 0xfffff5dc);
    label(canvas, text, x, y, size, Color.rgb(74, 45, 22));
  }

  private boolean withinTapSlop(float x, float y) {
    return Math.abs(x - downX) <= touchSlop && Math.abs(y - downY) <= touchSlop;
  }

  @Override public boolean onTouchEvent(MotionEvent event) {
    if (!isEnabled() || !isClickable()) return super.onTouchEvent(event);
    float x = event.getX();
    float y = event.getY();
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        downX = x;
        downY = y;
        touched = null;
        touchedBug = false;
        moved = false;
        touchedAirship = sky && airshipBounds.contains(x, y);
        touchedTier = sky && lockedTierBounds.contains(x, y) ? lockedTier : null;
        if (touchedAirship || touchedTier != null) return true;
        for (int i = 0; i < cells.size(); i++) {
          Cell cell = cells.get(i);
          if (cell.bounds.contains(x, y)) {
            touched = cell;
            touchedBug = hitBug(cell, x, y);
            break;
          }
        }
        return true;
      case MotionEvent.ACTION_MOVE:
        if (!withinTapSlop(x, y)) {
          moved = true;
          touched = null;
        }
        return true;
      case MotionEvent.ACTION_UP:
        Cell cell = touched;
        GardenModels.CloudTier tier = touchedTier;
        boolean ship = touchedAirship;
        touched = null;
        touchedTier = null;
        touchedAirship = false;
        if (moved || !withinTapSlop(x, y)) return true;
        if (ship && sky) {
          performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
          listener.onAirship();
        } else if (tier != null && tier == lockedTier && lockedTierBounds.contains(x, y)) {
          performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
          listener.onLockedTier(tier);
        } else if (cell != null && cell.bounds.contains(x, y)) {
          performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
          if (touchedBug) listener.onBug(cell.slot);
          else listener.onSlot(cell.slot);
        } else {
          listener.onClearSelection();
        }
        return true;
      case MotionEvent.ACTION_CANCEL:
        touched = null;
        touchedTier = null;
        touchedAirship = false;
        return true;
      default:
        return super.onTouchEvent(event);
    }
  }
}

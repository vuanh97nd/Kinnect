package app.kinnect.live;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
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

final class GardenCanvasView extends View {
  interface Listener {
    void onSlot(GardenModels.Slot slot);
    void onBug(GardenModels.Slot slot);
    void onChooseSlot();
    void onTick();
  }

  private static final int FARM_ACCENT = 0xff32644a;
  private static final int SKY_ACCENT = 0xff544487;
  private static final int WHITE = 0xfffffdf9;
  private static final int MUTED = 0xff53596b;
  private static final int INK = 0xff263441;
  private static final int COLUMNS = 2;
  private static final int SCENE_HEIGHT = 86;
  private static final long POP_MS = 280, PARTICLE_MS = 460, REWARD_MS = 850;
  private static final int DUST = 0, WATER = 1, STAR = 2, BUG = 3;
  private static final String EMPTY_BOARD = "Chưa có chỗ trồng";
  private final float density;
  private final int touchSlop;
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
  private final Path shape = new Path();
  private final Path leafShape = leafShape();
  private final Path dropShape = dropShape();
  private final Rect viewport = new Rect();
  private final Rect sceneViewport = new Rect();
  private final RectF sceneBounds = new RectF();
  private final RectF spriteBounds = new RectF();
  private final Shader selectionGlow = new RadialGradient(0, 0, 1,
      new int[] {0xffffedac, 0xd9ffcc58, 0x00eb9b22}, new float[] {0, .62f, 1},
      Shader.TileMode.CLAMP);
  private final Shader silverGlow = new RadialGradient(0, -11, 43,
      0xfff9ffff, 0x00e7f6ff, Shader.TileMode.CLAMP);
  private final List<Cell> cells = new ArrayList<>();
  private final List<Tier> tiers = new ArrayList<>();
  private final Particle[] particles = new Particle[48];
  private final Reward[] rewards = new Reward[4];
  private final GardenModels.ServerClock clock;
  private final Listener listener;
  private final Bitmap farmWorld, skyWorld, barn, kitchen, bed, cloudTier, beetle;
  private final Bitmap[] pots;
  private final Map<String, Bitmap> crops = new HashMap<>();
  private final Runnable countdownTicker = this::tick;
  private final Runnable frameTicker = this::frame;
  private final ViewTreeObserver.OnScrollChangedListener scrollListener = this::updateViewport;
  private final ViewTreeObserver.OnGlobalLayoutListener layoutListener = this::updateViewport;
  private Shader farmSky, cloudSky;
  private GardenModels.Snapshot current;
  private long frameTime = SystemClock.uptimeMillis();
  private float downX, downY;
  private Cell touched;
  private int rows, selectedId, accent = FARM_ACCENT, nextParticle, nextReward;
  private boolean sky, active, attached, visible, framePending, reducedMotion, touchedBug;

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
    final String title, name, quality, hydration;
    final boolean crop, watered, bug;
    final int potStyle;
    final Bitmap cropArt;
    String countdown = "";
    float progress;
    long lastSeconds = -1, popStarted;
    int stage;

    Cell(GardenModels.Slot slot, boolean sky, Bitmap cropArt) {
      this.slot = slot;
      this.cropArt = cropArt;
      title = slot.label(sky);
      name = slot.displayName();
      quality = slot.pot == null ? "" : slot.pot.qualityLabel;
      crop = slot.isCrop();
      watered = crop && slot.job != null && slot.job.wateredAtMs != null;
      bug = crop && slot.job != null && slot.job.hasBug;
      hydration = slot.job == null || !crop ? ""
          : (bug ? "Có bọ · " : "") + (watered ? "Đã tưới" : "Cần tưới");
      String material = slot.pot == null ? "" : slot.pot.quality;
      potStyle = "silver_cloud".equals(material) ? 2 : "ceramic".equals(material) ? 1 : 0;
    }
  }

  private static final class Tier {
    final String title;
    final int first, count, row;
    final RectF bounds = new RectF();

    Tier(int number, int first, int count, int row) {
      title = "Tầng mây " + number;
      this.first = first;
      this.count = count;
      this.row = row;
    }
  }

  GardenCanvasView(Context context, GardenModels.ServerClock clock, Listener listener) {
    super(context);
    this.clock = clock;
    this.listener = listener;
    for (int i = 0; i < particles.length; i++) particles[i] = new Particle();
    for (int i = 0; i < rewards.length; i++) rewards[i] = new Reward();
    density = getResources().getDisplayMetrics().density;
    farmWorld = loadArt("garden_farm_world");
    skyWorld = loadArt("garden_sky_world");
    barn = loadArt("garden_farm_barn");
    kitchen = loadArt("garden_farm_kitchen");
    bed = loadArt("garden_farm_bed");
    cloudTier = loadArt("garden_sky_cloud_tier");
    beetle = loadArt("garden_bug_sprite");
    pots = new Bitmap[] {loadArt("garden_pot_terracotta"), loadArt("garden_pot_ceramic"),
        loadArt("garden_pot_silver")};
    for (String crop : new String[] {"radish", "carrot", "corn", "cloudberry"}) {
      crops.put(crop, loadArt("garden_crop_" + crop));
    }
    touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    textPaint.setTypeface(Typeface.DEFAULT_BOLD);
    stroke.setStyle(Paint.Style.STROKE);
    stroke.setStrokeCap(Paint.Cap.ROUND);
    stroke.setStrokeJoin(Paint.Join.ROUND);
    setFocusable(true);
    setOnClickListener(view -> listener.onChooseSlot());
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
  }

  private Bitmap loadArt(String name) {
    Resources resources = getResources();
    int id = resources.getIdentifier(name, "drawable", getContext().getPackageName());
    return id == 0 ? null : BitmapFactory.decodeResource(resources, id);
  }

  Bitmap cropArt(String cropId) {
    return crops.get(cropId);
  }

  void show(GardenModels.Snapshot snapshot, int selectedId) {
    this.selectedId = selectedId;
    if (snapshot == current) {
      invalidate();
      return;
    }
    current = snapshot;
    touched = null;
    sky = snapshot != null && GardenModels.SKY.equals(snapshot.gameId);
    updateSceneBounds();
    accent = sky ? SKY_ACCENT : FARM_ACCENT;
    cells.clear();
    tiers.clear();
    rows = 0;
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
        grouped.computeIfAbsent(slot.tier, key -> new ArrayList<>()).add(slot);
      }
      for (Map.Entry<Integer, List<GardenModels.Slot>> entry : grouped.entrySet()) {
        List<GardenModels.Slot> slots = entry.getValue();
        tiers.add(new Tier(entry.getKey(), cells.size(), slots.size(), rows));
        for (GardenModels.Slot slot : slots) addCell(slot);
        rows += rowCount(slots.size());
      }
    } else {
      for (GardenModels.Slot slot : snapshot.boardSlots) addCell(slot);
      rows = rowCount(cells.size());
    }
    setClickable(!cells.isEmpty());
    setContentDescription(cells.isEmpty() ? EMPTY_BOARD
        : GardenModels.title(snapshot.gameId) + ", " + cells.size()
            + (sky ? " chậu. Mở danh sách chậu." : " ô. Mở danh sách ô."));
    layoutBoard(getWidth());
    requestLayout();
    tick();
  }

  @Override public CharSequence getAccessibilityClassName() {
    return isClickable() ? Button.class.getName() : super.getAccessibilityClassName();
  }

  private void addCell(GardenModels.Slot slot) {
    cells.add(new Cell(slot, sky, slot.job == null ? null : cropArt(slot.job.cropId)));
  }

  void select(int id) {
    selectedId = id;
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
    Rect target = new Rect();
    cell.bounds.roundOut(target);
    requestRectangleOnScreen(target, true);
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
    if (cell != null && !reducedMotion) cell.popStarted = frameTime;
    if (kind == BUG && cell != null) {
      float scale = illustrationScale(cell);
      x += beetleX(cell.slot.id * 317) * scale;
      y += (-14 + beetleY(cell.slot.id * 317)) * scale;
    }
    if (!reducedMotion) spawnParticles(kind, x, y);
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
        cell.countdown = seconds == 0 ? (cell.slot.isCrop() ? "Đã chín" : "Đã xong")
            : timeLabel(seconds);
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

  private static int rowCount(int count) {
    return (count + COLUMNS - 1) / COLUMNS;
  }

  private float dp(float value) {
    return density * value;
  }

  private float rowHeight() {
    return dp(sky ? 160 : 151);
  }

  @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
    float content = rows == 0 ? dp(42) : rowHeight() * rows;
    int height = (int) Math.ceil(dp(SCENE_HEIGHT + 16 + 54 * tiers.size()) + content);
    setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize(height, heightMeasureSpec));
  }

  @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
    farmSky = new LinearGradient(0, 0, 0, dp(SCENE_HEIGHT + 110),
        0xffffcf86, 0xffdcebb8, Shader.TileMode.CLAMP);
    cloudSky = new LinearGradient(0, 0, 0, Math.max(dp(320), h),
        0xff3269b4, 0xff92c4ec, Shader.TileMode.CLAMP);
    layoutBoard(w);
    updateViewport();
  }

  private void updateViewport() {
    updateSceneBounds();
    updateAnimation();
  }

  private void updateSceneBounds() {
    Bitmap world = sky ? skyWorld : farmWorld;
    if (world == null) return;
    if (!getLocalVisibleRect(sceneViewport)) sceneViewport.set(0, 0, getWidth(), getHeight());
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
    float y = dp(SCENE_HEIGHT + 8);
    if (!sky) {
      placeCells(width, y, 0, cells.size());
      return;
    }
    for (int i = 0; i < tiers.size(); i++) {
      Tier tier = tiers.get(i);
      float top = y + tier.row * rowHeight() + dp(54 * i);
      tier.bounds.set(dp(4), top, width - dp(4), top + dp(44) + rowCount(tier.count) * rowHeight());
      placeCells(width, top + dp(40), tier.first, tier.count);
    }
  }

  private void placeCells(int width, float top, int first, int count) {
    float gap = dp(8);
    float cellWidth = Math.max(0f, (width - dp(24)) / COLUMNS);
    for (int i = 0; i < count; i++) {
      float x = gap + (i % COLUMNS) * (cellWidth + gap);
      float y = top + (i / COLUMNS) * rowHeight();
      Cell cell = cells.get(first + i);
      cell.bounds.set(x, y, x + cellWidth, y + rowHeight() - gap);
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
    if (current == null) return;
    for (int i = 1; i < tiers.size(); i++) {
      drawVine(canvas, tiers.get(i - 1), tiers.get(i));
    }
    for (int i = 0; i < tiers.size(); i++) {
      drawTier(canvas, tiers.get(i), i);
    }
    if (cells.isEmpty()) {
      round(canvas, dp(8), dp(94), getWidth() - dp(8), dp(129), dp(14), WHITE);
      label(canvas, EMPTY_BOARD, dp(20), dp(117), 15, accent);
    }
    for (int i = 0; i < cells.size(); i++) drawCell(canvas, cells.get(i));
    drawFeedback(canvas);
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

  private void drawVine(Canvas canvas, Tier above, Tier below) {
    int save = canvas.save();
    canvas.translate(below.bounds.right - dp(24), above.bounds.bottom - dp(11));
    canvas.scale(density, density);
    float height = (below.bounds.top - above.bounds.bottom) / density + 24;
    shape.rewind();
    shape.moveTo(0, 0);
    shape.cubicTo(-18, height * .27f, 22, height * .72f, -2, height);
    stroke.setColor(0xff377e62);
    stroke.setStrokeWidth(2.5f);
    canvas.drawPath(shape, stroke);
    leaf(canvas, 1, height * .38f, 11, -160, 0xff60ab70);
    leaf(canvas, 5, height * .67f, 12, -32, 0xff83c47c);
    canvas.restoreToCount(save);
  }

  private void drawTier(Canvas canvas, Tier tier, int index) {
    RectF area = tier.bounds;
    float bob = dp(2) * wave(5200, 570 * index);
    float bottom = area.bottom + bob;
    if (cloudTier != null) {
      drawSprite(canvas, cloudTier, area.centerX(), bottom + dp(12),
          Math.max(0, area.width()), area.height());
      labelPlate(canvas, tier.title, area.left + dp(15), area.top + dp(27), 15,
          accent, area.width() - dp(30));
      return;
    }
    round(canvas, area.left + dp(3), area.top + dp(12) + bob, area.right - dp(3),
        bottom + dp(5), dp(27), 0xffa9c6e8);
    for (float x = area.left + dp(21); x < area.right - dp(13); x += dp(29)) {
      circle(canvas, x, bottom - dp(4), dp(15), 0xffcfe5f8);
      circle(canvas, x, area.top + dp(15) + bob, dp(16), 0xffecf7ff);
    }
    round(canvas, area.left, area.top + dp(8) + bob, area.right, bottom - dp(3),
        dp(25), 0xffecf7ff);
    label(canvas, tier.title, area.left + dp(15), area.top + dp(27), 15, accent);
  }

  private void drawCell(Canvas canvas, Cell cell) {
    RectF area = cell.bounds;
    if (area.width() <= dp(18)) return;
    int save = canvas.save();
    float scaleY = cellScale(cell);
    if (scaleY != 1f) canvas.scale(1f / scaleY, scaleY, area.centerX(), area.centerY());
    canvas.clipRect(area.left, area.top, area.right, area.bottom);
    float x = area.left + dp(12);
    float y = area.top;
    labelPlate(canvas, cell.title, x, y + dp(18), 13, accent, area.width() - dp(25));
    drawIllustration(canvas, cell);
    float bottom = area.bottom;
    boolean hasDetails = cell.slot.job != null || sky && !cell.quality.isEmpty();
    round(canvas, area.left + dp(5), y + dp(93), area.right - dp(5),
        hasDetails ? bottom : y + dp(119), dp(10), 0xfafff4de);
    canvas.clipRect(x, area.top, area.right - dp(10), bottom);
    label(canvas, cell.name, x, y + dp(108), 14, INK);
    if (sky && cell.slot.job == null) {
      label(canvas, cell.quality, x, y + dp(130), 12, accent);
    }
    if (cell.slot.job != null) {
      label(canvas, cell.countdown, x, bottom - dp(22), 12, accent);
      label(canvas, cell.hydration, x, bottom - dp(10), 11, MUTED);
      float right = area.right - dp(12);
      round(canvas, x, bottom - dp(8), right, bottom - dp(5), dp(2),
          sky ? 0xffdee8f8 : 0xffe2eed7);
      if (cell.progress > 0) {
        round(canvas, x, bottom - dp(8), x + (right - x) * cell.progress, bottom - dp(5),
            dp(2), accent);
      }
    }
    canvas.restoreToCount(save);
  }

  private float cellScale(Cell cell) {
    return cell.popStarted == 0 ? 1f : squashScale((float) (frameTime - cell.popStarted) / POP_MS);
  }

  private float illustrationBase(Cell cell) {
    return cell.bounds.top + dp(73);
  }

  private float illustrationScale(Cell cell) {
    return Math.min(density, (cell.bounds.width() - dp(18)) / 130f);
  }

  private void drawIllustration(Canvas canvas, Cell cell) {
    RectF area = cell.bounds;
    int save = canvas.save();
    canvas.clipRect(area.left, area.top + dp(20), area.right, area.top + dp(94));
    canvas.translate(area.centerX(), illustrationBase(cell));
    float scale = illustrationScale(cell);
    canvas.scale(scale, scale);
    if (cell.slot.id == selectedId) drawSelectionGlow(canvas);
    int offset = cell.slot.id * 317;
    if (cell.crop) {
      if (sky) {
        Bitmap pot = pots[cell.potStyle];
        if (pot != null) drawSprite(canvas, pot, 0, 13, 58, 39);
        else drawPot(canvas, cell.potStyle);
      } else if (bed != null) {
        drawSprite(canvas, bed, 0, 15, 76, 44);
      } else {
        drawBed(canvas);
      }
      if (cell.slot.job != null) {
        canvas.translate(0, sky ? -14 : -3);
        drawPlant(canvas, cell, offset);
      }
    } else if ("animal".equals(cell.slot.kind)) {
      if (barn != null) drawSprite(canvas, barn, 0, 14, 74, 65);
      else drawCoop(canvas);
    } else {
      if (kitchen != null) drawSprite(canvas, kitchen, 0, 14, 74, 65);
      else drawKitchen(canvas, offset);
    }
    canvas.restoreToCount(save);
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
    canvas.translate(0, 12);
    canvas.scale(58, 11);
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
    float sway = wave(3200, offset);
    if (ripe && cell.watered) {
      int alpha = 104 + (int) (wave(1700, offset) * 65);
      stroke.setColor((alpha << 24) | 0x00e7a62a);
      stroke.setStrokeWidth(1.5f);
      canvas.drawOval(-36, -42, 36, 6, stroke);
    }
    int save = canvas.save();
    canvas.rotate(sway * (ripe ? 2f : 4f));
    if (ripe && cell.cropArt != null) {
      drawSprite(canvas, cell.cropArt, 0, 1, 45, sky ? 38 : 43);
    } else if (cell.stage == 0) {
      oval(canvas, -6, -5, 5, 0, 0xffd18a49);
      line(canvas, -3, -2, 2, -4, 1, 0xffffcf80);
    } else {
      int height = cell.stage == 1 ? 13 : ripe ? 31 : 24;
      line(canvas, 0, 0, 1, -height, 2.4f, 0xff337451);
      leaf(canvas, 0, -7, height * .7f, -146, 0xff438a56);
      leaf(canvas, 1, -12, height * .6f, -29, 0xff72ac5b);
      if (cell.stage >= 2) {
        leaf(canvas, 0, -height + 3, height * .55f, -116, 0xff4f9b5e);
        leaf(canvas, 1, -height + 1, height * .48f, -55, 0xff88bb60);
      }
      if (ripe) drawFruit(canvas, cell.slot.job.cropId);
      else if (sky && cell.stage == 2) drawBlossom(canvas, 1, -24);
    }
    canvas.restoreToCount(save);
    if (ripe) {
      float light = wave(2100, offset);
      sparkle(canvas, -27, -28, 3.4f + light, 0xffdea022);
      sparkle(canvas, 24, -37, 3.4f - light, 0xffffc44e);
    }
    if (cell.watered) drawWater(canvas, offset);
    if (cell.bug) drawBeetle(canvas, offset);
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

  private void drawWater(Canvas canvas, int offset) {
    for (int i = 0; i < 3; i++) {
      float fall = phase(1550, offset + i * 390);
      float x = i == 2 ? 31 : -31 + i * 9;
      int save = canvas.save();
      canvas.translate(x, -27 + 28 * fall);
      int alpha = (int) (215 * Math.sin(Math.PI * fall));
      fillPath(canvas, dropShape, (alpha << 24) | 0x003cabe9);
      circle(canvas, -1, 0, .85f, (alpha << 24) | 0x00e4faff);
      canvas.restoreToCount(save);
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
        + (-14 + beetleY(offset)) * scale) * scaleY;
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
    for (Particle particle : particles) {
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
    for (Reward reward : rewards) {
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

  private void labelPlate(Canvas canvas, String text, float x, float y, int size, int color,
      float maxWidth) {
    textPaint.setTextSize(dp(size));
    float right = x + Math.min(maxWidth, textPaint.measureText(text)) + dp(5);
    round(canvas, x - dp(5), y - dp(size + 2), right, y + dp(4), dp(8), 0xfafff4de);
    label(canvas, text, x, y, size, color);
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
        if (Math.abs(x - downX) > touchSlop || Math.abs(y - downY) > touchSlop) touched = null;
        return true;
      case MotionEvent.ACTION_UP:
        Cell cell = touched;
        touched = null;
        if (cell != null && cell.bounds.contains(x, y)) {
          if (touchedBug) listener.onBug(cell.slot);
          else listener.onSlot(cell.slot);
        }
        return true;
      case MotionEvent.ACTION_CANCEL:
        touched = null;
        return true;
      default:
        return super.onTouchEvent(event);
    }
  }
}

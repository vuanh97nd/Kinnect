package app.kinnect.live;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class GardenCanvasView extends View {
  interface Listener {
    void onSlot(GardenModels.Slot slot);
    void onChooseSlot();
    void onTick();
  }

  private static final int FARM_ACCENT = 0xff32644a;
  private static final int SKY_ACCENT = 0xff544487;
  private static final int WHITE = 0xfffcfdfd;
  private static final int MUTED = 0xff53596b;
  private static final int COLUMNS = 2;
  private final float density;
  private final int touchSlop;
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF shape = new RectF();
  private final List<Cell> cells = new ArrayList<>();
  private final List<Tier> tiers = new ArrayList<>();
  private final GardenModels.ServerClock clock;
  private final Listener listener;
  private final Runnable ticker = this::tick;
  private GardenModels.Snapshot current;
  private float downX, downY;
  private Cell touched;
  private int rows, selectedId, accent = FARM_ACCENT;
  private boolean sky, active, attached, hasTimers;

  private static final class Cell {
    final GardenModels.Slot slot;
    final RectF bounds = new RectF();
    final String title, name, quality, effect, hydration;
    String countdown = "";
    float progress;
    long lastSeconds = -1;
    int effectEnd, effectNext;

    Cell(GardenModels.Slot slot, boolean sky) {
      this.slot = slot;
      title = slot.label(sky);
      name = slot.displayName();
      quality = slot.pot == null ? "" : slot.pot.qualityLabel;
      effect = slot.pot == null ? "" : slot.pot.effectLabel;
      hydration = slot.job == null || !slot.isCrop() ? ""
          : (sky && slot.job.hasBug ? "Có bọ · " : "")
              + (slot.job.wateredAtMs == null ? "Cần tưới" : "Đã tưới");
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
    density = getResources().getDisplayMetrics().density;
    touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    paint.setTypeface(Typeface.DEFAULT_BOLD);
    setFocusable(true);
    setOnClickListener(view -> listener.onChooseSlot());
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
  }

  void show(GardenModels.Snapshot snapshot, int selectedId) {
    this.selectedId = selectedId;
    if (snapshot == current) {
      invalidate();
      return;
    }
    current = snapshot;
    sky = snapshot != null && GardenModels.SKY.equals(snapshot.gameId);
    accent = sky ? SKY_ACCENT : FARM_ACCENT;
    cells.clear();
    tiers.clear();
    rows = 0;
    hasTimers = false;
    if (snapshot == null) {
      setContentDescription(null);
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
    setContentDescription(GardenModels.title(snapshot.gameId) + ", " + cells.size()
        + (sky ? " chậu. Mở danh sách chậu." : " ô. Mở danh sách ô."));
    layoutBoard(getWidth());
    requestLayout();
    tick();
  }

  private void addCell(GardenModels.Slot slot) {
    cells.add(new Cell(slot, sky));
    hasTimers |= slot.job != null;
  }

  void select(int id) {
    selectedId = id;
    invalidate();
  }

  void setActive(boolean active) {
    this.active = active;
    if (active && attached) tick();
    else removeCallbacks(ticker);
  }

  @Override protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    attached = true;
    if (active) tick();
  }

  @Override protected void onDetachedFromWindow() {
    attached = false;
    touched = null;
    removeCallbacks(ticker);
    super.onDetachedFromWindow();
  }

  private void tick() {
    removeCallbacks(ticker);
    long now = clock.nowMs();
    boolean counting = false;
    for (int i = 0; i < cells.size() && hasTimers; i++) {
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
    }
    invalidate();
    if (active && attached) {
      listener.onTick();
      if (counting) postDelayed(ticker, 250);
    }
  }

  static String timeLabel(long seconds) {
    long minutes = seconds / 60;
    long part = seconds % 60;
    return minutes + (part < 10 ? ":0" : ":") + part;
  }

  private static int rowCount(int count) {
    return (count + COLUMNS - 1) / COLUMNS;
  }

  private float dp(float value) {
    return density * value;
  }

  private float rowHeight() {
    return dp(sky ? 164 : 132);
  }

  @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
    int height = (int) (dp(12 + 48 * tiers.size()) + rowHeight() * Math.max(1, rows));
    setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize(height, heightMeasureSpec));
  }

  @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
    layoutBoard(w);
  }

  private void layoutBoard(int width) {
    float y = dp(8);
    if (!sky) {
      placeCells(width, y, 0, cells.size());
      return;
    }
    for (int i = 0; i < tiers.size(); i++) {
      Tier tier = tiers.get(i);
      float top = y + tier.row * rowHeight() + dp(48 * i);
      tier.bounds.set(0, top, width, top + dp(40) + rowCount(tier.count) * rowHeight());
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
      if (sky && !cell.effect.isEmpty()) wrapEffect(cell, cellWidth - dp(22));
    }
  }

  @Override protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    canvas.drawColor(sky ? 0xffe4eeff : 0xffe5efd9);
    for (int i = 0; i < tiers.size(); i++) {
      Tier tier = tiers.get(i);
      paint.setColor(0xfff1f0ff);
      canvas.drawRoundRect(tier.bounds, dp(22), dp(22), paint);
      paint.setColor(WHITE);
      float cloudX = tier.bounds.right - dp(38);
      float cloudY = tier.bounds.top + dp(22);
      canvas.drawCircle(cloudX - dp(10), cloudY, dp(9), paint);
      canvas.drawCircle(cloudX, cloudY - dp(6), dp(12), paint);
      canvas.drawCircle(cloudX + dp(12), cloudY, dp(9), paint);
      label(canvas, tier.title, dp(14), tier.bounds.top + dp(26), 15, accent);
    }
    if (cells.isEmpty()) label(canvas, "Chưa có chỗ trồng", dp(14), dp(34), 15, accent);
    for (int i = 0; i < cells.size(); i++) drawCell(canvas, cells.get(i));
  }

  private void drawCell(Canvas canvas, Cell cell) {
    RectF area = cell.bounds;
    paint.setColor(cell.slot.id == selectedId ? accent : WHITE);
    canvas.drawRoundRect(area, dp(14), dp(14), paint);
    shape.set(area);
    shape.inset(dp(2), dp(2));
    paint.setColor(WHITE);
    canvas.drawRoundRect(shape, dp(12), dp(12), paint);

    int save = canvas.save();
    canvas.clipRect(area.left + dp(9), area.top, area.right - dp(8), area.bottom);
    float x = area.left + dp(12);
    float y = area.top;
    label(canvas, cell.title, x, y + dp(23), 13, accent);
    label(canvas, cell.name, x, y + dp(45), 14, 0xff1e2932);
    drawIcon(canvas, cell.slot, area.right - dp(21), y + dp(20));
    if (sky) {
      label(canvas, cell.quality, x, y + dp(65), 12, accent);
      drawEffect(canvas, cell, x, y + dp(81));
    }
    if (cell.slot.job != null) {
      float bottom = area.bottom;
      label(canvas, cell.countdown, x, bottom - dp(39), 13, accent);
      label(canvas, cell.hydration, x, bottom - dp(23), 11, MUTED);
      paint.setColor(sky ? 0xffe5def6 : 0xffdfebd7);
      float right = area.right - dp(12);
      shape.set(x, bottom - dp(13), right, bottom - dp(8));
      canvas.drawRoundRect(shape, dp(3), dp(3), paint);
      paint.setColor(accent);
      shape.right = x + (right - x) * cell.progress;
      canvas.drawRoundRect(shape, dp(3), dp(3), paint);
    }
    canvas.restoreToCount(save);
  }

  private void wrapEffect(Cell cell, float width) {
    paint.setTextSize(dp(11));
    String effect = cell.effect;
    int end = paint.breakText(effect, true, Math.max(0, width), null);
    if (end < effect.length()) {
      int space = effect.lastIndexOf(' ', end);
      if (space > 0) end = space;
    }
    cell.effectEnd = end;
    cell.effectNext = end < effect.length() && effect.charAt(end) == ' ' ? end + 1 : end;
  }

  private void drawEffect(Canvas canvas, Cell cell, float x, float y) {
    if (cell.effect.isEmpty()) return;
    paint.setColor(MUTED);
    paint.setTextSize(dp(11));
    canvas.drawText(cell.effect, 0, cell.effectEnd, x, y, paint);
    if (cell.effectNext < cell.effect.length()) {
      canvas.drawText(cell.effect, cell.effectNext, cell.effect.length(), x, y + dp(13), paint);
    }
  }

  private void drawIcon(Canvas canvas, GardenModels.Slot slot, float x, float y) {
    paint.setColor(sky ? 0xff9c87ca : slot.isCrop() ? 0xffa67a58 : 0xffe4b069);
    shape.set(x - dp(8), y, x + dp(8), y + dp(9));
    canvas.drawRoundRect(shape, dp(3), dp(3), paint);
    if (slot.isCrop() && slot.job != null) {
      paint.setColor(0xff438956);
      shape.set(x - dp(7), y - dp(8), x + dp(1), y);
      canvas.drawOval(shape, paint);
      shape.offset(dp(6), -dp(2));
      canvas.drawOval(shape, paint);
    }
  }

  private void label(Canvas canvas, String text, float x, float y, int size, int color) {
    paint.setColor(color);
    paint.setTextSize(dp(size));
    canvas.drawText(text, x, y, paint);
  }

  @Override public boolean onTouchEvent(MotionEvent event) {
    float x = event.getX();
    float y = event.getY();
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        downX = x;
        downY = y;
        touched = null;
        for (int i = 0; i < cells.size(); i++) {
          Cell cell = cells.get(i);
          if (cell.bounds.contains(x, y)) {
            touched = cell;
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
        if (cell != null && cell.bounds.contains(x, y)) listener.onSlot(cell.slot);
        return true;
      case MotionEvent.ACTION_CANCEL:
        touched = null;
        return true;
      default:
        return super.onTouchEvent(event);
    }
  }
}

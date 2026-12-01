package app.kinnect.live;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;
import java.util.Random;

/**
 * Native Canvas board, step-by-step pebble sowing animation, and AI for Vietnamese Ô Ăn Quan.
 * Supports both vs Bot and 2-player local Pass & Play modes.
 */
final class OAnQuanBoardView extends View implements GameActivity.LocalTwoPlayerBoard {
  private static final int QUAN_VALUE = 10;
  private static final int[] PEBBLE_COLORS = {
    0xff38bdf8, 0xfffbbf24, 0xff34d399, 0xfffb7185, 0xffa78bfa, 0xfffde68a
  };

  // Ring indices 0..11:
  // 0..4: Bottom row (P1 left->right), 5: Right Quan,
  // 6..10: Top row (P2/Bot right->left), 11: Left Quan
  private final int[] small = new int[12];
  private final boolean[] bigQuan = new boolean[12]; // only [5] and [11] can be true
  private final int[] score = new int[2];
  private final int[] debt = new int[2];

  private final TextView info;
  private final GameSoundFx soundFx;
  private final boolean dark;
  private final boolean motion;
  private final float density;
  private final Random random = new Random();
  private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF boardRect = new RectF();
  private final RectF tmpRect = new RectF();
  private final RectF[] cellRects = new RectF[12];
  private final RectF leftDirRect = new RectF();
  private final RectF rightDirRect = new RectF();

  private boolean twoPlayer = false;
  private int turn = 0; // 0 = P1 (bottom), 1 = P2 / Bot (top)
  private int selectedIdx = -1;
  private boolean animatingSow = false;
  private int animIdx = -1;
  private int animDir = 1;
  private int handCount = 0;
  private boolean over = false;
  private float downX, downY;

  private final Runnable sowTick = this::stepSowAnimation;
  private final Runnable botTask = this::runBotMove;

  OAnQuanBoardView(Context ctx, TextView info, GameSoundFx soundFx) {
    super(ctx);
    this.info = info;
    this.soundFx = soundFx;
    this.dark = WebTheme.isDark(ctx);
    this.motion = UiMotion.enabled(ctx);
    this.density = ctx.getResources().getDisplayMetrics().density;
    for (int i = 0; i < 12; i++) cellRects[i] = new RectF();
    stroke.setStyle(Paint.Style.STROKE);
    stroke.setStrokeCap(Paint.Cap.ROUND);
    fill.setTextAlign(Paint.Align.CENTER);
    fill.setTypeface(Typeface.DEFAULT_BOLD);
    reset();
  }

  @Override
  public void setTwoPlayer(boolean twoPlayer) {
    if (this.twoPlayer != twoPlayer) {
      this.twoPlayer = twoPlayer;
      reset();
    }
  }

  @Override
  public void reset() {
    removeCallbacks(sowTick);
    removeCallbacks(botTask);
    for (int i = 0; i < 12; i++) {
      boolean isQuan = (i == 5 || i == 11);
      small[i] = isQuan ? 0 : 5;
      bigQuan[i] = isQuan;
    }
    score[0] = 0;
    score[1] = 0;
    debt[0] = 0;
    debt[1] = 0;
    turn = 0;
    selectedIdx = -1;
    animatingSow = false;
    animIdx = -1;
    handCount = 0;
    over = false;
    updateStatus();
    invalidate();
  }

  private static boolean isQuanIdx(int idx) {
    return idx == 5 || idx == 11;
  }

  private static int pitValue(int[] sm, boolean[] bq, int idx) {
    return sm[idx] + (bq[idx] ? QUAN_VALUE : 0);
  }

  private static boolean sideEmpty(int[] sm, int player) {
    int start = player == 0 ? 0 : 6;
    for (int i = 0; i < 5; i++) if (sm[start + i] > 0) return false;
    return true;
  }

  private static boolean gameFinished(int[] sm, boolean[] bq) {
    return pitValue(sm, bq, 5) == 0 && pitValue(sm, bq, 11) == 0;
  }

  private static void refillIfNeeded(int[] sm, int[] sc, int[] dt, int player) {
    if (!sideEmpty(sm, player)) return;
    int start = player == 0 ? 0 : 6;
    if (sc[player] >= 5) {
      sc[player] -= 5;
    } else {
      int needed = 5 - sc[player];
      sc[player] = 0;
      dt[player] += needed;
    }
    for (int i = 0; i < 5; i++) sm[start + i] = 1;
  }

  private static int simulateMove(int[] sm, boolean[] bq, int startIdx, int dir) {
    int hand = sm[startIdx];
    sm[startIdx] = 0;
    int cur = startIdx;
    int gained = 0;
    int guard = 0;
    while (guard++ < 300) {
      while (hand > 0) {
        cur = (cur + dir + 12) % 12;
        sm[cur]++;
        hand--;
      }
      int next = (cur + dir + 12) % 12;
      if (!isQuanIdx(next) && sm[next] > 0) {
        hand = sm[next];
        sm[next] = 0;
        cur = next;
        continue;
      }
      while (pitValue(sm, bq, next) == 0) {
        int after = (next + dir + 12) % 12;
        int val = pitValue(sm, bq, after);
        if (val <= 0) break;
        gained += val;
        sm[after] = 0;
        bq[after] = false;
        cur = after;
        next = (cur + dir + 12) % 12;
      }
      break;
    }
    return gained;
  }

  private void startMove(int idx, int dir) {
    if (over || animatingSow || small[idx] <= 0) return;
    selectedIdx = -1;
    animDir = dir;
    animIdx = idx;
    handCount = small[idx];
    small[idx] = 0;
    animatingSow = true;
    if (soundFx != null) soundFx.pebbleSow();
    updateStatus();
    invalidate();
    if (motion) postDelayed(sowTick, 120L);
    else {
      while (animatingSow) stepSowAnimation();
    }
  }

  private void stepSowAnimation() {
    if (!animatingSow) return;
    if (handCount > 0) {
      animIdx = (animIdx + animDir + 12) % 12;
      small[animIdx]++;
      handCount--;
      if (soundFx != null) soundFx.pebbleSow();
      invalidate();
      if (motion) {
        postDelayed(sowTick, 115L);
        return;
      }
      if (handCount > 0)
        return;
    }

    int next = (animIdx + animDir + 12) % 12;
    if (!isQuanIdx(next) && small[next] > 0) {
      handCount = small[next];
      small[next] = 0;
      animIdx = next;
      if (soundFx != null) soundFx.pebbleSow();
      invalidate();
      if (motion) {
        postDelayed(sowTick, 160L);
        return;
      }
    }

    int totalCaptured = 0;
    int cur = animIdx;
    int checkNext = (cur + animDir + 12) % 12;
    while (pitValue(small, bigQuan, checkNext) == 0) {
      int after = (checkNext + animDir + 12) % 12;
      int val = pitValue(small, bigQuan, after);
      if (val <= 0) break;
      totalCaptured += val;
      small[after] = 0;
      bigQuan[after] = false;
      cur = after;
      checkNext = (cur + animDir + 12) % 12;
    }

    score[turn] += totalCaptured;
    if (totalCaptured > 0 && soundFx != null) soundFx.pebbleCapture();

    animatingSow = false;
    animIdx = -1;
    finishTurn();
  }

  private void finishTurn() {
    if (gameFinished(small, bigQuan)) {
      for (int i = 0; i < 5; i++) {
        score[0] += small[i];
        small[i] = 0;
        score[1] += small[6 + i];
        small[6 + i] = 0;
      }
      score[0] = Math.max(0, score[0] - debt[0]);
      score[1] = Math.max(0, score[1] - debt[1]);
      over = true;
      if (soundFx != null) {
        if (score[0] > score[1]) soundFx.win();
        else if (score[1] > score[0] && !twoPlayer) soundFx.lose();
        else if (score[1] > score[0]) soundFx.win();
      }
    } else {
      turn = 1 - turn;
      refillIfNeeded(small, score, debt, turn);
    }
    updateStatus();
    invalidate();
    if (!over && !twoPlayer && turn == 1) {
      postDelayed(botTask, 520L);
    }
  }

  private void runBotMove() {
    if (over || animatingSow || twoPlayer || turn != 1 || !isAttachedToWindow()) return;
    int bestIdx = -1, bestDir = 1;
    double bestScore = Double.NEGATIVE_INFINITY;
    for (int idx = 6; idx <= 10; idx++) {
      if (small[idx] <= 0) continue;
      for (int dir : new int[] { 1, -1 }) {
        int[] simSm = small.clone();
        boolean[] simBq = bigQuan.clone();
        int gain = simulateMove(simSm, simBq, idx, dir);
        double eval = gain * 10.0;
        if (gameFinished(simSm, simBq)) {
          int remBot = 0, remP1 = 0;
          for (int i = 0; i < 5; i++) {
            remP1 += simSm[i];
            remBot += simSm[6 + i];
          }
          eval += (score[1] + gain + remBot - (score[0] + remP1)) * 50.0;
        } else {
          int[] dummySc = score.clone(), dummyDt = debt.clone();
          refillIfNeeded(simSm, dummySc, dummyDt, 0);
          int maxOpp = 0;
          for (int pIdx = 0; pIdx <= 4; pIdx++) {
            if (simSm[pIdx] <= 0) continue;
            for (int pDir : new int[] { 1, -1 }) {
              int oppGain = simulateMove(simSm.clone(), simBq.clone(), pIdx, pDir);
              if (oppGain > maxOpp) maxOpp = oppGain;
            }
          }
          eval -= maxOpp * 6.5;
        }
        eval += random.nextDouble() * 1.5;
        if (eval > bestScore) {
          bestScore = eval;
          bestIdx = idx;
          bestDir = dir;
        }
      }
    }
    if (bestIdx >= 0) startMove(bestIdx, bestDir);
  }

  private void updateStatus() {
    String tail = "  ·  " + score[0] + " - " + score[1];
    if (over) {
      String res;
      if (score[0] == score[1]) res = GameActivity.gameText("Hòa!", "Draw!");
      else if (twoPlayer) res = score[0] > score[1]
          ? GameActivity.gameText("Bên dưới thắng!", "Bottom wins!")
          : GameActivity.gameText("Bên trên thắng!", "Top wins!");
      else res = score[0] > score[1] ? I18n.t("Bạn thắng!") : I18n.t("Bot thắng!");
      info.setText(res + tail);
      return;
    }
    if (animatingSow) {
      info.setText(GameActivity.gameText("Đang rải quân… (trên tay: ", "Sowing… (hand: ") + handCount + ")" + tail);
      return;
    }
    if (selectedIdx >= 0) {
      info.setText(GameActivity.gameText("Chọn chiều ← hoặc → để rải", "Tap ← or → to sow") + tail);
      return;
    }
    if (twoPlayer) {
      info.setText((turn == 0 ? GameActivity.gameText("Lượt hàng dưới", "Bottom's turn")
          : GameActivity.gameText("Lượt hàng trên", "Top's turn")) + tail);
    } else {
      info.setText((turn == 0 ? GameActivity.gameText("Lượt bạn · Chạm ô có quân", "Your turn · Tap a pit")
          : I18n.t("Bot đang nghĩ…")) + tail);
    }
  }

  private void computeGeometry() {
    float w = getWidth(), h = getHeight();
    float bw = w * 0.94f;
    float bh = Math.min(h * 0.72f, bw * 0.56f);
    float left = (w - bw) / 2f;
    float top = (h - bh) / 2f;
    boardRect.set(left, top, left + bw, top + bh);

    float pad = bw * 0.03f;
    float innerL = left + pad, innerT = top + pad, innerR = left + bw - pad, innerB = top + bh - pad;
    float quanW = (innerR - innerL) * 0.16f;
    float midL = innerL + quanW, midR = innerR - quanW;
    float cellW = (midR - midL) / 5f;
    float rowH = (innerB - innerT) / 2f;

    cellRects[11].set(innerL, innerT, midL, innerB);
    cellRects[5].set(midR, innerT, innerR, innerB);
    for (int c = 0; c < 5; c++) {
      cellRects[c].set(midL + c * cellW, innerT + rowH, midL + (c + 1) * cellW, innerB);
      cellRects[10 - c].set(midL + c * cellW, innerT, midL + (c + 1) * cellW, innerT + rowH);
    }
  }

  @Override
  public boolean onTouchEvent(MotionEvent e) {
    if (over || animatingSow || (!twoPlayer && turn != 0)) return true;
    computeGeometry();

    if (e.getAction() == MotionEvent.ACTION_DOWN) {
      downX = e.getX();
      downY = e.getY();
      return true;
    }
    if (e.getAction() != MotionEvent.ACTION_UP) return true;

    float x = e.getX(), y = e.getY();
    if (selectedIdx >= 0) {
      if (leftDirRect.contains(x, y)) {
        // Bottom row visual Left is -1; Top row visual Left is +1
        startMove(selectedIdx, selectedIdx <= 4 ? -1 : 1);
        return true;
      }
      if (rightDirRect.contains(x, y)) {
        startMove(selectedIdx, selectedIdx <= 4 ? 1 : -1);
        return true;
      }
    }

    int start = turn == 0 ? 0 : 6;
    for (int i = 0; i < 5; i++) {
      int idx = start + i;
      if (cellRects[idx].contains(x, y) && small[idx] > 0) {
        float dx = x - downX;
        if (Math.abs(dx) > 22f * density && cellRects[idx].contains(downX, downY)) {
          boolean swipeRight = dx > 0;
          startMove(idx, idx <= 4 ? (swipeRight ? 1 : -1) : (swipeRight ? -1 : 1));
          return true;
        }
        selectedIdx = (selectedIdx == idx) ? -1 : idx;
        updateStatus();
        invalidate();
        return true;
      }
    }
    if (selectedIdx >= 0) {
      selectedIdx = -1;
      updateStatus();
      invalidate();
    }
    return true;
  }

  @Override
  protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    if (!over && !animatingSow && !twoPlayer && turn == 1) postDelayed(botTask, 520L);
  }

  @Override
  protected void onDetachedFromWindow() {
    removeCallbacks(sowTick);
    removeCallbacks(botTask);
    super.onDetachedFromWindow();
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    if (getWidth() <= 0 || getHeight() <= 0) return;
    computeGeometry();

    float outerR = boardRect.height() * 0.44f;
    GameArtPrimitives.drawWoodBoardFrame(canvas, boardRect, outerR, dark);

    // Subtle divider lines inside board
    float pad = boardRect.width() * 0.03f;
    float midL = cellRects[0].left, midR = cellRects[4].right;
    float top = boardRect.top + pad, bot = boardRect.bottom - pad, midY = (top + bot) / 2f;
    stroke.setStrokeWidth(Math.max(2f, boardRect.width() * 0.005f));
    stroke.setColor(dark ? 0x9994a3b8 : 0xaa613919);
    canvas.drawLine(midL, top + 4f * density, midL, bot - 4f * density, stroke);
    canvas.drawLine(midR, top + 4f * density, midR, bot - 4f * density, stroke);
    canvas.drawLine(midL, midY, midR, midY, stroke);
    for (int c = 1; c < 5; c++) {
      float vx = cellRects[c].left;
      canvas.drawLine(vx, top + 2f * density, vx, bot - 2f * density, stroke);
    }

    // Draw all 12 pits
    for (int idx = 0; idx < 12; idx++) {
      RectF cr = cellRects[idx];
      boolean isQuan = isQuanIdx(idx);
      float inset = Math.min(cr.width(), cr.height()) * 0.09f;
      tmpRect.set(cr.left + inset, cr.top + inset, cr.right - inset, cr.bottom - inset);
      float rad = isQuan ? Math.min(tmpRect.width(), tmpRect.height()) * 0.45f : 12f * density;

      fill.setShader(null);
      if (idx == animIdx) {
        fill.setColor(0x55f59e0b);
      } else if (idx == selectedIdx) {
        fill.setColor(0x4410b981);
      } else {
        fill.setColor(dark ? 0x330f172a : 0x263f220d);
      }
      canvas.drawRoundRect(tmpRect, rad, rad, fill);

      if (idx == selectedIdx || idx == animIdx) {
        stroke.setColor(idx == animIdx ? 0xfffbbf24 : 0xff10b981);
        stroke.setStrokeWidth(2.4f * density);
        canvas.drawRoundRect(tmpRect, rad, rad, stroke);
      }

      // Draw pebbles visually inside pit
      float cx = cr.centerX(), cy = cr.centerY();
      if (bigQuan[idx]) {
        float qr = Math.min(cr.width(), cr.height()) * 0.24f;
        fill.setShader(new LinearGradient(cx - qr, cy - qr, cx + qr, cy + qr,
            0xfffde68a, 0xffd97706, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, qr, fill);
        fill.setShader(null);
        stroke.setColor(0x9978350f);
        stroke.setStrokeWidth(1.5f * density);
        canvas.drawCircle(cx, cy, qr, stroke);
      }

      int visPebbles = Math.min(small[idx], isQuan ? 6 : 8);
      float pr = Math.min(cr.width(), cr.height()) * 0.085f;
      for (int k = 0; k < visPebbles; k++) {
        double ang = (k * 2.0 * Math.PI) / Math.max(visPebbles, 1) + idx * 0.7;
        float dist = visPebbles == 1 && !bigQuan[idx] ? 0f
            : Math.min(cr.width(), cr.height()) * (bigQuan[idx] ? 0.30f : 0.21f);
        float px = cx + (float) (Math.cos(ang) * dist);
        float py = cy + (float) (Math.sin(ang) * dist) - (isQuan ? 0f : 3f * density);
        fill.setColor(PEBBLE_COLORS[(idx * 3 + k) % PEBBLE_COLORS.length]);
        canvas.drawCircle(px, py, pr, fill);
      }

      // Numeric count badge
      int totalVal = pitValue(small, bigQuan, idx);
      fill.setColor(dark ? 0xfff8fafc : 0xff2b1608);
      fill.setTextSize(12.5f * density);
      float badgeY = isQuan ? (cr.bottom - inset - 8f * density) : (cr.bottom - inset - 5f * density);
      canvas.drawText(String.valueOf(totalVal), cx, badgeY, fill);
    }

    // Score labels top & bottom
    fill.setTextSize(13f * density);
    fill.setColor(dark ? 0xffcbd5e1 : 0xff3f2410);
    String topName = twoPlayer ? GameActivity.gameText("Hàng trên: ", "Top: ") : GameActivity.gameText("Bot: ", "Bot: ");
    String botName = twoPlayer ? GameActivity.gameText("Hàng dưới: ", "Bottom: ") : GameActivity.gameText("Bạn: ", "You: ");
    canvas.drawText(topName + score[1] + GameActivity.gameText(" điểm", " pts"),
        boardRect.centerX(), boardRect.top - 10f * density, fill);
    canvas.drawText(botName + score[0] + GameActivity.gameText(" điểm", " pts"),
        boardRect.centerX(), boardRect.bottom + 20f * density, fill);

    // Direction picker pills for selected pit
    if (selectedIdx >= 0 && !animatingSow) {
      RectF sr = cellRects[selectedIdx];
      float btnW = Math.max(46f * density, sr.width() * 0.72f);
      float btnH = 38f * density;
      float gap = 10f * density;
      float midX = Math.max(btnW + gap, Math.min(getWidth() - btnW - gap, sr.centerX()));
      float btnY = selectedIdx <= 4 ? (sr.top - btnH - 8f * density) : (sr.bottom + 8f * density);
      leftDirRect.set(midX - btnW - gap * 0.5f, btnY, midX - gap * 0.5f, btnY + btnH);
      rightDirRect.set(midX + gap * 0.5f, btnY, midX + btnW + gap * 0.5f, btnY + btnH);

      drawDirPill(canvas, leftDirRect, "←");
      drawDirPill(canvas, rightDirRect, "→");
    } else {
      leftDirRect.setEmpty();
      rightDirRect.setEmpty();
    }
  }

  private void drawDirPill(Canvas canvas, RectF rect, String arrow) {
    fill.setShader(null);
    fill.setColor(0xff0d9488);
    canvas.drawRoundRect(rect, 19f * density, 19f * density, fill);
    stroke.setColor(0x99ffffff);
    stroke.setStrokeWidth(1.5f * density);
    canvas.drawRoundRect(rect, 19f * density, 19f * density, stroke);
    fill.setColor(0xffffffff);
    fill.setTextSize(17f * density);
    canvas.drawText(arrow, rect.centerX(), rect.centerY() - (fill.ascent() + fill.descent()) / 2f, fill);
  }
}

package app.kinnect.live;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;
import java.util.Random;

/**
 * Native Canvas 37-cell Hexxagon / Hex Territory board with clone (dist 1), jump (dist 2),
 * infection capture, Bot AI, and 2-player local Pass & Play modes.
 */
final class HexTerritoryBoardView extends View implements GameActivity.LocalTwoPlayerBoard {
  private static final int RADIUS = 3;
  private static final int CELL_COUNT = 37;
  private static final int[][] HEX_DIRS = { { 1, 0 }, { 1, -1 }, { 0, -1 }, { -1, 0 }, { -1, 1 }, { 0, 1 } };

  private final int[] qs = new int[CELL_COUNT];
  private final int[] rs = new int[CELL_COUNT];
  private final int[] board = new int[CELL_COUNT]; // 0=empty, 1=P1 (Cyan), 2=P2/Bot (Rose)
  private final long[] flipAnimAt = new long[CELL_COUNT];
  private final float[] cxCache = new float[CELL_COUNT];
  private final float[] cyCache = new float[CELL_COUNT];

  private final TextView info;
  private final GameSoundFx soundFx;
  private final boolean dark;
  private final boolean motion;
  private final float density;
  private final Random random = new Random();
  private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path hexPath = new Path();
  private final Runnable botTask = this::runBotMove;

  private boolean twoPlayer = false;
  private int turn = 1;
  private int selIdx = -1;
  private int lastToIdx = -1;
  private boolean over = false;
  private int winner = 0;

  HexTerritoryBoardView(Context ctx, TextView info, GameSoundFx soundFx) {
    super(ctx);
    this.info = info;
    this.soundFx = soundFx;
    this.dark = WebTheme.isDark(ctx);
    this.motion = UiMotion.enabled(ctx);
    this.density = ctx.getResources().getDisplayMetrics().density;
    stroke.setStyle(Paint.Style.STROKE);
    stroke.setStrokeCap(Paint.Cap.ROUND);
    stroke.setStrokeJoin(Paint.Join.ROUND);
    fill.setTextAlign(Paint.Align.CENTER);
    fill.setTypeface(Typeface.DEFAULT_BOLD);

    int idx = 0;
    for (int q = -RADIUS; q <= RADIUS; q++) {
      int r1 = Math.max(-RADIUS, -q - RADIUS);
      int r2 = Math.min(RADIUS, -q + RADIUS);
      for (int r = r1; r <= r2; r++) {
        qs[idx] = q;
        rs[idx] = r;
        idx++;
      }
    }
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
    removeCallbacks(botTask);
    for (int i = 0; i < CELL_COUNT; i++) {
      board[i] = 0;
      flipAnimAt[i] = 0L;
    }
    setCell(0, 3, 1);
    setCell(-3, 0, 1);
    setCell(3, -3, 1);
    setCell(0, -3, 2);
    setCell(3, 0, 2);
    setCell(-3, 3, 2);

    turn = 1;
    selIdx = -1;
    lastToIdx = -1;
    over = false;
    winner = 0;
    updateStatus();
    invalidate();
  }

  private int indexOf(int q, int r) {
    for (int i = 0; i < CELL_COUNT; i++) {
      if (qs[i] == q && rs[i] == r) return i;
    }
    return -1;
  }

  private void setCell(int q, int r, int val) {
    int idx = indexOf(q, r);
    if (idx >= 0) board[idx] = val;
  }

  private int hexDist(int i, int j) {
    int dq = qs[i] - qs[j];
    int dr = rs[i] - rs[j];
    int ds = (-qs[i] - rs[i]) - (-qs[j] - rs[j]);
    return (Math.abs(dq) + Math.abs(dr) + Math.abs(ds)) / 2;
  }

  private boolean hasAnyMove(int[] state, int who) {
    for (int i = 0; i < CELL_COUNT; i++) {
      if (state[i] != who) continue;
      for (int j = 0; j < CELL_COUNT; j++) {
        if (state[j] != 0) continue;
        int d = hexDist(i, j);
        if (d == 1 || d == 2) return true;
      }
    }
    return false;
  }

  private int applyHexMove(int[] state, int src, int dst, int who, long animTime) {
    int d = hexDist(src, dst);
    if (d == 2) state[src] = 0;
    state[dst] = who;
    int opp = 3 - who;
    int converted = 0;
    for (int[] dir : HEX_DIRS) {
      int nb = indexOf(qs[dst] + dir[0], rs[dst] + dir[1]);
      if (nb >= 0 && state[nb] == opp) {
        state[nb] = who;
        if (animTime > 0L) flipAnimAt[nb] = animTime;
        converted++;
      }
    }
    return converted;
  }

  private int countPlayer(int[] state, int who) {
    int cnt = 0;
    for (int v : state) if (v == who) cnt++;
    return cnt;
  }

  private void executeMove(int src, int dst) {
    int d = hexDist(src, dst);
    if (d != 1 && d != 2) return;
    long now = SystemClock.uptimeMillis();
    flipAnimAt[dst] = now;
    int converted = applyHexMove(board, src, dst, turn, now);
    selIdx = -1;
    lastToIdx = dst;

    if (soundFx != null) {
      if (converted > 0) soundFx.hexCapture();
      else if (d == 2) soundFx.hexJump();
      else soundFx.stone();
    }

    int opp = 3 - turn;
    if (!hasAnyMove(board, opp)) {
      // Standard Hexxagon rule: active side fills remaining empty cells when opponent is trapped
      if (hasAnyMove(board, turn)) {
        for (int i = 0; i < CELL_COUNT; i++) {
          if (board[i] == 0) {
            board[i] = turn;
            flipAnimAt[i] = now;
          }
        }
      }
      finishMatch();
    } else if (countPlayer(board, 0) == 0) {
      finishMatch();
    } else {
      turn = opp;
    }

    updateStatus();
    invalidate();
    if (!over && !twoPlayer && turn == 2) {
      postDelayed(botTask, 450L);
    }
  }

  private void finishMatch() {
    over = true;
    int p1 = countPlayer(board, 1);
    int p2 = countPlayer(board, 2);
    winner = p1 > p2 ? 1 : (p2 > p1 ? 2 : 0);
    if (soundFx != null) {
      if (winner == 1 || (twoPlayer && winner == 2)) soundFx.win();
      else if (winner == 2) soundFx.lose();
    }
  }

  private void runBotMove() {
    if (over || twoPlayer || turn != 2 || !isAttachedToWindow()) return;
    int bestSrc = -1, bestDst = -1;
    int bestScore = Integer.MIN_VALUE;

    for (int src = 0; src < CELL_COUNT; src++) {
      if (board[src] != 2) continue;
      for (int dst = 0; dst < CELL_COUNT; dst++) {
        if (board[dst] != 0) continue;
        int d = hexDist(src, dst);
        if (d != 1 && d != 2) continue;
        int[] sim = board.clone();
        int converted = applyHexMove(sim, src, dst, 2, 0L);
        int gain = (d == 1 ? 1 : 0) + converted * 2;
        int score = gain * 100;
        if (!hasAnyMove(sim, 1)) {
          score += 5000;
        } else {
          // Light 1-ply counter check
          int maxOppSwing = 0;
          for (int os = 0; os < CELL_COUNT; os++) {
            if (sim[os] != 1) continue;
            for (int od = 0; od < CELL_COUNT; od++) {
              if (sim[od] != 0) continue;
              int odist = hexDist(os, od);
              if (odist != 1 && odist != 2) continue;
              int oppConv = 0;
              for (int[] dir : HEX_DIRS) {
                int nb = indexOf(qs[od] + dir[0], rs[od] + dir[1]);
                if (nb >= 0 && sim[nb] == 2) oppConv++;
              }
              int swing = (odist == 1 ? 1 : 0) + oppConv * 2;
              if (swing > maxOppSwing) maxOppSwing = swing;
            }
          }
          score -= maxOppSwing * 75;
        }
        int centerDist = (Math.abs(qs[dst]) + Math.abs(rs[dst]) + Math.abs(qs[dst] + rs[dst])) / 2;
        score += (RADIUS - centerDist) * 8 + (d == 1 ? 12 : 0) + random.nextInt(6);
        if (score > bestScore) {
          bestScore = score;
          bestSrc = src;
          bestDst = dst;
        }
      }
    }
    if (bestSrc >= 0) executeMove(bestSrc, bestDst);
  }

  private void updateStatus() {
    int p1 = countPlayer(board, 1);
    int p2 = countPlayer(board, 2);
    String tail = "  ·  " + p1 + " - " + p2;
    if (over) {
      if (winner == 0) info.setText(GameActivity.gameText("Hòa!", "Draw!") + tail);
      else if (twoPlayer) info.setText((winner == 1 ? GameActivity.gameText("Xanh thắng!", "Cyan wins!")
          : GameActivity.gameText("Đỏ thắng!", "Rose wins!")) + tail);
      else info.setText((winner == 1 ? I18n.t("Bạn thắng!") : I18n.t("Bot thắng!")) + tail);
      return;
    }
    if (twoPlayer) {
      info.setText((turn == 1 ? GameActivity.gameText("Lượt Xanh", "Cyan's turn")
          : GameActivity.gameText("Lượt Đỏ", "Rose's turn")) + tail);
    } else {
      info.setText((turn == 1 ? GameActivity.gameText("Lượt bạn (Xanh)", "Your turn (Cyan)")
          : I18n.t("Bot đang nghĩ…")) + tail);
    }
  }

  private float computeGeometry() {
    float w = getWidth(), h = getHeight();
    float minDim = Math.min(w, h);
    if (minDim <= 0f) return 0f;
    float hexR = minDim / 13.4f;
    float cx = w / 2f, cy = h / 2f;
    float sqrt3 = (float) Math.sqrt(3.0);
    for (int i = 0; i < CELL_COUNT; i++) {
      cxCache[i] = cx + hexR * sqrt3 * (qs[i] + rs[i] * 0.5f);
      cyCache[i] = cy + hexR * 1.5f * rs[i];
    }
    return hexR;
  }

  @Override
  public boolean onTouchEvent(MotionEvent e) {
    if (e.getAction() != MotionEvent.ACTION_UP || over || (!twoPlayer && turn != 1)) return true;
    float hexR = computeGeometry();
    if (hexR <= 0f) return true;

    int hit = -1;
    float best = hexR * 0.96f;
    for (int i = 0; i < CELL_COUNT; i++) {
      float d = (float) Math.hypot(e.getX() - cxCache[i], e.getY() - cyCache[i]);
      if (d < best) {
        best = d;
        hit = i;
      }
    }
    if (hit < 0) return true;

    if (board[hit] == turn) {
      selIdx = (selIdx == hit) ? -1 : hit;
      invalidate();
      return true;
    }
    if (selIdx >= 0 && board[hit] == 0) {
      int dist = hexDist(selIdx, hit);
      if (dist == 1 || dist == 2) executeMove(selIdx, hit);
    }
    return true;
  }

  @Override
  protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    if (!over && !twoPlayer && turn == 2) postDelayed(botTask, 450L);
  }

  @Override
  protected void onDetachedFromWindow() {
    removeCallbacks(botTask);
    super.onDetachedFromWindow();
  }

  private void buildHexPath(float cx, float cy, float r) {
    hexPath.reset();
    for (int k = 0; k < 6; k++) {
      double ang = Math.toRadians(60 * k - 30);
      float x = cx + (float) (r * Math.cos(ang));
      float y = cy + (float) (r * Math.sin(ang));
      if (k == 0) hexPath.moveTo(x, y);
      else hexPath.lineTo(x, y);
    }
    hexPath.close();
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    float hexR = computeGeometry();
    if (hexR <= 2f) return;

    float size = Math.min(getWidth(), getHeight());
    float left = (getWidth() - size) / 2f;
    float top = (getHeight() - size) / 2f;
    fill.setShader(new LinearGradient(left, top, left + size, top + size,
        dark ? 0xff111827 : 0xff1e293b, dark ? 0xff1e1b4b : 0xff312e81, Shader.TileMode.CLAMP));
    canvas.drawRoundRect(left, top, left + size, top + size, 18f * density, 18f * density, fill);
    fill.setShader(null);

    long now = SystemClock.uptimeMillis();
    boolean animating = false;
    float drawR = hexR * 0.91f;

    for (int i = 0; i < CELL_COUNT; i++) {
      float cx = cxCache[i], cy = cyCache[i];
      buildHexPath(cx, cy, drawR);

      int moveDist = (selIdx >= 0 && board[i] == 0) ? hexDist(selIdx, i) : 0;
      if (moveDist == 1) {
        fill.setColor(0x5510b981);
        canvas.drawPath(hexPath, fill);
        stroke.setColor(0xff34d399);
        stroke.setStrokeWidth(2.2f * density);
        canvas.drawPath(hexPath, stroke);
      } else if (moveDist == 2) {
        fill.setColor(0x44f59e0b);
        canvas.drawPath(hexPath, fill);
        stroke.setColor(0xfffbbf24);
        stroke.setStrokeWidth(2.0f * density);
        canvas.drawPath(hexPath, stroke);
      } else {
        fill.setColor(dark ? 0xff1f2937 : 0xff293548);
        canvas.drawPath(hexPath, fill);
        stroke.setColor(i == selIdx ? 0xfffde047 : (i == lastToIdx ? 0xaa94a3b8 : 0x55475569));
        stroke.setStrokeWidth((i == selIdx ? 2.6f : 1.3f) * density);
        canvas.drawPath(hexPath, stroke);
      }

      if (board[i] != 0) {
        float scale = 1f;
        if (motion && flipAnimAt[i] > 0L) {
          float elapsed = (now - flipAnimAt[i]) / 260f;
          if (elapsed < 1f) {
            animating = true;
            scale = 0.78f + 0.22f * elapsed + 0.14f * (float) Math.sin(elapsed * Math.PI);
          }
        }
        float rad = hexR * 0.56f * scale;
        boolean isP1 = board[i] == 1;
        fill.setColor(0x44000000);
        canvas.drawCircle(cx, cy + rad * 0.14f, rad, fill);
        fill.setShader(new RadialGradient(cx - rad * 0.28f, cy - rad * 0.28f, rad * 1.35f,
            isP1 ? new int[] { 0xffa5f3fc, 0xff06b6d4, 0xff155e75 }
                 : new int[] { 0xfffecdd3, 0xfff43f5e, 0xff9f1239 },
            new float[] { 0f, 0.55f, 1f }, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, rad, fill);
        fill.setShader(null);
      }
    }
    if (animating) postInvalidateOnAnimation();
  }
}

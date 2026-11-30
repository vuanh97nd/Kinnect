package app.kinnect.live;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Native Canvas board & AI for Vietnamese Cờ Gánh (5×5 intersections, Gánh + Chẹt captures).
 * Supports both vs Bot and 2-player local Pass & Play modes.
 */
final class CoGanhBoardView extends View implements GameActivity.LocalTwoPlayerBoard {
  private static final int N = 5;
  private static final int[][] ORTHO_DIRS = { { -1, 0 }, { 1, 0 }, { 0, -1 }, { 0, 1 } };
  private static final int[][] DIAG_DIRS = { { -1, -1 }, { -1, 1 }, { 1, -1 }, { 1, 1 } };

  private final int[][] board = new int[N][N]; // 1 = Player 1 (Jade), 2 = Player 2 / Bot (Crimson)
  private final long[][] flipAnimAt = new long[N][N];
  private final TextView info;
  private final GameSoundFx soundFx;
  private final boolean dark;
  private final boolean motion;
  private final float density;
  private final Random random = new Random();
  private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF frameRect = new RectF();
  private final Runnable botTask = this::runBotMove;

  private boolean twoPlayer = false;
  private int turn = 1;
  private int selR = -1, selC = -1;
  private int lastFromR = -1, lastFromC = -1, lastToR = -1, lastToC = -1;
  private int quietMoves = 0;
  private boolean over = false;
  private int winner = 0; // 0 = draw/ongoing, 1 = p1, 2 = p2

  CoGanhBoardView(Context ctx, TextView info, GameSoundFx soundFx) {
    super(ctx);
    this.info = info;
    this.soundFx = soundFx;
    this.dark = WebTheme.isDark(ctx);
    this.motion = UiMotion.enabled(ctx);
    this.density = ctx.getResources().getDisplayMetrics().density;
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
    removeCallbacks(botTask);
    for (int r = 0; r < N; r++) {
      for (int c = 0; c < N; c++) {
        board[r][c] = 0;
        flipAnimAt[r][c] = 0L;
      }
    }
    // Red (Bot / Player 2): top edge + upper wings
    for (int c = 0; c < N; c++) board[0][c] = 2;
    board[1][0] = 2;
    board[1][4] = 2;
    board[2][0] = 2;

    // Jade (Player 1): bottom edge + lower wings
    for (int c = 0; c < N; c++) board[4][c] = 1;
    board[3][0] = 1;
    board[3][4] = 1;
    board[2][4] = 1;

    turn = 1;
    selR = -1;
    selC = -1;
    lastFromR = -1;
    lastFromC = -1;
    lastToR = -1;
    lastToC = -1;
    quietMoves = 0;
    over = false;
    winner = 0;
    updateStatus();
    invalidate();
  }

  private static boolean inside(int r, int c) {
    return r >= 0 && r < N && c >= 0 && c < N;
  }

  private static boolean hasDiagonals(int r, int c) {
    return ((r + c) & 1) == 0;
  }

  private static List<int[]> neighbors(int r, int c) {
    List<int[]> list = new ArrayList<>(8);
    for (int[] d : ORTHO_DIRS) {
      int nr = r + d[0], nc = c + d[1];
      if (inside(nr, nc)) list.add(new int[] { nr, nc });
    }
    if (hasDiagonals(r, c)) {
      for (int[] d : DIAG_DIRS) {
        int nr = r + d[0], nc = c + d[1];
        if (inside(nr, nc)) list.add(new int[] { nr, nc });
      }
    }
    return list;
  }

  private static boolean isEdge(int r1, int c1, int r2, int c2) {
    int dr = Math.abs(r1 - r2), dc = Math.abs(c1 - c2);
    if (dr + dc == 1) return true;
    return dr == 1 && dc == 1 && hasDiagonals(r1, c1);
  }

  private static int applyMoveAndCaptures(int[][] grid, int sr, int sc, int tr, int tc, int who, List<int[]> flippedOut) {
    int opp = 3 - who;
    grid[tr][tc] = who;
    grid[sr][sc] = 0;
    int captures = 0;

    // 1. Gánh: enemy pairs symmetrically bracketing destination (tr, tc)
    for (int[] d : ORTHO_DIRS) {
      int r1 = tr + d[0], c1 = tc + d[1];
      int r2 = tr - d[0], c2 = tc - d[1];
      if (inside(r1, c1) && inside(r2, c2) && grid[r1][c1] == opp && grid[r2][c2] == opp) {
        grid[r1][c1] = who;
        grid[r2][c2] = who;
        captures += 2;
        if (flippedOut != null) {
          flippedOut.add(new int[] { r1, c1 });
          flippedOut.add(new int[] { r2, c2 });
        }
      }
    }
    if (hasDiagonals(tr, tc)) {
      for (int[] d : DIAG_DIRS) {
        int r1 = tr + d[0], c1 = tc + d[1];
        int r2 = tr - d[0], c2 = tc - d[1];
        if (inside(r1, c1) && inside(r2, c2) && grid[r1][c1] == opp && grid[r2][c2] == opp) {
          grid[r1][c1] = who;
          grid[r2][c2] = who;
          captures += 2;
          if (flippedOut != null) {
            flippedOut.add(new int[] { r1, c1 });
            flippedOut.add(new int[] { r2, c2 });
          }
        }
      }
    }

    // 2. Chẹt / Vây: connected opponent groups with zero empty adjacent vertices
    boolean[][] seen = new boolean[N][N];
    for (int r = 0; r < N; r++) {
      for (int c = 0; c < N; c++) {
        if (grid[r][c] != opp || seen[r][c]) continue;
        List<int[]> group = new ArrayList<>();
        ArrayDeque<int[]> q = new ArrayDeque<>();
        seen[r][c] = true;
        q.add(new int[] { r, c });
        boolean hasLiberty = false;
        while (!q.isEmpty()) {
          int[] cur = q.poll();
          group.add(cur);
          for (int[] nb : neighbors(cur[0], cur[1])) {
            int val = grid[nb[0]][nb[1]];
            if (val == 0) {
              hasLiberty = true;
            } else if (val == opp && !seen[nb[0]][nb[1]]) {
              seen[nb[0]][nb[1]] = true;
              q.add(nb);
            }
          }
        }
        if (!hasLiberty) {
          for (int[] cell : group) {
            grid[cell[0]][cell[1]] = who;
            captures++;
            if (flippedOut != null) flippedOut.add(cell);
          }
        }
      }
    }
    return captures;
  }

  private static boolean hasLegalMove(int[][] grid, int who) {
    for (int r = 0; r < N; r++) {
      for (int c = 0; c < N; c++) {
        if (grid[r][c] != who) continue;
        for (int[] nb : neighbors(r, c)) {
          if (grid[nb[0]][nb[1]] == 0) return true;
        }
      }
    }
    return false;
  }

  private static int countPieces(int[][] grid, int who) {
    int count = 0;
    for (int r = 0; r < N; r++) for (int c = 0; c < N; c++) if (grid[r][c] == who) count++;
    return count;
  }

  private static int[][] copyGrid(int[][] src) {
    int[][] out = new int[N][N];
    for (int r = 0; r < N; r++) System.arraycopy(src[r], 0, out[r], 0, N);
    return out;
  }

  private void executeMove(int sr, int sc, int tr, int tc) {
    List<int[]> flipped = new ArrayList<>();
    int captured = applyMoveAndCaptures(board, sr, sc, tr, tc, turn, flipped);
    lastFromR = sr;
    lastFromC = sc;
    lastToR = tr;
    lastToC = tc;
    selR = -1;
    selC = -1;
    quietMoves = captured > 0 ? 0 : (quietMoves + 1);

    long now = SystemClock.uptimeMillis();
    for (int[] f : flipped) flipAnimAt[f[0]][f[1]] = now;

    if (soundFx != null) {
      if (captured > 0) soundFx.stoneFlip();
      else soundFx.stone();
    }

    int opp = 3 - turn;
    int oppCount = countPieces(board, opp);
    if (oppCount == 0 || !hasLegalMove(board, opp)) {
      over = true;
      winner = turn;
    } else if (quietMoves >= 80) {
      over = true;
      winner = 0;
    } else {
      turn = opp;
    }

    if (over && soundFx != null) {
      if (winner == 1 || (twoPlayer && winner == 2)) soundFx.win();
      else if (winner == 2) soundFx.lose();
    }

    updateStatus();
    invalidate();
    if (!over && !twoPlayer && turn == 2) {
      postDelayed(botTask, 430L);
    }
  }

  private void runBotMove() {
    if (over || twoPlayer || turn != 2 || !isAttachedToWindow()) return;
    int bestSr = -1, bestSc = -1, bestTr = -1, bestTc = -1;
    int bestScore = Integer.MIN_VALUE;

    for (int r = 0; r < N; r++) {
      for (int c = 0; c < N; c++) {
        if (board[r][c] != 2) continue;
        for (int[] nb : neighbors(r, c)) {
          int tr = nb[0], tc = nb[1];
          if (board[tr][tc] != 0) continue;
          int[][] sim = copyGrid(board);
          int cap = applyMoveAndCaptures(sim, r, c, tr, tc, 2, null);
          int score = cap * 140;
          int p1Left = countPieces(sim, 1);
          if (p1Left == 0 || !hasLegalMove(sim, 1)) {
            score += 20000;
          } else {
            // Penalize best immediate counter-capture by Player 1
            int worstReply = 0;
            for (int pr = 0; pr < N; pr++) {
              for (int pc = 0; pc < N; pc++) {
                if (sim[pr][pc] != 1) continue;
                for (int[] pnb : neighbors(pr, pc)) {
                  if (sim[pnb[0]][pnb[1]] != 0) continue;
                  int[][] sim2 = copyGrid(sim);
                  int oppCap = applyMoveAndCaptures(sim2, pr, pc, pnb[0], pnb[1], 1, null);
                  if (oppCap > worstReply) worstReply = oppCap;
                }
              }
            }
            score -= worstReply * 115;
          }
          score += (hasDiagonals(tr, tc) ? 10 : 0) + (6 - Math.abs(tr - 2) - Math.abs(tc - 2)) * 4;
          score += random.nextInt(5);
          if (score > bestScore) {
            bestScore = score;
            bestSr = r;
            bestSc = c;
            bestTr = tr;
            bestTc = tc;
          }
        }
      }
    }
    if (bestSr >= 0) executeMove(bestSr, bestSc, bestTr, bestTc);
  }

  private void updateStatus() {
    int p1 = countPieces(board, 1);
    int p2 = countPieces(board, 2);
    String scoreTail = "  ·  " + p1 + " - " + p2;
    if (over) {
      if (winner == 0) info.setText(GameActivity.gameText("Hòa!", "Draw!") + scoreTail);
      else if (twoPlayer) info.setText((winner == 1 ? GameActivity.gameText("Xanh thắng!", "Jade wins!")
          : GameActivity.gameText("Đỏ thắng!", "Red wins!")) + scoreTail);
      else info.setText((winner == 1 ? I18n.t("Bạn thắng!") : I18n.t("Bot thắng!")) + scoreTail);
      return;
    }
    if (twoPlayer) {
      info.setText((turn == 1 ? GameActivity.gameText("Lượt Xanh", "Jade's turn")
          : GameActivity.gameText("Lượt Đỏ", "Red's turn")) + scoreTail);
    } else {
      info.setText((turn == 1 ? GameActivity.gameText("Lượt bạn (Xanh)", "Your turn (Jade)")
          : I18n.t("Bot đang nghĩ…")) + scoreTail);
    }
  }

  @Override
  public boolean onTouchEvent(MotionEvent e) {
    if (e.getAction() != MotionEvent.ACTION_UP || over || (!twoPlayer && turn != 1)) return true;
    float s = Math.min(getWidth(), getHeight());
    if (s <= 0f) return true;
    float left = (getWidth() - s) / 2f;
    float top = (getHeight() - s) / 2f;
    float pad = s * 0.12f;
    float step = (s - 2f * pad) / (N - 1);
    if (step <= 0f) return true;

    int hitR = -1, hitC = -1;
    float bestDist = step * 0.45f;
    for (int r = 0; r < N; r++) {
      for (int c = 0; c < N; c++) {
        float px = left + pad + c * step;
        float py = top + pad + r * step;
        float d = (float) Math.hypot(e.getX() - px, e.getY() - py);
        if (d < bestDist) {
          bestDist = d;
          hitR = r;
          hitC = c;
        }
      }
    }
    if (hitR < 0) return true;

    if (board[hitR][hitC] == turn) {
      selR = (selR == hitR && selC == hitC) ? -1 : hitR;
      selC = selR < 0 ? -1 : hitC;
      invalidate();
      return true;
    }

    if (selR >= 0 && board[hitR][hitC] == 0 && isEdge(selR, selC, hitR, hitC)) {
      executeMove(selR, selC, hitR, hitC);
    }
    return true;
  }

  @Override
  protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    if (!over && !twoPlayer && turn == 2) postDelayed(botTask, 430L);
  }

  @Override
  protected void onDetachedFromWindow() {
    removeCallbacks(botTask);
    super.onDetachedFromWindow();
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    float s = Math.min(getWidth(), getHeight());
    if (s <= 8f) return;
    float left = (getWidth() - s) / 2f;
    float top = (getHeight() - s) / 2f;
    frameRect.set(left, top, left + s, top + s);
    GameArtPrimitives.drawWoodBoardFrame(canvas, frameRect, 18f * density, dark);

    float pad = s * 0.12f;
    float step = (s - 2f * pad) / (N - 1);
    float lineW = Math.max(1.8f, s * 0.007f);
    stroke.setStrokeWidth(lineW);
    stroke.setColor(dark ? 0xaa94a3b8 : 0xaa5a3418);

    // Horizontal, vertical & valid diagonal lines
    for (int i = 0; i < N; i++) {
      float x = left + pad + i * step;
      float y = top + pad + i * step;
      canvas.drawLine(left + pad, y, left + pad + (N - 1) * step, y, stroke);
      canvas.drawLine(x, top + pad, x, top + pad + (N - 1) * step, stroke);
    }
    for (int r = 0; r < N; r++) {
      for (int c = 0; c < N; c++) {
        if (!hasDiagonals(r, c)) continue;
        float x1 = left + pad + c * step, y1 = top + pad + r * step;
        if (r + 1 < N && c + 1 < N) {
          canvas.drawLine(x1, y1, left + pad + (c + 1) * step, top + pad + (r + 1) * step, stroke);
        }
        if (r + 1 < N && c - 1 >= 0) {
          canvas.drawLine(x1, y1, left + pad + (c - 1) * step, top + pad + (r + 1) * step, stroke);
        }
      }
    }

    // Center & corner vertex dots
    fill.setShader(null);
    for (int r = 0; r < N; r++) {
      for (int c = 0; c < N; c++) {
        float px = left + pad + c * step, py = top + pad + r * step;
        fill.setColor(hasDiagonals(r, c) ? (dark ? 0xffcbd5e1 : 0xff6b3f1d) : (dark ? 0x8894a3b8 : 0x886b3f1d));
        canvas.drawCircle(px, py, lineW * (r == 2 && c == 2 ? 1.85f : 1.15f), fill);
      }
    }

    // Last move subtle indicator
    if (lastFromR >= 0 && lastToR >= 0) {
      stroke.setColor(0x66fbbf24);
      stroke.setStrokeWidth(lineW * 1.4f);
      canvas.drawLine(left + pad + lastFromC * step, top + pad + lastFromR * step,
          left + pad + lastToC * step, top + pad + lastToR * step, stroke);
    }

    // Legal targets for selected piece
    if (selR >= 0) {
      for (int[] nb : neighbors(selR, selC)) {
        if (board[nb[0]][nb[1]] != 0) continue;
        float tx = left + pad + nb[1] * step, ty = top + pad + nb[0] * step;
        fill.setColor(0x4410b981);
        canvas.drawCircle(tx, ty, step * 0.22f, fill);
        stroke.setColor(0xff10b981);
        stroke.setStrokeWidth(2.2f * density);
        canvas.drawCircle(tx, ty, step * 0.22f, stroke);
      }
    }

    // Pieces
    long now = SystemClock.uptimeMillis();
    boolean animating = false;
    float radius = step * 0.28f;
    for (int r = 0; r < N; r++) {
      for (int c = 0; c < N; c++) {
        int val = board[r][c];
        if (val == 0) continue;
        float cx = left + pad + c * step, cy = top + pad + r * step;
        float scale = 1f;
        if (motion && flipAnimAt[r][c] > 0L) {
          float elapsed = (now - flipAnimAt[r][c]) / 260f;
          if (elapsed < 1f) {
            animating = true;
            scale = 1f + 0.18f * (float) Math.sin(elapsed * Math.PI);
          }
        }
        float rad = radius * scale;
        fill.setShader(null);
        fill.setColor(0x44000000);
        canvas.drawCircle(cx, cy + rad * 0.14f, rad, fill);

        int lightCol = val == 1 ? 0xff5eead4 : 0xfffda4af;
        int midCol = val == 1 ? 0xff0d9488 : 0xffe11d48;
        int darkCol = val == 1 ? 0xff115e59 : 0xff881337;
        fill.setShader(new RadialGradient(cx - rad * 0.28f, cy - rad * 0.28f, rad * 1.35f,
            new int[] { lightCol, midCol, darkCol }, new float[] { 0f, 0.55f, 1f }, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, rad, fill);
        fill.setShader(null);

        if (r == selR && c == selC) {
          stroke.setColor(0xfffde047);
          stroke.setStrokeWidth(2.8f * density);
          canvas.drawCircle(cx, cy, rad + 3f * density, stroke);
        } else if (r == lastToR && c == lastToC) {
          stroke.setColor(0xbbffffff);
          stroke.setStrokeWidth(1.6f * density);
          canvas.drawCircle(cx, cy, rad, stroke);
        }
      }
    }
    if (animating) postInvalidateOnAnimation();
  }
}

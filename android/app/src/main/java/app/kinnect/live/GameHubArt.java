package app.kinnect.live;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * Pure native Canvas studio artwork for the 5 Kinnect game cards.
 * Uses GameArtPrimitives for sculpted wood boards, velvet tables,
 * Staunton chess pieces, glossy Ludo pawns, beveled dice, and vector playing cards.
 */
final class GameHubArt extends View {
  private String gameId;
  private final boolean dark;
  private final float density;

  private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF bounds = new RectF();
  private final RectF tempRect = new RectF();
  private final Path clipPath = new Path();
  private final Path shapePath = new Path();

  private int cachedW = -1;
  private int cachedH = -1;
  private LinearGradient bgGradient;

  GameHubArt(Context context, String gameId) {
    super(context);
    this.gameId = gameId == null ? "caro" : gameId;
    this.dark = WebTheme.isDark(context);
    this.density = context.getResources().getDisplayMetrics().density;
    strokePaint.setStyle(Paint.Style.STROKE);
    strokePaint.setStrokeCap(Paint.Cap.ROUND);
    strokePaint.setStrokeJoin(Paint.Join.ROUND);
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  void setGameId(String id) {
    String next = id == null ? "caro" : id;
    if (!next.equals(this.gameId)) {
      this.gameId = next;
      this.bgGradient = null;
      invalidate();
    }
  }

  private float dp(float v) {
    return v * density;
  }

  private void setFillShader(Shader shader) {
    fillPaint.setAlpha(255);
    fillPaint.setShader(shader);
  }

  private int[] gradientColors() {
    switch (gameId) {
      case "chess":
        return dark ? new int[] { 0xff161028, 0xff2f1f54 } : new int[] { 0xff22173d, 0xff472d78 };
      case "ludo":
        return dark ? new int[] { 0xff111c36, 0xff1d3861 } : new int[] { 0xff1a3673, 0xff235da6 };
      case "tlmb":
        return new int[] { 0xff0b2b1d, 0xff124b33 };
      case "phom":
        return new int[] { 0xff092529, 0xff0e4b49 };
      case "othello":
        return dark ? new int[] { 0xff06281e, 0xff0d4d3a } : new int[] { 0xff0a3b2c, 0xff146c52 };
      case "connect4":
        return dark ? new int[] { 0xff0a1a4a, 0xff163480 } : new int[] { 0xff102c78, 0xff2255c2 };
      case "g2048":
        return dark ? new int[] { 0xff451a03, 0xff92400e } : new int[] { 0xffb45309, 0xfff59e0b };
      case "mines":
        return dark ? new int[] { 0xff1e293b, 0xff334155 } : new int[] { 0xff334155, 0xff475569 };
      case "snake":
        return dark ? new int[] { 0xff052e16, 0xff14532d } : new int[] { 0xff14532d, 0xff16a34a };
      case "coganh":
        return dark ? new int[] { 0xff2b1810, 0xff542d1a } : new int[] { 0xff5a311c, 0xff8a4e2c };
      case "oanquan":
        return dark ? new int[] { 0xff2a1e11, 0xff4f381b } : new int[] { 0xff6b4720, 0xff9d6a2e };
      case "hex":
        return dark ? new int[] { 0xff121933, 0xff272054 } : new int[] { 0xff1c2754, 0xff40297a };
      case "caro":
      default:
        return dark ? new int[] { 0xff261b3a, 0xff3b2754 } : new int[] { 0xff51301e, 0xff824e2d };
    }
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    int w = getWidth();
    int h = getHeight();
    if (w <= 0 || h <= 0) {
      return;
    }

    if (bgGradient == null || cachedW != w || cachedH != h) {
      cachedW = w;
      cachedH = h;
      int[] cols = gradientColors();
      bgGradient = new LinearGradient(0f, 0f, w, h, cols[0], cols[1], Shader.TileMode.CLAMP);
    }

    float radius = dp(14f);
    bounds.set(0f, 0f, w, h);
    clipPath.reset();
    clipPath.addRoundRect(bounds, radius, radius, Path.Direction.CW);

    int save = canvas.save();
    canvas.clipPath(clipPath);

    // Rich studio backdrop gradient
    setFillShader(bgGradient);
    canvas.drawRect(bounds, fillPaint);
    fillPaint.setShader(null);

    // Dramatic warm studio overhead radial spotlight
    int spotCol = "caro".equals(gameId) ? 0x42fde68a
        : "chess".equals(gameId) ? 0x36c4b5fd
        : "ludo".equals(gameId) ? 0x3693c5fd
        : "tlmb".equals(gameId) ? 0x2c6ee7b7
        : 0x305eead4;
    setFillShader(new RadialGradient(
        w * 0.5f, h * 0.36f, Math.max(w, h) * 0.65f,
        spotCol, 0x00000000, Shader.TileMode.CLAMP));
    canvas.drawRect(bounds, fillPaint);
    fillPaint.setShader(null);

    switch (gameId) {
      case "chess":
        drawChess(canvas, w, h);
        break;
      case "ludo":
        drawLudo(canvas, w, h);
        break;
      case "tlmb":
        drawTlmb(canvas, w, h);
        break;
      case "phom":
        drawPhom(canvas, w, h);
        break;
      case "othello":
        GameArtPrimitives.drawOthelloCardArt(canvas, w, h, dp(1f));
        break;
      case "connect4":
        GameArtPrimitives.drawConnect4CardArt(canvas, w, h, dp(1f));
        break;
      case "g2048":
        draw2048Card(canvas, w, h);
        break;
      case "mines":
        drawMinesCard(canvas, w, h);
        break;
      case "snake":
        drawSnakeCard(canvas, w, h);
        break;
      case "coganh":
        drawCoGanhCard(canvas, w, h);
        break;
      case "oanquan":
        drawOAnQuanCard(canvas, w, h);
        break;
      case "hex":
        drawHexCard(canvas, w, h);
        break;
      case "caro":
      default:
        drawCaro(canvas, w, h);
        break;
    }

    // Subtle glossy glass top sheen & crisp inner rim
    setFillShader(new LinearGradient(
        0f, 0f, 0f, h * 0.34f,
        0x22ffffff, 0x00ffffff, Shader.TileMode.CLAMP));
    canvas.drawRect(0f, 0f, w, h * 0.34f, fillPaint);
    fillPaint.setShader(null);

    tempRect.set(dp(0.6f), dp(0.6f), w - dp(0.6f), h - dp(0.6f));
    strokePaint.setColor(0x2effffff);
    strokePaint.setStrokeWidth(dp(1.1f));
    canvas.drawRoundRect(tempRect, radius - dp(0.5f), radius - dp(0.5f), strokePaint);

    canvas.restoreToCount(save);
  }

  private void drawCaro(Canvas canvas, int w, int h) {
    float pad = dp(8f);
    float size = Math.min(w - pad * 2f, h - pad * 1.6f);
    float left = (w - size) * 0.5f;
    float top = (h - size) * 0.5f;

    // Warm hinoki wood framed mini-board
    tempRect.set(left, top, left + size, top + size);
    float framePad = GameArtPrimitives.drawWoodBoardFrame(canvas, tempRect, dp(10f), false);

    float gLeft = left + framePad + dp(2f);
    float gTop = top + framePad + dp(2f);
    float gSize = size - (framePad + dp(2f)) * 2f;
    int cells = 6;
    float cell = gSize / cells;

    // Crisp wood-ink grid lines
    strokePaint.setColor(0x587a5228);
    strokePaint.setStrokeWidth(Math.max(1f, dp(0.85f)));
    for (int i = 0; i <= cells; i++) {
      float x = gLeft + i * cell;
      float y = gTop + i * cell;
      canvas.drawLine(x, gTop, x, gTop + gSize, strokePaint);
      canvas.drawLine(gLeft, y, gLeft + gSize, y, strokePaint);
    }

    // Glossy dimensional X & O stones
    int[][] xs = { { 0, 1 }, { 1, 2 }, { 2, 3 }, { 3, 4 }, { 4, 5 }, { 3, 1 } };
    int[][] os = { { 0, 2 }, { 1, 1 }, { 2, 2 }, { 3, 3 }, { 4, 2 }, { 2, 5 } };
    for (int[] p : os) {
      GameArtPrimitives.drawCaroStone(canvas,
          gLeft + (p[1] + 0.5f) * cell, gTop + (p[0] + 0.5f) * cell, cell, 2, false);
    }
    for (int[] p : xs) {
      GameArtPrimitives.drawCaroStone(canvas,
          gLeft + (p[1] + 0.5f) * cell, gTop + (p[0] + 0.5f) * cell, cell, 1, false);
    }

    // Luminous golden 5-in-a-row strike across the 5 winning X's
    float x1 = gLeft + 1.15f * cell;
    float y1 = gTop + 0.15f * cell;
    float x2 = gLeft + 5.85f * cell;
    float y2 = gTop + 4.85f * cell;
    strokePaint.setColor(0x55fbbf24);
    strokePaint.setStrokeWidth(dp(6.5f));
    canvas.drawLine(x1, y1, x2, y2, strokePaint);
    strokePaint.setColor(0xfffbbf24);
    strokePaint.setStrokeWidth(dp(2.8f));
    canvas.drawLine(x1, y1, x2, y2, strokePaint);
    strokePaint.setColor(0xeefffbeb);
    strokePaint.setStrokeWidth(dp(1.1f));
    canvas.drawLine(x1, y1, x2, y2, strokePaint);

    // Studio sparkles along the win line
    GameArtPrimitives.drawSparkle(canvas, x2 - dp(1f), y2 - dp(1f), dp(6.5f), 0xfffef08a);
    GameArtPrimitives.drawSparkle(canvas, x1 + dp(2f), y1 + dp(2f), dp(4.5f), 0xffffffff);
    GameArtPrimitives.drawSparkle(canvas, gLeft + 3.5f * cell, gTop + 2.5f * cell, dp(5.5f), 0xfffde047);
  }

  private void drawChess(Canvas canvas, int w, int h) {
    float cx = w * 0.5f;
    float cy = h * 0.52f;
    float boardSize = Math.min(w * 0.62f, h * 0.80f);

    // Subtle dramatic angled luxury walnut & ivory mini-board
    int saveBoard = canvas.save();
    canvas.rotate(-7f, cx, cy);
    tempRect.set(cx - boardSize * 0.5f, cy - boardSize * 0.5f,
        cx + boardSize * 0.5f, cy + boardSize * 0.5f);
    float framePad = GameArtPrimitives.drawWoodBoardFrame(canvas, tempRect, dp(9f), false);

    float gLeft = tempRect.left + framePad;
    float gTop = tempRect.top + framePad;
    float gSize = boardSize - framePad * 2f;
    int n = 4;
    float cell = gSize / n;

    int saveClip = canvas.save();
    shapePath.reset();
    shapePath.addRoundRect(new RectF(gLeft, gTop, gLeft + gSize, gTop + gSize),
        dp(4f), dp(4f), Path.Direction.CW);
    canvas.clipPath(shapePath);
    for (int r = 0; r < n; r++) {
      for (int c = 0; c < n; c++) {
        boolean light = ((r + c) & 1) == 0;
        fillPaint.setColor(light ? 0xfff4ebdc : 0xff6e5b9a);
        canvas.drawRect(gLeft + c * cell, gTop + r * cell,
            gLeft + (c + 1) * cell, gTop + (r + 1) * cell, fillPaint);
      }
    }
    // Warm amber spotlight on diagonal hero squares
    fillPaint.setColor(0x38fbbf24);
    canvas.drawRect(gLeft + cell, gTop + cell, gLeft + 2 * cell, gTop + 2 * cell, fillPaint);
    canvas.restoreToCount(saveClip);
    canvas.restoreToCount(saveBoard);

    // Sculpted Staunton White Queen (left hero) & Midnight Obsidian Knight (right hero)
    float pieceSize = Math.min(w * 0.44f, h * 0.76f);
    // Warm gold rim backlight behind hero pieces
    setFillShader(new RadialGradient(
        cx - pieceSize * 0.24f, cy - pieceSize * 0.04f, pieceSize * 0.58f,
        0x48fbbf24, 0x00fbbf24, Shader.TileMode.CLAMP));
    canvas.drawCircle(cx - pieceSize * 0.24f, cy - pieceSize * 0.04f, pieceSize * 0.58f, fillPaint);
    fillPaint.setShader(null);

    GameArtPrimitives.drawChessPiece(canvas, "wQ", cx - pieceSize * 0.30f, cy + dp(2f), pieceSize * 1.02f);
    GameArtPrimitives.drawChessPiece(canvas, "bN", cx + pieceSize * 0.34f, cy + dp(6f), pieceSize * 0.88f);

    GameArtPrimitives.drawSparkle(canvas, cx - pieceSize * 0.54f, cy - pieceSize * 0.34f, dp(5f), 0xfffef08a);
    GameArtPrimitives.drawSparkle(canvas, cx + pieceSize * 0.52f, cy - pieceSize * 0.28f, dp(4f), 0xffe9d5ff);
  }

  private void drawLudo(Canvas canvas, int w, int h) {
    float pad = dp(8f);
    float size = Math.min(w - pad * 2f, h - pad * 1.5f);
    float left = (w - size) * 0.5f;
    float top = (h - size) * 0.5f;
    float half = size * 0.5f;
    float gap = dp(3.5f);
    float qSize = half - gap * 0.5f;

    // Glossy beveled cream tabletop crest backing
    tempRect.set(left - dp(4f), top - dp(4f), left + size + dp(4f), top + size + dp(4f));
    fillPaint.setColor(0x40000000);
    canvas.drawRoundRect(new RectF(tempRect.left, tempRect.top + dp(2f), tempRect.right, tempRect.bottom + dp(2.5f)),
        dp(12f), dp(12f), fillPaint);
    setFillShader(new LinearGradient(
        tempRect.left, tempRect.top, tempRect.right, tempRect.bottom,
        0xfffffbf2, 0xffece2cf, Shader.TileMode.CLAMP));
    canvas.drawRoundRect(tempRect, dp(12f), dp(12f), fillPaint);
    fillPaint.setShader(null);

    int[] mainCols = { 0xffef4444, 0xff2563eb, 0xff16a34a, 0xfff59e0b };
    int[] darkCols = { 0xff991b1b, 0xff1e3a8a, 0xff14532d, 0xff92400e };
    int[] lightCols = { 0xffff9494, 0xff7dd3fc, 0xff86efac, 0xfffef08a };
    float[][] origins = {
        { left, top },
        { left + half + gap * 0.5f, top },
        { left, top + half + gap * 0.5f },
        { left + half + gap * 0.5f, top + half + gap * 0.5f }
    };
    float corner = dp(7f);
    for (int i = 0; i < 4; i++) {
      float qx = origins[i][0];
      float qy = origins[i][1];
      tempRect.set(qx, qy, qx + qSize, qy + qSize);
      setFillShader(new LinearGradient(
          qx, qy, qx + qSize, qy + qSize, mainCols[i], darkCols[i], Shader.TileMode.CLAMP));
      canvas.drawRoundRect(tempRect, corner, corner, fillPaint);
      fillPaint.setShader(null);

      // Recessed inner tray
      tempRect.inset(qSize * 0.14f, qSize * 0.14f);
      fillPaint.setColor(0xf4ffffff);
      canvas.drawRoundRect(tempRect, dp(5f), dp(5f), fillPaint);

      // Sculpted 3D pawn positioned neatly in each quadrant
      float px = qx + (i % 2 == 0 ? qSize * 0.42f : qSize * 0.58f);
      float py = qy + (i < 2 ? qSize * 0.46f : qSize * 0.54f);
      GameArtPrimitives.drawLudoPawn(canvas, px, py, qSize * 0.24f,
          mainCols[i], darkCols[i], lightCols[i], "", false, 0f);
    }

    // Center tilted beveled ivory die showing 6
    float cx = w * 0.5f;
    float cy = h * 0.5f;
    float dieSize = size * 0.44f;
    int saveDie = canvas.save();
    canvas.rotate(-12f, cx, cy);
    tempRect.set(cx - dieSize * 0.5f, cy - dieSize * 0.5f, cx + dieSize * 0.5f, cy + dieSize * 0.5f);
    GameArtPrimitives.drawBeveledDice(canvas, tempRect, 6, density);
    canvas.restoreToCount(saveDie);

    GameArtPrimitives.drawSparkle(canvas, cx + dieSize * 0.52f, cy - dieSize * 0.42f, dp(4.5f), 0xfffef08a);
  }

  private void drawTlmb(Canvas canvas, int w, int h) {
    // Deep emerald casino velvet mini-table inset inside thumbnail
    float margin = dp(5f);
    tempRect.set(margin, margin, w - margin, h - margin);
    GameArtPrimitives.drawVelvetTable(canvas, tempRect, dp(11f), 0xff15754a, 0xff072b1b);

    float cardH = h * 0.66f;
    float cardW = cardH * 0.70f;
    float cx = w * 0.5f;
    float cy = h * 0.54f;

    // Fanned glossy vector cards: 2♠, 2♥ (front hero), A♦
    drawTiltedCard(canvas, cx - cardW * 0.56f, cy + dp(3f), cardW, cardH, -15f, "2S", false, false);
    drawTiltedCard(canvas, cx + cardW * 0.56f, cy + dp(4f), cardW, cardH, 15f, "AD", false, false);
    drawTiltedCard(canvas, cx, cy - dp(2f), cardW * 1.04f, cardH * 1.04f, 0f, "2H", false, true);

    GameArtPrimitives.drawSparkle(canvas, cx + cardW * 0.52f, cy - cardH * 0.42f, dp(4.8f), 0xfffef08a);
  }

  private void drawPhom(Canvas canvas, int w, int h) {
    // Royal jade salon mini-table
    float margin = dp(5f);
    tempRect.set(margin, margin, w - margin, h - margin);
    GameArtPrimitives.drawVelvetTable(canvas, tempRect, dp(11f), 0xff0f6d66, 0xff06292b);

    float cardH = h * 0.62f;
    float cardW = cardH * 0.70f;
    float cx = w * 0.52f;
    float cy = h * 0.53f;

    // Patterned Kinnect card-back peeking behind meld on left
    int saveBack = canvas.save();
    float bx = cx - cardW * 1.02f;
    float by = cy + dp(3f);
    canvas.rotate(-22f, bx, by);
    tempRect.set(bx - cardW * 0.46f, by - cardH * 0.46f, bx + cardW * 0.46f, by + cardH * 0.46f);
    GameArtPrimitives.drawCardBack(canvas, tempRect, 0xff43238a, density);
    canvas.restoreToCount(saveBack);

    // 3 fanned golden-aura Phỏm cards: 7♦ 8♦ 9♦
    drawTiltedCard(canvas, cx - cardW * 0.50f, cy + dp(3f), cardW, cardH, -12f, "7D", false, true);
    drawTiltedCard(canvas, cx + cardW * 0.04f, cy - dp(3f), cardW, cardH, 0f, "8D", false, true);
    drawTiltedCard(canvas, cx + cardW * 0.58f, cy + dp(3f), cardW, cardH, 12f, "9D", false, true);

    // Shimmering golden meld arc underneath
    strokePaint.setColor(0x55fbbf24);
    strokePaint.setStrokeWidth(dp(5f));
    float arcW = cardW * 1.85f;
    tempRect.set(cx - arcW * 0.46f, cy + cardH * 0.30f, cx + arcW * 0.54f, cy + cardH * 0.56f);
    canvas.drawArc(tempRect, 18f, 144f, false, strokePaint);
    strokePaint.setColor(0xfffbbf24);
    strokePaint.setStrokeWidth(dp(2.0f));
    canvas.drawArc(tempRect, 18f, 144f, false, strokePaint);

    GameArtPrimitives.drawSparkle(canvas, cx + cardW * 0.04f, cy - cardH * 0.52f, dp(4.8f), 0xfffef08a);
  }

  private void draw2048Card(Canvas c, float w, float h) {
    float s = Math.min(w, h) * 0.72f, l = (w - s) / 2f, t = (h - s) / 2f;
    fillPaint.setShader(null);
    fillPaint.setColor(0xffbbada0);
    c.drawRoundRect(new RectF(l, t, l + s, t + s), dp(10), dp(10), fillPaint);
    int[] cols = { 0xffeee4da, 0xffede0c8, 0xfff2b179, 0xfff59563, 0xfff67c5f, 0xffedc22e };
    String[] nums = { "2", "4", "8", "64", "512", "2048" };
    float cell = s * 0.43f, gap = s * 0.045f;
    for (int i = 0; i < 4; i++) {
      int r = i / 2, col = i % 2;
      float x = l + gap + col * (cell + gap), y = t + gap + r * (cell + gap);
      int idx = i == 3 ? 5 : i + 2;
      fillPaint.setColor(cols[idx]);
      c.drawRoundRect(new RectF(x, y, x + cell, y + cell), dp(6), dp(6), fillPaint);
      fillPaint.setColor(0xffffffff);
      fillPaint.setTextSize(cell * (i == 3 ? 0.32f : 0.42f));
      fillPaint.setTextAlign(Paint.Align.CENTER);
      c.drawText(nums[idx], x + cell / 2f, y + cell * 0.62f, fillPaint);
    }
    fillPaint.setTextAlign(Paint.Align.LEFT);
  }

  private void drawMinesCard(Canvas c, float w, float h) {
    float s = Math.min(w, h) * 0.72f, l = (w - s) / 2f, t = (h - s) / 2f, cell = s / 3f;
    fillPaint.setShader(null);
    for (int r = 0; r < 3; r++) {
      for (int col = 0; col < 3; col++) {
        float x = l + col * cell + dp(1.5f), y = t + r * cell + dp(1.5f), cw = cell - dp(3);
        boolean open = (r == 0 && col == 0) || (r == 1 && col == 0) || (r == 0 && col == 1);
        fillPaint.setColor(open ? 0xffe2e8f0 : 0xff64748b);
        c.drawRoundRect(new RectF(x, y, x + cw, y + cw), dp(4), dp(4), fillPaint);
        if (r == 1 && col == 1) {
          fillPaint.setColor(0xffef4444);
          c.drawCircle(x + cw * 0.5f, y + cw * 0.42f, cw * 0.22f, fillPaint);
        } else if (open) {
          fillPaint.setColor(r == 0 && col == 1 ? 0xff2563eb : 0xff16a34a);
          fillPaint.setTextSize(cw * 0.55f);
          fillPaint.setTextAlign(Paint.Align.CENTER);
          c.drawText(r == 0 && col == 1 ? "1" : "2", x + cw / 2f, y + cw * 0.7f, fillPaint);
        }
      }
    }
    fillPaint.setTextAlign(Paint.Align.LEFT);
  }

  private void drawSnakeCard(Canvas c, float w, float h) {
    float s = Math.min(w, h) * 0.72f, l = (w - s) / 2f, t = (h - s) / 2f;
    fillPaint.setShader(null);
    fillPaint.setColor(0xff064e3b);
    c.drawRoundRect(new RectF(l, t, l + s, t + s), dp(10), dp(10), fillPaint);
    float seg = s * 0.16f;
    int[][] pts = { { 1, 3 }, { 2, 3 }, { 2, 2 }, { 3, 2 }, { 4, 2 } };
    for (int i = 0; i < pts.length; i++) {
      fillPaint.setColor(i == pts.length - 1 ? 0xff4ade80 : 0xff22c55e);
      float x = l + pts[i][0] * seg, y = t + pts[i][1] * seg;
      c.drawRoundRect(new RectF(x, y, x + seg * 0.9f, y + seg * 0.9f), dp(3), dp(3), fillPaint);
    }
    fillPaint.setColor(0xffef4444);
    c.drawCircle(l + 5.2f * seg, t + 4.2f * seg, seg * 0.45f, fillPaint);
  }

  private void drawCoGanhCard(Canvas c, float w, float h) {
    float s = Math.min(w, h) * 0.72f, l = (w - s) / 2f, t = (h - s) / 2f;
    fillPaint.setShader(null);
    fillPaint.setColor(0xffdeb887);
    c.drawRoundRect(new RectF(l, t, l + s, t + s), dp(10), dp(10), fillPaint);
    float step = s * 0.2f, gl = l + step, gt = t + step, gs = step * 3f;
    strokePaint.setColor(0xff6b3f1d);
    strokePaint.setStrokeWidth(dp(1.4f));
    for (int i = 0; i <= 3; i++) {
      c.drawLine(gl + i * step, gt, gl + i * step, gt + gs, strokePaint);
      c.drawLine(gl, gt + i * step, gl + gs, gt + i * step, strokePaint);
    }
    c.drawLine(gl, gt, gl + gs, gt + gs, strokePaint);
    c.drawLine(gl + gs, gt, gl, gt + gs, strokePaint);
    float r = step * 0.34f;
    int[][] pts = { { 1, 1, 0xff0d9488 }, { 0, 1, 0xffe11d48 }, { 2, 1, 0xffe11d48 }, { 1, 0, 0xff0d9488 }, { 2, 2, 0xff0d9488 } };
    for (int[] pt : pts) {
      float cx = gl + pt[0] * step, cy = gt + pt[1] * step;
      fillPaint.setColor(0x44000000);
      c.drawCircle(cx, cy + dp(1.5f), r, fillPaint);
      fillPaint.setColor(pt[2]);
      c.drawCircle(cx, cy, r, fillPaint);
      fillPaint.setColor(0x55ffffff);
      c.drawCircle(cx - r * 0.28f, cy - r * 0.28f, r * 0.32f, fillPaint);
    }
  }

  private void drawOAnQuanCard(Canvas c, float w, float h) {
    float bw = w * 0.80f, bh = h * 0.56f, l = (w - bw) / 2f, t = (h - bh) / 2f;
    fillPaint.setShader(null);
    fillPaint.setColor(0xffc99a62);
    c.drawRoundRect(new RectF(l, t, l + bw, t + bh), bh * 0.45f, bh * 0.45f, fillPaint);
    strokePaint.setColor(0xff5c3a1a);
    strokePaint.setStrokeWidth(dp(1.5f));
    float endW = bw * 0.19f, midW = bw - endW * 2f, cellW = midW / 4f, cellH = bh / 2f;
    c.drawLine(l + endW, t, l + endW, t + bh, strokePaint);
    c.drawLine(l + bw - endW, t, l + bw - endW, t + bh, strokePaint);
    c.drawLine(l + endW, t + cellH, l + bw - endW, t + cellH, strokePaint);
    for (int i = 1; i < 4; i++) {
      c.drawLine(l + endW + i * cellW, t, l + endW + i * cellW, t + bh, strokePaint);
    }
    fillPaint.setColor(0xfff59e0b);
    c.drawCircle(l + endW * 0.52f, t + bh * 0.5f, dp(6.2f), fillPaint);
    c.drawCircle(l + bw - endW * 0.52f, t + bh * 0.5f, dp(6.2f), fillPaint);
    int[] pebbleCols = { 0xff0ea5e9, 0xfffef3c7, 0xff10b981, 0xfff43f5e };
    for (int row = 0; row < 2; row++) {
      for (int col = 0; col < 4; col++) {
        float cx = l + endW + (col + 0.5f) * cellW;
        float cy = t + (row + 0.5f) * cellH;
        fillPaint.setColor(pebbleCols[(row + col) % pebbleCols.length]);
        c.drawCircle(cx - dp(2.2f), cy - dp(1.4f), dp(2.3f), fillPaint);
        c.drawCircle(cx + dp(2.2f), cy + dp(1.4f), dp(2.3f), fillPaint);
      }
    }
  }

  private void drawHexCard(Canvas c, float w, float h) {
    float r = Math.min(w, h) * 0.14f, cx = w * 0.5f, cy = h * 0.5f;
    float dx = r * 1.62f, dy = r * 1.42f;
    int[][] hexes = {
      { 0, 0, 0xff22d3ee }, { -1, 0, 0xff22d3ee }, { 1, 0, 0xff818cf8 },
      { 0, -1, 0xfff43f5e }, { 1, -1, 0xfff43f5e }, { -1, 1, 0xff22d3ee }, { 0, 1, 0xff334155 }
    };
    fillPaint.setShader(null);
    strokePaint.setColor(0x66e0e7ff);
    strokePaint.setStrokeWidth(dp(1.2f));
    for (int[] hx : hexes) {
      float hxX = cx + hx[0] * dx + hx[1] * (dx * 0.5f);
      float hxY = cy + hx[1] * dy;
      shapePath.reset();
      for (int k = 0; k < 6; k++) {
        double ang = Math.toRadians(60 * k - 30);
        float px = hxX + (float) (r * 0.9f * Math.cos(ang));
        float py = hxY + (float) (r * 0.9f * Math.sin(ang));
        if (k == 0) shapePath.moveTo(px, py); else shapePath.lineTo(px, py);
      }
      shapePath.close();
      fillPaint.setColor(hx[2]);
      c.drawPath(shapePath, fillPaint);
      c.drawPath(shapePath, strokePaint);
    }
  }

  private void drawTiltedCard(Canvas canvas, float cx, float cy, float cardW, float cardH,
      float angleDeg, String code, boolean selected, boolean goldAura) {
    int save = canvas.save();
    canvas.rotate(angleDeg, cx, cy);
    tempRect.set(cx - cardW * 0.5f, cy - cardH * 0.5f, cx + cardW * 0.5f, cy + cardH * 0.5f);
    GameArtPrimitives.drawPlayingCard(canvas, tempRect, code, selected, goldAura, false, density, false);
    canvas.restoreToCount(save);
  }
}

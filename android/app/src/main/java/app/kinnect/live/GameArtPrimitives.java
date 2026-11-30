package app.kinnect.live;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import java.util.Locale;

/**
 * Shared studio-grade native Canvas drawing primitives for Kinnect Games Hub
 * and all 5 tabletop / card game arenas. Zero WebView, 100% vector Canvas.
 */
final class GameArtPrimitives {
  private GameArtPrimitives() {}

  // Reusable scratch objects (always invoked on Android UI thread inside onDraw)
  private static final Paint FILL = new Paint(Paint.ANTI_ALIAS_FLAG);
  private static final Paint STROKE = new Paint(Paint.ANTI_ALIAS_FLAG);
  private static final Paint TEXT = new Paint(Paint.ANTI_ALIAS_FLAG);
  private static final Path PATH_A = new Path();
  private static final Path PATH_B = new Path();
  private static final Path SUIT_PATH = new Path();
  private static final RectF TMP_A = new RectF();
  private static final RectF TMP_B = new RectF();

  static {
    FILL.setStyle(Paint.Style.FILL);
    STROKE.setStyle(Paint.Style.STROKE);
    STROKE.setStrokeCap(Paint.Cap.ROUND);
    STROKE.setStrokeJoin(Paint.Join.ROUND);
    TEXT.setTypeface(Typeface.DEFAULT_BOLD);
  }

  // Android Skia multiplies Shader colors by Paint.getAlpha(); always reset alpha to 255
  // before binding a shader so preceding translucent shadows never bleed into opaque fills.
  private static void setFillShader(Shader shader) {
    FILL.setAlpha(255);
    FILL.setShader(shader);
  }

  private static void setStrokeShader(Shader shader) {
    STROKE.setAlpha(255);
    STROKE.setShader(shader);
  }

  /**
   * Draws a beveled walnut / mahogany outer board frame with antique-gold inlay,
   * recessed inner shadow, and warm hinoki wood (or dark royal obsidian) playing surface.
   * Returns the inner inset padding used so callers can align board grids cleanly.
   */
  static float drawWoodBoardFrame(Canvas canvas, RectF outer, float corner, boolean dark) {
    if (outer == null || outer.width() <= 4f || outer.height() <= 4f) {
      return 0f;
    }
    float minDim = Math.min(outer.width(), outer.height());
    float framePad = Math.max(4f, Math.min(minDim * 0.042f, 22f));
    float innerCorner = Math.max(2f, corner - framePad * 0.45f);

    // 1. Soft outer drop shadow
    TMP_A.set(outer.left, outer.top + framePad * 0.25f, outer.right, outer.bottom + framePad * 0.42f);
    FILL.setShader(null);
    FILL.setColor(dark ? 0x66000000 : 0x331a0f08);
    canvas.drawRoundRect(TMP_A, corner, corner, FILL);

    // 2. Outer beveled walnut / obsidian wood frame
    int[] frameCols = dark
        ? new int[] { 0xff3b2954, 0xff221736, 0xff140d22 }
        : new int[] { 0xff7c4b2b, 0xff54301a, 0xff3a1f10 };
    setFillShader(new LinearGradient(
        outer.left, outer.top, outer.right, outer.bottom,
        frameCols, new float[] { 0f, 0.52f, 1f }, Shader.TileMode.CLAMP));
    canvas.drawRoundRect(outer, corner, corner, FILL);
    FILL.setShader(null);

    // Subtle diagonal wood grain sheen across outer frame
    int saveOuter = canvas.save();
    PATH_A.reset();
    PATH_A.addRoundRect(outer, corner, corner, Path.Direction.CW);
    canvas.clipPath(PATH_A);
    STROKE.setColor(dark ? 0x16c4b5fd : 0x1efff0d4);
    STROKE.setStrokeWidth(Math.max(1f, framePad * 0.11f));
    for (int i = 0; i < 6; i++) {
      float y = outer.top + outer.height() * (0.12f + i * 0.16f);
      canvas.drawLine(outer.left, y, outer.right, y + outer.height() * 0.04f, STROKE);
    }
    canvas.restoreToCount(saveOuter);

    // Outer top bevel highlight & dark outer hairline
    TMP_A.set(outer.left + 1f, outer.top + 1f, outer.right - 1f, outer.bottom - 1f);
    STROKE.setColor(dark ? 0x38d8b4fe : 0x42ffe7bf);
    STROKE.setStrokeWidth(Math.max(1.2f, framePad * 0.12f));
    canvas.drawRoundRect(TMP_A, corner - 1f, corner - 1f, STROKE);

    // 3. Antique-gold inlay hairline
    TMP_A.set(outer);
    TMP_A.inset(framePad * 0.66f, framePad * 0.66f);
    STROKE.setColor(dark ? 0x80d4af37 : 0xaae9c46a);
    STROKE.setStrokeWidth(Math.max(1f, framePad * 0.09f));
    canvas.drawRoundRect(TMP_A, Math.max(2f, corner - framePad * 0.35f),
        Math.max(2f, corner - framePad * 0.35f), STROKE);

    // 4. Inner playing surface (warm hinoki wood vs royal obsidian)
    TMP_B.set(outer);
    TMP_B.inset(framePad, framePad);
    int saveInner = canvas.save();
    PATH_A.reset();
    PATH_A.addRoundRect(TMP_B, innerCorner, innerCorner, Path.Direction.CW);
    canvas.clipPath(PATH_A);

    int[] surfCols = dark
        ? new int[] { 0xff221a3b, 0xff18122d, 0xff120d22 }
        : new int[] { 0xfff8ecd3, 0xfff2e0bc, 0xffe8cfa0 };
    setFillShader(new LinearGradient(
        TMP_B.left, TMP_B.top, TMP_B.right, TMP_B.bottom,
        surfCols, new float[] { 0f, 0.55f, 1f }, Shader.TileMode.CLAMP));
    canvas.drawRect(TMP_B, FILL);
    FILL.setShader(null);

    // Organic hinoki wood grain lines (subtle silk sheen in dark mode)
    STROKE.setColor(dark ? 0x0ec4b5fd : 0x1a8f632e);
    STROKE.setStrokeWidth(Math.max(0.8f, minDim * 0.0032f));
    int grains = 14;
    for (int i = 0; i < grains; i++) {
      float t = (i + 0.5f) / grains;
      float gy = TMP_B.top + TMP_B.height() * t;
      float amp = TMP_B.height() * (0.012f + (i % 3) * 0.005f);
      PATH_B.reset();
      PATH_B.moveTo(TMP_B.left - 4f, gy);
      PATH_B.cubicTo(
          TMP_B.left + TMP_B.width() * 0.32f, gy - amp,
          TMP_B.left + TMP_B.width() * 0.68f, gy + amp,
          TMP_B.right + 4f, gy - amp * 0.3f);
      canvas.drawPath(PATH_B, STROKE);
    }

    // Subtle overhead soft studio light radial lift
    setFillShader(new RadialGradient(
        TMP_B.centerX(), TMP_B.top + TMP_B.height() * 0.35f,
        Math.max(TMP_B.width(), TMP_B.height()) * 0.68f,
        dark ? 0x16a78bfa : 0x26ffffff, 0x00ffffff, Shader.TileMode.CLAMP));
    canvas.drawRect(TMP_B, FILL);
    FILL.setShader(null);

    // Subtle recessed inner shadow along top & left of well
    STROKE.setColor(dark ? 0x66000000 : 0x33472910);
    STROKE.setStrokeWidth(Math.max(2f, framePad * 0.24f));
    canvas.drawRoundRect(TMP_B, innerCorner, innerCorner, STROKE);

    canvas.restoreToCount(saveInner);
    return framePad;
  }

  /**
   * Draws a luxury casino velvet card table with mahogany rail border, recessed felt shadow,
   * radial emerald/jade felt spotlight, double antique-gold inner trim, and subtle Kinnect K crest.
   */
  static float drawVelvetTable(Canvas canvas, RectF outer, float corner, int centerColor, int edgeColor) {
    if (outer == null || outer.width() <= 8f || outer.height() <= 8f) {
      return 0f;
    }
    float minDim = Math.min(outer.width(), outer.height());
    float rail = Math.max(5f, Math.min(minDim * 0.038f, 14f));
    float innerCorner = Math.max(4f, corner - rail * 0.55f);

    // Outer table cast shadow
    TMP_A.set(outer.left, outer.top + rail * 0.25f, outer.right, outer.bottom + rail * 0.45f);
    FILL.setShader(null);
    FILL.setColor(0x40000000);
    canvas.drawRoundRect(TMP_A, corner, corner, FILL);

    // Mahogany wooden rail border
    setFillShader(new LinearGradient(
        outer.left, outer.top, outer.right, outer.bottom,
        new int[] { 0xff6e381e, 0xff472110, 0xff2c1308 },
        new float[] { 0f, 0.5f, 1f }, Shader.TileMode.CLAMP));
    canvas.drawRoundRect(outer, corner, corner, FILL);
    FILL.setShader(null);

    // Specular rail highlight
    TMP_A.set(outer.left + 1f, outer.top + 1f, outer.right - 1f, outer.bottom - 1f);
    STROKE.setColor(0x3affdfc0);
    STROKE.setStrokeWidth(Math.max(1.2f, rail * 0.14f));
    canvas.drawRoundRect(TMP_A, corner - 1f, corner - 1f, STROKE);

    // Inner felt surface
    TMP_B.set(outer);
    TMP_B.inset(rail, rail);
    int save = canvas.save();
    PATH_A.reset();
    PATH_A.addRoundRect(TMP_B, innerCorner, innerCorner, Path.Direction.CW);
    canvas.clipPath(PATH_A);

    float rad = Math.max(TMP_B.width(), TMP_B.height()) * 0.72f;
    setFillShader(new RadialGradient(
        TMP_B.centerX(), TMP_B.top + TMP_B.height() * 0.40f,
        Math.max(1f, rad),
        new int[] { centerColor, blendColor(centerColor, edgeColor, 0.55f), edgeColor },
        new float[] { 0f, 0.58f, 1f }, Shader.TileMode.CLAMP));
    canvas.drawRect(TMP_B, FILL);
    FILL.setShader(null);

    // Overhead velvet spotlight pool
    setFillShader(new RadialGradient(
        TMP_B.centerX(), TMP_B.top + TMP_B.height() * 0.34f,
        Math.max(1f, TMP_B.width() * 0.56f),
        0x1dffffff, 0x00ffffff, Shader.TileMode.CLAMP));
    canvas.drawRect(TMP_B, FILL);
    FILL.setShader(null);

    // Subtle woven felt micro-diagonal sheen lines
    STROKE.setColor(0x09ffffff);
    STROKE.setStrokeWidth(1f);
    float step = Math.max(10f, minDim * 0.048f);
    for (float x = TMP_B.left - TMP_B.height(); x < TMP_B.right + TMP_B.height(); x += step) {
      canvas.drawLine(x, TMP_B.top, x + TMP_B.height() * 0.45f, TMP_B.bottom, STROKE);
    }

    // Recessed inner rail shadow
    STROKE.setColor(0x66000000);
    STROKE.setStrokeWidth(Math.max(3f, rail * 0.45f));
    canvas.drawRoundRect(TMP_B, innerCorner, innerCorner, STROKE);

    // Double antique-gold trim lines
    float trimInset1 = Math.max(4f, rail * 0.65f);
    TMP_A.set(TMP_B);
    TMP_A.inset(trimInset1, trimInset1);
    STROKE.setColor(0x6be8c468);
    STROKE.setStrokeWidth(Math.max(1.2f, rail * 0.14f));
    canvas.drawRoundRect(TMP_A, Math.max(3f, innerCorner - trimInset1 * 0.4f),
        Math.max(3f, innerCorner - trimInset1 * 0.4f), STROKE);

    float trimInset2 = trimInset1 + Math.max(3f, rail * 0.35f);
    TMP_A.set(TMP_B);
    TMP_A.inset(trimInset2, trimInset2);
    STROKE.setColor(0x3ae8c468);
    STROKE.setStrokeWidth(Math.max(0.8f, rail * 0.08f));
    canvas.drawRoundRect(TMP_A, Math.max(2f, innerCorner - trimInset2 * 0.4f),
        Math.max(2f, innerCorner - trimInset2 * 0.4f), STROKE);

    // Subtle translucent diamond + Kinnect K emblem watermark at center
    float wmCx = TMP_B.centerX();
    float wmCy = TMP_B.centerY();
    float wmR = Math.min(TMP_B.width(), TMP_B.height()) * 0.17f;
    if (wmR >= 10f) {
      PATH_B.reset();
      PATH_B.moveTo(wmCx, wmCy - wmR);
      PATH_B.lineTo(wmCx + wmR * 0.82f, wmCy);
      PATH_B.lineTo(wmCx, wmCy + wmR);
      PATH_B.lineTo(wmCx - wmR * 0.82f, wmCy);
      PATH_B.close();
      STROKE.setColor(0x18f5d888);
      STROKE.setStrokeWidth(Math.max(1.2f, wmR * 0.06f));
      canvas.drawPath(PATH_B, STROKE);

      // Inner diamond ring
      float r2 = wmR * 0.78f;
      PATH_B.reset();
      PATH_B.moveTo(wmCx, wmCy - r2);
      PATH_B.lineTo(wmCx + r2 * 0.82f, wmCy);
      PATH_B.lineTo(wmCx, wmCy + r2);
      PATH_B.lineTo(wmCx - r2 * 0.82f, wmCy);
      PATH_B.close();
      STROKE.setColor(0x10f5d888);
      STROKE.setStrokeWidth(Math.max(0.9f, wmR * 0.035f));
      canvas.drawPath(PATH_B, STROKE);

      // Stylized vector K crest inside watermark
      float ks = wmR * 0.40f;
      STROKE.setColor(0x1bf5d888);
      STROKE.setStrokeWidth(Math.max(1.5f, wmR * 0.09f));
      canvas.drawLine(wmCx - ks * 0.42f, wmCy - ks, wmCx - ks * 0.42f, wmCy + ks, STROKE);
      canvas.drawLine(wmCx + ks * 0.48f, wmCy - ks, wmCx - ks * 0.34f, wmCy + ks * 0.04f, STROKE);
      canvas.drawLine(wmCx - ks * 0.12f, wmCy - ks * 0.10f, wmCx + ks * 0.52f, wmCy + ks, STROKE);
    }

    canvas.restoreToCount(save);
    return rail;
  }

  /**
   * Draws a bespoke sculpted Staunton Tournament Chess Piece using pure Android vector Paths,
   * dimensional gradients, soft ground shadow, and crisp rim contrast.
   * Accepts standard piece codes like "wK", "bQ", "wN", "bP".
   */
  static void drawChessPiece(Canvas canvas, String piece, float cx, float cy, float size) {
    if (piece == null || piece.length() < 2 || size <= 4f) {
      return;
    }
    boolean isWhite = piece.charAt(0) == 'w' || piece.charAt(0) == 'W';
    char kind = Character.toUpperCase(piece.charAt(1));
    float s = size * 0.86f;

    // 1. Soft oval ground shadow
    FILL.setShader(null);
    FILL.setColor(isWhite ? 0x3b181028 : 0x48070510);
    TMP_A.set(cx - s * 0.36f, cy + s * 0.33f, cx + s * 0.36f, cy + s * 0.46f);
    canvas.drawOval(TMP_A, FILL);

    // 2. Build sculpted Staunton silhouette Path
    PATH_A.reset();
    switch (kind) {
      case 'K':
        buildKingPath(PATH_A, cx, cy, s);
        break;
      case 'Q':
        buildQueenPath(PATH_A, cx, cy, s);
        break;
      case 'R':
        buildRookPath(PATH_A, cx, cy, s);
        break;
      case 'B':
        buildBishopPath(PATH_A, cx, cy, s);
        break;
      case 'N':
        buildKnightPath(PATH_A, cx, cy, s);
        break;
      case 'P':
      default:
        buildPawnPath(PATH_A, cx, cy, s);
        break;
    }

    // 3. Dimensional pearl-ivory (White) or midnight-obsidian (Black) fill
    if (isWhite) {
      setFillShader(new LinearGradient(
          cx - s * 0.34f, cy - s * 0.42f, cx + s * 0.34f, cy + s * 0.42f,
          new int[] { 0xffffffff, 0xfff5efe4, 0xffd7ccbc },
          new float[] { 0f, 0.56f, 1f }, Shader.TileMode.CLAMP));
    } else {
      setFillShader(new LinearGradient(
          cx - s * 0.34f, cy - s * 0.42f, cx + s * 0.34f, cy + s * 0.42f,
          new int[] { 0xff4c426e, 0xff282040, 0xff110d1f },
          new float[] { 0f, 0.46f, 1f }, Shader.TileMode.CLAMP));
    }
    canvas.drawPath(PATH_A, FILL);
    FILL.setShader(null);

    // 4. Inner rim highlight (soft silver-violet on Black so dark pieces read cleanly on dark squares!)
    int saveClip = canvas.save();
    canvas.clipPath(PATH_A);
    STROKE.setColor(isWhite ? 0xb0ffffff : 0xb5c4b5fd);
    STROKE.setStrokeWidth(Math.max(1.3f, s * 0.055f));
    canvas.save();
    canvas.translate(s * 0.022f, s * 0.022f);
    canvas.drawPath(PATH_A, STROKE);
    canvas.restore();
    canvas.restoreToCount(saveClip);

    // 5. Crisp silhouette contour
    STROKE.setColor(isWhite ? 0xff241c33 : 0xff090710);
    STROKE.setStrokeWidth(Math.max(1.2f, s * 0.036f));
    canvas.drawPath(PATH_A, STROKE);

    // Extra subtle silver-violet outer hairline on dark pieces for dark-square separation
    if (!isWhite) {
      STROKE.setColor(0x55c4b5fd);
      STROKE.setStrokeWidth(Math.max(0.8f, s * 0.018f));
      canvas.drawPath(PATH_A, STROKE);
    }

    // 6. Sculpted Staunton interior details (collars, pearls, bishop slash, knight eye/mane, finial specular)
    int detailCol = isWhite ? 0xff46395c : 0xffc4b5fd;
    int specCol = isWhite ? 0xbbffffff : 0x66e9d5ff;
    STROKE.setStrokeWidth(Math.max(1.0f, s * 0.028f));

    if (kind == 'K') {
      // Base molding & collar ring lines
      STROKE.setColor(detailCol);
      canvas.drawLine(cx - s * 0.25f, cy + s * 0.33f, cx + s * 0.25f, cy + s * 0.33f, STROKE);
      canvas.drawLine(cx - s * 0.16f, cy + s * 0.02f, cx + s * 0.16f, cy + s * 0.02f, STROKE);
      // Crown central rib & specular crest
      canvas.drawLine(cx, cy - s * 0.23f, cx, cy - s * 0.02f, STROKE);
      STROKE.setColor(specCol);
      canvas.drawLine(cx - s * 0.15f, cy - s * 0.18f, cx - s * 0.07f, cy - s * 0.05f, STROKE);
    } else if (kind == 'Q') {
      // 5 pearl tips on scalloped coronet
      float pr = Math.max(1.6f, s * 0.042f);
      float[][] pearls = {
          { -0.34f, -0.27f }, { -0.16f, -0.35f }, { 0f, -0.39f },
          { 0.16f, -0.35f }, { 0.34f, -0.27f }
      };
      for (float[] pt : pearls) {
        float px = cx + pt[0] * s;
        float py = cy + pt[1] * s;
        FILL.setColor(isWhite ? 0xfffffdf8 : 0xff3b3259);
        canvas.drawCircle(px, py, pr, FILL);
        STROKE.setColor(isWhite ? 0xff241c33 : 0xffc4b5fd);
        STROKE.setStrokeWidth(Math.max(0.9f, s * 0.024f));
        canvas.drawCircle(px, py, pr, STROKE);
      }
      STROKE.setColor(detailCol);
      canvas.drawLine(cx - s * 0.25f, cy + s * 0.33f, cx + s * 0.25f, cy + s * 0.33f, STROKE);
      canvas.drawLine(cx - s * 0.18f, cy + s * 0.05f, cx + s * 0.18f, cy + s * 0.05f, STROKE);
    } else if (kind == 'R') {
      STROKE.setColor(detailCol);
      canvas.drawLine(cx - s * 0.24f, cy + s * 0.33f, cx + s * 0.24f, cy + s * 0.33f, STROKE);
      canvas.drawLine(cx - s * 0.20f, cy - s * 0.14f, cx + s * 0.20f, cy - s * 0.14f, STROKE);
      canvas.drawLine(cx - s * 0.15f, cy + s * 0.22f, cx + s * 0.15f, cy + s * 0.22f, STROKE);
    } else if (kind == 'B') {
      // Signature diagonal mitre slash
      STROKE.setColor(detailCol);
      STROKE.setStrokeWidth(Math.max(1.4f, s * 0.038f));
      canvas.drawLine(cx + s * 0.02f, cy - s * 0.20f, cx + s * 0.16f, cy - s * 0.05f, STROKE);
      STROKE.setStrokeWidth(Math.max(1.0f, s * 0.026f));
      canvas.drawLine(cx - s * 0.15f, cy + s * 0.10f, cx + s * 0.15f, cy + s * 0.10f, STROKE);
      canvas.drawLine(cx - s * 0.23f, cy + s * 0.33f, cx + s * 0.23f, cy + s * 0.33f, STROKE);
      // Top finial pearl bead
      float fr = Math.max(1.8f, s * 0.054f);
      FILL.setColor(isWhite ? 0xffffffff : 0xff453b66);
      canvas.drawCircle(cx, cy - s * 0.38f, fr, FILL);
      STROKE.setColor(isWhite ? 0xff241c33 : 0xffc4b5fd);
      canvas.drawCircle(cx, cy - s * 0.38f, fr, STROKE);
    } else if (kind == 'N') {
      // Carved eye, nostril, flowing mane ridge & base molding
      FILL.setColor(detailCol);
      canvas.drawCircle(cx - s * 0.11f, cy - s * 0.17f, Math.max(1.2f, s * 0.032f), FILL);
      canvas.drawCircle(cx - s * 0.28f, cy - s * 0.03f, Math.max(0.9f, s * 0.020f), FILL);
      STROKE.setColor(detailCol);
      STROKE.setStrokeWidth(Math.max(1.0f, s * 0.026f));
      PATH_B.reset();
      PATH_B.moveTo(cx + s * 0.13f, cy - s * 0.24f);
      PATH_B.quadTo(cx + s * 0.22f, cy - s * 0.02f, cx + s * 0.15f, cy + s * 0.21f);
      canvas.drawPath(PATH_B, STROKE);
      canvas.drawLine(cx - s * 0.24f, cy + s * 0.33f, cx + s * 0.24f, cy + s * 0.33f, STROKE);
    } else {
      // Pawn collar line & glossy head specular highlight
      STROKE.setColor(detailCol);
      canvas.drawLine(cx - s * 0.13f, cy + s * 0.04f, cx + s * 0.13f, cy + s * 0.04f, STROKE);
      canvas.drawLine(cx - s * 0.20f, cy + s * 0.34f, cx + s * 0.20f, cy + s * 0.34f, STROKE);
      FILL.setColor(specCol);
      canvas.drawCircle(cx - s * 0.055f, cy - s * 0.22f, Math.max(1.2f, s * 0.046f), FILL);
    }
  }

  private static void buildKingPath(Path p, float cx, float cy, float s) {
    // Base + waist + collar + imperial crown + Maltese cross
    p.moveTo(cx - s * 0.33f, cy + s * 0.41f);
    p.lineTo(cx + s * 0.33f, cy + s * 0.41f);
    p.quadTo(cx + s * 0.34f, cy + s * 0.33f, cx + s * 0.26f, cy + s * 0.29f);
    p.quadTo(cx + s * 0.16f, cy + s * 0.18f, cx + s * 0.15f, cy + s * 0.04f);
    // Collar right flare
    p.lineTo(cx + s * 0.21f, cy + s * 0.01f);
    p.lineTo(cx + s * 0.17f, cy - s * 0.04f);
    // Crown right arch
    p.cubicTo(cx + s * 0.31f, cy - s * 0.11f, cx + s * 0.27f, cy - s * 0.28f, cx + s * 0.042f, cy - s * 0.27f);
    // Cross right side
    p.lineTo(cx + s * 0.042f, cy - s * 0.34f);
    p.lineTo(cx + s * 0.125f, cy - s * 0.34f);
    p.lineTo(cx + s * 0.125f, cy - s * 0.41f);
    p.lineTo(cx + s * 0.042f, cy - s * 0.41f);
    p.lineTo(cx + s * 0.042f, cy - s * 0.48f);
    p.lineTo(cx - s * 0.042f, cy - s * 0.48f);
    p.lineTo(cx - s * 0.042f, cy - s * 0.41f);
    p.lineTo(cx - s * 0.125f, cy - s * 0.41f);
    p.lineTo(cx - s * 0.125f, cy - s * 0.34f);
    p.lineTo(cx - s * 0.042f, cy - s * 0.34f);
    p.lineTo(cx - s * 0.042f, cy - s * 0.27f);
    // Crown left arch
    p.cubicTo(cx - s * 0.27f, cy - s * 0.28f, cx - s * 0.31f, cy - s * 0.11f, cx - s * 0.17f, cy - s * 0.04f);
    p.lineTo(cx - s * 0.21f, cy + s * 0.01f);
    p.lineTo(cx - s * 0.15f, cy + s * 0.04f);
    p.quadTo(cx - s * 0.16f, cy + s * 0.18f, cx - s * 0.26f, cy + s * 0.29f);
    p.quadTo(cx - s * 0.34f, cy + s * 0.33f, cx - s * 0.33f, cy + s * 0.41f);
    p.close();
  }

  private static void buildQueenPath(Path p, float cx, float cy, float s) {
    p.moveTo(cx - s * 0.33f, cy + s * 0.41f);
    p.lineTo(cx + s * 0.33f, cy + s * 0.41f);
    p.quadTo(cx + s * 0.34f, cy + s * 0.33f, cx + s * 0.26f, cy + s * 0.29f);
    p.quadTo(cx + s * 0.17f, cy + s * 0.18f, cx + s * 0.19f, cy + s * 0.05f);
    // 5-point scalloped coronet
    p.lineTo(cx + s * 0.33f, cy - s * 0.23f);
    p.lineTo(cx + s * 0.18f, cy - s * 0.07f);
    p.lineTo(cx + s * 0.15f, cy - s * 0.31f);
    p.lineTo(cx + s * 0.06f, cy - s * 0.09f);
    p.lineTo(cx, cy - s * 0.35f);
    p.lineTo(cx - s * 0.06f, cy - s * 0.09f);
    p.lineTo(cx - s * 0.15f, cy - s * 0.31f);
    p.lineTo(cx - s * 0.18f, cy - s * 0.07f);
    p.lineTo(cx - s * 0.33f, cy - s * 0.23f);
    p.lineTo(cx - s * 0.19f, cy + s * 0.05f);
    p.quadTo(cx - s * 0.17f, cy + s * 0.18f, cx - s * 0.26f, cy + s * 0.29f);
    p.quadTo(cx - s * 0.34f, cy + s * 0.33f, cx - s * 0.33f, cy + s * 0.41f);
    p.close();
  }

  private static void buildRookPath(Path p, float cx, float cy, float s) {
    p.moveTo(cx - s * 0.32f, cy + s * 0.41f);
    p.lineTo(cx + s * 0.32f, cy + s * 0.41f);
    p.lineTo(cx + s * 0.30f, cy + s * 0.31f);
    p.lineTo(cx + s * 0.21f, cy + s * 0.24f);
    p.lineTo(cx + s * 0.17f, cy - s * 0.10f);
    p.lineTo(cx + s * 0.26f, cy - s * 0.17f);
    // 3 merlons
    p.lineTo(cx + s * 0.26f, cy - s * 0.38f);
    p.lineTo(cx + s * 0.13f, cy - s * 0.38f);
    p.lineTo(cx + s * 0.13f, cy - s * 0.26f);
    p.lineTo(cx + s * 0.065f, cy - s * 0.26f);
    p.lineTo(cx + s * 0.065f, cy - s * 0.38f);
    p.lineTo(cx - s * 0.065f, cy - s * 0.38f);
    p.lineTo(cx - s * 0.065f, cy - s * 0.26f);
    p.lineTo(cx - s * 0.13f, cy - s * 0.26f);
    p.lineTo(cx - s * 0.13f, cy - s * 0.38f);
    p.lineTo(cx - s * 0.26f, cy - s * 0.38f);
    p.lineTo(cx - s * 0.26f, cy - s * 0.17f);
    p.lineTo(cx - s * 0.17f, cy - s * 0.10f);
    p.lineTo(cx - s * 0.21f, cy + s * 0.24f);
    p.lineTo(cx - s * 0.30f, cy + s * 0.31f);
    p.close();
  }

  private static void buildBishopPath(Path p, float cx, float cy, float s) {
    p.moveTo(cx - s * 0.31f, cy + s * 0.41f);
    p.lineTo(cx + s * 0.31f, cy + s * 0.41f);
    p.quadTo(cx + s * 0.31f, cy + s * 0.32f, cx + s * 0.22f, cy + s * 0.28f);
    p.quadTo(cx + s * 0.14f, cy + s * 0.20f, cx + s * 0.15f, cy + s * 0.12f);
    p.lineTo(cx + s * 0.19f, cy + s * 0.08f);
    p.lineTo(cx + s * 0.15f, cy + s * 0.04f);
    // Sculpted mitre dome
    p.cubicTo(cx + s * 0.25f, cy - s * 0.08f, cx + s * 0.18f, cy - s * 0.27f, cx, cy - s * 0.34f);
    p.cubicTo(cx - s * 0.18f, cy - s * 0.27f, cx - s * 0.25f, cy - s * 0.08f, cx - s * 0.15f, cy + s * 0.04f);
    p.lineTo(cx - s * 0.19f, cy + s * 0.08f);
    p.lineTo(cx - s * 0.15f, cy + s * 0.12f);
    p.quadTo(cx - s * 0.14f, cy + s * 0.20f, cx - s * 0.22f, cy + s * 0.28f);
    p.quadTo(cx - s * 0.31f, cy + s * 0.32f, cx - s * 0.31f, cy + s * 0.41f);
    p.close();
  }

  private static void buildKnightPath(Path p, float cx, float cy, float s) {
    // Classic Staunton carved horse silhouette facing left
    p.moveTo(cx - s * 0.32f, cy + s * 0.41f);
    p.lineTo(cx + s * 0.32f, cy + s * 0.41f);
    p.quadTo(cx + s * 0.32f, cy + s * 0.32f, cx + s * 0.25f, cy + s * 0.27f);
    // Arched mane along right side
    p.cubicTo(cx + s * 0.34f, cy + s * 0.02f, cx + s * 0.30f, cy - s * 0.25f, cx + s * 0.10f, cy - s * 0.34f);
    // Alert upright ear
    p.lineTo(cx + s * 0.06f, cy - s * 0.44f);
    p.lineTo(cx - s * 0.03f, cy - s * 0.34f);
    // Forehead & sculpted snout
    p.cubicTo(cx - s * 0.17f, cy - s * 0.29f, cx - s * 0.28f, cy - s * 0.16f, cx - s * 0.34f, cy - s * 0.06f);
    p.quadTo(cx - s * 0.36f, cy + s * 0.03f, cx - s * 0.26f, cy + s * 0.05f);
    // Jaw & throat tuck
    p.lineTo(cx - s * 0.18f, cy + s * 0.02f);
    p.quadTo(cx - s * 0.09f, cy + s * 0.04f, cx - s * 0.03f, cy - s * 0.02f);
    // Chest sweeping to stepped base
    p.cubicTo(cx - s * 0.08f, cy + s * 0.10f, cx - s * 0.22f, cy + s * 0.17f, cx - s * 0.24f, cy + s * 0.27f);
    p.quadTo(cx - s * 0.32f, cy + s * 0.32f, cx - s * 0.32f, cy + s * 0.41f);
    p.close();
  }

  private static void buildPawnPath(Path p, float cx, float cy, float s) {
    // Stepped base + concave stem + collar
    p.moveTo(cx - s * 0.27f, cy + s * 0.41f);
    p.lineTo(cx + s * 0.27f, cy + s * 0.41f);
    p.quadTo(cx + s * 0.27f, cy + s * 0.33f, cx + s * 0.19f, cy + s * 0.29f);
    p.quadTo(cx + s * 0.11f, cy + s * 0.18f, cx + s * 0.10f, cy + s * 0.07f);
    p.lineTo(cx + s * 0.16f, cy + s * 0.04f);
    p.lineTo(cx + s * 0.10f, cy);
    // Spherical finial head integrated cleanly into silhouette
    TMP_A.set(cx - s * 0.175f, cy - s * 0.345f, cx + s * 0.175f, cy + s * 0.005f);
    p.arcTo(TMP_A, 58f, -296f, false);
    p.lineTo(cx - s * 0.16f, cy + s * 0.04f);
    p.lineTo(cx - s * 0.10f, cy + s * 0.07f);
    p.quadTo(cx - s * 0.11f, cy + s * 0.18f, cx - s * 0.19f, cy + s * 0.29f);
    p.quadTo(cx - s * 0.27f, cy + s * 0.33f, cx - s * 0.27f, cy + s * 0.41f);
    p.close();
  }

  /**
   * Draws a glossy dimensional Ludo pawn / horse token with soft oval ground shadow,
   * radial-shaded body, white sculpted collar ring, specular head sheen, crisp badge number,
   * and an animated gold/white beacon ring when movable.
   */
  static void drawLudoPawn(Canvas canvas, float cx, float cy, float r,
      int mainColor, int darkColor, int lightColor, String label, boolean movable, float pulse) {
    if (r <= 2f) return;

    // 1. Animated glowing beacon ring when movable
    if (movable) {
      float haloR = r * (1.28f + pulse * 0.38f);
      setFillShader(new RadialGradient(cx, cy, Math.max(1f, haloR * 1.15f),
          new int[] { 0x66fde047, 0x22fbbf24, 0x00fbbf24 },
          new float[] { 0.35f, 0.72f, 1f }, Shader.TileMode.CLAMP));
      canvas.drawCircle(cx, cy, haloR * 1.15f, FILL);
      FILL.setShader(null);

      STROKE.setColor(0xfffde047);
      STROKE.setAlpha((int) (245 - pulse * 95));
      STROKE.setStrokeWidth(Math.max(2f, r * 0.22f));
      canvas.drawCircle(cx, cy, haloR, STROKE);
      STROKE.setAlpha(255);
    }

    // 2. Soft oval ground shadow
    FILL.setShader(null);
    FILL.setColor(0x4a000000);
    TMP_A.set(cx - r * 0.96f, cy + r * 0.44f, cx + r * 0.96f, cy + r * 1.02f);
    canvas.drawOval(TMP_A, FILL);

    // 3. Sculpted tapered body base (slight pawn silhouette rising above base disc)
    float bodyTop = cy - r * 0.38f;
    float baseBot = cy + r * 0.78f;
    PATH_A.reset();
    PATH_A.moveTo(cx - r * 0.88f, baseBot);
    PATH_A.cubicTo(cx - r * 0.92f, cy + r * 0.22f, cx - r * 0.56f, bodyTop, cx, bodyTop);
    PATH_A.cubicTo(cx + r * 0.56f, bodyTop, cx + r * 0.92f, cy + r * 0.22f, cx + r * 0.88f, baseBot);
    PATH_A.quadTo(cx, baseBot + r * 0.24f, cx - r * 0.88f, baseBot);
    PATH_A.close();

    setFillShader(new LinearGradient(
        cx - r * 0.85f, bodyTop, cx + r * 0.85f, baseBot,
        new int[] { lightColor, mainColor, darkColor },
        new float[] { 0f, 0.48f, 1f }, Shader.TileMode.CLAMP));
    canvas.drawPath(PATH_A, FILL);
    FILL.setShader(null);

    STROKE.setColor(movable ? 0xfffef08a : 0xf0ffffff);
    STROKE.setStrokeWidth(Math.max(1.2f, r * 0.14f));
    canvas.drawPath(PATH_A, STROKE);

    // 4. Crisp white collar ring
    float collarY = cy - r * 0.26f;
    TMP_A.set(cx - r * 0.48f, collarY - r * 0.12f, cx + r * 0.48f, collarY + r * 0.14f);
    FILL.setColor(0xf2ffffff);
    canvas.drawOval(TMP_A, FILL);

    // 5. Glossy spherical head finial
    float headCy = cy - r * 0.62f;
    float headR = r * 0.52f;
    setFillShader(new RadialGradient(
        cx - headR * 0.32f, headCy - headR * 0.32f, Math.max(1f, headR * 1.45f),
        new int[] { lightColor, mainColor, darkColor },
        new float[] { 0f, 0.52f, 1f }, Shader.TileMode.CLAMP));
    canvas.drawCircle(cx, headCy, headR, FILL);
    FILL.setShader(null);

    STROKE.setColor(movable ? 0xfffef08a : 0xe8ffffff);
    STROKE.setStrokeWidth(Math.max(1f, r * 0.11f));
    canvas.drawCircle(cx, headCy, headR, STROKE);

    // Glossy white specular crescent on head
    FILL.setColor(0x99ffffff);
    TMP_A.set(cx - headR * 0.52f, headCy - headR * 0.62f, cx + headR * 0.12f, headCy - headR * 0.10f);
    canvas.drawOval(TMP_A, FILL);

    // 6. Clean badge number centered on body
    if (label != null && !label.isEmpty()) {
      TEXT.setTextAlign(Paint.Align.CENTER);
      TEXT.setTextSize(r * 0.92f);
      Paint.FontMetrics fm = TEXT.getFontMetrics();
      float ty = cy + r * 0.34f - (fm.ascent + fm.descent) * 0.5f;
      TEXT.setColor(0x70000000);
      canvas.drawText(label, cx, ty + Math.max(0.8f, r * 0.06f), TEXT);
      TEXT.setColor(Color.WHITE);
      canvas.drawText(label, cx, ty, TEXT);
    }
  }

  /**
   * Draws a tactile beveled ivory die cube with soft drop shadow, inner beveled rim,
   * top specular highlight, Vietnamese crimson pips for 1 & 4, and obsidian pips for 2,3,5,6.
   */
  static void drawBeveledDice(Canvas canvas, RectF rect, int value, float density) {
    if (rect == null || rect.width() <= 4f || rect.height() <= 4f) return;
    float s = Math.min(rect.width(), rect.height());
    float cr = s * 0.21f;

    // Soft cast shadow
    TMP_A.set(rect.left + density * 1.2f, rect.top + density * 2.4f,
        rect.right + density * 1.2f, rect.bottom + density * 2.4f);
    FILL.setShader(null);
    FILL.setColor(0x3a000000);
    canvas.drawRoundRect(TMP_A, cr, cr, FILL);

    // Outer beveled ivory shell
    setFillShader(new LinearGradient(
        rect.left, rect.top, rect.right, rect.bottom,
        new int[] { 0xffffffff, 0xfff6f0e5, 0xffded5c5 },
        new float[] { 0f, 0.58f, 1f }, Shader.TileMode.CLAMP));
    canvas.drawRoundRect(rect, cr, cr, FILL);
    FILL.setShader(null);

    // Inner concave dish face for tactile depth
    TMP_B.set(rect);
    TMP_B.inset(s * 0.09f, s * 0.09f);
    setFillShader(new LinearGradient(
        TMP_B.left, TMP_B.top, TMP_B.right, TMP_B.bottom,
        new int[] { 0xfff3ede2, 0xffffffff, 0xfffbf9f5 },
        new float[] { 0f, 0.55f, 1f }, Shader.TileMode.CLAMP));
    canvas.drawRoundRect(TMP_B, cr * 0.72f, cr * 0.72f, FILL);
    FILL.setShader(null);

    // Specular top sheen
    TMP_A.set(rect.left + s * 0.14f, rect.top + s * 0.06f, rect.right - s * 0.14f, rect.top + s * 0.26f);
    FILL.setColor(0x70ffffff);
    canvas.drawRoundRect(TMP_A, cr * 0.5f, cr * 0.5f, FILL);

    // Crisp outer rim stroke
    boolean lucky = (value == 1 || value == 6);
    STROKE.setColor(lucky ? 0x99dc2626 : 0xffc6bdb0);
    STROKE.setStrokeWidth(Math.max(1.1f, density * 1.25f));
    canvas.drawRoundRect(rect, cr, cr, STROKE);

    float cx = rect.centerX();
    float cy = rect.centerY();

    if (value < 1 || value > 6) {
      TEXT.setTextAlign(Paint.Align.CENTER);
      TEXT.setTextSize(s * 0.46f);
      TEXT.setColor(0xff6b7280);
      Paint.FontMetrics fm = TEXT.getFontMetrics();
      canvas.drawText("?", cx, cy - (fm.ascent + fm.descent) * 0.5f, TEXT);
      return;
    }

    // Classic Vietnamese crimson pips for 1 & 4; deep obsidian for 2, 3, 5, 6
    boolean crimson = (value == 1 || value == 4);
    int pipTopCol = crimson ? 0xffe11d48 : 0xff2c2642;
    int pipBotCol = crimson ? 0xff991b1b : 0xff0c0916;
    float pipR = (value == 1) ? s * 0.14f : s * 0.095f;
    float d = s * 0.245f;

    if (value == 1 || value == 3 || value == 5) {
      drawSinglePip(canvas, cx, cy, pipR, pipTopCol, pipBotCol);
    }
    if (value >= 2) {
      drawSinglePip(canvas, cx - d, cy - d, pipR, pipTopCol, pipBotCol);
      drawSinglePip(canvas, cx + d, cy + d, pipR, pipTopCol, pipBotCol);
    }
    if (value >= 4) {
      drawSinglePip(canvas, cx + d, cy - d, pipR, pipTopCol, pipBotCol);
      drawSinglePip(canvas, cx - d, cy + d, pipR, pipTopCol, pipBotCol);
    }
    if (value == 6) {
      drawSinglePip(canvas, cx - d, cy, pipR, pipTopCol, pipBotCol);
      drawSinglePip(canvas, cx + d, cy, pipR, pipTopCol, pipBotCol);
    }
  }

  private static void drawSinglePip(Canvas canvas, float px, float py, float r, int topCol, int botCol) {
    // Subtle lower light catch giving recessed carved-dot look
    FILL.setShader(null);
    FILL.setColor(0x99ffffff);
    canvas.drawCircle(px, py + r * 0.22f, r, FILL);

    setFillShader(new RadialGradient(
        px - r * 0.25f, py - r * 0.25f, Math.max(1f, r * 1.4f),
        botCol, topCol, Shader.TileMode.CLAMP));
    canvas.drawCircle(px, py, r, FILL);
    FILL.setShader(null);
  }

  /**
   * Draws razor-sharp vector playing-card suit symbols ('S', 'C', 'D', 'H')
   * centered at (cx, cy) with total height approximately equal to size.
   */
  static void drawSuit(Canvas canvas, char suit, float cx, float cy, float size, Paint paint) {
    if (size <= 1f || paint == null) return;
    char s = Character.toUpperCase(suit);
    float r = size * 0.5f;
    SUIT_PATH.reset();

    if (s == 'H') {
      // Symmetrical classic heart
      SUIT_PATH.moveTo(cx, cy + r * 0.96f);
      SUIT_PATH.cubicTo(cx - r * 1.10f, cy + r * 0.26f, cx - r * 1.12f, cy - r * 0.62f, cx - r * 0.48f, cy - r * 0.84f);
      SUIT_PATH.cubicTo(cx - r * 0.16f, cy - r * 0.94f, cx, cy - r * 0.64f, cx, cy - r * 0.44f);
      SUIT_PATH.cubicTo(cx, cy - r * 0.64f, cx + r * 0.16f, cy - r * 0.94f, cx + r * 0.48f, cy - r * 0.84f);
      SUIT_PATH.cubicTo(cx + r * 1.12f, cy - r * 0.62f, cx + r * 1.10f, cy + r * 0.26f, cx, cy + r * 0.96f);
      SUIT_PATH.close();
    } else if (s == 'D') {
      // Luxury subtly concave French diamond
      float rx = r * 0.78f;
      float ry = r * 0.98f;
      float c = 0.22f;
      SUIT_PATH.moveTo(cx, cy - ry);
      SUIT_PATH.quadTo(cx + rx * c, cy - ry * c, cx + rx, cy);
      SUIT_PATH.quadTo(cx + rx * c, cy + ry * c, cx, cy + ry);
      SUIT_PATH.quadTo(cx - rx * c, cy + ry * c, cx - rx, cy);
      SUIT_PATH.quadTo(cx - rx * c, cy - ry * c, cx, cy - ry);
      SUIT_PATH.close();
    } else if (s == 'C') {
      // Sculpted 3-lobe trefoil club + pedestal stem
      float lobeR = r * 0.41f;
      SUIT_PATH.addCircle(cx, cy - r * 0.44f, lobeR, Path.Direction.CW);
      SUIT_PATH.addCircle(cx - r * 0.46f, cy + r * 0.08f, lobeR, Path.Direction.CW);
      SUIT_PATH.addCircle(cx + r * 0.46f, cy + r * 0.08f, lobeR, Path.Direction.CW);
      SUIT_PATH.addCircle(cx, cy - r * 0.04f, lobeR * 0.62f, Path.Direction.CW);
      // Stem
      SUIT_PATH.moveTo(cx - r * 0.12f, cy + r * 0.14f);
      SUIT_PATH.quadTo(cx - r * 0.14f, cy + r * 0.66f, cx - r * 0.36f, cy + r * 0.94f);
      SUIT_PATH.lineTo(cx + r * 0.36f, cy + r * 0.94f);
      SUIT_PATH.quadTo(cx + r * 0.14f, cy + r * 0.66f, cx + r * 0.12f, cy + r * 0.14f);
      SUIT_PATH.close();
    } else {
      // Sleek classic Spade ('S')
      SUIT_PATH.moveTo(cx, cy - r * 0.98f);
      SUIT_PATH.cubicTo(cx + r * 0.92f, cy - r * 0.20f, cx + r * 1.06f, cy + r * 0.56f, cx + r * 0.42f, cy + r * 0.62f);
      SUIT_PATH.cubicTo(cx + r * 0.22f, cy + r * 0.64f, cx + r * 0.11f, cy + r * 0.48f, cx + r * 0.09f, cy + r * 0.38f);
      SUIT_PATH.quadTo(cx + r * 0.13f, cy + r * 0.72f, cx + r * 0.34f, cy + r * 0.96f);
      SUIT_PATH.lineTo(cx - r * 0.34f, cy + r * 0.96f);
      SUIT_PATH.quadTo(cx - r * 0.13f, cy + r * 0.72f, cx - r * 0.09f, cy + r * 0.38f);
      SUIT_PATH.cubicTo(cx - r * 0.11f, cy + r * 0.48f, cx - r * 0.22f, cy + r * 0.64f, cx - r * 0.42f, cy + r * 0.62f);
      SUIT_PATH.cubicTo(cx - r * 1.06f, cy + r * 0.56f, cx - r * 0.92f, cy - r * 0.20f, cx, cy - r * 0.98f);
      SUIT_PATH.close();
    }

    canvas.drawPath(SUIT_PATH, paint);
  }

  /**
   * Draws a high-craft ivory playing card with cast shadow, crisp vector corner suit pip,
   * ornate court/ace/2 accents, glowing purple selection rim, golden Phỏm halo + ribbon,
   * and ruby "ĂN" badge. Scales cleanly from mini felt cards up to full hand cards.
   */
  static void drawPlayingCard(Canvas canvas, RectF rect, String card,
      boolean selected, boolean goldAura, boolean eatenTag, float density) {
    drawPlayingCard(canvas, rect, card, selected, goldAura, eatenTag, density, goldAura);
  }

  static void drawPlayingCard(Canvas canvas, RectF rect, String card,
      boolean selected, boolean goldAura, boolean eatenTag, float density, boolean showPhomRibbon) {
    if (rect == null || rect.width() <= 6f || rect.height() <= 8f) return;
    float w = rect.width();
    float h = rect.height();
    float cr = Math.max(density * 4f, Math.min(w * 0.15f, density * 10f));
    boolean compact = w < density * 38f;

    String safe = card == null ? "" : card.trim().toUpperCase(Locale.ROOT);
    String rank = safe.length() >= 2 ? safe.substring(0, safe.length() - 1) : safe;
    char suit = safe.length() >= 1 ? safe.charAt(safe.length() - 1) : 'S';
    boolean isRed = (suit == 'H' || suit == 'D');
    int suitColor = isRed ? 0xffcf1f2e : 0xff191528;

    // 1. Soft cast shadow (deeper when selected/lifted)
    float shDx = density * (selected ? 1.5f : 1.0f);
    float shDy = density * (selected ? 5.0f : 2.5f);
    TMP_A.set(rect.left + shDx, rect.top + shDy, rect.right + shDx, rect.bottom + shDy);
    FILL.setShader(null);
    FILL.setColor(selected ? 0x48000000 : 0x34000000);
    canvas.drawRoundRect(TMP_A, cr, cr, FILL);

    // 2. Luminous selection / gold aura outer glow
    if (selected) {
      TMP_A.set(rect);
      TMP_A.inset(-density * 2.2f, -density * 2.2f);
      FILL.setColor(0x458b5cf6);
      canvas.drawRoundRect(TMP_A, cr + density * 2f, cr + density * 2f, FILL);
    } else if (goldAura) {
      TMP_A.set(rect);
      TMP_A.inset(-density * 2.0f, -density * 2.0f);
      FILL.setColor(0x48fbbf24);
      canvas.drawRoundRect(TMP_A, cr + density * 2f, cr + density * 2f, FILL);
    }

    // 3. Ivory card surface gradient
    int topBg = selected ? 0xffffffff : (goldAura ? 0xfffffef7 : 0xffffffff);
    int botBg = selected ? 0xffefe8ff : (goldAura ? 0xfffff3d1 : 0xfff2ede3);
    setFillShader(new LinearGradient(
        rect.left, rect.top, rect.right, rect.bottom,
        topBg, botBg, Shader.TileMode.CLAMP));
    canvas.drawRoundRect(rect, cr, cr, FILL);
    FILL.setShader(null);

    // 4. Subtle ornate inner court / Ace / 2 hairline border
    boolean isRoyalty = "2".equals(rank) || "A".equals(rank) || "K".equals(rank)
        || "Q".equals(rank) || "J".equals(rank);
    if (isRoyalty && !compact) {
      TMP_B.set(rect);
      TMP_B.inset(w * 0.085f, h * 0.065f);
      STROKE.setColor("2".equals(rank) || "A".equals(rank) ? 0x55d4a017 : 0x389c7e4c);
      STROKE.setStrokeWidth(Math.max(0.8f, density * 0.85f));
      canvas.drawRoundRect(TMP_B, cr * 0.55f, cr * 0.55f, STROKE);
    }

    // 5. Crisp card border
    if (selected) {
      STROKE.setColor(0xff7c3aed);
      STROKE.setStrokeWidth(Math.max(1.8f, density * 2.1f));
    } else if (goldAura) {
      STROKE.setColor(0xfff59e0b);
      STROKE.setStrokeWidth(Math.max(1.6f, density * 1.9f));
    } else {
      STROKE.setColor(0xffcfc8bb);
      STROKE.setStrokeWidth(Math.max(0.9f, density * 1.0f));
    }
    canvas.drawRoundRect(rect, cr, cr, STROKE);

    // 6. Top-left rank & crisp vector suit pip (tight to left margin so 13-card fans stay 100% legible!)
    float padL = rect.left + Math.max(density * 2.5f, w * 0.072f);
    float rankSize = compact ? Math.min(h * 0.34f, w * 0.44f) : Math.min(h * 0.21f, w * 0.30f);
    TEXT.setColor(suitColor);
    TEXT.setTextAlign(Paint.Align.LEFT);
    TEXT.setTextSize(rankSize);
    boolean isTen = "10".equals(rank);
    TEXT.setTextScaleX(isTen ? 0.74f : 0.94f);
    float rankBaseline = rect.top + Math.max(rankSize * 1.04f, h * (compact ? 0.35f : 0.235f));
    canvas.drawText(rank, padL, rankBaseline, TEXT);
    TEXT.setTextScaleX(1f);

    // Small vector suit pip directly under rank
    float pipSize = compact ? rankSize * 0.72f : rankSize * 0.76f;
    float pipCx = padL + (isTen ? rankSize * 0.40f : rankSize * 0.28f);
    float pipCy = rankBaseline + pipSize * 0.64f;
    FILL.setColor(suitColor);
    drawSuit(canvas, suit, pipCx, pipCy, pipSize, FILL);

    // 7. Center large luxury vector suit emblem (offset gently toward lower-right for fan harmony)
    float centerCx = compact ? rect.centerX() + w * 0.06f : rect.centerX() + w * 0.07f;
    float centerCy = compact ? rect.top + h * 0.66f : rect.top + h * 0.60f;
    float centerSuitSize = compact ? Math.min(w * 0.46f, h * 0.38f) : Math.min(w * 0.48f, h * 0.34f);

    // Soft decorative crest halo on Ace / 2 / Court cards
    if (isRoyalty && !compact) {
      FILL.setColor(isRed ? 0x12cf1f2e : 0x10191528);
      canvas.drawCircle(centerCx, centerCy, centerSuitSize * 0.66f, FILL);
      if ("K".equals(rank) || "Q".equals(rank) || "J".equals(rank)) {
        drawMiniCrown(canvas, centerCx, centerCy - centerSuitSize * 0.62f, centerSuitSize * 0.56f, 0xffd99b18);
      }
    }
    FILL.setColor(suitColor);
    drawSuit(canvas, suit, centerCx, centerCy, centerSuitSize, FILL);

    // 8. Golden "PHỎM" mini-ribbon along bottom edge when showPhomRibbon & card is full-sized
    if (showPhomRibbon && !compact && w >= density * 40f) {
      float ribH = Math.max(density * 11f, h * 0.145f);
      float ribW = Math.min(w * 0.78f, density * 40f);
      TMP_B.set(rect.centerX() - ribW * 0.5f, rect.bottom - ribH - density * 3.5f,
          rect.centerX() + ribW * 0.5f, rect.bottom - density * 3.5f);
      setFillShader(new LinearGradient(
          TMP_B.left, TMP_B.top, TMP_B.right, TMP_B.bottom,
          0xfffbbf24, 0xffd97706, Shader.TileMode.CLAMP));
      canvas.drawRoundRect(TMP_B, ribH * 0.5f, ribH * 0.5f, FILL);
      FILL.setShader(null);

      TEXT.setTextAlign(Paint.Align.CENTER);
      TEXT.setColor(0xff231407);
      TEXT.setTextSize(ribH * 0.68f);
      Paint.FontMetrics fm = TEXT.getFontMetrics();
      canvas.drawText("PHỎM", TMP_B.centerX(), TMP_B.centerY() - (fm.ascent + fm.descent) * 0.5f, TEXT);
    }

    // 9. Ruby "ĂN" badge tag (Phỏm eaten card)
    if (eatenTag && !compact) {
      float tagH = Math.max(density * 11.5f, h * 0.14f);
      float tagW = Math.max(density * 21f, w * 0.36f);
      TMP_B.set(rect.right - tagW - density * 2.5f, rect.top + density * 2.5f,
          rect.right - density * 2.5f, rect.top + density * 2.5f + tagH);
      FILL.setColor(0xffdc2626);
      canvas.drawRoundRect(TMP_B, tagH * 0.48f, tagH * 0.48f, FILL);
      STROKE.setColor(0x99ffffff);
      STROKE.setStrokeWidth(Math.max(0.7f, density * 0.7f));
      canvas.drawRoundRect(TMP_B, tagH * 0.48f, tagH * 0.48f, STROKE);

      TEXT.setTextAlign(Paint.Align.CENTER);
      TEXT.setColor(Color.WHITE);
      TEXT.setTextSize(tagH * 0.68f);
      Paint.FontMetrics fm = TEXT.getFontMetrics();
      canvas.drawText("ĂN", TMP_B.centerX(), TMP_B.centerY() - (fm.ascent + fm.descent) * 0.5f, TEXT);
    }
  }

  private static void drawMiniCrown(Canvas canvas, float cx, float cy, float width, int color) {
    float hw = width * 0.5f;
    float hh = width * 0.32f;
    PATH_B.reset();
    PATH_B.moveTo(cx - hw * 0.78f, cy + hh);
    PATH_B.lineTo(cx - hw, cy - hh * 0.55f);
    PATH_B.lineTo(cx - hw * 0.38f, cy + hh * 0.12f);
    PATH_B.lineTo(cx, cy - hh);
    PATH_B.lineTo(cx + hw * 0.38f, cy + hh * 0.12f);
    PATH_B.lineTo(cx + hw, cy - hh * 0.55f);
    PATH_B.lineTo(cx + hw * 0.78f, cy + hh);
    PATH_B.close();
    FILL.setColor(color);
    canvas.drawPath(PATH_B, FILL);
  }

  /**
   * Draws a patterned luxury Kinnect card back: crisp white outer edge, deep gradient inner panel
   * with ornate gold diamond lattice pattern and central K crest.
   */
  static void drawCardBack(Canvas canvas, RectF rect, int themeColor, float density) {
    if (rect == null || rect.width() <= 6f || rect.height() <= 8f) return;
    float w = rect.width();
    float h = rect.height();
    float cr = Math.max(density * 3.5f, Math.min(w * 0.15f, density * 9f));

    // Drop shadow
    TMP_A.set(rect.left + density * 1f, rect.top + density * 2f,
        rect.right + density * 1f, rect.bottom + density * 2f);
    FILL.setShader(null);
    FILL.setColor(0x3a000000);
    canvas.drawRoundRect(TMP_A, cr, cr, FILL);

    // Crisp ivory-white outer edge
    FILL.setColor(0xfffdfcf9);
    canvas.drawRoundRect(rect, cr, cr, FILL);
    STROKE.setColor(0xffccc5b8);
    STROKE.setStrokeWidth(Math.max(0.8f, density * 0.9f));
    canvas.drawRoundRect(rect, cr, cr, STROKE);

    // Inset patterned panel
    float inset = Math.max(density * 2.0f, w * 0.085f);
    TMP_B.set(rect);
    TMP_B.inset(inset, inset);
    float innerCr = Math.max(density * 2f, cr - inset * 0.55f);

    int darkShade = darkenColor(themeColor, 0.52f);
    int save = canvas.save();
    PATH_A.reset();
    PATH_A.addRoundRect(TMP_B, innerCr, innerCr, Path.Direction.CW);
    canvas.clipPath(PATH_A);

    setFillShader(new LinearGradient(
        TMP_B.left, TMP_B.top, TMP_B.right, TMP_B.bottom,
        themeColor, darkShade, Shader.TileMode.CLAMP));
    canvas.drawRect(TMP_B, FILL);
    FILL.setShader(null);

    // Ornate diamond lattice cross-hatch
    STROKE.setColor(0x28f6d379);
    STROKE.setStrokeWidth(Math.max(0.6f, density * 0.7f));
    float step = Math.max(density * 4.5f, w * 0.18f);
    for (float offset = -TMP_B.height(); offset < TMP_B.width() + TMP_B.height(); offset += step) {
      canvas.drawLine(TMP_B.left + offset, TMP_B.top, TMP_B.left + offset + TMP_B.height(), TMP_B.bottom, STROKE);
      canvas.drawLine(TMP_B.left + offset, TMP_B.bottom, TMP_B.left + offset + TMP_B.height(), TMP_B.top, STROKE);
    }

    // Center gold medallion + K crest
    float cx = TMP_B.centerX();
    float cy = TMP_B.centerY();
    float mr = Math.min(TMP_B.width(), TMP_B.height()) * 0.28f;
    if (mr >= density * 3.5f) {
      FILL.setColor(darkenColor(themeColor, 0.38f));
      canvas.drawCircle(cx, cy, mr, FILL);
      STROKE.setColor(0xccf5d376);
      STROKE.setStrokeWidth(Math.max(0.8f, density * 0.9f));
      canvas.drawCircle(cx, cy, mr, STROKE);

      TEXT.setTextAlign(Paint.Align.CENTER);
      TEXT.setColor(0xfffbe5a2);
      TEXT.setTextSize(mr * 1.25f);
      Paint.FontMetrics fm = TEXT.getFontMetrics();
      canvas.drawText("K", cx, cy - (fm.ascent + fm.descent) * 0.5f, TEXT);
    }

    canvas.restoreToCount(save);

    // Gold inner hairline frame
    STROKE.setColor(0x99f2cf72);
    STROKE.setStrokeWidth(Math.max(0.8f, density * 0.85f));
    canvas.drawRoundRect(TMP_B, innerCr, innerCr, STROKE);
  }

  /**
   * Draws a glossy dimensional Cờ Caro piece: sculpted purple X (player == 1)
   * or coral-pink O (player == 2) with drop shadow and specular sheen.
   */
  static void drawCaroStone(Canvas canvas, float cx, float cy, float cell, int player, boolean dark) {
    float r = cell * 0.31f;
    float sw = Math.max(2.2f, cell * 0.155f);
    if (player == 1) {
      float d = cell * 0.27f;
      // Soft drop shadow
      STROKE.setColor(dark ? 0x55000000 : 0x302e1065);
      STROKE.setStrokeWidth(sw * 1.06f);
      canvas.drawLine(cx - d, cy - d + sw * 0.28f, cx + d, cy + d + sw * 0.28f, STROKE);
      canvas.drawLine(cx + d, cy - d + sw * 0.28f, cx - d, cy + d + sw * 0.28f, STROKE);

      // Rich violet gradient bars
      setStrokeShader(new LinearGradient(
          cx - d, cy - d, cx + d, cy + d,
          dark ? 0xffc4b5fd : 0xff8b5cf6,
          dark ? 0xff6d28d9 : 0xff4c1d95,
          Shader.TileMode.CLAMP));
      STROKE.setStrokeWidth(sw);
      canvas.drawLine(cx - d, cy - d, cx + d, cy + d, STROKE);
      canvas.drawLine(cx + d, cy - d, cx - d, cy + d, STROKE);
      STROKE.setShader(null);

      // Glossy top specular hairline
      STROKE.setColor(0x68ffffff);
      STROKE.setStrokeWidth(Math.max(1f, sw * 0.26f));
      canvas.drawLine(cx - d * 0.86f, cy - d * 0.86f - sw * 0.16f,
          cx + d * 0.86f, cy + d * 0.86f - sw * 0.16f, STROKE);
    } else {
      // Soft drop shadow
      STROKE.setColor(dark ? 0x55000000 : 0x30881337);
      STROKE.setStrokeWidth(sw * 1.06f);
      canvas.drawCircle(cx, cy + sw * 0.26f, r, STROKE);

      // Sculpted coral-pink ring
      setStrokeShader(new LinearGradient(
          cx - r, cy - r, cx + r, cy + r,
          dark ? 0xffffa6cf : 0xffff6aa8,
          dark ? 0xffdb2777 : 0xffbe123c,
          Shader.TileMode.CLAMP));
      STROKE.setStrokeWidth(sw);
      canvas.drawCircle(cx, cy, r, STROKE);
      STROKE.setShader(null);

      // Glossy specular top-left arc
      TMP_A.set(cx - r, cy - r, cx + r, cy + r);
      STROKE.setColor(0x7affffff);
      STROKE.setStrokeWidth(Math.max(1f, sw * 0.28f));
      canvas.drawArc(TMP_A, 208f, 78f, false, STROKE);
    }
  }

  /** Draws crisp glowing corner target brackets around a square cell. */
  static void drawCornerBrackets(Canvas canvas, float left, float top, float size,
      int color, float strokeW) {
    float inset = strokeW * 0.7f;
    float l = left + inset;
    float t = top + inset;
    float r = left + size - inset;
    float b = top + size - inset;
    float arm = size * 0.24f;
    STROKE.setColor(color);
    STROKE.setStrokeWidth(strokeW);
    // Top-left
    canvas.drawLine(l, t + arm, l, t, STROKE);
    canvas.drawLine(l, t, l + arm, t, STROKE);
    // Top-right
    canvas.drawLine(r - arm, t, r, t, STROKE);
    canvas.drawLine(r, t, r, t + arm, STROKE);
    // Bottom-left
    canvas.drawLine(l, b - arm, l, b, STROKE);
    canvas.drawLine(l, b, l + arm, b, STROKE);
    // Bottom-right
    canvas.drawLine(r - arm, b, r, b, STROKE);
    canvas.drawLine(r, b, r, b - arm, STROKE);
  }

  /** Draws a crisp 4-point diamond studio sparkle accent. */
  static void drawSparkle(Canvas canvas, float cx, float cy, float r, int color) {
    PATH_B.reset();
    float inner = r * 0.24f;
    PATH_B.moveTo(cx, cy - r);
    PATH_B.quadTo(cx + inner, cy - inner, cx + r, cy);
    PATH_B.quadTo(cx + inner, cy + inner, cx, cy + r);
    PATH_B.quadTo(cx - inner, cy + inner, cx - r, cy);
    PATH_B.quadTo(cx - inner, cy - inner, cx, cy - r);
    PATH_B.close();
    FILL.setShader(null);
    FILL.setColor(color);
    canvas.drawPath(PATH_B, FILL);
  }

  /** Draws a clean 5-point vector star centered at (cx, cy). */
  static void drawStar(Canvas canvas, float cx, float cy, float outerR, int fillCol, int strokeCol) {
    PATH_B.reset();
    float innerR = outerR * 0.44f;
    for (int i = 0; i < 10; i++) {
      double angle = -Math.PI * 0.5 + i * Math.PI / 5.0;
      float rad = (i % 2 == 0) ? outerR : innerR;
      float x = cx + (float) (Math.cos(angle) * rad);
      float y = cy + (float) (Math.sin(angle) * rad);
      if (i == 0) PATH_B.moveTo(x, y);
      else PATH_B.lineTo(x, y);
    }
    PATH_B.close();
    FILL.setShader(null);
    FILL.setColor(fillCol);
    canvas.drawPath(PATH_B, FILL);
    if (strokeCol != 0) {
      STROKE.setColor(strokeCol);
      STROKE.setStrokeWidth(Math.max(1f, outerR * 0.12f));
      canvas.drawPath(PATH_B, STROKE);
    }
  }

  static int blendColor(int c1, int c2, float ratio) {
    float inv = 1f - ratio;
    int a = Math.round(Color.alpha(c1) * inv + Color.alpha(c2) * ratio);
    int r = Math.round(Color.red(c1) * inv + Color.red(c2) * ratio);
    int g = Math.round(Color.green(c1) * inv + Color.green(c2) * ratio);
    int b = Math.round(Color.blue(c1) * inv + Color.blue(c2) * ratio);
    return Color.argb(a, r, g, b);
  }

  static int darkenColor(int color, float factor) {
    int r = Math.max(0, Math.min(255, Math.round(Color.red(color) * factor)));
    int g = Math.max(0, Math.min(255, Math.round(Color.green(color) * factor)));
    int b = Math.max(0, Math.min(255, Math.round(Color.blue(color) * factor)));
    return Color.argb(Color.alpha(color), r, g, b);
  }

  private static final BoardArt CATALOG_BOARD_ART = new BoardArt();

  /** Scalable faces and symbols shared by the arcade boards. */
  static final class ArcadeArt {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shape = new Path();
    private final java.util.Map<Long, Shader> gradients = new java.util.HashMap<>();
    private final Shader mine = new RadialGradient(-.12f, -.16f, .68f,
        new int[] {0xff667694, 0xff232c43, 0xff0b1120}, null, Shader.TileMode.CLAMP);
    private final Shader apple = new RadialGradient(-.16f, -.21f, .75f,
        new int[] {0xffff867b, 0xffed334f, 0xff8e153b}, null, Shader.TileMode.CLAMP);

    void face(Canvas c, float x, float y, float w, float h, float radius,
        int top, int bottom, int rim, float depth) {
      if (w <= 0f || h <= 0f) return;
      long key = ((long) top << 32) | (bottom & 0xffffffffL);
      Shader shader = gradients.get(key);
      if (shader == null) {
        shader = new LinearGradient(0f, 0f, .23f, 1f, top, bottom, Shader.TileMode.CLAMP);
        gradients.put(key, shader);
      }
      int restore = c.save();
      c.translate(x, y);
      c.scale(w, h);
      float rx = radius / w, ry = radius / h;
      paint.setStyle(Paint.Style.FILL);
      paint.setShader(null);
      paint.setColor(0x52050916);
      c.drawRoundRect(0f, depth, 1f, 1f + depth, rx, ry, paint);
      paint.setColor(Color.WHITE);
      paint.setShader(shader);
      c.drawRoundRect(0f, 0f, 1f, 1f, rx, ry, paint);
      paint.setShader(null);
      paint.setStyle(Paint.Style.STROKE);
      paint.setColor(rim);
      paint.setStrokeWidth(.018f);
      c.drawRoundRect(.013f, .013f, .987f, .987f, rx, ry, paint);
      paint.setStyle(Paint.Style.FILL);
      c.restoreToCount(restore);
    }

    void flag(Canvas c, float x, float y, float size) {
      int save = c.save();
      c.translate(x, y);
      c.scale(size, size);
      paint.setColor(0xb01d2b45);
      c.drawOval(-.30f, .22f, .23f, .33f, paint);
      paint.setStrokeWidth(.075f);
      paint.setStrokeCap(Paint.Cap.ROUND);
      paint.setColor(0xffebf1ff);
      c.drawLine(-.13f, -.29f, -.13f, .24f, paint);
      shape.reset();
      shape.moveTo(-.10f, -.33f);
      shape.lineTo(.34f, -.13f);
      shape.lineTo(-.10f, .06f);
      shape.close();
      paint.setColor(0xffff4672);
      c.drawPath(shape, paint);
      paint.setColor(0xffffa0ba);
      paint.setStrokeWidth(.033f);
      c.drawLine(-.06f, -.27f, .24f, -.13f, paint);
      c.restoreToCount(save);
    }

    void mine(Canvas c, float x, float y, float size, boolean active) {
      int save = c.save();
      c.translate(x, y);
      c.scale(size, size);
      paint.setColor(0xff25324a);
      paint.setStrokeWidth(.069f);
      for (int i = 0; i < 8; i++) {
        double a = i * Math.PI / 4.0;
        float dx = (float) Math.cos(a), dy = (float) Math.sin(a);
        c.drawLine(dx * .18f, dy * .18f, dx * .38f, dy * .38f, paint);
      }
      paint.setColor(Color.WHITE);
      paint.setShader(mine);
      c.drawCircle(0f, 0f, .27f, paint);
      paint.setShader(null);
      paint.setColor(active ? 0xffffe6ae : 0xffd6e9ff);
      c.drawCircle(-.069f, -.072f, .077f, paint);
      c.restoreToCount(save);
    }

    void apple(Canvas c, float x, float y, float size, float pulse) {
      int save = c.save();
      c.translate(x, y);
      c.scale(size, size);
      paint.setColor(0x42071815);
      c.drawOval(-.42f, .25f, .42f, .44f, paint);
      paint.setColor(Color.WHITE);
      paint.setShader(apple);
      c.drawOval(-.38f, -.22f, .10f, .36f, paint);
      c.drawOval(-.11f, -.22f, .38f, .36f, paint);
      paint.setShader(null);
      paint.setStrokeCap(Paint.Cap.ROUND);
      paint.setStrokeWidth(.075f);
      paint.setColor(0xffb9774b);
      c.drawLine(-.015f, -.19f, .055f, -.40f, paint);
      int leaf = c.save();
      c.rotate(-34f, .16f, -.36f);
      paint.setColor(0xff92f27c);
      c.drawOval(.015f, -.42f, .34f, -.29f, paint);
      c.restoreToCount(leaf);
      paint.setColor(0x00fff5e5 | (Math.round(115 + 110 * pulse) << 24));
      c.drawOval(-.26f, -.13f, -.13f, -.025f, paint);
      c.restoreToCount(save);
    }
  }

  static void drawOthelloCardArt(Canvas c, float w, float h, float d) {
    if (w <= 0f || h <= 0f) return;
    float cell = Math.min(w / 9.25f, h / 9.25f);
    CATALOG_BOARD_ART.drawOthello(
        c, (w - 8f * cell) / 2f, (h - 8f * cell) / 2f, cell,
        (row, col) -> BoardArt.OTHELLO_PREVIEW[row].charAt(col) - '0',
        null, 0f);
  }

  static void drawConnect4CardArt(Canvas c, float w, float h, float d) {
    if (w <= 0f || h <= 0f) return;
    float cell = Math.min(w / 8.15f, h / 7.05f);
    CATALOG_BOARD_ART.drawConnect4(
        c, (w - 7f * cell) / 2f, (h - 6f * cell) / 2f, cell,
        (row, col) -> BoardArt.CONNECT4_PREVIEW[row].charAt(col) - '0');
  }

  static final class BoardArt {
    interface Cells { int at(int row, int col); }
    interface LegalMoves { boolean at(int row, int col); }

    private static final String[] OTHELLO_PREVIEW = {
        "00000000", "00000000", "00010000", "00121000",
        "00012000", "00021100", "00001000", "00000000"
    };

    private static final String[] CONNECT4_PREVIEW = {
        "0000000", "0000000", "0001000",
        "0002100", "0011200", "0122120"
    };

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcBounds = new RectF();
    private final Path feltLight = new Path();
    private final Path feltDark = new Path();
    private final Path blueFace = new Path();

    private final Shader wood = linear(-.3f, -.3f, 7.5f, 8.3f,
        0xFFE9B47B, 0xFF88502F, 0xFF402014, 0xFFB97544, 0xFF512819);
    private final Shader felt = radial(2.9f, 2.2f, 7.4f,
        0xFF198362, 0xFF0D5F49, 0xFF063C32);
    private final Shader blue = linear(0f, -.22f, 3.1f, 6.22f,
        0xFF72ADFF, 0xFF316EE0, 0xFF1A49B2, 0xFF102B7A);
    private final Shader wellBevel = linear(0f, -.44f, 0f, .44f,
        0xFF102D76, 0xFF16489E, 0xFF71A9F9);
    private final Shader well = radial(-.11f, -.20f, .67f,
        0xFF08193D, 0xFF132F61, 0xFF2C5490);
    private final Shader gloss = radial(-.28f, -.33f, 1.08f,
        0xBFFFFFFF, 0x35FFFFFF, 0x00FFFFFF);

    private final int[] discEdges = { 0xFF070B10, 0xFF929E9C, 0xFF790D28, 0xFF965114 };
    private final int[] discRings = { 0xFF78828A, 0xFFE0E7DE, 0xFFFF8591, 0xFFFFE398 };
    private final Shader[] discFaces = {
        linear(-.62f, -.79f, .61f, .86f, 0xFF536074, 0xFF222A36, 0xFF080B11),
        linear(-.62f, -.79f, .61f, .86f, 0xFFFFFFFF, 0xFFF3F2E6, 0xFFBCC6C4),
        linear(-.62f, -.79f, .61f, .86f, 0xFFFF8185, 0xFFE82B48, 0xFF9B1339),
        linear(-.62f, -.79f, .61f, .86f, 0xFFFFF0A3, 0xFFFFC630, 0xFFE88416)
    };

    BoardArt() {
      java.util.Random grain = new java.util.Random(47191L);
      for (int i = 0; i < 2200; i++) {
        float x = .045f + grain.nextFloat() * 7.91f;
        float y = .045f + grain.nextFloat() * 7.91f;
        float r = .004f + grain.nextFloat() * .012f;
        Path layer = (i & 1) == 0 ? feltLight : feltDark;
        layer.addOval(x - r, y - r * .55f, x + r, y + r * .55f, Path.Direction.CW);
      }
      blueFace.setFillType(Path.FillType.EVEN_ODD);
      blueFace.addRoundRect(-.21f, -.22f, 7.21f, 6.23f, .34f, .34f, Path.Direction.CW);
      for (int row = 0; row < 6; row++) {
        for (int col = 0; col < 7; col++) {
          blueFace.addCircle(col + .5f, row + .5f, .414f, Path.Direction.CW);
        }
      }
    }

    boolean drawOthello(Canvas c, float left, float top, float cell, Cells cells, LegalMoves legalMoves, float pulse) {
      return drawOthello(c, left, top, cell, cells, legalMoves, pulse, -1, 0L, 1f);
    }

    boolean drawOthello(Canvas c, float left, float top, float cell, Cells cells, LegalMoves legalMoves,
        float pulse, int placed, long flipped, float progress) {
      if (cell <= 0f) return false;
      int save = c.save();
      c.translate(left, top);
      c.scale(cell, cell);
      round(c, -.36f, -.23f, 8.36f, 8.48f, .34f, 0x18000000, null);
      round(c, -.30f, -.24f, 8.30f, 8.36f, .30f, 0x39000000, null);
      round(c, -.26f, -.26f, 8.26f, 8.30f, .27f, 0, wood);
      round(c, -.12f, -.12f, 8.12f, 8.12f, .16f, 0xFF321E17, null);
      round(c, -.055f, -.055f, 8.055f, 8.055f, .105f, 0xFF092C26, null);
      round(c, 0f, 0f, 8f, 8f, .07f, 0, felt);
      fill(0x220C2721, null); c.drawPath(feltDark, paint);
      fill(0x25B3F4CA, null); c.drawPath(feltLight, paint);
      for (int i = 1; i < 8; i++) {
        stroke(0x47092C25, .027f);
        c.drawLine(i, .02f, i, 7.98f, paint); c.drawLine(.02f, i, 7.98f, i, paint);
        stroke(0x23A8E1BB, .012f);
        c.drawLine(i + .022f, .02f, i + .022f, 7.98f, paint); c.drawLine(.02f, i + .022f, 7.98f, i + .022f, paint);
      }
      for (int row = 2; row <= 6; row += 4) {
        for (int col = 2; col <= 6; col += 4) {
          circle(c, col, row + .018f, .068f, 0x4488D7A5, null);
          circle(c, col, row, .056f, 0xFF063027, null);
        }
      }
      boolean hasMarker = false;
      for (int row = 0; row < 8; row++) {
        for (int col = 0; col < 8; col++) {
          int value = cells.at(row, col);
          float x = col + .5f, y = row + .5f;
          int square = row * 8 + col;
          if (value == 1 || value == 2) {
            if (progress < 1f && (flipped & (1L << square)) != 0L) {
              int transform = c.save();
              float width = Math.max(.10f, Math.abs((float) Math.cos(Math.PI * progress)));
              c.scale(width, 1f, x, y);
              disc(c, x, y, .414f, progress < .5f ? 2 - value : value - 1);
              c.restoreToCount(transform);
            } else {
              float scale = square == placed ? 1f - .38f * (1f - progress) * (1f - progress) : 1f;
              disc(c, x, y, .414f * scale, value - 1);
            }
          } else if (value == 0 && legalMoves != null && legalMoves.at(row, col)) {
            marker(c, x, y, pulse);
            hasMarker = true;
          }
        }
      }
      c.restoreToCount(save);
      return hasMarker;
    }

    void drawConnect4(Canvas c, float left, float top, float cell, Cells cells) {
      drawConnect4(c, left, top, cell, cells, -1, -1, 1f);
    }

    void drawConnect4(Canvas c, float left, float top, float cell, Cells cells,
        int dropRow, int dropCol, float progress) {
      if (cell <= 0f) return;
      int save = c.save();
      c.translate(left, top);
      c.scale(cell, cell);
      round(c, -.33f, -.17f, 7.33f, 6.44f, .38f, 0x19000000, null);
      round(c, -.27f, -.17f, 7.27f, 6.36f, .34f, 0x40030A24, null);
      round(c, -.23f, -.21f, 7.23f, 6.30f, .35f, 0xFF10245D, null);
      round(c, -.18f, -.19f, 7.18f, 6.20f, .29f, 0xFF081B42, null);
      for (int row = 0; row < 6; row++) {
        for (int col = 0; col < 7; col++) {
          int slot = c.save();
          c.translate(col + .5f, row + .5f);
          circle(c, 0f, 0f, .435f, 0, wellBevel);
          circle(c, 0f, .012f, .371f, 0, well);
          int value = cells.at(row, col);
          if ((value == 1 || value == 2) && (progress >= 1f || row != dropRow || col != dropCol)) {
            disc(c, 0f, .006f, .345f, value + 1);
          }
          c.restoreToCount(slot);
        }
      }
      fill(0, blue); c.drawPath(blueFace, paint);
      stroke(0x80B4D8FF, .022f); c.drawRoundRect(-.182f, -.19f, 7.182f, 6.192f, .32f, .32f, paint);
      for (int row = 0; row < 6; row++)
        for (int col = 0; col < 7; col++)
          arc(c, col + .5f, row + .5f, .421f, 25f, 132f, .019f, 0x7BAED5FF);
      if (progress < 1f && dropRow >= 0) {
        float fall = Math.min(1f, progress / .84f);
        float rebound = progress > .84f ? .12f * (float) Math.sin(Math.PI * (progress - .84f) / .16f) : 0f;
        float y = .12f + (dropRow + .386f) * fall * fall - rebound;
        disc(c, dropCol + .5f, y, .345f, cells.at(dropRow, dropCol) + 1);
      }
      c.restoreToCount(save);
    }

    private void disc(Canvas c, float x, float y, float radius, int palette) {
      int save = c.save();
      c.translate(x, y); c.scale(radius, radius);
      fill(0x23000000, null); c.drawOval(-1.05f, -.75f, 1.08f, 1.23f, paint);
      fill(0x64000000, null); c.drawOval(-.99f, -.75f, 1.02f, 1.13f, paint);
      circle(c, 0f, .084f, 1f, discEdges[palette], null);
      circle(c, 0f, 0f, .976f, 0, discFaces[palette]);
      circle(c, 0f, 0f, .944f, 0, gloss);
      stroke(discRings[palette], .027f); c.drawCircle(0f, 0f, .774f, paint);
      arc(c, 0f, 0f, .897f, 210f, 85f, .041f, 0xC5FFFFFF);
      arc(c, 0f, 0f, .89f, 25f, 108f, .038f, 0x36000000);
      c.restoreToCount(save);
    }

    private void marker(Canvas c, float x, float y, float pulse) {
      float alpha = Math.max(0f, Math.min(1f, pulse));
      stroke(0x173CF2AA, .075f); c.drawCircle(x, y, .223f + .048f * alpha, paint);
      stroke(0xFF102D23, .062f); c.drawCircle(x, y, .205f, paint);
      stroke(0x00A6FFCE | (Math.round(187f + 68f * alpha) << 24), .030f); c.drawCircle(x, y, .205f, paint);
      circle(c, x, y, .036f, 0xDDB5FFD7, null);
    }

    private void round(Canvas c, float l, float t, float r, float b, float radius, int color, Shader shader) {
      fill(color, shader); c.drawRoundRect(l, t, r, b, radius, radius, paint);
    }
    private void circle(Canvas c, float x, float y, float radius, int color, Shader shader) {
      fill(color, shader); c.drawCircle(x, y, radius, paint);
    }
    private void arc(Canvas c, float x, float y, float radius, float start, float sweep, float width, int color) {
      stroke(color, width); arcBounds.set(x - radius, y - radius, x + radius, y + radius); c.drawArc(arcBounds, start, sweep, false, paint);
    }
    private void fill(int color, Shader shader) {
      paint.setStyle(Paint.Style.FILL); paint.setShader(shader); paint.setColor(shader == null ? color : 0xFFFFFFFF);
    }
    private void stroke(int color, float width) {
      paint.setShader(null); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(width); paint.setStrokeCap(Paint.Cap.ROUND); paint.setColor(color);
    }
    private static Shader linear(float x0, float y0, float x1, float y1, int... colors) {
      return new LinearGradient(x0, y0, x1, y1, colors, null, Shader.TileMode.CLAMP);
    }
    private static Shader radial(float x, float y, float radius, int... colors) {
      return new RadialGradient(x, y, radius, colors, null, Shader.TileMode.CLAMP);
    }
  }
}

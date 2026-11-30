package app.kinnect.live;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Centralized motion accessibility gate, subtle press/haptic feedback, and
 * geometry-matched shimmer skeleton builders.
 */
final class UiMotion {
  private UiMotion() {}

  static boolean enabled(Context context) {
    try {
      return ValueAnimator.areAnimatorsEnabled();
    } catch (Throwable ignored) {
      return false;
    }
  }

  static long duration(Context context, long ms) {
    return enabled(context) ? Math.max(0L, ms) : 0L;
  }

  static void hapticTap(View view) {
    if (view == null) return;
    try {
      view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    } catch (Throwable ignored) {}
  }

  static void hapticTick(View view) {
    if (view == null) return;
    try {
      view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    } catch (Throwable ignored) {}
  }

  static void attachTactile(View view) {
    attachTactile(view, 0.97f, true);
  }

  static void attachTactile(View view, final float pressedScale, final boolean withHaptic) {
    if (view == null) return;
    view.setOnTouchListener((v, event) -> {
      int action = event.getActionMasked();
      if (action == MotionEvent.ACTION_DOWN) {
        if (withHaptic) hapticTap(v);
        if (enabled(v.getContext())) {
          v.animate().scaleX(pressedScale).scaleY(pressedScale).setDuration(WebDesign.MOTION_FAST).start();
        }
      } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
        if (enabled(v.getContext())) {
          v.animate().scaleX(1f).scaleY(1f).setDuration(WebDesign.MOTION_BASE).start();
        } else {
          v.setScaleX(1f);
          v.setScaleY(1f);
        }
      }
      return false;
    });
  }

  private static int dp(Context c, int n) {
    return Math.round(n * c.getResources().getDisplayMetrics().density * WebDesign.UI_SCALE);
  }

  private static GradientDrawable round(Context c, int color, int radiusDp, int strokeColor) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(radiusDp >= 999 ? dp(c, 999) : dp(c, radiusDp));
    if (strokeColor != 0) {
      d.setStroke(Math.max(1, dp(c, 1)), strokeColor);
    }
    return d;
  }

  /** Smooth diagonal shimmer sweep over a skeleton container; respects UiMotion.enabled(). */
  static final class ShimmerFrame extends FrameLayout {
    private final Paint shimmerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix shaderMatrix = new Matrix();
    private LinearGradient gradient;
    private int lastWidth;
    private float progress = -1f;
    private ValueAnimator animator;
    private final int highlightColor;

    ShimmerFrame(Context c, int highlightColor) {
      super(c);
      this.highlightColor = highlightColor;
      setWillNotDraw(false);
    }

    private void startIfNeeded() {
      if (!enabled(getContext()) || animator != null || !isAttachedToWindow()) return;
      animator = ValueAnimator.ofFloat(-0.6f, 1.6f);
      animator.setDuration(1350L);
      animator.setRepeatCount(ValueAnimator.INFINITE);
      animator.setInterpolator(new LinearInterpolator());
      animator.addUpdateListener(a -> {
        progress = (Float) a.getAnimatedValue();
        postInvalidateOnAnimation();
      });
      animator.start();
    }

    private void stopShimmer() {
      if (animator != null) {
        animator.cancel();
        animator = null;
      }
      progress = -1f;
    }

    @Override
    protected void onAttachedToWindow() {
      super.onAttachedToWindow();
      startIfNeeded();
    }

    @Override
    protected void onDetachedFromWindow() {
      stopShimmer();
      super.onDetachedFromWindow();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
      super.dispatchDraw(canvas);
      if (animator == null || progress < -0.55f || getWidth() <= 0 || getHeight() <= 0) return;
      int w = getWidth();
      if (gradient == null || lastWidth != w) {
        lastWidth = w;
        float band = Math.max(dp(getContext(), 96), w * 0.48f);
        gradient = new LinearGradient(
            0f, 0f, band, dp(getContext(), 28),
            new int[] { 0x00ffffff, highlightColor, 0x00ffffff },
            new float[] { 0f, 0.5f, 1f },
            Shader.TileMode.CLAMP);
        shimmerPaint.setShader(gradient);
      }
      shaderMatrix.reset();
      shaderMatrix.setTranslate(progress * w, 0f);
      gradient.setLocalMatrix(shaderMatrix);
      canvas.drawRect(0, 0, w, getHeight(), shimmerPaint);
    }
  }

  private static View bar(Context c, int fill, int radiusDp, int widthPx, int heightPx, int topMarginPx) {
    View v = new View(c);
    v.setBackground(round(c, fill, radiusDp, 0));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(widthPx, heightPx);
    lp.topMargin = topMarginPx;
    v.setLayoutParams(lp);
    return v;
  }

  private static View postSkeletonCard(Context c, int v, boolean includeMedia) {
    int cardCol = WebDesign.CARD[v];
    int washCol = WebDesign.WASH[v];
    int lineCol = WebDesign.LINE[v];
    int highlight = v == 1 ? 0x16ffffff : 0x44ffffff;

    ShimmerFrame wrap = new ShimmerFrame(c, highlight);
    wrap.setBackground(round(c, cardCol, WebDesign.CARD_RADIUS, lineCol));
    wrap.setClipToOutline(true);

    LinearLayout card = new LinearLayout(c);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14));

    LinearLayout header = new LinearLayout(c);
    header.setOrientation(LinearLayout.HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    View avatar = new View(c);
    avatar.setBackground(round(c, washCol, 999, 0));
    header.addView(avatar, new LinearLayout.LayoutParams(dp(c, 40), dp(c, 40)));

    LinearLayout meta = new LinearLayout(c);
    meta.setOrientation(LinearLayout.VERTICAL);
    meta.setPadding(dp(c, 10), 0, 0, 0);
    meta.addView(bar(c, washCol, 6, dp(c, 128), dp(c, 12), 0));
    meta.addView(bar(c, washCol, 5, dp(c, 84), dp(c, 10), dp(c, 6)));
    header.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    card.addView(header);

    card.addView(bar(c, washCol, 6, ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 11), dp(c, 12)));
    card.addView(bar(c, washCol, 6, dp(c, 196), dp(c, 11), dp(c, 7)));
    if (includeMedia) {
      // Concentric inner media radius: 24dp outer - 12..16dp padding -> 12dp inner
      card.addView(bar(c, washCol, 12, ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 144), dp(c, 12)));
    }

    wrap.addView(card, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return wrap;
  }

  /** Geometry-matched post/list skeleton replacing plain 4-bar alpha pulse. */
  static View skeletonList(Context c, int cards, String message) {
    int v = WebTheme.isDark(c) ? 1 : 0;
    LinearLayout root = new LinearLayout(c);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setPadding(0, dp(c, 6), 0, dp(c, 12));
    int count = Math.max(1, cards);
    for (int i = 0; i < count; i++) {
      View card = postSkeletonCard(c, v, i == 0);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      lp.bottomMargin = dp(c, 10);
      root.addView(card, lp);
    }
    if (message != null && !message.trim().isEmpty()) {
      TextView caption = new KinnectText(c);
      caption.setText(message);
      caption.setTextSize(12);
      caption.setTextColor(WebDesign.MUTED_STRICT[v]);
      caption.setTypeface(ApprovedTypography.font(c, Typeface.NORMAL));
      caption.setGravity(Gravity.CENTER);
      caption.setPadding(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
      root.addView(caption, new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }
    root.setTag("loading");
    return root;
  }

  /** Immersive dark-stage skeleton for Shorts vertical video viewport. */
  static View shortsSkeleton(Context c) {
    ShimmerFrame stage = new ShimmerFrame(c, 0x16ffffff);
    stage.setBackgroundColor(0xff0d0a1c);

    LinearLayout rail = new LinearLayout(c);
    rail.setOrientation(LinearLayout.VERTICAL);
    rail.setGravity(Gravity.CENTER_HORIZONTAL);
    for (int i = 0; i < 4; i++) {
      View circle = new View(c);
      circle.setBackground(round(c, 0x26ffffff, 999, 0));
      LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(c, 44), dp(c, 44));
      cp.topMargin = i == 0 ? 0 : dp(c, 14);
      rail.addView(circle, cp);
    }
    FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.BOTTOM | Gravity.END);
    rp.setMargins(0, 0, dp(c, 14), dp(c, 84));
    stage.addView(rail, rp);

    LinearLayout meta = new LinearLayout(c);
    meta.setOrientation(LinearLayout.VERTICAL);
    meta.addView(bar(c, 0x2affffff, 6, dp(c, 132), dp(c, 14), 0));
    meta.addView(bar(c, 0x20ffffff, 6, dp(c, 220), dp(c, 12), dp(c, 8)));
    meta.addView(bar(c, 0x1affffff, 6, dp(c, 164), dp(c, 12), dp(c, 6)));
    FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.BOTTOM | Gravity.START);
    mp.setMargins(dp(c, 16), 0, dp(c, 84), dp(c, 28));
    stage.addView(meta, mp);

    stage.setTag("shorts:loading");
    return stage;
  }

  /** Geometry-matched 2-column Store skeleton (hero banner + category chips + 2x2 tiles). */
  static View storeSkeleton(Context c) {
    int v = WebTheme.isDark(c) ? 1 : 0;
    int cardCol = WebDesign.CARD[v];
    int washCol = WebDesign.WASH[v];
    int lineCol = WebDesign.LINE[v];
    int highlight = v == 1 ? 0x16ffffff : 0x44ffffff;

    ShimmerFrame root = new ShimmerFrame(c, highlight);
    LinearLayout col = new LinearLayout(c);
    col.setOrientation(LinearLayout.VERTICAL);

    // Hero banner skeleton (20dp)
    col.addView(bar(c, washCol, 20, ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 92), 0));

    // Pill strip skeleton
    LinearLayout pills = new LinearLayout(c);
    pills.setOrientation(LinearLayout.HORIZONTAL);
    pills.setPadding(0, dp(c, 10), 0, dp(c, 8));
    for (int i = 0; i < 4; i++) {
      View p = new View(c);
      p.setBackground(round(c, washCol, 999, 0));
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, 78), dp(c, 34));
      lp.rightMargin = dp(c, 6);
      pills.addView(p, lp);
    }
    col.addView(pills);

    // 2x2 product grid skeleton (16dp outer tile, 10dp inner art)
    for (int rowIdx = 0; rowIdx < 2; rowIdx++) {
      LinearLayout row = new LinearLayout(c);
      row.setOrientation(LinearLayout.HORIZONTAL);
      LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      rp.topMargin = dp(c, 8);
      for (int colIdx = 0; colIdx < 2; colIdx++) {
        LinearLayout tile = new LinearLayout(c);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(dp(c, 8), dp(c, 8), dp(c, 8), dp(c, 8));
        tile.setBackground(round(c, cardCol, 16, lineCol));
        tile.addView(bar(c, washCol, 10, ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 120), 0));
        tile.addView(bar(c, washCol, 5, dp(c, 96), dp(c, 12), dp(c, 8)));
        tile.addView(bar(c, washCol, 5, dp(c, 64), dp(c, 10), dp(c, 5)));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (colIdx == 0) tp.rightMargin = dp(c, 4);
        else tp.leftMargin = dp(c, 4);
        row.addView(tile, tp);
      }
      col.addView(row, rp);
    }

    root.addView(col, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    root.setTag("store:loading");
    return root;
  }

  /** Geometry-matched Wallet skeleton (hero card + 3 shortcuts + 2 stat tiles + 3 ledger rows). */
  static View walletSkeleton(Context c) {
    int v = WebTheme.isDark(c) ? 1 : 0;
    int cardCol = WebDesign.CARD[v];
    int washCol = WebDesign.WASH[v];
    int lineCol = WebDesign.LINE[v];
    int highlight = v == 1 ? 0x16ffffff : 0x44ffffff;

    ShimmerFrame root = new ShimmerFrame(c, highlight);
    LinearLayout col = new LinearLayout(c);
    col.setOrientation(LinearLayout.VERTICAL);
    col.setPadding(dp(c, 16), dp(c, 8), dp(c, 16), dp(c, 24));

    // Balance hero card
    col.addView(bar(c, washCol, 18, ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 126), 0));

    // 3 shortcuts
    LinearLayout shortcuts = new LinearLayout(c);
    shortcuts.setOrientation(LinearLayout.HORIZONTAL);
    shortcuts.setGravity(Gravity.CENTER);
    shortcuts.setPadding(0, dp(c, 12), 0, dp(c, 8));
    for (int i = 0; i < 3; i++) {
      LinearLayout cell = new LinearLayout(c);
      cell.setOrientation(LinearLayout.VERTICAL);
      cell.setGravity(Gravity.CENTER);
      View orb = new View(c);
      orb.setBackground(round(c, washCol, 999, 0));
      cell.addView(orb, new LinearLayout.LayoutParams(dp(c, 44), dp(c, 44)));
      cell.addView(bar(c, washCol, 5, dp(c, 48), dp(c, 10), dp(c, 6)));
      shortcuts.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    }
    col.addView(shortcuts);

    // 2 stat cards
    LinearLayout stats = new LinearLayout(c);
    stats.setOrientation(LinearLayout.HORIZONTAL);
    for (int i = 0; i < 2; i++) {
      LinearLayout stat = new LinearLayout(c);
      stat.setOrientation(LinearLayout.VERTICAL);
      stat.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
      stat.setBackground(round(c, cardCol, 16, lineCol));
      stat.addView(bar(c, washCol, 5, dp(c, 76), dp(c, 10), 0));
      stat.addView(bar(c, washCol, 6, dp(c, 92), dp(c, 18), dp(c, 8)));
      LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
      if (i == 0) sp.rightMargin = dp(c, 4);
      else sp.leftMargin = dp(c, 4);
      stats.addView(stat, sp);
    }
    col.addView(stats);

    // Ledger list card
    LinearLayout ledger = new LinearLayout(c);
    ledger.setOrientation(LinearLayout.VERTICAL);
    ledger.setPadding(dp(c, 14), dp(c, 10), dp(c, 14), dp(c, 10));
    ledger.setBackground(round(c, cardCol, 16, lineCol));
    for (int i = 0; i < 3; i++) {
      LinearLayout row = new LinearLayout(c);
      row.setOrientation(LinearLayout.HORIZONTAL);
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.setPadding(0, dp(c, 8), 0, dp(c, 8));
      View icon = new View(c);
      icon.setBackground(round(c, washCol, 999, 0));
      row.addView(icon, new LinearLayout.LayoutParams(dp(c, 32), dp(c, 32)));
      LinearLayout copy = new LinearLayout(c);
      copy.setOrientation(LinearLayout.VERTICAL);
      copy.setPadding(dp(c, 10), 0, dp(c, 8), 0);
      copy.addView(bar(c, washCol, 5, dp(c, 112), dp(c, 12), 0));
      copy.addView(bar(c, washCol, 5, dp(c, 74), dp(c, 10), dp(c, 5)));
      row.addView(copy, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
      row.addView(bar(c, washCol, 5, dp(c, 52), dp(c, 12), 0));
      ledger.addView(row);
    }
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.topMargin = dp(c, 14);
    col.addView(ledger, lp);

    root.addView(col, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    root.setTag("wallet:loading");
    return root;
  }
}

package app.kinnect.live;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.util.*;

/**
 * Thin Activity shell around unified StoreUi (CommerceUi UI_SCALE = 0.9f,
 * concentric 16dp/10dp radii,
 * interactivePreviewBanner, shimmer skeleton, and safe bottom navigation
 * insets).
 */
public class StoreActivity extends Activity {
  @Override
  public void setContentView(View view) {
    super.setContentView(CommerceChrome.wrap(this, view));
  }

  @Override
  protected void attachBaseContext(Context base) {
    super.attachBaseContext(I18n.localized(base));
  }

  private JSONObject catalog;
  private String selectedTab = "style";
  private boolean initialResume = true;
  private CommerceUi ui;
  private LinearLayout headerActionHost;
  private LinearLayout body;
  private ScrollView storeScroll;
  private StoreUi storeUi;
  private File pendingSaveFile;
  private Uri pendingSaveUri;
  private String pendingSaveMime, pendingSaveExt;

  private void styleBars() {
    int v = WebTheme.isDark(this) ? 1 : 0;
    UiMetrics.styleSystemBars(this, WebDesign.BG[v], WebDesign.BG[v], v == 0);
  }

  private String tr(String s) {
    return I18n.t(s);
  }

  @Override
  public void onCreate(Bundle saved) {
    setTheme(getResources().getIdentifier(
        WebTheme.isDark(this) ? "Kinnect.App.Dark" : "Kinnect.App.Light", "style", getPackageName()));
    super.onCreate(saved);
    final boolean isDebug = (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    if (isDebug && getIntent() != null && getIntent().getBooleanExtra("ui_review_fixture", false)) {
      NativeApi.enableFixture(this, true);
    }
    styleBars();
    NativeApi.shared.initialize(this, ServerConfig.DEFAULT_ORIGIN);
    JSONObject cached = NativeApi.shared.cachedGet("/api/store");
    if (cached != null) {
      catalog = cached;
      draw();
    } else {
      mountShell();
      if (storeUi != null) {
        storeUi.renderLoading();
      }
    }
    if (storeUi != null) {
      storeUi.reloadInternal(true);
    }
  }

  private void mountShell() {
    ui = new CommerceUi(this);
    LinearLayout root = ui.col();
    root.setBackgroundColor(ui.bg);
    root.addView(storeHeader());

    storeScroll = new ScrollView(this);
    storeScroll.setTag("store:scroll");
    storeScroll.setClipToPadding(false);
    storeScroll.setFillViewport(true);
    body = ui.col();
    final int basePadH = ui.dp(16);
    final int basePadTop = ui.dp(6);
    final int basePadBottom = UiMetrics.dpRaw(this, 24) + ui.dp(24);
    body.setPadding(basePadH, basePadTop, basePadH, basePadBottom);
    storeScroll.addView(body, new ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    root.addView(storeScroll, new LinearLayout.LayoutParams(-1, 0, 1));
    setContentView(root);

    if (storeUi != null) {
      storeUi.close();
    }
    storeUi = new StoreUi(this, body, headerActionHost, null, false);
  }

  private LinearLayout storeHeader() {
    LinearLayout wrap = ui.col();
    wrap.setBackgroundColor(ui.card);
    wrap.setElevation(ui.dp(2));
    LinearLayout line = ui.row();
    line.setPadding(ui.dp(6), 0, ui.dp(12), 0);
    int raw48 = ui.dpRaw(48);
    FrameLayout back = ui.backButton(this::finish);
    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(raw48, raw48);
    bp.rightMargin = ui.dp(4);
    line.addView(back, bp);
    UiMetrics.enforceMinTouchTarget(back);
    TextView title = ui.text("Cửa hàng", WebDesign.TITLE, ui.ink, true);
    title.setSingleLine(true);
    title.setEllipsize(android.text.TextUtils.TruncateAt.END);
    line.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    headerActionHost = ui.row();
    line.addView(headerActionHost, new LinearLayout.LayoutParams(-2, -2));
    wrap.addView(line, new LinearLayout.LayoutParams(-1, Math.max(raw48, ui.dpRaw(UiMetrics.HEADER_HEIGHT))));
    View divider = new View(this);
    divider.setBackgroundColor(WebDesign.LINE[WebTheme.isDark(this) ? 1 : 0]);
    wrap.addView(divider, new LinearLayout.LayoutParams(-1, 1));
    return wrap;
  }

  @Override
  protected void onResume() {
    super.onResume();
    CommerceChrome.refreshAccount(this);
    if (initialResume) {
      initialResume = false;
    } else if (storeUi != null) {
      storeUi.reloadInternal(false);
    }
  }

  private void selectTab(String key) {
    selectedTab = key;
    if (storeUi == null) {
      mountShell();
    }
    if (catalog != null && storeUi.currentCatalog() == null) {
      storeUi.setCatalogAndTab(catalog, key);
    }
    storeUi.selectTabInternal(key);
    catalog = storeUi.currentCatalog();
    if (storeScroll != null) {
      storeScroll.scrollTo(0, 0);
    }
  }

  private void draw() {
    int scrollY = storeScroll == null ? 0 : storeScroll.getScrollY();
    styleBars();
    mountShell();
    if (catalog == null && storeUi != null) {
      catalog = storeUi.currentCatalog();
    }
    storeUi.setCatalogAndTab(catalog, selectedTab);
    storeUi.draw();
    if (UiMotion.enabled(this)) {
      storeScroll.setAlpha(0f);
      storeScroll.setTranslationY(ui.dp(6));
      storeScroll.animate().alpha(1f).translationY(0f).setDuration(160).start();
    }
    final ScrollView current = storeScroll;
    current.post(() -> current.scrollTo(0, scrollY));
  }

  private void showPlan(JSONObject p) {
    if (storeUi == null) {
      mountShell();
    }
    if (catalog != null) {
      storeUi.setCatalogAndTab(catalog, selectedTab);
    }
    storeUi.showPlanInternal(p);
  }

  private void deleteTempExport(File f) {
    if (f == null)
      return;
    try {
      if (f.getName().startsWith("Kinnect-Photo-")
          || f.getAbsolutePath().startsWith(getCacheDir().getAbsolutePath())) {
        f.delete();
      }
    } catch (Exception ignored) {
    }
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (request == 701 && result == RESULT_OK && data != null && data.getData() != null) {
      Intent ed = new Intent(this, PhotoEditActivity.class)
          .setData(data.getData())
          .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
      ed.setClipData(ClipData.newRawUri("photo", data.getData()));
      startActivityForResult(ed, 702);
      return;
    }
    if (request == 700 && result == RESULT_OK && data != null && data.getData() != null) {
      Intent ed = new Intent(this, MediaEditActivity.class)
          .setData(data.getData())
          .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          .putExtra("store_pro", true);
      ed.setClipData(ClipData.newRawUri("video", data.getData()));
      startActivityForResult(ed, 703);
      return;
    }
    if ((request == 702 || request == 703) && result == RESULT_OK && data != null) {
      String imgPath = data.getStringExtra(StudioActivity.EXTRA_IMAGE);
      String vidPath = data.getStringExtra(StudioActivity.EXTRA_VIDEO);
      String path = imgPath != null && !imgPath.isEmpty() ? imgPath : vidPath;
      Uri contentUri = data.getData();
      boolean isVideo = data.hasExtra("media_is_image")
          ? !data.getBooleanExtra("media_is_image", false)
          : (vidPath != null && !vidPath.isEmpty() || (path == null && request == 703));
      deleteTempExport(pendingSaveFile);
      if (path != null) {
        File f = new File(path);
        if (!f.isFile())
          return;
        pendingSaveFile = f;
        pendingSaveUri = null;
        boolean png = path.toLowerCase(Locale.ROOT).endsWith(".png");
        pendingSaveMime = isVideo ? "video/mp4" : png ? "image/png" : "image/jpeg";
        pendingSaveExt = isVideo ? ".mp4" : png ? ".png" : ".jpg";
      } else if (contentUri != null) {
        pendingSaveFile = null;
        pendingSaveUri = contentUri;
        String mime = getContentResolver().getType(contentUri);
        pendingSaveMime = mime != null ? mime : (isVideo ? "video/mp4" : "image/jpeg");
        pendingSaveExt = pendingSaveMime.startsWith("video/") ? ".mp4"
            : pendingSaveMime.equals("image/png") ? ".png" : ".jpg";
      } else {
        return;
      }
      new Sheet(this)
          .setTitle(tr("Đã chỉnh sửa xong"))
          .setMessage(tr("Bạn muốn lưu tệp đã chỉnh sửa về máy?"))
          .setPositiveButton(tr("Lưu về máy"), (d, w) -> {
            try {
              startActivityForResult(
                  new Intent(Intent.ACTION_CREATE_DOCUMENT)
                      .addCategory(Intent.CATEGORY_OPENABLE)
                      .setType(pendingSaveMime)
                      .putExtra(Intent.EXTRA_TITLE, "Kinnect_" + System.currentTimeMillis() + pendingSaveExt),
                  704);
            } catch (Exception e) {
              deleteTempExport(pendingSaveFile);
              pendingSaveFile = null;
              pendingSaveUri = null;
              message(tr("Không mở được nơi lưu tệp."));
            }
          })
          .setNegativeButton(tr("Đóng"), (d, w) -> {
            deleteTempExport(pendingSaveFile);
            pendingSaveFile = null;
            pendingSaveUri = null;
          })
          .setOnCancelListener(d -> {
            deleteTempExport(pendingSaveFile);
            pendingSaveFile = null;
            pendingSaveUri = null;
          })
          .show();
      return;
    }
    if (request == 704) {
      final File srcFile = pendingSaveFile;
      final Uri srcUri = pendingSaveUri;
      pendingSaveFile = null;
      pendingSaveUri = null;
      if (result != RESULT_OK || data == null || data.getData() == null || (srcFile == null && srcUri == null)) {
        deleteTempExport(srcFile);
        message(tr("Đã hủy lưu tệp."));
        return;
      }
      final Uri dest = data.getData();
      new Thread(() -> {
        boolean saved = false;
        try (
            InputStream in = srcFile != null ? new FileInputStream(srcFile)
                : getContentResolver().openInputStream(srcUri);
            OutputStream out = getContentResolver().openOutputStream(dest, "w")) {
          if (in != null && out != null) {
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) != -1;)
              out.write(buf, 0, n);
            out.flush();
            saved = true;
          }
        } catch (Exception ignored) {
        } finally {
          deleteTempExport(srcFile);
        }
        final boolean ok = saved;
        runOnUiThread(() -> {
          if (!isFinishing() && !isDestroyed()) {
            message(ok ? tr("Đã lưu tệp về máy.") : tr("Không lưu được tệp."));
          }
        });
      }, "kinnect-store-save").start();
    }
  }

  public void message(String text) {
    runOnUiThread(() -> {
      if (!isDestroyed() && !SuccessEffects.message(this, text)) {
        Toast.makeText(this, I18n.t(text), Toast.LENGTH_LONG).show();
      }
    });
  }

  @Override
  protected void onDestroy() {
    deleteTempExport(pendingSaveFile);
    pendingSaveFile = null;
    pendingSaveUri = null;
    SuccessEffects.clear(this);
    if (storeUi != null) {
      storeUi.close();
      storeUi = null;
    }
    super.onDestroy();
  }
}

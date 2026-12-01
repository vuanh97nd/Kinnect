package app.kinnect.live;

import android.Manifest;
import android.app.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.*;
import org.json.*;
import org.webrtc.SurfaceViewRenderer;

/**
 * Foreground audio/video calls, interoperable with the web signaling protocol.
 */
final class NativeCalls implements NativeSocket.Events {
    private final Activity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Dialog dialog;
    private LinearLayout root;
    private TextView status;
    private SurfaceViewRenderer local, remote;
    private NativeRtc rtc;
    private String id, requestId, mode, pendingAcceptCallId;
    private boolean incoming, ready, accepted, closed;
    private Runnable permission;
    private android.media.AudioManager audio;
    private int previousMode;
    private boolean previousSpeaker;
    private Object commListener;

    static void applySpeakerRoute(android.media.AudioManager audio, boolean on) {
        if (audio == null)
            return;
        try {
            audio.setMode(android.media.AudioManager.MODE_IN_COMMUNICATION);
            if (Build.VERSION.SDK_INT >= 31) {
                android.media.AudioDeviceInfo target = null, earpiece = null;
                for (android.media.AudioDeviceInfo dev : audio.getAvailableCommunicationDevices()) {
                    int t = dev.getType();
                    if (on && t == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                        target = dev;
                        break;
                    }
                    if (!on && (t == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                            || t == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
                            || t == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET
                            || t == android.media.AudioDeviceInfo.TYPE_USB_HEADSET)) {
                        target = dev;
                        break;
                    }
                    if (!on && t == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
                        earpiece = dev;
                }
                if (target != null)
                    audio.setCommunicationDevice(target);
                else if (!on && earpiece != null)
                    audio.setCommunicationDevice(earpiece);
                else if (!on)
                    audio.clearCommunicationDevice();
            }
            audio.setSpeakerphoneOn(on);
        } catch (Exception ignored) {
        }
    }

    static void clearCommunicationRoute(android.media.AudioManager audio) {
        if (audio == null)
            return;
        try {
            if (Build.VERSION.SDK_INT >= 31)
                audio.clearCommunicationDevice();
        } catch (Exception ignored) {
        }
    }

    private android.media.MediaPlayer ring;
    private android.media.ToneGenerator progressTone;
    private View returnBanner;
    private boolean ending;
    private boolean reconnecting;
    private boolean restartingIce;
    private long reconnectStarted;
    private FrameLayout overlay, callStage, pipBox;
    private boolean inPip, pipSwapped;
    private java.util.function.BooleanSupplier externalBusy;

    void setExternalBusyCheck(java.util.function.BooleanSupplier check) {
        externalBusy = check;
    }

    private final java.util.List<android.animation.Animator> animators = new java.util.ArrayList<>();
    private final Runnable reconnectSound = new Runnable() {
        public void run() {
            if (!reconnecting || dialog == null)
                return;
            cue(android.media.ToneGenerator.TONE_PROP_BEEP2);
            handler.postDelayed(this, 4000);
        }
    };
    private final Runnable reconnectDeadline = () -> {
        if (reconnecting) {
            toast(I18n.t("Không thể nối lại cuộc gọi. Hãy gọi lại."));
            end(true);
        }
    };

    private void reconnect() {
        if (ending || dialog == null || !accepted)
            return;
        if (!reconnecting) {
            reconnecting = true;
            reconnectStarted = System.currentTimeMillis();
            handler.post(reconnectSound);
            handler.postDelayed(reconnectDeadline, 48000);
        }
        if (status != null)
            status.setText(I18n.t("Đang nối lại…"));
    }

    private void restored() {
        if (!ending && reconnecting) {
            reconnecting = false;
            handler.removeCallbacks(reconnectSound);
            handler.removeCallbacks(reconnectDeadline);
            cue(android.media.ToneGenerator.TONE_PROP_ACK);
        }
    }

    boolean isBusy() {
        return (dialog != null && !ending) || (externalBusy != null && externalBusy.getAsBoolean());
    }

    boolean onBackPressed() {
        if (dialog != null && dialog.isShowing() && !inPip) {
            minimize();
            return true;
        }
        return false;
    }

    private void ensureOverlayAttached() {
        if (overlay == null)
            return;
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content != null && overlay.getParent() != content) {
            if (overlay.getParent() instanceof ViewGroup)
                ((ViewGroup) overlay.getParent()).removeView(overlay);
            activity.addContentView(overlay, new FrameLayout.LayoutParams(-1, -1));
        }
    }

    private void setStageChromeVisibility(int vis) {
        if (callStage == null)
            return;
        for (int i = 0; i < callStage.getChildCount(); i++) {
            View v = callStage.getChildAt(i);
            if (v == remote || v == local)
                continue;
            if (vis == View.GONE) {
                v.setVisibility(View.GONE);
            } else {
                if (v == controls) {
                    v.setAlpha(1f);
                    v.setVisibility(incoming && !accepted ? View.GONE : View.VISIBLE);
                } else if (v == incomingBar) {
                    v.setVisibility(incoming && !accepted ? View.VISIBLE : View.GONE);
                } else {
                    v.setVisibility(View.VISIBLE);
                }
            }
        }
    }

    boolean enterPip() {
        if (dialog == null || ending || !accepted || !"video".equals(mode) || inPip || callStage == null
                || !activity.getPackageManager().hasSystemFeature("android.software.picture_in_picture"))
            return false;
        try {
            if (returnBanner != null && returnBanner.getParent() != null)
                ((ViewGroup) returnBanner.getParent()).removeView(returnBanner);
            returnBanner = null;
            ensureOverlayAttached();
            if (callStage.getParent() != overlay) {
                if (callStage.getParent() instanceof ViewGroup)
                    ((ViewGroup) callStage.getParent()).removeView(callStage);
                overlay.addView(callStage, new FrameLayout.LayoutParams(-1, -1));
            }
            overlay.setBackgroundColor(0xff000000);
            if (remote != null)
                remote.setVisibility(pipSwapped ? View.GONE : View.VISIBLE);
            if (local != null)
                local.setVisibility(pipSwapped ? View.VISIBLE : View.GONE);
            if (pipBox != null)
                pipBox.setVisibility(View.GONE);
            overlay.setVisibility(View.VISIBLE);
            overlay.bringToFront();
            setStageChromeVisibility(View.GONE);
            inPip = true;
            boolean entered = activity.enterPictureInPictureMode(
                    new PictureInPictureParams.Builder().setAspectRatio(new android.util.Rational(3, 4)).build());
            if (!entered)
                restorePip(true);
            return entered;
        } catch (RuntimeException error) {
            restorePip(true);
            return false;
        }
    }

    void restorePip() {
        restorePip(true);
    }

    private void restorePip(boolean showDialog) {
        if (!inPip)
            return;
        inPip = false;
        boolean active = dialog != null && !ending;
        if (showDialog && active && overlay != null && callStage != null) {
            ensureOverlayAttached();
            if (remote != null)
                remote.setVisibility(View.VISIBLE);
            if (local != null)
                local.setVisibility(View.VISIBLE);
            if (pipBox != null)
                pipBox.setVisibility(View.VISIBLE);
            setStageChromeVisibility(View.VISIBLE);
            overlay.setVisibility(View.VISIBLE);
            overlay.bringToFront();
        } else if (overlay != null) {
            overlay.setVisibility(View.GONE);
        }
    }

    private void cue(int kind) {
        try {
            final android.media.ToneGenerator tone = new android.media.ToneGenerator(
                    android.media.AudioManager.STREAM_VOICE_CALL, 65);
            tone.startTone(kind, 220);
            new Handler(Looper.getMainLooper()).postDelayed(tone::release, 300);
        } catch (RuntimeException ignored) {
        }
    }

    private final Runnable dialing = new Runnable() {
        public void run() {
            if (dialog == null || accepted)
                return;
            try {
                if (progressTone == null)
                    progressTone = new android.media.ToneGenerator(android.media.AudioManager.STREAM_VOICE_CALL, 55);
                progressTone.startTone(android.media.ToneGenerator.TONE_SUP_RINGTONE, 1000);
            } catch (RuntimeException ignored) {
            }
            handler.postDelayed(this, 3000);
        }
    };

    private void stopDial() {
        handler.removeCallbacks(dialing);
        if (progressTone != null) {
            progressTone.release();
            progressTone = null;
        }
    }

    void attachReturn(ViewGroup parent) {
        ensureOverlayAttached();
        if (returnBanner != null && returnBanner.getParent() != null)
            ((ViewGroup) returnBanner.getParent()).removeView(returnBanner);
        returnBanner = null;
        if (dialog == null || dialog.isShowing())
            return;
        TextView banner = text(I18n.t("Cuộc gọi đang tiếp tục · Chạm để quay lại"), 13);
        banner.setBackgroundColor(0xff5b3fd6);
        banner.setGravity(Gravity.CENTER);
        banner.setOnClickListener(v -> {
            if (dialog != null)
                dialog.show();
            if (returnBanner != null && returnBanner.getParent() != null)
                ((ViewGroup) returnBanner.getParent()).removeView(returnBanner);
        });
        returnBanner = banner;
        if (parent instanceof LinearLayout) {
            parent.addView(banner, Math.min(1, parent.getChildCount()),
                    new LinearLayout.LayoutParams(-1, UiMetrics.dpRaw(activity, 48)));
            UiMetrics.enforceMinTouchTarget(banner, 48);
        }
    }

    private void minimize() {
        if (dialog == null)
            return;
        dialog.hide();
        ViewGroup content = (ViewGroup) activity.findViewById(android.R.id.content);
        if (content != null && content.getChildCount() > 0 && content.getChildAt(0) instanceof ViewGroup)
            attachReturn((ViewGroup) content.getChildAt(0));
    }

    NativeCalls(Activity activity, String origin) {
        this.activity = activity;
        NativeCallEnds.initialize(activity);
        KinnectService.start(activity);
        KinnectService.listen(this);
        handler.post(this::checkPending);
    }

    void checkPending() {
        JSONObject m = KinnectService.pendingIncoming;
        if (m == null)
            return;
        if (dialog == null)
            event(m);
        if (KinnectService.isPendingAcceptFresh() && dialog != null && incoming && !accepted && id != null
                && id.equals(m.optString("callId"))) {
            KinnectService.markPendingAccept(false);
            accept();
        }
    }

    private void accept() {
        stopRing();
        if (incomingBar != null)
            incomingBar.setVisibility(View.GONE);
        if (controls != null)
            controls.setVisibility(View.VISIBLE);
        if (status != null)
            status.setText(I18n.t("Đang kết nối…"));
        KinnectService.cancelCallNotification(activity);
        permissions(() -> media(() -> {
            accepted = true;
            pendingAcceptCallId = id;
            KinnectService.pendingIncoming = null;
            if (KinnectService.isReady()) {
                pendingAcceptCallId = null;
                KinnectService.send(NativeSocket.json("type", "call-accept", "callId", id));
            }
            status.setText(I18n.t("Đang kết nối…"));
        }));
    }

    private void startRing() {
        if (!KinnectService.appVisible || KinnectService.isPendingAcceptFresh())
            return;
        stopRing();
        android.media.AudioManager am = (android.media.AudioManager) activity.getSystemService(Activity.AUDIO_SERVICE);
        int ringerMode = am != null ? am.getRingerMode() : android.media.AudioManager.RINGER_MODE_NORMAL;
        if (ringerMode == android.media.AudioManager.RINGER_MODE_NORMAL) {
            android.media.MediaPlayer mp = null;
            try {
                android.media.AudioAttributes attrs = new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
                mp = new android.media.MediaPlayer();
                mp.setAudioAttributes(attrs);
                try {
                    mp.setDataSource(activity, KinnectService.sound(activity, "kinnect_ring"));
                } catch (Exception fallback) {
                    android.net.Uri sys = android.media.RingtoneManager
                            .getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE);
                    if (sys != null)
                        mp.setDataSource(activity, sys);
                }
                mp.setLooping(true);
                mp.prepare();
                mp.start();
                ring = mp;
            } catch (Exception ignored) {
                if (mp != null && ring != mp) {
                    try {
                        mp.release();
                    } catch (RuntimeException ignored2) {
                    }
                }
            }
        }
        if (ringerMode != android.media.AudioManager.RINGER_MODE_SILENT)
            try {
                android.os.Vibrator v = (android.os.Vibrator) activity.getSystemService(Activity.VIBRATOR_SERVICE);
                if (v != null && v.hasVibrator())
                    v.vibrate(android.os.VibrationEffect.createWaveform(KinnectService.CALL_VIBRATE, 0));
            } catch (Exception ignored) {
            }
    }

    private void stopRing() {
        if (ring != null) {
            try {
                ring.stop();
            } catch (RuntimeException ignored) {
            }
            ring.release();
            ring = null;
        }
        android.os.Vibrator v = (android.os.Vibrator) activity.getSystemService(Activity.VIBRATOR_SERVICE);
        if (v != null)
            v.cancel();
    }

    private TextView text(String value, int size) {
        TextView v = new KinnectText(activity);
        v.setText(value);
        v.setTextColor(0xfff6f0ff);
        v.setTextSize(size);
        v.setPadding(16, 12, 16, 12);
        return v;
    }

    private Button button(String value, Runnable task) {
        Button b = new KinnectButton(activity);
        b.setText(value);
        b.setAllCaps(false);
        b.setOnClickListener(v -> task.run());
        return b;
    }

    private void toast(String value) {
        Toast.makeText(activity, value, Toast.LENGTH_LONG).show();
    }

    void start(JSONObject person, String mode) {
        if (!ready) {
            toast(I18n.t("Đang kết nối dịch vụ cuộc gọi. Thử lại sau giây lát."));
            return;
        }
        if (isBusy()) {
            toast(I18n.t("Bạn đang có cuộc gọi."));
            return;
        }
        this.mode = mode;
        incoming = false;
        open(person);
        permissions(() -> media(() -> {
            requestId = java.util.UUID.randomUUID().toString();
            KinnectService.send(NativeSocket.json("type", "call-start", "to", person.optString("id"), "mode", mode,
                    "requestId", requestId));
            status.setText(I18n.t("Đang gọi…"));
        }));
    }

    private View controls, incomingBar;
    private long connectedAt;
    private boolean speaker;

    private int dp(float v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }

    private GradientDrawable oval(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    private ImageView glyph(String name, int color) {
        ImageView i = new ImageView(activity);
        android.graphics.drawable.Drawable d = WebIcons.load(activity, name);
        d.setTint(color);
        i.setImageDrawable(d);
        return i;
    }

    /** Round control with caption, styled like a phone dialer. */
    private LinearLayout control(String icon, String label, int size, int fill, Runnable task) {
        LinearLayout c = new LinearLayout(activity);
        c.setOrientation(1);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout b = new FrameLayout(activity);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x55ffffff), oval(fill), null));
        b.addView(glyph(icon, 0xffffffff),
                new FrameLayout.LayoutParams(dp(size * .48f), dp(size * .48f), Gravity.CENTER));
        b.setOnClickListener(v -> task.run());
        UiMotion.attachTactile(b);
        c.addView(b, new LinearLayout.LayoutParams(dp(size), dp(size)));
        TextView t = new KinnectText(activity);
        t.setText(I18n.t(label));
        t.setTextSize(12);
        t.setTextColor(0xe6ffffff);
        t.setPadding(0, dp(8), 0, 0);
        t.setMaxLines(2);
        t.setGravity(Gravity.CENTER);
        c.addView(t, new LinearLayout.LayoutParams(-1, dp(42)));
        return c;
    }

    /**
     * Highlighted = solid white with dark glyph (speaker on, mic muted, camera
     * off).
     */
    private void toggle(LinearLayout c, boolean on) {
        FrameLayout b = (FrameLayout) c.getChildAt(0);
        b.setBackground(
                new RippleDrawable(ColorStateList.valueOf(0x55888888), oval(on ? 0xffffffff : 0x33ffffff), null));
        ((ImageView) b.getChildAt(0)).setColorFilter(on ? 0xff1b1240 : 0xffffffff);
    }

    private void open(JSONObject person) {
        ending = false;
        inPip = false;
        pipSwapped = false;
        String name = person == null ? "Kinnect" : person.optString("name", "Kinnect");
        boolean video = !mode.equals("audio");
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        if (overlay != null && overlay.getParent() instanceof ViewGroup)
            ((ViewGroup) overlay.getParent()).removeView(overlay);
        overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(0xff000000);
        overlay.setClickable(true);
        overlay.setFocusable(true);
        overlay.setFocusableInTouchMode(true);
        overlay.setElevation(dp(100));
        FrameLayout stage = new FrameLayout(activity);
        callStage = stage;
        stage.setBackground(video ? new ColorDrawable(0xff0b0b10)
                : new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] { 0xff31343b, 0xff202227, 0xff0e0f12 }));
        remote = new SurfaceViewRenderer(activity);
        local = new SurfaceViewRenderer(activity);
        remote.setZOrderMediaOverlay(false);
        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(1);
        info.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView title = new KinnectText(activity);
        title.setText(name);
        title.setTextColor(0xffffffff);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        title.setMaxLines(2);
        title.setTextSize(video ? 22 : 28);
        title.setAutoSizeTextTypeUniformWithConfiguration(12, video ? 22 : 28, 1,
                android.util.TypedValue.COMPLEX_UNIT_SP);
        status = KinnectText.tabular(new KinnectText(activity));
        status.setText(incoming ? (video ? I18n.t("Cuộc gọi video đến…") : I18n.t("Cuộc gọi thoại đến…"))
                : I18n.t("Đang chuẩn bị…"));
        status.setTextColor(0xffbfc2c9);
        status.setTextSize(13);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(6), 0, 0);
        FrameLayout pipBoxRef = null;
        TextView brandView = null;
        if (video) {
            stage.addView(remote, new FrameLayout.LayoutParams(-1, -1));
            View top = new View(activity);
            top.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] { 0xcc000000, 0x00000000 }));
            stage.addView(top, new FrameLayout.LayoutParams(-1, dp(170), Gravity.TOP));
            View bottom = new View(activity);
            bottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                    new int[] { 0xdd000000, 0x00000000 }));
            stage.addView(bottom, new FrameLayout.LayoutParams(-1, dp(300), Gravity.BOTTOM));
            FrameLayout pipFrame = new FrameLayout(activity);
            pipBoxRef = pipFrame;
            pipBox = pipFrame;
            GradientDrawable pg = new GradientDrawable();
            pg.setCornerRadius(dp(16));
            pg.setColor(0xff1d1b2a);
            pg.setStroke(dp(1), 0x55ffffff);
            pipFrame.setBackground(pg);
            pipFrame.setClipToOutline(true);
            pipFrame.setElevation(dp(6));
            pipFrame.setContentDescription(I18n.t("Đổi khung hình camera"));
            local.setZOrderMediaOverlay(true);
            pipFrame.addView(local, new FrameLayout.LayoutParams(-1, -1));
            pipFrame.setOnClickListener(v -> {
                if (local == null || remote == null || callStage == null || pipBox == null)
                    return;
                pipSwapped = !pipSwapped;
                SurfaceViewRenderer fullView = pipSwapped ? local : remote;
                SurfaceViewRenderer smallView = pipSwapped ? remote : local;
                if (fullView.getParent() instanceof ViewGroup)
                    ((ViewGroup) fullView.getParent()).removeView(fullView);
                if (smallView.getParent() instanceof ViewGroup)
                    ((ViewGroup) smallView.getParent()).removeView(smallView);
                fullView.setZOrderMediaOverlay(false);
                smallView.setZOrderMediaOverlay(true);
                callStage.addView(fullView, 0, new FrameLayout.LayoutParams(-1, -1));
                pipBox.addView(smallView, new FrameLayout.LayoutParams(-1, -1));
            });
            FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(dp(108), dp(156), Gravity.TOP | Gravity.END);
            pp.setMargins(0, dp(140), dp(16), 0);
            stage.addView(pipFrame, pp);
            info.addView(title);
            info.addView(status);
            FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
            ip.setMargins(dp(24), dp(64), dp(24), 0);
            stage.addView(info, ip);
        } else {
            FrameLayout halo = new FrameLayout(activity);
            int size = dp(210);
            for (int k = 0; k < 3; k++) {
                View ring = new View(activity);
                ring.setBackground(oval(0x117f8590));
                halo.addView(ring, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
                if (UiMotion.enabled(activity)) {
                    for (android.animation.ObjectAnimator o : new android.animation.ObjectAnimator[] {
                            android.animation.ObjectAnimator.ofFloat(ring, "scaleX", .55f, 1f),
                            android.animation.ObjectAnimator.ofFloat(ring, "scaleY", .55f, 1f),
                            android.animation.ObjectAnimator.ofFloat(ring, "alpha", .9f, 0f) }) {
                        o.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                        o.setDuration(1800);
                        o.setStartDelay(k * 600L);
                        o.start();
                        animators.add(o);
                    }
                } else {
                    float st = 0.68f + k * 0.14f;
                    ring.setScaleX(st);
                    ring.setScaleY(st);
                    ring.setAlpha(0.45f - k * 0.12f);
                }
            }
            FrameLayout avBox = new FrameLayout(activity);
            GradientDrawable ag = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[] { 0xff626875, 0xff3b404a });
            ag.setShape(GradientDrawable.OVAL);
            ag.setStroke(dp(3), 0x66ffffff);
            avBox.setBackground(ag);
            avBox.setClipToOutline(true);
            TextView av = new KinnectText(activity);
            av.setText(name.isEmpty() ? "K" : name.substring(0, 1).toUpperCase());
            av.setTextSize(46);
            av.setTextColor(0xffffffff);
            av.setTypeface(Typeface.DEFAULT_BOLD);
            av.setGravity(Gravity.CENTER);
            avBox.addView(av, new FrameLayout.LayoutParams(-1, -1));
            String avatarPath = person == null ? "" : person.optString("avatar", "");
            if (!avatarPath.isEmpty() && !"null".equals(avatarPath)) {
                ImageView avImg = new ImageView(activity);
                avImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
                avBox.addView(avImg, new FrameLayout.LayoutParams(-1, -1));
                MediaImageLoader.displayImage(activity, NativeApi.shared, avatarPath, avImg, dp(112),
                        () -> !ending && dialog != null);
            }
            halo.addView(avBox, new FrameLayout.LayoutParams(dp(112), dp(112), Gravity.CENTER));
            info.addView(halo, new LinearLayout.LayoutParams(size, size));
            title.setPadding(0, dp(18), 0, 0);
            info.addView(title);
            info.addView(status);
            FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
            ip.setMargins(dp(24), dp(110), dp(24), 0);
            stage.addView(info, ip);
            TextView brand = new KinnectText(activity);
            brandView = brand;
            brand.setText("KINNECT");
            brand.setLetterSpacing(.3f);
            brand.setTextSize(12);
            brand.setTextColor(0xffa5a8b0);
            brand.setTypeface(Typeface.DEFAULT_BOLD);
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            bp.topMargin = dp(52);
            stage.addView(brand, bp);
        }
        final boolean[] mic = { true }, cam = { true };
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(1);
        bar.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER);
        row.setBaselineAligned(false);
        final LinearLayout[] spk = new LinearLayout[1], micB = new LinearLayout[1], camB = new LinearLayout[1];
        speaker = video;
        spk[0] = control("volume_2", "Loa", 56, 0x33ffffff, () -> {
            speaker = !speaker;
            applySpeakerRoute(audio, speaker);
            toggle(spk[0], speaker);
        });
        toggle(spk[0], speaker);
        micB[0] = control("mic", "Mic", 56, 0x33ffffff, () -> {
            if (rtc == null)
                return;
            mic[0] = !mic[0];
            rtc.microphone(mic[0]);
            toggle(micB[0], !mic[0]);
        });
        LinearLayout endB = control("call_decline", "Kết thúc", 56, 0xffff3b4f, () -> end(true));
        if (video) {
            camB[0] = control("video", "Camera", 56, 0x33ffffff, () -> {
                if (rtc == null)
                    return;
                cam[0] = !cam[0];
                rtc.camera(cam[0]);
                toggle(camB[0], !cam[0]);
            });
            row.addView(camB[0], new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(micB[0], new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(spk[0], new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(endB, new LinearLayout.LayoutParams(0, -2, 1));
            bar.addView(row, new LinearLayout.LayoutParams(-1, -2));
        } else {
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(spk[0], new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(endB, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(micB[0], new LinearLayout.LayoutParams(0, -2, 1));
            bar.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        controls = bar;
        LinearLayout inc = new LinearLayout(activity);
        inc.setGravity(Gravity.CENTER);
        inc.addView(control("call_decline", "Từ chối", 56, 0xffff3b4f, () -> end(true)),
                new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout ok = control(video ? "video" : "call_accept", "Nhận", 56, 0xff22c55e, this::accept);
        inc.addView(ok, new LinearLayout.LayoutParams(0, -2, 1));

        incomingBar = inc;
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        cp.setMargins(dp(16), 0, dp(16), dp(72));
        stage.addView(bar, cp);
        stage.addView(inc, new FrameLayout.LayoutParams(cp));
        bar.setElevation(dp(24));
        inc.setElevation(dp(24));
        bar.setVisibility(incoming ? View.GONE : View.VISIBLE);
        inc.setVisibility(incoming ? View.VISIBLE : View.GONE);
        int raw48 = UiMetrics.dpRaw(activity, 48);
        FrameLayout minimizeCore = new FrameLayout(activity);
        minimizeCore.addView(glyph("chevron_down", 0xffffffff),
                new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        minimizeCore.setContentDescription(I18n.t("Thu nhỏ cuộc gọi"));
        minimizeCore.setOnClickListener(v -> minimize());
        minimizeCore.setLayoutParams(new FrameLayout.LayoutParams(dp(44), dp(44)));
        final FrameLayout minimize = UiMetrics.wrapMinTouchTarget(activity, minimizeCore, 48);
        FrameLayout.LayoutParams minimizeAt = new FrameLayout.LayoutParams(Math.max(dp(44), raw48),
                Math.max(dp(44), raw48), Gravity.TOP | Gravity.LEFT);
        minimizeAt.setMargins(dp(10), dp(10), 0, 0);
        stage.addView(minimize, minimizeAt);
        FrameLayout flip = null;
        if (video) {
            FrameLayout flipCore = new FrameLayout(activity);
            flipCore.setBackground(oval(0x55ffffff));
            flipCore.addView(glyph("flip", 0xffffffff), new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
            flipCore.setContentDescription(I18n.t("Đổi camera"));
            flipCore.setOnClickListener(v -> {
                if (rtc != null)
                    rtc.flip();
            });
            flipCore.setLayoutParams(new FrameLayout.LayoutParams(dp(44), dp(44)));
            flip = UiMetrics.wrapMinTouchTarget(activity, flipCore, 48);
            FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(Math.max(dp(44), raw48),
                    Math.max(dp(44), raw48), Gravity.TOP | Gravity.RIGHT);
            position.setMargins(0, dp(10), dp(10), 0);
            stage.addView(flip, position);
        }
        final FrameLayout flipBtn = flip, pipView = pipBoxRef;
        final TextView brandLabel = brandView;
        stage.setOnApplyWindowInsetsListener((v, i) -> {
            int topInset = Build.VERSION.SDK_INT >= 30 ? i.getInsets(WindowInsets.Type.systemBars()).top
                    : i.getSystemWindowInsetTop();
            int botInset = Build.VERSION.SDK_INT >= 30 ? i.getInsets(WindowInsets.Type.systemBars()).bottom
                    : i.getSystemWindowInsetBottom();
            ((FrameLayout.LayoutParams) bar.getLayoutParams()).bottomMargin = botInset + dp(56);
            ((FrameLayout.LayoutParams) inc.getLayoutParams()).bottomMargin = botInset + dp(56);
            ((FrameLayout.LayoutParams) minimize.getLayoutParams()).topMargin = topInset + dp(10);
            if (flipBtn != null) {
                ((FrameLayout.LayoutParams) flipBtn.getLayoutParams()).topMargin = topInset + dp(10);
                flipBtn.requestLayout();
            }
            ((FrameLayout.LayoutParams) info.getLayoutParams()).topMargin = topInset + dp(video ? 64 : 96);
            if (brandLabel != null) {
                ((FrameLayout.LayoutParams) brandLabel.getLayoutParams()).topMargin = topInset + dp(24);
                brandLabel.requestLayout();
            }
            if (pipView != null) {
                ((FrameLayout.LayoutParams) pipView.getLayoutParams()).topMargin = topInset + dp(140);
                pipView.requestLayout();
            }
            bar.requestLayout();
            inc.requestLayout();
            minimize.requestLayout();
            info.requestLayout();
            return i;
        });
        if (video)
            stage.setOnClickListener(v -> {
                if (!accepted || inPip || controls == null)
                    return;
                final View c = controls;
                c.animate().cancel();
                if (c.getVisibility() == View.VISIBLE && c.getAlpha() > .5f) {
                    if (UiMotion.enabled(activity))
                        c.animate().alpha(0f).setDuration(180).withEndAction(() -> {
                            if (controls == c && !inPip)
                                c.setVisibility(View.GONE);
                        }).start();
                    else {
                        c.setAlpha(0f);
                        c.setVisibility(View.GONE);
                    }
                } else {
                    c.setVisibility(View.VISIBLE);
                    if (UiMotion.enabled(activity)) {
                        c.setAlpha(0f);
                        c.animate().alpha(1f).setDuration(180).start();
                    } else
                        c.setAlpha(1f);
                }
            });
        overlay.addView(stage, new FrameLayout.LayoutParams(-1, -1));
        overlay.setOnKeyListener((v, key, event) -> {
            if (key == android.view.KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == android.view.KeyEvent.ACTION_UP)
                    minimize();
                return true;
            }
            return false;
        });
        activity.addContentView(overlay, new FrameLayout.LayoutParams(-1, -1));
        overlay.requestApplyInsets();
        dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen) {
            @Override
            public boolean isShowing() {
                return overlay != null && overlay.getVisibility() == View.VISIBLE;
            }

            @Override
            public void show() {
                ensureOverlayAttached();
                if (remote != null)
                    remote.setVisibility(View.VISIBLE);
                if (local != null && !inPip)
                    local.setVisibility(View.VISIBLE);
                if (overlay != null) {
                    overlay.setVisibility(View.VISIBLE);
                    overlay.bringToFront();
                    overlay.requestFocus();
                }
            }

            @Override
            public void hide() {
                if (remote != null && !inPip)
                    remote.setVisibility(View.GONE);
                if (local != null && !inPip)
                    local.setVisibility(View.GONE);
                if (overlay != null)
                    overlay.setVisibility(View.GONE);
            }

            @Override
            public void dismiss() {
                if (remote != null)
                    remote.setVisibility(View.GONE);
                if (local != null)
                    local.setVisibility(View.GONE);
                if (overlay != null) {
                    overlay.setVisibility(View.GONE);
                    if (overlay.getParent() instanceof ViewGroup)
                        ((ViewGroup) overlay.getParent()).removeView(overlay);
                }
            }
        };
        dialog.show();
        if (incoming)
            startRing();
        handler.postDelayed(() -> {
            if (dialog != null && !accepted) {
                toast(I18n.t("Cuộc gọi quá thời gian chờ."));
                end(true);
            }
        }, 50000);
    }

    private final Runnable clock = new Runnable() {
        public void run() {
            if (dialog == null || connectedAt == 0)
                return;
            long s = (System.currentTimeMillis() - connectedAt) / 1000;
            if (!reconnecting)
                status.setText(String.format(java.util.Locale.ROOT, "%02d:%02d", s / 60, s % 60));
            handler.postDelayed(this, 1000);
        }
    };

    private void showStatus(String value) {
        if (status == null)
            return;
        if (reconnecting) {
            status.setText(I18n.t("Đang nối lại…"));
            return;
        }
        if (I18n.t("Đã kết nối").equals(value)) {
            if (connectedAt == 0) {
                connectedAt = System.currentTimeMillis();
                handler.post(clock);
            }
            return;
        }
        if (connectedAt == 0)
            status.setText(value);
    }

    private void permissions(Runnable task) {
        boolean camera = mode.equals("audio")
                || activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        boolean mic = activity
                .checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        if (camera && mic) {
            task.run();
            return;
        }
        permission = task;
        activity.requestPermissions(mode.equals("audio") ? new String[] { Manifest.permission.RECORD_AUDIO }
                : new String[] { Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA }, 901);
    }

    void permissionsResult(int[] grants) {
        Runnable task = permission;
        permission = null;
        for (int grant : grants)
            if (grant != PackageManager.PERMISSION_GRANTED) {
                toast(I18n.t("Cần cấp quyền để bắt đầu cuộc gọi."));
                end(true);
                return;
            }
        if (grants.length > 0 && task != null && dialog != null)
            task.run();
        else
            end(true);
    }

    private void restartIce() {
        if (ending || incoming || dialog == null || rtc == null || restartingIce)
            return;
        restartingIce = true;
        final Dialog generation = dialog;
        final NativeRtc currentRtc = rtc;
        NativeApi.shared.call("GET", "/api/call-config", null, null, (config, error, code) -> {
            restartingIce = false;
            if (ending || closed || dialog != generation || rtc != currentRtc || rtc == null)
                return;
            if (error == null && config != null)
                rtc.updateIceServers(config);
            if (ready && !incoming)
                rtc.restart("call");
        }, () -> restartingIce = false);
    }

    private void media(Runnable done) {
        if (rtc != null) {
            done.run();
            return;
        }
        final Dialog generation = dialog;
        NativeApi.shared.call("GET", "/api/call-config", null, null, (config, error, code) -> {
            if (dialog != generation || closed || dialog == null)
                return;
            if (error != null) {
                toast(error);
                end(true);
                return;
            }
            try {
                rtc = new NativeRtc(activity, config, local, remote, new NativeRtc.Events() {
                    public void connection(String state) {
                        if (ending || dialog != generation)
                            return;
                        if (state.equals("CONNECTED") || state.equals("COMPLETED")) {
                            restored();
                            applySpeakerRoute(audio, speaker);
                        } else if (state.equals("DISCONNECTED") || state.equals("FAILED")) {
                            reconnect();
                            if (!incoming && ready && rtc != null)
                                restartIce();
                        }
                    }

                    public void status(String value) {
                        if (!ending && dialog == generation)
                            showStatus(value);
                    }

                    public void signal(String peer, JSONObject payload) {
                        if (ending || dialog != generation)
                            return;
                        try {
                            payload.put("type", "call-signal");
                            payload.put("callId", id);
                            KinnectService.send(payload);
                        } catch (JSONException ignored) {
                        }
                    }
                });
                rtc.media(activity, !mode.equals("audio"));
                audio = (android.media.AudioManager) activity.getSystemService(Activity.AUDIO_SERVICE);
                if (audio != null) {
                    previousMode = audio.getMode();
                    previousSpeaker = audio.isSpeakerphoneOn();
                    applySpeakerRoute(audio, speaker);
                    if (Build.VERSION.SDK_INT >= 31 && commListener == null) {
                        android.media.AudioManager.OnCommunicationDeviceChangedListener l = dev -> {
                            if (!ending && dialog != null && audio != null && speaker && dev != null
                                    && dev.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                                applySpeakerRoute(audio, true);
                            }
                        };
                        commListener = l;
                        audio.addOnCommunicationDeviceChangedListener(activity.getMainExecutor(), l);
                    }
                }
                done.run();
            } catch (Exception e) {
                toast(I18n.t("Không mở được camera/micro."));
                end(true);
            }
        }, () -> {
            if (dialog != generation || closed || dialog == null)
                return;
            toast(I18n.t("Mất kết nối cuộc gọi."));
            end(true);
        });
    }

    public void event(JSONObject m) {
        String type = m.optString("type");
        if (type.equals("call-incoming") && NativeCallEnds.contains(m.optString("callId")))
            return;
        if (type.equals("welcome")) {
            ready = true;
            if (pendingAcceptCallId != null && id != null && id.equals(pendingAcceptCallId) && accepted) {
                pendingAcceptCallId = null;
                KinnectService.send(NativeSocket.json("type", "call-accept", "callId", id));
            } else if (reconnecting && accepted && id != null)
                KinnectService.send(NativeSocket.json("type", "call-resume", "callId", id));
            return;
        }
        if (type.equals("call-incoming")) {
            String incId = m.optString("callId");
            if (dialog != null) {
                if (id != null && id.equals(incId)) {
                    if (accepted || id.equals(pendingAcceptCallId)) {
                        pendingAcceptCallId = null;
                        KinnectService.send(NativeSocket.json("type", "call-accept", "callId", id));
                    }
                    return;
                }
                KinnectService.send(NativeSocket.json("type", "call-decline", "callId", incId));
                return;
            }
            if (externalBusy != null && externalBusy.getAsBoolean()) {
                KinnectService.send(NativeSocket.json("type", "call-decline", "callId", incId));
                if (KinnectService.pendingIncoming != null
                        && incId.equals(KinnectService.pendingIncoming.optString("callId")))
                    KinnectService.clearCall(activity);
                return;
            }
            id = incId;
            mode = m.optString("mode", "video");
            incoming = true;
            accepted = false;
            open(m.optJSONObject("from"));
            return;
        }
        if (type.equals("call-ringing")) {
            if (dialog != null && m.optString("requestId").equals(requestId)) {
                id = m.optString("callId");
                status.setText(I18n.t("Đang đổ chuông…"));
                stopDial();
                handler.post(dialing);
            } else
                KinnectService.send(NativeSocket.json("type", "call-end", "callId", m.optString("callId")));
            return;
        }
        if (type.equals("call-ended") && dialog != null && ((id != null && id.equals(m.optString("callId")))
                || (requestId != null && requestId.equals(m.optString("requestId"))))) {
            String reason = m.optString("reason");
            toast(reason.equals("busy") ? I18n.t("Người này đang bận.")
                    : reason.equals("declined") ? I18n.t("Cuộc gọi bị từ chối.")
                            : reason.equals("unavailable") ? I18n.t("Người này chưa sẵn sàng nhận cuộc gọi.")
                                    : I18n.t("Cuộc gọi đã kết thúc."));
            end(false);
            return;
        }
        if (dialog == null || id == null || !id.equals(m.optString("callId")))
            return;
        if (type.equals("call-reconnecting")) {
            reconnect();
            return;
        }
        if (type.equals("call-resumed")) {
            if (!incoming && rtc != null)
                restartIce();
            return;
        }
        if (type.equals("call-accepted")) {
            if (rtc == null) {
                if (incoming && !accepted) {
                    toast(I18n.t("Cuộc gọi đã được nhận trên thiết bị khác."));
                    end(false);
                }
                return;
            }
            accepted = true;
            pendingAcceptCallId = null;
            stopDial();
            cue(android.media.ToneGenerator.TONE_PROP_ACK);
            status.setText(I18n.t("Đang kết nối…"));
            applySpeakerRoute(audio, speaker);
            if (!incoming)
                rtc.offer("call");
            handler.postDelayed(() -> {
                if (dialog != null && rtc != null && connectedAt == 0 && !reconnecting) {
                    toast(I18n.t("Chưa kết nối được media. Vui lòng thử mạng khác."));
                    end(true);
                }
            }, 35000);
        }
        if (type.equals("call-signal") && rtc != null)
            rtc.signal("call", m);
    }

    public void closed() {
        ready = false;
        if (dialog != null) {
            if (accepted)
                reconnect();
            else {
                toast(I18n.t("Mất kết nối cuộc gọi."));
                end(false);
            }
        }
    }

    private void end(boolean notify) {
        if (ending)
            return;
        ending = true;
        for (android.animation.Animator a : animators)
            a.cancel();
        animators.clear();
        boolean hadCall = dialog != null;
        String endedId = id, endedRequest = requestId;
        boolean decline = incoming && !accepted;
        reconnecting = false;
        restartingIce = false;
        pendingAcceptCallId = null;
        handler.removeCallbacksAndMessages(null);
        if (inPip)
            restorePip(false);
        stopDial();
        stopRing();
        if (returnBanner != null && returnBanner.getParent() != null)
            ((ViewGroup) returnBanner.getParent()).removeView(returnBanner);
        returnBanner = null;
        permission = null;
        Dialog old = dialog;
        dialog = null;
        id = null;
        requestId = null;
        accepted = false;
        connectedAt = 0;
        controls = null;
        incomingBar = null;
        if (endedId != null && KinnectService.pendingIncoming != null
                && endedId.equals(KinnectService.pendingIncoming.optString("callId")))
            KinnectService.clearCall(activity);
        if (notify) {
            if (endedId != null)
                KinnectService
                        .send(NativeSocket.json("type", decline ? "call-decline" : "call-end", "callId", endedId));
            else if (endedRequest != null)
                KinnectService.send(NativeSocket.json("type", "call-cancel", "requestId", endedRequest));
        }
        if (old != null)
            try {
                old.dismiss();
            } catch (Exception ignored) {
            }
        if (overlay != null) {
            overlay.setVisibility(View.GONE);
            if (overlay.getParent() instanceof ViewGroup)
                ((ViewGroup) overlay.getParent()).removeView(overlay);
            overlay = null;
        }
        pipSwapped = false;
        pipBox = null;
        callStage = null;
        local = null;
        remote = null;
        try {
            activity.getWindow()
                    .clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                            | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                            | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
            if (Build.VERSION.SDK_INT >= 27) {
                activity.setShowWhenLocked(false);
                activity.setTurnScreenOn(false);
            }
        } catch (Exception ignored) {
        }
        if (rtc != null) {
            NativeRtc previous = rtc;
            rtc = null;
            previous.close();
        }
        if (audio != null) {
            if (Build.VERSION.SDK_INT >= 31 && commListener != null) {
                try {
                    audio.removeOnCommunicationDeviceChangedListener(
                            (android.media.AudioManager.OnCommunicationDeviceChangedListener) commListener);
                } catch (Exception ignored) {
                }
                commListener = null;
            }
            clearCommunicationRoute(audio);
            audio.setMode(previousMode);
            audio.setSpeakerphoneOn(previousSpeaker);
            audio = null;
        }
        if (hadCall)
            cue(android.media.ToneGenerator.TONE_PROP_NACK);
    }

    void close() {
        closed = true;
        JSONObject ringing = dialog != null && incoming && !accepted ? KinnectService.pendingIncoming : null;
        end(ringing == null);
        if (ringing != null) {
            KinnectService.pendingIncoming = ringing;
            KinnectService.ringAgain();
        }
        KinnectService.unlisten(this);
    }
}

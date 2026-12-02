package app.kinnect.live;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.SoundPool;
import android.os.Build;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/** Manages looping Sky Garden background music, SoundPool SFX, focus ducking, and mute settings. */
final class GardenAudio {
  private static final String PREF_MUSIC = "musicEnabled";
  private static final String PREF_SFX = "sfxEnabled";
  private static final float MUSIC_VOLUME = 0.42f;
  private static final float MUSIC_DUCK_VOLUME = 0.15f;
  private static final String[] CUES = {
      "garden_sfx_tap",
      "garden_sfx_plant",
      "garden_sfx_water",
      "garden_sfx_bug",
      "garden_sfx_harvest",
      "garden_sfx_upgrade"
  };

  private final Context context;
  private final SharedPreferences prefs;
  private final AudioManager audioManager;
  private final Map<String, Integer> soundIds = new HashMap<>();
  private final Map<Integer, Boolean> loaded = new HashMap<>();
  private final Random random = new Random();
  private final AudioManager.OnAudioFocusChangeListener focusListener = this::onAudioFocusChange;

  private SoundPool soundPool;
  private MediaPlayer bgm;
  private AudioFocusRequest focusRequest;
  private boolean musicEnabled;
  private boolean sfxEnabled;
  private boolean active;
  private boolean hasAudioFocus;
  private boolean ducked;
  private boolean released;

  GardenAudio(Context context, SharedPreferences prefs) {
    this.context = context.getApplicationContext();
    this.prefs = prefs;
    this.audioManager = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
    this.musicEnabled = prefs.getBoolean(PREF_MUSIC, true);
    this.sfxEnabled = prefs.getBoolean(PREF_SFX, true);
    initSoundPool();
  }

  static String actionCue(String action) {
    if (action == null) return "garden_sfx_tap";
    switch (action) {
      case "plant":
        return "garden_sfx_plant";
      case "water":
      case "water_friend":
        return "garden_sfx_water";
      case "catch-bug":
      case "catch_bug_friend":
        return "garden_sfx_bug";
      case "harvest":
      case "harvest_friend":
      case "fulfill-order":
      case "buy_seed":
        return "garden_sfx_harvest";
      case "upgrade-pot":
      case "unlock_tier":
        return "garden_sfx_upgrade";
      default:
        return "garden_sfx_tap";
    }
  }

  boolean isMusicEnabled() {
    return musicEnabled;
  }

  boolean isSfxEnabled() {
    return sfxEnabled;
  }

  void setMusicEnabled(boolean enabled) {
    musicEnabled = enabled;
    prefs.edit().putBoolean(PREF_MUSIC, enabled).apply();
    if (enabled && active) startMusic();
    else pauseMusic(true);
  }

  void setSfxEnabled(boolean enabled) {
    sfxEnabled = enabled;
    prefs.edit().putBoolean(PREF_SFX, enabled).apply();
  }

  void onResume() {
    if (released) return;
    active = true;
    if (musicEnabled) startMusic();
  }

  void onPause() {
    active = false;
    pauseMusic(true);
  }

  void release() {
    if (released) return;
    released = true;
    active = false;
    abandonFocus();
    if (bgm != null) {
      try {
        bgm.release();
      } catch (Throwable ignored) {}
      bgm = null;
    }
    if (soundPool != null) {
      try {
        soundPool.release();
      } catch (Throwable ignored) {}
      soundPool = null;
    }
    soundIds.clear();
    loaded.clear();
  }

  void playTap() {
    playCue("garden_sfx_tap");
  }

  void playAction(String action) {
    playCue(actionCue(action));
  }

  private void initSoundPool() {
    try {
      AudioAttributes attrs = new AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_GAME)
          .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
          .build();
      soundPool = new SoundPool.Builder()
          .setMaxStreams(6)
          .setAudioAttributes(attrs)
          .build();
      soundPool.setOnLoadCompleteListener((pool, sampleId, status) -> {
        if (status == 0) loaded.put(sampleId, Boolean.TRUE);
      });
      for (String cue : CUES) {
        int resId = rawId(cue);
        if (resId != 0) {
          int sampleId = soundPool.load(context, resId, 1);
          soundIds.put(cue, sampleId);
        }
      }
    } catch (Throwable ignored) {
      soundPool = null;
    }
  }

  private void playCue(String cue) {
    if (released || !sfxEnabled || soundPool == null) return;
    Integer sampleId = soundIds.get(cue);
    if (sampleId == null || !Boolean.TRUE.equals(loaded.get(sampleId))) return;
    float pitch = ("garden_sfx_tap".equals(cue)
        || "garden_sfx_plant".equals(cue)
        || "garden_sfx_water".equals(cue))
        ? 0.95f + random.nextFloat() * 0.11f
        : 1.0f;
    float gain = "garden_sfx_tap".equals(cue) ? 0.68f : 0.88f;
    try {
      soundPool.play(sampleId, gain, gain, 1, 0, pitch);
    } catch (Throwable ignored) {}
  }

  private void startMusic() {
    if (released || !musicEnabled || !active) return;
    if (!requestFocus()) return;
    try {
      if (bgm == null) {
        int resId = rawId("garden_bgm_sky");
        if (resId == 0) return;
        AssetFileDescriptor afd = context.getResources().openRawResourceFd(resId);
        if (afd == null) return;
        MediaPlayer player = new MediaPlayer();
        try {
          player.setAudioAttributes(new AudioAttributes.Builder()
              .setUsage(AudioAttributes.USAGE_GAME)
              .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
              .build());
          player.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
          player.setLooping(true);
          player.prepare();
          bgm = player;
        } finally {
          afd.close();
        }
      }
      applyMusicVolume();
      if (!bgm.isPlaying()) bgm.start();
    } catch (Throwable ignored) {
      if (bgm != null) {
        try {
          bgm.release();
        } catch (Throwable ignore2) {}
        bgm = null;
      }
    }
  }

  private void pauseMusic(boolean releaseFocus) {
    if (bgm != null) {
      try {
        if (bgm.isPlaying()) bgm.pause();
      } catch (Throwable ignored) {}
    }
    if (releaseFocus) abandonFocus();
  }

  private void applyMusicVolume() {
    if (bgm == null) return;
    float v = ducked ? MUSIC_DUCK_VOLUME : MUSIC_VOLUME;
    try {
      bgm.setVolume(v, v);
    } catch (Throwable ignored) {}
  }

  private boolean requestFocus() {
    if (audioManager == null) return true;
    if (hasAudioFocus) return true;
    try {
      int result;
      if (Build.VERSION.SDK_INT >= 26) {
        if (focusRequest == null) {
          focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
              .setAudioAttributes(new AudioAttributes.Builder()
                  .setUsage(AudioAttributes.USAGE_GAME)
                  .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                  .build())
              .setOnAudioFocusChangeListener(focusListener)
              .build();
        }
        result = audioManager.requestAudioFocus(focusRequest);
      } else {
        result = audioManager.requestAudioFocus(focusListener,
            AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
      }
      hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
      ducked = false;
      return hasAudioFocus;
    } catch (Throwable ignored) {
      return true;
    }
  }

  private void abandonFocus() {
    if (audioManager == null || !hasAudioFocus) return;
    hasAudioFocus = false;
    ducked = false;
    try {
      if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) {
        audioManager.abandonAudioFocusRequest(focusRequest);
      } else {
        audioManager.abandonAudioFocus(focusListener);
      }
    } catch (Throwable ignored) {}
  }

  private void onAudioFocusChange(int change) {
    if (released) return;
    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
      if (change == AudioManager.AUDIOFOCUS_LOSS) hasAudioFocus = false;
      ducked = false;
      pauseMusic(false);
    } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
      ducked = true;
      applyMusicVolume();
    } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
      hasAudioFocus = true;
      ducked = false;
      if (musicEnabled && active) startMusic();
      else applyMusicVolume();
    }
  }

  private int rawId(String name) {
    return context.getResources().getIdentifier(name, "raw", context.getPackageName());
  }
}

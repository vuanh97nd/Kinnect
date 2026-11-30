package app.kinnect.live;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.SoundPool;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Low-latency procedural tabletop & card sound effects engine for Kinnect games.
 * Synthesizes 22050Hz 16-bit mono PCM buffers in memory, caches lightweight WAVs in app cache,
 * and plays polyphonically through Android SoundPool with zero external asset bloat.
 */
final class GameSoundFx {
  private static final int SAMPLE_RATE = 22050;
  private static final String PREFS_NAME = "kinnect_games";
  private static final String PREF_ENABLED = "sound_enabled";
  private static final String SFX_VERSION = "v2_";

  private static final String SFX_STONE = "stone";
  private static final String SFX_CHESS_MOVE = "chess_move";
  private static final String SFX_CHESS_CAPTURE = "chess_capture";
  private static final String SFX_CHECK = "check";
  private static final String SFX_DICE = "dice";
  private static final String SFX_LUDO_STEP = "ludo_step";
  private static final String SFX_LUDO_KICK = "ludo_kick";
  private static final String SFX_CARD_SELECT = "card_select";
  private static final String SFX_CARD_PLAY = "card_play";
  private static final String SFX_SPECIAL = "special";
  private static final String SFX_TURN = "turn";
  private static final String SFX_WIN = "win";
  private static final String SFX_LOSE = "lose";
  private static final String SFX_EMOTE = "emote";

  private final SharedPreferences prefs;
  private final Random rng = new Random();
  private final Map<String, Integer> soundIds = Collections.synchronizedMap(new HashMap<String, Integer>());
  private final Set<Integer> loadedIds = Collections.synchronizedSet(new HashSet<Integer>());

  private volatile SoundPool pool;
  private volatile boolean enabled;
  private volatile boolean released = false;

  GameSoundFx(Context context, String game) {
    Context appCtx = context.getApplicationContext();
    this.prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    this.enabled = prefs.getBoolean(PREF_ENABLED, true);
    initAsync(appCtx, game);
  }

  boolean isEnabled() {
    return enabled;
  }

  boolean toggleEnabled() {
    enabled = !enabled;
    try {
      prefs.edit().putBoolean(PREF_ENABLED, enabled).apply();
    } catch (Throwable ignored) {
    }
    if (enabled) {
      cardSelect();
    }
    return enabled;
  }

  void stone() {
    play(SFX_STONE, 0.78f, randomPitch(0.96f, 1.04f));
  }

  void chessMove() {
    play(SFX_CHESS_MOVE, 0.80f, randomPitch(0.96f, 1.04f));
  }

  void chessCapture() {
    play(SFX_CHESS_CAPTURE, 0.88f, randomPitch(0.97f, 1.03f));
  }

  void check() {
    play(SFX_CHECK, 0.82f, 1.0f);
  }

  void dice() {
    play(SFX_DICE, 0.85f, randomPitch(0.96f, 1.04f));
  }

  void ludoStep() {
    play(SFX_LUDO_STEP, 0.72f, randomPitch(0.95f, 1.06f));
  }

  void ludoKick() {
    play(SFX_LUDO_KICK, 0.88f, 1.0f);
  }

  void cardSelect() {
    play(SFX_CARD_SELECT, 0.56f, randomPitch(0.95f, 1.06f));
  }

  void cardPlay() {
    play(SFX_CARD_PLAY, 0.80f, randomPitch(0.95f, 1.05f));
  }

  void special() {
    play(SFX_SPECIAL, 0.84f, 1.0f);
  }

  void turn() {
    play(SFX_TURN, 0.55f, 1.0f);
  }

  void win() {
    play(SFX_WIN, 0.88f, 1.0f);
  }

  void lose() {
    play(SFX_LOSE, 0.72f, 1.0f);
  }

  void emote() {
    play(SFX_EMOTE, 0.65f, randomPitch(0.96f, 1.05f));
  }

  void tileSlide() { play("tile_slide", 0.57f, 1f); }

  void tileMerge(int value) {
    int octave = 31 - Integer.numberOfLeadingZeros(Math.max(4, value));
    play("tile_merge", 0.75f, 1f + Math.min(10, octave - 2) * 0.035f);
  }

  void mineReveal() { play("mine_reveal", 0.63f, randomPitch(0.96f, 1.05f)); }
  void mineFlag() { play("mine_flag", 0.68f, 1f); }
  void mineBoom() { play("mine_boom", 0.88f, 1f); }
  void snakeEat() { play("snake_eat", 0.75f, 1f); }
  void snakeCrash() { play("snake_crash", 0.78f, 1f); }
  void discDrop() { play("disc_drop", 0.78f, randomPitch(0.95f, 1.05f)); }
  void stoneFlip() { play("stone_flip", 0.65f, 1f); }
  void pebbleSow() { play("pebble_sow", 0.66f, randomPitch(0.92f, 1.09f)); }
  void pebbleCapture() { play("pebble_capture", 0.80f, 1f); }
  void hexJump() { play("hex_jump", 0.68f, randomPitch(0.95f, 1.06f)); }
  void hexCapture() { play("hex_capture", 0.78f, 1f); }

  void release() {
    released = true;
    SoundPool sp = pool;
    pool = null;
    soundIds.clear();
    loadedIds.clear();
    if (sp != null) {
      try {
        sp.release();
      } catch (Throwable ignored) {
      }
    }
  }

  private float randomPitch(float min, float max) {
    return min + rng.nextFloat() * (max - min);
  }

  private void play(String key, float volume, float rate) {
    if (!enabled || released) {
      return;
    }
    SoundPool sp = pool;
    if (sp == null) {
      return;
    }
    Integer sid = soundIds.get(key);
    if (sid == null || !loadedIds.contains(sid)) {
      return;
    }
    try {
      sp.play(sid, volume, volume, 1, 0, rate);
    } catch (Throwable ignored) {
    }
  }

  private void initAsync(Context appCtx, String game) {
    try {
      AudioAttributes attrs = new AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_GAME)
          .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
          .build();
      final SoundPool sp = new SoundPool.Builder()
          .setMaxStreams(6)
          .setAudioAttributes(attrs)
          .build();
      sp.setOnLoadCompleteListener((soundPool, sampleId, status) -> {
        if (status == 0 && !released) {
          loadedIds.add(sampleId);
        }
      });
      this.pool = sp;

      Thread loader = new Thread(() -> {
        try {
          File cacheRoot = appCtx.getCacheDir();
          if (cacheRoot == null || released) {
            return;
          }
          File dir = new File(cacheRoot, "kinnect_game_sfx");
          if (!dir.exists()) {
            dir.mkdirs();
          }
          if (GameActivity.isArcadeGame(game)) {
            loadArcadeSounds(sp, dir, game);
            loadOne(sp, dir, SFX_WIN, synthWin());
            loadOne(sp, dir, SFX_LOSE, synthLose());
            loadOne(sp, dir, SFX_CARD_SELECT, synthCardSelect());
            return;
          }
          loadOne(sp, dir, SFX_STONE, synthStone());
          loadOne(sp, dir, SFX_CHESS_MOVE, synthChessMove());
          loadOne(sp, dir, SFX_CHESS_CAPTURE, synthChessCapture());
          loadOne(sp, dir, SFX_CHECK, synthCheck());
          loadOne(sp, dir, SFX_DICE, synthDice());
          loadOne(sp, dir, SFX_LUDO_STEP, synthLudoStep());
          loadOne(sp, dir, SFX_LUDO_KICK, synthLudoKick());
          loadOne(sp, dir, SFX_CARD_SELECT, synthCardSelect());
          loadOne(sp, dir, SFX_CARD_PLAY, synthCardPlay());
          loadOne(sp, dir, SFX_SPECIAL, synthSpecial());
          loadOne(sp, dir, SFX_TURN, synthTurn());
          loadOne(sp, dir, SFX_WIN, synthWin());
          loadOne(sp, dir, SFX_LOSE, synthLose());
          loadOne(sp, dir, SFX_EMOTE, synthEmote());
        } catch (Throwable ignored) {
        }
      }, "kinnect-game-sfx");
      loader.setDaemon(true);
      loader.start();
    } catch (Throwable ignored) {
    }
  }

  private void loadArcadeSounds(SoundPool sp, File dir, String game) {
    switch (game) {
      case "g2048":
        loadOne(sp, dir, "tile_slide", sweep(62, 350, 610, 0.22, 0.55, 26));
        loadOne(sp, dir, "tile_merge", twoNotes(146, 585, 880, 38));
        break;
      case "mines":
        loadOne(sp, dir, "mine_reveal", sweep(54, 980, 420, 0.49, 0.21, 68));
        loadOne(sp, dir, "mine_flag", twoNotes(112, 620, 1040, 25));
        loadOne(sp, dir, "mine_boom", sweep(268, 132, 42, 0.67, 0.86, 14));
        break;
      case "snake":
        loadOne(sp, dir, "snake_eat", twoNotes(122, 740, 1180, 29));
        loadOne(sp, dir, "snake_crash", sweep(184, 320, 71, 0.55, 0.62, 20));
        break;
      case "connect4":
        loadOne(sp, dir, "disc_drop", synthDiscDrop());
        break;
      case "othello":
        loadOne(sp, dir, SFX_STONE, synthStone());
        loadOne(sp, dir, "stone_flip", sweep(86, 640, 1230, 0.29, 0.46, 32));
        break;
      case "coganh":
        loadOne(sp, dir, SFX_STONE, synthStone());
        loadOne(sp, dir, "stone_flip", sweep(92, 680, 1320, 0.32, 0.46, 30));
        break;
      case "oanquan":
        loadOne(sp, dir, "pebble_sow", sweep(42, 1180, 760, 0.46, 0.25, 62));
        loadOne(sp, dir, "pebble_capture", twoNotes(138, 660, 1020, 34));
        break;
      case "hex":
        loadOne(sp, dir, SFX_STONE, synthStone());
        loadOne(sp, dir, "hex_jump", sweep(78, 440, 920, 0.28, 0.48, 30));
        loadOne(sp, dir, "hex_capture", twoNotes(144, 720, 1140, 32));
        break;
      default:
        break;
    }
  }

  private void loadOne(SoundPool sp, File dir, String key, short[] pcm) {
    if (released || pcm == null || pcm.length == 0) {
      return;
    }
    try {
      File out = new File(dir, SFX_VERSION + key + ".wav");
      synchronized (GameSoundFx.class) {
        if (out.length() != 44L + 2L * pcm.length) {
          writeWav(out, pcm);
        }
      }
      if (released) {
        return;
      }
      int id = sp.load(out.getAbsolutePath(), 1);
      if (id > 0) {
        soundIds.put(key, id);
      }
    } catch (Throwable ignored) {
    }
  }

  // ==================== PROCEDURAL PCM SYNTHESIZERS ====================

  /** Caro: warm hinoki wood stone clack (~46ms). */
  private static short[] synthStone() {
    int n = ms(46);
    short[] buf = new short[n];
    Random r = new Random(101);
    double lp = 0.0;
    for (int i = 0; i < n; i++) {
      double t = (double) i / SAMPLE_RATE;
      double env = Math.exp(-t * 88.0) * smoothAttack(t, 0.0012);
      double clickEnv = Math.exp(-t * 420.0);
      double noise = (r.nextDouble() * 2.0 - 1.0);
      lp += 0.35 * (noise - lp);
      double wood = 0.58 * Math.sin(2.0 * Math.PI * 520.0 * t)
          + 0.30 * Math.sin(2.0 * Math.PI * 1040.0 * t) * Math.exp(-t * 45.0)
          + 0.14 * Math.sin(2.0 * Math.PI * 1580.0 * t) * Math.exp(-t * 90.0);
      double s = wood * env * 0.72 + lp * clickEnv * 0.48;
      buf[i] = clampPcm(s);
    }
    return buf;
  }

  /** Chess move: crisp weighted wood thock (~56ms). */
  private static short[] synthChessMove() {
    int n = ms(56);
    short[] buf = new short[n];
    Random r = new Random(202);
    double lp = 0.0;
    for (int i = 0; i < n; i++) {
      double t = (double) i / SAMPLE_RATE;
      double envBody = Math.exp(-t * 68.0) * smoothAttack(t, 0.0015);
      double envTap = Math.exp(-t * 240.0);
      double freq = 195.0 - 45.0 * Math.min(1.0, t / 0.035);
      double body = Math.sin(2.0 * Math.PI * freq * t)
          + 0.32 * Math.sin(2.0 * Math.PI * 820.0 * t) * envTap;
      double noise = (r.nextDouble() * 2.0 - 1.0);
      lp += 0.28 * (noise - lp);
      buf[i] = clampPcm(body * envBody * 0.74 + lp * envTap * 0.36);
    }
    return buf;
  }

  /** Chess capture: heavier double-knock wood snap (~76ms). */
  private static short[] synthChessCapture() {
    int n = ms(76);
    short[] buf = new short[n];
    Random r = new Random(303);
    double lp = 0.0;
    for (int i = 0; i < n; i++) {
      double t = (double) i / SAMPLE_RATE;
      double noise = r.nextDouble() * 2.0 - 1.0;
      lp += 0.34 * (noise - lp);
      // Initial piece impact
      double e1 = Math.exp(-t * 72.0) * smoothAttack(t, 0.001);
      double s1 = (0.75 * Math.sin(2.0 * Math.PI * 165.0 * t)
          + 0.38 * Math.sin(2.0 * Math.PI * 690.0 * t) * Math.exp(-t * 140.0)
          + 0.42 * lp * Math.exp(-t * 260.0)) * e1;
      // Secondary knock at 18ms
      double s2 = 0.0;
      if (t >= 0.018) {
        double t2 = t - 0.018;
        double e2 = Math.exp(-t2 * 95.0) * smoothAttack(t2, 0.001);
        s2 = (0.55 * Math.sin(2.0 * Math.PI * 240.0 * t2)
            + 0.30 * Math.sin(2.0 * Math.PI * 1160.0 * t2) * Math.exp(-t2 * 190.0)) * e2;
      }
      buf[i] = clampPcm((s1 + s2 * 0.65) * 0.78);
    }
    return buf;
  }

  /** Chess check: crisp double-chime alert A5 -> E6 (~160ms). */
  private static short[] synthCheck() {
    int n = ms(165);
    short[] buf = new short[n];
    addTone(buf, 0, 80, 880.0, 0.42, 24.0);
    addTone(buf, 64, 100, 1318.5, 0.48, 20.0);
    return buf;
  }

  /** Ludo dice: 4-bounce wooden dice rattle sequence (~230ms). */
  private static short[] synthDice() {
    int n = ms(230);
    short[] buf = new short[n];
    int[] startsMs = { 0, 52, 108, 170 };
    double[] freqs = { 960.0, 1220.0, 860.0, 1080.0 };
    double[] amps = { 0.85, 0.70, 0.56, 0.44 };
    Random r = new Random(404);
    for (int k = 0; k < startsMs.length; k++) {
      int st = ms(startsMs[k]);
      int dur = ms(44);
      double lp = 0.0;
      for (int i = 0; i < dur && (st + i) < n; i++) {
        double t = (double) i / SAMPLE_RATE;
        double env = Math.exp(-t * 145.0) * smoothAttack(t, 0.0008);
        double noise = r.nextDouble() * 2.0 - 1.0;
        lp += 0.45 * (noise - lp);
        double tone = 0.55 * Math.sin(2.0 * Math.PI * freqs[k] * t)
            + 0.32 * Math.sin(2.0 * Math.PI * (freqs[k] * 1.48) * t)
            + 0.46 * lp;
        int idx = st + i;
        buf[idx] = clampPcm(buf[idx] / 32767.0 + tone * env * amps[k] * 0.68);
      }
    }
    return buf;
  }

  /** Ludo token hop: playful upward pop 440 -> 660Hz (~58ms). */
  private static short[] synthLudoStep() {
    int n = ms(58);
    short[] buf = new short[n];
    double phase = 0.0;
    for (int i = 0; i < n; i++) {
      double t = (double) i / SAMPLE_RATE;
      double p = Math.min(1.0, t / 0.050);
      double freq = 440.0 + 220.0 * p;
      phase += 2.0 * Math.PI * freq / SAMPLE_RATE;
      double env = Math.exp(-t * 52.0) * smoothAttack(t, 0.002);
      double s = (Math.sin(phase) + 0.22 * Math.sin(phase * 2.0)) * env * 0.66;
      buf[i] = clampPcm(s);
    }
    return buf;
  }

  /** Ludo kick: punchy downward drop + playful bounce (~170ms). */
  private static short[] synthLudoKick() {
    int n = ms(170);
    short[] buf = new short[n];
    double phase = 0.0;
    for (int i = 0; i < n; i++) {
      double t = (double) i / SAMPLE_RATE;
      double s = 0.0;
      if (t < 0.105) {
        double p = t / 0.105;
        double freq = 540.0 - 350.0 * p;
        phase += 2.0 * Math.PI * freq / SAMPLE_RATE;
        double env = Math.exp(-t * 24.0) * smoothAttack(t, 0.002);
        s = (Math.sin(phase) + 0.25 * Math.sin(phase * 2.0)) * env * 0.72;
      } else {
        double t2 = t - 0.105;
        double p2 = Math.min(1.0, t2 / 0.055);
        double freq = 240.0 + 160.0 * p2;
        phase += 2.0 * Math.PI * freq / SAMPLE_RATE;
        double env = Math.exp(-t2 * 48.0) * smoothAttack(t2, 0.002);
        s = Math.sin(phase) * env * 0.56;
      }
      buf[i] = clampPcm(s);
    }
    return buf;
  }

  /** Card select: subtle crisp papery tick (~24ms). */
  private static short[] synthCardSelect() {
    int n = ms(24);
    short[] buf = new short[n];
    Random r = new Random(505);
    double prev = 0.0;
    for (int i = 0; i < n; i++) {
      double t = (double) i / SAMPLE_RATE;
      double white = r.nextDouble() * 2.0 - 1.0;
      double hp = white - 0.65 * prev;
      prev = white;
      double env = Math.exp(-t * 240.0) * smoothAttack(t, 0.0008);
      double ping = 0.30 * Math.sin(2.0 * Math.PI * 1620.0 * t);
      buf[i] = clampPcm((hp * 0.42 + ping) * env * 0.62);
    }
    return buf;
  }

  /** Card play: realistic papery flick/slide onto velvet felt (~70ms). */
  private static short[] synthCardPlay() {
    int n = ms(70);
    short[] buf = new short[n];
    Random r = new Random(606);
    double lp = 0.0;
    double prev = 0.0;
    for (int i = 0; i < n; i++) {
      double t = (double) i / SAMPLE_RATE;
      double white = r.nextDouble() * 2.0 - 1.0;
      // Band-pass paper friction swoosh
      lp += 0.40 * (white - lp);
      double bp = lp - 0.48 * prev;
      prev = lp;
      double swooshEnv = Math.exp(-t * 58.0) * smoothAttack(t, 0.008);
      double snap = 0.0;
      if (t >= 0.006) {
        double ts = t - 0.006;
        snap = Math.sin(2.0 * Math.PI * 410.0 * ts) * Math.exp(-ts * 190.0) * 0.36;
      }
      buf[i] = clampPcm(bp * swooshEnv * 0.95 + snap);
    }
    return buf;
  }

  /** Special combo / Ăn bài / Hạ Phỏm / Chặt heo: shimmering major triad arpeggio (~300ms). */
  private static short[] synthSpecial() {
    int n = ms(300);
    short[] buf = new short[n];
    double[] notes = { 523.25, 659.25, 783.99, 1046.50 };
    for (int i = 0; i < notes.length; i++) {
      addTone(buf, i * 52, 145, notes[i], 0.32, 16.0);
    }
    return buf;
  }

  /** Turn cue: soft warm bell chime (~90ms). */
  private static short[] synthTurn() {
    int n = ms(90);
    short[] buf = new short[n];
    addTone(buf, 0, 88, 659.25, 0.36, 26.0);
    addTone(buf, 0, 72, 987.77, 0.16, 36.0);
    return buf;
  }

  /** Victory fanfare chord (~450ms). */
  private static short[] synthWin() {
    int n = ms(450);
    short[] buf = new short[n];
    addTone(buf, 0, 140, 523.25, 0.28, 15.0);
    addTone(buf, 68, 160, 659.25, 0.28, 14.0);
    addTone(buf, 136, 180, 783.99, 0.30, 12.0);
    addTone(buf, 205, 240, 1046.50, 0.36, 8.5);
    addTone(buf, 205, 240, 659.25, 0.18, 9.5);
    addTone(buf, 205, 240, 783.99, 0.18, 9.5);
    return buf;
  }

  /** Gentle descending cadence on loss (~330ms). */
  private static short[] synthLose() {
    int n = ms(330);
    short[] buf = new short[n];
    addTone(buf, 0, 110, 392.00, 0.28, 16.0);
    addTone(buf, 85, 110, 349.23, 0.26, 16.0);
    addTone(buf, 170, 155, 293.66, 0.28, 11.0);
    return buf;
  }

  /** Cute bubbly emote pop chime (~68ms). */
  private static short[] synthEmote() {
    int n = ms(68);
    short[] buf = new short[n];
    addTone(buf, 0, 34, 587.33, 0.34, 48.0);
    addTone(buf, 22, 44, 880.00, 0.36, 36.0);
    return buf;
  }

  private static short[] twoNotes(int duration, double first, double second, int offset) {
    short[] pcm = new short[ms(duration)];
    addTone(pcm, 0, duration, first, 0.42, 38);
    addTone(pcm, offset, duration - offset, second, 0.44, 40);
    int tail = ms(8);
    for (int i = 0; i < tail; i++) {
      int index = pcm.length - tail + i;
      pcm[index] = (short) (pcm[index] * (tail - 1 - i) / tail);
    }
    return pcm;
  }

  private static short[] synthDiscDrop() {
    short[] pcm = sweep(120, 278, 135, 0.58, 0.23, 42);
    addTone(pcm, 24, 70, 820, 0.30, 70);
    return pcm;
  }

  private static short[] sweep(int duration, double startHz, double endHz, double tone,
      double noise, double decay) {
    short[] pcm = new short[ms(duration)];
    Random random = new Random(1701L + duration);
    double phase = 0, filteredNoise = 0;
    for (int i = 0; i < pcm.length; i++) {
      double t = (double) i / SAMPLE_RATE;
      double p = (double) i / pcm.length;
      phase += 2 * Math.PI * (startHz + (endHz - startHz) * p) / SAMPLE_RATE;
      filteredNoise += 0.36 * (2 * random.nextDouble() - 1 - filteredNoise);
      double envelope = smoothAttack(t, 0.002) * Math.exp(-t * decay) * Math.min(1, (1 - p) * 9);
      double body = Math.sin(phase) + 0.24 * Math.sin(phase * 2.13) * Math.exp(-t * 35);
      pcm[i] = clampPcm(envelope * (tone * body + noise * filteredNoise));
    }
    return pcm;
  }

  private static void addTone(short[] buf, int startMs, int durMs, double freq, double amp, double decay) {
    int st = ms(startMs);
    int dur = ms(durMs);
    for (int i = 0; i < dur && (st + i) < buf.length; i++) {
      double t = (double) i / SAMPLE_RATE;
      double env = Math.exp(-t * decay) * smoothAttack(t, 0.003);
      double wave = Math.sin(2.0 * Math.PI * freq * t)
          + 0.22 * Math.sin(2.0 * Math.PI * (freq * 2.0) * t) * Math.exp(-t * decay * 1.4);
      int idx = st + i;
      double mixed = buf[idx] / 32767.0 + wave * env * amp;
      buf[idx] = clampPcm(mixed);
    }
  }

  private static double smoothAttack(double t, double attackSec) {
    return t < attackSec ? (t / attackSec) : 1.0;
  }

  private static int ms(int millis) {
    return Math.max(1, (SAMPLE_RATE * millis) / 1000);
  }

  private static short clampPcm(double v) {
    if (v > 0.96) v = 0.96;
    else if (v < -0.96) v = -0.96;
    return (short) Math.round(v * 32767.0);
  }

  private static void writeWav(File file, short[] pcm) throws IOException {
    int dataSize = pcm.length * 2;
    byte[] raw = new byte[44 + dataSize];
    // RIFF header
    raw[0] = 'R'; raw[1] = 'I'; raw[2] = 'F'; raw[3] = 'F';
    writeIntLE(raw, 4, 36 + dataSize);
    raw[8] = 'W'; raw[9] = 'A'; raw[10] = 'V'; raw[11] = 'E';
    // fmt chunk
    raw[12] = 'f'; raw[13] = 'm'; raw[14] = 't'; raw[15] = ' ';
    writeIntLE(raw, 16, 16);
    writeShortLE(raw, 20, 1); // PCM
    writeShortLE(raw, 22, 1); // Mono
    writeIntLE(raw, 24, SAMPLE_RATE);
    writeIntLE(raw, 28, SAMPLE_RATE * 2);
    writeShortLE(raw, 32, 2);
    writeShortLE(raw, 34, 16);
    // data chunk
    raw[36] = 'd'; raw[37] = 'a'; raw[38] = 't'; raw[39] = 'a';
    writeIntLE(raw, 40, dataSize);
    int pos = 44;
    for (short sample : pcm) {
      raw[pos++] = (byte) (sample & 0xff);
      raw[pos++] = (byte) ((sample >> 8) & 0xff);
    }
    FileOutputStream fos = new FileOutputStream(file);
    try {
      fos.write(raw);
    } finally {
      fos.close();
    }
  }

  private static void writeIntLE(byte[] b, int off, int val) {
    b[off] = (byte) (val & 0xff);
    b[off + 1] = (byte) ((val >> 8) & 0xff);
    b[off + 2] = (byte) ((val >> 16) & 0xff);
    b[off + 3] = (byte) ((val >> 24) & 0xff);
  }

  private static void writeShortLE(byte[] b, int off, int val) {
    b[off] = (byte) (val & 0xff);
    b[off + 1] = (byte) ((val >> 8) & 0xff);
  }
}

import { randomInt, randomUUID } from "node:crypto";
import { GAME_CATALOG, getGame } from "./index.js";

const BOT_NAMES = ["Bot Minh", "Bot Linh", "Bot Hùng", "Bot Trang"];
const DEFAULT_ELO = 1200;
const MIN_ELO = 100;
const ELO_K_HUMAN = 24;
const ELO_BOT_WIN = 8;
const ELO_BOT_LOSS = -4;
const MAX_ROOMS = 500;
const MAX_BOT_CHAIN = 200;
const DEFAULT_TURN_TIMEOUT_MS = 60000;
const DEFAULT_DISCONNECT_GRACE_MS = 60000;
const DEFAULT_INVITE_TTL_MS = 10 * 60 * 1000;

function avatarUrl(userRow) {
  if (!userRow || !userRow.avatar) return null;
  const ver = userRow.avatar_updated_at || userRow.created || 1;
  return `/api/users/${userRow.id}/avatar?v=${ver}`;
}

function defaultStats() {
  return { elo: DEFAULT_ELO, wins: 0, losses: 0, draws: 0, streak: 0, bestStreak: 0 };
}

function normalizeOptions(meta, rawOptions, botLevel) {
  const opts = {};
  for (const rule of meta?.rules || []) {
    if (rule && typeof rule.key === "string") opts[rule.key] = rule.default;
  }
  if (rawOptions && typeof rawOptions === "object" && !Array.isArray(rawOptions)) {
    for (const [k, v] of Object.entries(rawOptions)) {
      if (typeof k !== "string" || k.length > 40 || k === "__proto__" || k === "constructor" || k === "prototype") continue;
      if (typeof v === "boolean" || (typeof v === "number" && Number.isFinite(v)) || (typeof v === "string" && v.length <= 40)) {
        opts[k] = v;
      }
    }
  }
  if (typeof botLevel === "string" && ["easy", "normal", "hard"].includes(botLevel)) {
    opts.botLevel = botLevel;
  }
  return opts;
}

function checkSameOrigin(req) {
  if (req.headers.origin) {
    let parsed;
    try {
      parsed = new URL(req.headers.origin);
    } catch {
      return false;
    }
    if (parsed.host !== req.headers.host) return false;
  } else if (req.headers["sec-fetch-site"] === "cross-site") {
    return false;
  }
  return true;
}

async function readJsonBody(req, maxBytes = 16384) {
  let size = 0;
  const chunks = [];
  for await (const chunk of req) {
    size += chunk.length;
    if (size > maxBytes) {
      const err = new Error("Dữ liệu quá lớn.");
      err.status = 413;
      throw err;
    }
    chunks.push(chunk);
  }
  const raw = Buffer.concat(chunks).toString("utf8");
  if (!raw) return {};
  let parsed;
  try {
    parsed = JSON.parse(raw);
  } catch {
    const err = new Error("Dữ liệu JSON không hợp lệ.");
    err.status = 400;
    throw err;
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    const err = new Error("Dữ liệu JSON không hợp lệ.");
    err.status = 400;
    throw err;
  }
  return parsed;
}

function createEngineState(game, room) {
  const seatCount = room.seats.length;
  const seatDescriptors = room.seats.map((s) => ({
    seat: s.seat,
    userId: s.userId || null,
    name: s.name,
    isBot: !!s.isBot,
  }));
  // Try standard seat-count argument first, and fall back to seat descriptor array if engine expects an array.
  try {
    const st = game.create(seatCount, room.options);
    const mismatch =
      (Array.isArray(st?.hands) && st.hands.length !== seatCount) ||
      (Array.isArray(st?.tokens) && st.tokens.length !== seatCount);
    if (!mismatch && st && typeof st === "object") return st;
  } catch {
    // Fallback below
  }
  return game.create(seatDescriptors, room.options);
}

export function createGameHub({
  db,
  social,
  wss = null,
  send,
  notifyUser,
  broadcastToUser,
  botDelayMs = 450,
  turnTimeoutMs = DEFAULT_TURN_TIMEOUT_MS,
  disconnectGraceMs = DEFAULT_DISCONNECT_GRACE_MS,
  inviteTtlMs = DEFAULT_INVITE_TTL_MS,
  catalog = GAME_CATALOG,
  resolveGame = getGame,
} = {}) {
  const database = db || social?.db;
  if (!database) throw new Error("createGameHub requires db or social.db");

  database.exec(`
    CREATE TABLE IF NOT EXISTS game_ratings(
      user_id TEXT NOT NULL,
      game_id TEXT NOT NULL,
      elo INTEGER NOT NULL DEFAULT 1200,
      wins INTEGER NOT NULL DEFAULT 0,
      losses INTEGER NOT NULL DEFAULT 0,
      draws INTEGER NOT NULL DEFAULT 0,
      streak INTEGER NOT NULL DEFAULT 0,
      best_streak INTEGER NOT NULL DEFAULT 0,
      updated INTEGER NOT NULL,
      PRIMARY KEY(user_id, game_id)
    );
    CREATE INDEX IF NOT EXISTS idx_game_ratings_game_elo ON game_ratings(game_id, elo DESC);
    CREATE TABLE IF NOT EXISTS game_matches(
      id TEXT PRIMARY KEY,
      game_id TEXT NOT NULL,
      code TEXT NOT NULL,
      mode TEXT NOT NULL,
      players_json TEXT NOT NULL,
      winner_user_id TEXT,
      summary TEXT NOT NULL,
      created INTEGER NOT NULL
    );
    CREATE INDEX IF NOT EXISTS idx_game_matches_created ON game_matches(created DESC);
  `);

  const safeSend =
    send ||
    ((ws, payload) => {
      if (ws && ws.readyState === 1) ws.send(JSON.stringify(payload));
    });

  const emitToUser =
    broadcastToUser ||
    ((userId, payload) => {
      if (!wss) return;
      for (const client of wss.clients) {
        if (client.userId === userId && (!client.authRequest || social?.authenticate?.(client.authRequest))) {
          safeSend(client, payload);
        }
      }
    });

  const sendNotice =
    notifyUser ||
    ((userId, actorId, kind, ref) => {
      try {
        social?.notice?.(userId, actorId, kind, ref);
      } catch {
        // Ignore notification errors in minimal harnesses
      }
    });

  const delayMs = typeof botDelayMs === "number" && botDelayMs >= 0 ? botDelayMs : 450;
  const turnMs =
    typeof turnTimeoutMs === "number" && Number.isFinite(turnTimeoutMs) && turnTimeoutMs > 0
      ? turnTimeoutMs
      : DEFAULT_TURN_TIMEOUT_MS;

  // In-memory state
  const rooms = new Map(); // code -> room
  const userActiveRoom = new Map(); // userId -> code
  const pendingInvites = new Map(); // targetUserId -> Map<inviteKey, invite>
  const inviteRateLimits = new Map(); // userId -> { time, count }
  let closed = false;

  // Prepared queries
  const stmtGetRating = database.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id=?");
  const stmtGetAllUserRatings = database.prepare("SELECT * FROM game_ratings WHERE user_id=?");
  const stmtUpsertRating = database.prepare(`
    INSERT INTO game_ratings(user_id, game_id, elo, wins, losses, draws, streak, best_streak, updated)
    VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)
    ON CONFLICT(user_id, game_id) DO UPDATE SET
      elo = excluded.elo,
      wins = excluded.wins,
      losses = excluded.losses,
      draws = excluded.draws,
      streak = excluded.streak,
      best_streak = excluded.best_streak,
      updated = excluded.updated
  `);
  const stmtInsertMatch = database.prepare(`
    INSERT INTO game_matches(id, game_id, code, mode, players_json, winner_user_id, summary, created)
    VALUES(?, ?, ?, ?, ?, ?, ?, ?)
  `);

  function getUserGameRating(userId, gameId) {
    const row = stmtGetRating.get(userId, gameId);
    if (!row) return defaultStats();
    return {
      elo: row.elo,
      wins: row.wins,
      losses: row.losses,
      draws: row.draws,
      streak: row.streak,
      bestStreak: row.best_streak,
    };
  }

  function getUserAggregateStats(userId, gameFilter = "all") {
    if (gameFilter && gameFilter !== "all") {
      return getUserGameRating(userId, gameFilter);
    }
    const rows = stmtGetAllUserRatings.all(userId);
    if (!rows.length) return defaultStats();
    let eloSum = 0;
    let wins = 0;
    let losses = 0;
    let draws = 0;
    let streak = 0;
    let bestStreak = 0;
    for (const r of rows) {
      eloSum += r.elo;
      wins += r.wins;
      losses += r.losses;
      draws += r.draws;
      if (r.streak > streak) streak = r.streak;
      if (r.best_streak > bestStreak) bestStreak = r.best_streak;
    }
    return {
      elo: Math.round(eloSum / rows.length),
      wins,
      losses,
      draws,
      streak,
      bestStreak,
    };
  }

  function generateRoomCode() {
    for (let attempt = 0; attempt < 50; attempt++) {
      const code = String(randomInt(100000, 1000000));
      if (!rooms.has(code)) return code;
    }
    for (let attempt = 0; attempt < 200; attempt++) {
      const code = String(randomInt(1000, 1000000));
      if (!rooms.has(code)) return code;
    }
    return null;
  }

  function isBlocked(a, b) {
    if (!a || !b || a === b) return false;
    try {
      return !!social?.blocked?.(a, b);
    } catch {
      return false;
    }
  }

  function lookupUser(userId) {
    if (!userId) return null;
    try {
      return social?.user?.(userId) || database.prepare("SELECT * FROM users WHERE id=?").get(userId) || null;
    } catch {
      return null;
    }
  }

  function isSocketAuthenticated(ws) {
    if (!ws || ws.readyState !== 1) return false;
    if (!ws.authRequest || !social?.authenticate) return true;
    try {
      return !!social.authenticate(ws.authRequest);
    } catch {
      return false;
    }
  }

  function clearRoomTimers(room) {
    if (!room) return;
    if (room.botTimer) {
      clearTimeout(room.botTimer);
      room.botTimer = null;
    }
    if (room.disconnectTimer) {
      clearTimeout(room.disconnectTimer);
      room.disconnectTimer = null;
    }
    if (room.turnTimer) {
      clearTimeout(room.turnTimer);
      room.turnTimer = null;
    }
  }

  function cleanupRoom(code) {
    const room = rooms.get(code);
    if (!room) return;
    clearRoomTimers(room);
    for (const s of room.seats) {
      if (!s.isBot && s.userId) {
        if (userActiveRoom.get(s.userId) === code) userActiveRoom.delete(s.userId);
        for (const sock of s.sockets) {
          if (sock.gameRoom === code) sock.gameRoom = null;
        }
        s.sockets.clear();
      }
    }
    rooms.delete(code);
  }

  function hasConnectedHuman(room) {
    return room.seats.some((s) => !s.isBot && s.connected);
  }

  function countHumanSeats(room) {
    return room.seats.filter((s) => !s.isBot).length;
  }

  function findSeatByUserId(room, userId) {
    if (!room || !userId) return -1;
    return room.seats.findIndex((s) => !s.isBot && s.userId === userId);
  }

  function serializeSeats(room) {
    return room.seats.map((s, idx) => ({
      seat: idx,
      userId: s.isBot ? null : s.userId,
      name: s.name,
      username: s.username || "",
      avatar: s.avatar || null,
      elo: s.elo ?? DEFAULT_ELO,
      isBot: !!s.isBot,
      connected: s.isBot ? true : !!s.connected,
    }));
  }

  function buildRoomPayloadForSeat(room, seatIndex) {
    const game = resolveGame(room.gameId);
    let view = null;
    if (room.state && game && typeof game.viewFor === "function") {
      view = game.viewFor(room.state, seatIndex);
    }
    return {
      type: "game-state",
      room: {
        code: room.code,
        gameId: room.gameId,
        gameName: room.gameName,
        mode: room.mode,
        status: room.status,
        hostSeat: room.hostSeat,
        mySeat: seatIndex,
        minPlayers: room.minPlayers,
        maxPlayers: room.maxPlayers,
        seats: serializeSeats(room),
        options: room.options,
        state: view,
        result: room.result,
        turnDeadline: room.status === "playing" ? room.turnDeadline : null,
      },
    };
  }

  function sendSeatState(room, seatIndex, specificWs = null) {
    const seat = room.seats[seatIndex];
    if (!seat || seat.isBot) return;
    const payload = buildRoomPayloadForSeat(room, seatIndex);
    if (specificWs) {
      if (isSocketAuthenticated(specificWs)) safeSend(specificWs, payload);
      return;
    }
    for (const sock of [...seat.sockets]) {
      if (isSocketAuthenticated(sock)) {
        safeSend(sock, payload);
      } else {
        seat.sockets.delete(sock);
      }
    }
  }

  function broadcastRoom(room) {
    for (let i = 0; i < room.seats.length; i++) {
      if (!room.seats[i].isBot) sendSeatState(room, i);
    }
  }

  function convertSeatToBot(room, seatIdx, { keepName = null } = {}) {
    const seat = room.seats[seatIdx];
    if (!seat) return;
    const usedNames = new Set(room.seats.filter((s, i) => i !== seatIdx && s.isBot).map((s) => s.name));
    const defaultBotName = BOT_NAMES.find((n) => !usedNames.has(n)) || BOT_NAMES[seatIdx % BOT_NAMES.length];
    seat.userId = null;
    seat.isBot = true;
    seat.name = keepName || defaultBotName;
    seat.username = "";
    seat.avatar = null;
    seat.elo = DEFAULT_ELO;
    seat.connected = true;
    seat.consecutiveTimeouts = 0;
    seat.sockets?.clear?.();
  }

  function reassignHostIfNeeded(room, departedSeatIdx = -1) {
    if (room.hostSeat === departedSeatIdx || room.seats[room.hostSeat]?.isBot) {
      const nextHost = room.seats.findIndex((s, idx) => idx !== departedSeatIdx && !s.isBot);
      if (nextHost >= 0) room.hostSeat = nextHost;
    }
  }

  function fillBots(room) {
    let botIdx = room.seats.filter((s) => s.isBot).length;
    while (room.seats.length < room.maxPlayers) {
      const name = BOT_NAMES[botIdx % BOT_NAMES.length];
      botIdx++;
      room.seats.push({
        seat: room.seats.length,
        userId: null,
        name,
        username: "",
        avatar: null,
        elo: DEFAULT_ELO,
        isBot: true,
        connected: true,
        consecutiveTimeouts: 0,
        abandonedUser: null,
        finishedUser: null,
        sockets: new Set(),
      });
    }
  }

  function normalizeResult(room, rawResult) {
    const winnerSeats = Array.isArray(rawResult?.winnerSeats)
      ? [...new Set(rawResult.winnerSeats.filter((n) => Number.isInteger(n) && n >= 0 && n < room.seats.length))]
      : Number.isInteger(room.state?.winnerSeat) && room.state.winnerSeat >= 0 && room.state.winnerSeat < room.seats.length
        ? [room.state.winnerSeat]
        : [];
    const draw = typeof rawResult?.draw === "boolean" ? rawResult.draw : winnerSeats.length === 0;
    const rankings =
      Array.isArray(rawResult?.rankings) && rawResult.rankings.length
        ? rawResult.rankings.filter((n) => Number.isInteger(n) && n >= 0 && n < room.seats.length)
        : [
            ...winnerSeats,
            ...room.seats.map((_, idx) => idx).filter((idx) => !winnerSeats.includes(idx)),
          ];
    let summary = typeof rawResult?.summary === "string" && rawResult.summary.trim() ? rawResult.summary.trim() : "";
    if (!summary) {
      if (draw) summary = "Ván đấu hòa.";
      else {
        const names = winnerSeats.map((i) => room.seats[i]?.name).filter(Boolean);
        summary = names.length ? `${names.join(", ")} giành chiến thắng.` : "Ván đấu đã kết thúc.";
      }
    }
    return { winnerSeats, draw, rankings, summary: summary.slice(0, 240) };
  }

  function recordMatchAndRatings(room, normalizedResult) {
    if (room.matchRecorded) return normalizedResult;
    room.matchRecorded = true;

    const now = Date.now();
    const participants = [];
    const participantBySeat = new Map();
    for (const s of room.seats) {
      if (!s.isBot && s.userId) {
        const p = { seat: s.seat, userId: s.userId, name: s.name, abandoned: false, finishedDeparted: false, seatObj: s };
        participants.push(p);
        participantBySeat.set(s.seat, p);
      } else if (s.finishedUser && s.finishedUser.userId) {
        const p = {
          seat: s.seat,
          userId: s.finishedUser.userId,
          name: s.finishedUser.name || s.name,
          abandoned: false,
          finishedDeparted: true,
          seatObj: s,
        };
        participants.push(p);
        participantBySeat.set(s.seat, p);
      } else if (s.abandonedUser && s.abandonedUser.userId) {
        const p = {
          seat: s.seat,
          userId: s.abandonedUser.userId,
          name: s.abandonedUser.name || s.name,
          abandoned: true,
          finishedDeparted: false,
          seatObj: s,
        };
        participants.push(p);
        participantBySeat.set(s.seat, p);
      }
    }

    const { winnerSeats, draw, rankings, summary } = normalizedResult;
    const eloChanges = {};
    const playersSummary = [];

    // Snapshot current ratings for all human participants (active + mid-game quitters)
    const ratingsBefore = new Map();
    for (const p of participants) {
      ratingsBefore.set(p.userId, getUserGameRating(p.userId, room.gameId));
    }

    const rankOfSeat = (seatIdx) => {
      const pos = rankings.indexOf(seatIdx);
      if (pos >= 0) return pos;
      return winnerSeats.includes(seatIdx) ? 0 : rankings.length + 1;
    };

    const rankOfParticipant = (p) => (p.abandoned ? 10000 : rankOfSeat(p.seat));

    const updates = new Map();
    if (participants.length === 1) {
      // Human vs Bot casual Elo & streak update (never touches wallet coins or money)
      const p = participants[0];
      const cur = ratingsBefore.get(p.userId);
      const isWinner = !p.abandoned && !draw && winnerSeats.includes(p.seat);
      const isDraw = !p.abandoned && draw;
      const delta = isDraw ? 0 : isWinner ? ELO_BOT_WIN : ELO_BOT_LOSS;
      const nextElo = Math.max(MIN_ELO, cur.elo + delta);
      const nextWins = cur.wins + (isWinner ? 1 : 0);
      const nextLosses = cur.losses + (!isDraw && !isWinner ? 1 : 0);
      const nextDraws = cur.draws + (isDraw ? 1 : 0);
      const nextStreak = isDraw ? cur.streak : isWinner ? cur.streak + 1 : 0;
      const nextBest = Math.max(cur.bestStreak, nextStreak);
      updates.set(p.userId, {
        eloBefore: cur.elo,
        eloAfter: nextElo,
        eloDelta: nextElo - cur.elo,
        wins: nextWins,
        losses: nextLosses,
        draws: nextDraws,
        streak: nextStreak,
        bestStreak: nextBest,
      });
    } else if (participants.length >= 2) {
      // Standard K=24 pairwise Elo for human-vs-human matches (abandoned quitters always rank last)
      const n = participants.length;
      for (const p of participants) {
        const cur = ratingsBefore.get(p.userId);
        let expectedSum = 0;
        let scoreSum = 0;
        for (const opp of participants) {
          if (opp.seat === p.seat) continue;
          const oppRating = ratingsBefore.get(opp.userId).elo;
          const expected = 1 / (1 + Math.pow(10, (oppRating - cur.elo) / 400));
          expectedSum += expected;
          if (p.abandoned) {
            continue;
          }
          if (opp.abandoned) {
            scoreSum += 1;
          } else if (draw) {
            scoreSum += 0.5;
          } else {
            const myRank = rankOfParticipant(p);
            const oppRank = rankOfParticipant(opp);
            if (myRank < oppRank) scoreSum += 1;
            else if (myRank === oppRank) scoreSum += 0.5;
          }
        }
        let delta = Math.round((ELO_K_HUMAN / (n - 1)) * (scoreSum - expectedSum));
        if (p.abandoned) {
          delta = cur.elo > MIN_ELO ? Math.min(delta, -1) : 0;
        }
        const isWinner = !p.abandoned && !draw && winnerSeats.includes(p.seat);
        const isDraw = !p.abandoned && draw;
        const nextElo = Math.max(MIN_ELO, cur.elo + delta);
        const nextWins = cur.wins + (isWinner ? 1 : 0);
        const nextLosses = cur.losses + (!isDraw && !isWinner ? 1 : 0);
        const nextDraws = cur.draws + (isDraw ? 1 : 0);
        const nextStreak = isDraw ? cur.streak : isWinner ? cur.streak + 1 : 0;
        const nextBest = Math.max(cur.bestStreak, nextStreak);
        updates.set(p.userId, {
          eloBefore: cur.elo,
          eloAfter: nextElo,
          eloDelta: nextElo - cur.elo,
          wins: nextWins,
          losses: nextLosses,
          draws: nextDraws,
          streak: nextStreak,
          bestStreak: nextBest,
        });
      }
    }

    for (const s of room.seats) {
      const p = participantBySeat.get(s.seat);
      const upd = p ? updates.get(p.userId) : null;
      if (upd) {
        if (!s.isBot) s.elo = upd.eloAfter;
        eloChanges[s.seat] = {
          userId: p.userId,
          before: upd.eloBefore,
          after: upd.eloAfter,
          delta: upd.eloDelta,
        };
      }
      playersSummary.push({
        seat: s.seat,
        userId: p && !p.abandoned ? p.userId : null,
        ...(p?.abandoned ? { abandonedByUserId: p.userId } : {}),
        abandoned: !!p?.abandoned,
        name: p && !p.abandoned ? p.name : s.name,
        isBot: p && !p.abandoned ? false : !!s.isBot,
        winner: !p?.abandoned && !draw && winnerSeats.includes(s.seat),
        eloBefore: upd ? upd.eloBefore : DEFAULT_ELO,
        eloAfter: upd ? upd.eloAfter : DEFAULT_ELO,
        eloDelta: upd ? upd.eloDelta : 0,
      });
    }

    const primaryWinnerParticipant = !draw && winnerSeats.length ? participantBySeat.get(winnerSeats[0]) : null;
    const winnerUserId = primaryWinnerParticipant && !primaryWinnerParticipant.abandoned ? primaryWinnerParticipant.userId : null;

    try {
      database.exec("BEGIN");
      for (const [uid, upd] of updates.entries()) {
        stmtUpsertRating.run(
          uid,
          room.gameId,
          upd.eloAfter,
          upd.wins,
          upd.losses,
          upd.draws,
          upd.streak,
          upd.bestStreak,
          now
        );
      }
      stmtInsertMatch.run(
        randomUUID(),
        room.gameId,
        room.code,
        room.mode,
        JSON.stringify(playersSummary),
        winnerUserId,
        summary,
        now
      );
      database.exec("COMMIT");
    } catch (err) {
      try {
        database.exec("ROLLBACK");
      } catch {
        // Ignore rollback failure
      }
      console.error("[GAME HUB] Failed to save match/ratings:", err?.message || err);
    }

    return { ...normalizedResult, eloChanges };
  }

  function finishRoomIfDone(room, game) {
    if (!room || !room.state) return false;
    const rawRes = typeof game.result === "function" ? game.result(room.state) : null;
    if (!rawRes && !room.state.finished) return false;
    clearRoomTimers(room);
    room.status = "finished";
    room.turnDeadline = null;
    const normalized = normalizeResult(room, rawRes);
    room.result = recordMatchAndRatings(room, normalized);
    broadcastRoom(room);
    return true;
  }

  function scheduleBotTurn(room) {
    if (closed || !room || !rooms.has(room.code) || room.status !== "playing" || !room.state || room.state.finished) {
      return;
    }
    if (room.botTimer) {
      clearTimeout(room.botTimer);
      room.botTimer = null;
    }
    if (!hasConnectedHuman(room)) return;
    const turnSeatIdx = room.state.turn;
    const turnSeat = room.seats[turnSeatIdx];
    if (!turnSeat || !turnSeat.isBot) return;
    if (room.botConsecutiveSteps >= MAX_BOT_CHAIN) return;

    const game = resolveGame(room.gameId);
    if (!game || typeof game.botMove !== "function") return;

    room.botTimer = setTimeout(() => {
      room.botTimer = null;
      if (closed || !rooms.has(room.code) || room.status !== "playing" || !room.state || room.state.finished) return;
      if (!hasConnectedHuman(room)) return;
      const activeTurn = room.state.turn;
      const activeBot = room.seats[activeTurn];
      if (!activeBot || !activeBot.isBot) return;

      try {
        const action = game.botMove(room.state, activeTurn);
        if (!action || typeof action !== "object") return;
        room.botConsecutiveSteps += 1;
        applyGameAction(room, activeTurn, action, { fromBot: true });
      } catch (err) {
        console.error("[GAME BOT ERROR]", room.gameId, room.code, err?.message || err);
      }
    }, delayMs);
    room.botTimer.unref?.();
  }

  function handleTurnTimeout(code, expectedSeatIdx) {
    const room = rooms.get(code);
    if (!room) return;
    room.turnTimer = null;
    if (closed || room.status !== "playing" || !room.state || room.state.finished) return;
    if (!hasConnectedHuman(room)) return;

    const turnSeatIdx = room.state.turn;
    if (turnSeatIdx !== expectedSeatIdx) return;
    const turnSeat = room.seats[turnSeatIdx];
    if (!turnSeat || turnSeat.isBot) return;

    turnSeat.consecutiveTimeouts = (turnSeat.consecutiveTimeouts || 0) + 1;

    try {
      if (["caro", "chess", "ludo"].includes(room.gameId)) {
        applyGameAction(room, turnSeatIdx, { kind: "resign" }, { fromTimeout: true });
        return;
      }

      if (room.gameId === "tlmb") {
        if (turnSeat.consecutiveTimeouts >= 2) {
          applyGameAction(room, turnSeatIdx, { kind: "resign" }, { fromTimeout: true });
          return;
        }
        if (room.state.currentTrick) {
          const passRes = applyGameAction(room, turnSeatIdx, { kind: "pass" }, { fromTimeout: true });
          if (!passRes?.ok) {
            applyGameAction(room, turnSeatIdx, { kind: "resign" }, { fromTimeout: true });
          }
          return;
        }
        const hand = room.state.hands?.[turnSeatIdx] || [];
        if (hand.length === 0) {
          applyGameAction(room, turnSeatIdx, { kind: "resign" }, { fromTimeout: true });
          return;
        }
        const card = room.state.mustInclude3S && hand.includes("3S") ? "3S" : hand[0];
        const playRes = applyGameAction(room, turnSeatIdx, { kind: "play", cards: [card] }, { fromTimeout: true });
        if (!playRes?.ok) {
          applyGameAction(room, turnSeatIdx, { kind: "resign" }, { fromTimeout: true });
        }
        return;
      }

      if (room.gameId === "phom") {
        if (turnSeat.consecutiveTimeouts >= 2 && room.seats.length === 2) {
          applyGameAction(room, turnSeatIdx, { kind: "resign" }, { fromTimeout: true });
          return;
        }

        if (
          room.status === "playing" &&
          !room.state.finished &&
          room.state.turn === turnSeatIdx &&
          room.state.phase === "draw_or_eat"
        ) {
          let stepRes;
          if (room.state.deck.length > 0) {
            stepRes = applyGameAction(room, turnSeatIdx, { kind: "draw" }, { fromTimeout: true });
          } else if (room.state.lastDiscard) {
            stepRes = applyGameAction(room, turnSeatIdx, { kind: "eat" }, { fromTimeout: true });
          } else {
            stepRes = { error: "Nọc đã hết bài." };
          }
          if (!stepRes?.ok) {
            applyGameAction(room, turnSeatIdx, { kind: "resign" }, { fromTimeout: true });
            return;
          }
        }

        if (
          room.status === "playing" &&
          !room.state.finished &&
          room.state.turn === turnSeatIdx &&
          room.state.phase === "discard"
        ) {
          const game = resolveGame(room.gameId);
          const act = game?.botMove?.(room.state, turnSeatIdx);
          if (!act || typeof act !== "object") {
            applyGameAction(room, turnSeatIdx, { kind: "resign" }, { fromTimeout: true });
            return;
          }
          const discardRes = applyGameAction(room, turnSeatIdx, act, { fromTimeout: true });
          if (!discardRes?.ok) {
            applyGameAction(room, turnSeatIdx, { kind: "resign" }, { fromTimeout: true });
            return;
          }
        }

        if (
          room.status === "playing" &&
          !room.state.finished &&
          room.state.turn === turnSeatIdx &&
          room.state.phase === "meld_send"
        ) {
          const hand = room.state.hands?.[turnSeatIdx] || [];
          const pendingEaten = (room.state.eaten?.[turnSeatIdx] || []).filter((c) => hand.includes(c));
          const game = resolveGame(room.gameId);
          const botAct = game?.botMove?.(room.state, turnSeatIdx);
          if (botAct?.kind === "meld" || pendingEaten.length > 0) {
            applyGameAction(room, turnSeatIdx, { kind: "meld", melds: null }, { fromTimeout: true });
          }
          if (
            room.status === "playing" &&
            !room.state.finished &&
            room.state.turn === turnSeatIdx &&
            room.state.phase === "meld_send"
          ) {
            const finRes = applyGameAction(room, turnSeatIdx, { kind: "finish_turn" }, { fromTimeout: true });
            if (!finRes?.ok) {
              applyGameAction(room, turnSeatIdx, { kind: "resign" }, { fromTimeout: true });
            }
          }
        }
      }
    } catch (err) {
      console.error("[GAME TURN TIMEOUT ERROR]", room.gameId, room.code, err?.message || err);
    }
  }

  function scheduleTurnTimeout(room) {
    if (!room) return;
    if (room.turnTimer) {
      clearTimeout(room.turnTimer);
      room.turnTimer = null;
    }
    if (closed || !rooms.has(room.code) || room.status !== "playing" || !room.state || room.state.finished) {
      return;
    }
    if (!hasConnectedHuman(room)) return;
    const turnSeatIdx = room.state.turn;
    const turnSeat = room.seats[turnSeatIdx];
    if (!turnSeat || turnSeat.isBot) return;

    const delay =
      typeof room.turnDeadline === "number" && Number.isFinite(room.turnDeadline)
        ? Math.max(1, room.turnDeadline - Date.now())
        : turnMs;

    room.turnTimer = setTimeout(() => handleTurnTimeout(room.code, turnSeatIdx), delay);
    room.turnTimer.unref?.();
  }

  function applyGameAction(room, seatIndex, action, { fromBot = false, fromTimeout = false } = {}) {
    const game = resolveGame(room.gameId);
    if (!game) return { error: "Trò chơi không tồn tại." };
    if (room.status !== "playing" || !room.state || room.state.finished) {
      return { error: "Ván đấu chưa bắt đầu hoặc đã kết thúc." };
    }
    if (!fromBot) {
      room.botConsecutiveSteps = 0;
    }
    let applied;
    try {
      applied = game.apply(room.state, seatIndex, action);
    } catch (err) {
      return { error: err?.message || "Nước đi không hợp lệ." };
    }
    if (applied && typeof applied === "object" && (applied.error || applied.ok === false)) {
      return { error: String(applied.error || "Nước đi không hợp lệ.") };
    }
    if (!fromBot && !fromTimeout && room.seats[seatIndex]) {
      room.seats[seatIndex].consecutiveTimeouts = 0;
    }
    if (applied && typeof applied === "object" && applied.state) {
      room.state = applied.state;
    } else if (applied && typeof applied === "object" && !("events" in applied)) {
      room.state = applied;
    }
    room.updatedAt = Date.now();
    if (finishRoomIfDone(room, game)) {
      return { ok: true, finished: true };
    }
    room.turnDeadline = Date.now() + turnMs;
    broadcastRoom(room);
    scheduleBotTurn(room);
    scheduleTurnTimeout(room);
    return { ok: true, finished: false };
  }

  function startMatch(room) {
    const game = resolveGame(room.gameId);
    if (!game) return { error: "Trò chơi không tồn tại." };
    clearRoomTimers(room);
    room.seats.forEach((s, idx) => {
      s.seat = idx;
      s.abandonedUser = null;
      s.finishedUser = null;
      s.consecutiveTimeouts = 0;
    });
    room.state = createEngineState(game, room);
    room.status = "playing";
    room.result = null;
    room.matchRecorded = false;
    room.botConsecutiveSteps = 0;
    room.turnDeadline = Date.now() + turnMs;
    room.updatedAt = Date.now();

    // Handle edge case where a game starts already finished (e.g., instant Ù khan in Phỏm!)
    if (!finishRoomIfDone(room, game)) {
      broadcastRoom(room);
      scheduleBotTurn(room);
      scheduleTurnTimeout(room);
    }
    return { ok: true };
  }

  function attachSeatSocket(room, seatIndex, ws) {
    const seat = room.seats[seatIndex];
    if (!seat || seat.isBot) return;
    seat.sockets.add(ws);
    seat.connected = true;
    ws.gameRoom = room.code;
    userActiveRoom.set(seat.userId, room.code);
    if (room.disconnectTimer) {
      clearTimeout(room.disconnectTimer);
      room.disconnectTimer = null;
    }
  }

  function removeUserFromRoom(userId, code, { notifySockets = true } = {}) {
    const room = rooms.get(code);
    if (!room) {
      if (userActiveRoom.get(userId) === code) userActiveRoom.delete(userId);
      return;
    }
    const seatIdx = findSeatByUserId(room, userId);
    if (seatIdx < 0) {
      if (userActiveRoom.get(userId) === code) userActiveRoom.delete(userId);
      return;
    }
    const seat = room.seats[seatIdx];
    const departedSockets = [...seat.sockets];
    for (const sock of departedSockets) {
      if (sock.gameRoom === code) sock.gameRoom = null;
      if (notifySockets && isSocketAuthenticated(sock)) {
        safeSend(sock, { type: "game-left", code });
      }
    }
    seat.sockets.clear();
    seat.connected = false;
    if (userActiveRoom.get(userId) === code) userActiveRoom.delete(userId);

    if (room.status === "waiting") {
      room.seats.splice(seatIdx, 1);
      room.seats.forEach((s, idx) => {
        s.seat = idx;
      });
      if (countHumanSeats(room) === 0) {
        cleanupRoom(code);
        return;
      }
      const nextHostIdx = room.seats.findIndex((s) => !s.isBot);
      room.hostSeat = nextHostIdx >= 0 ? nextHostIdx : 0;
      broadcastRoom(room);
      return;
    }

    if (room.status === "finished") {
      seat.abandonedUser = null;
      seat.finishedUser = null;
      convertSeatToBot(room, seatIdx);
      if (countHumanSeats(room) === 0) {
        cleanupRoom(code);
      } else {
        reassignHostIfNeeded(room, seatIdx);
        broadcastRoom(room);
      }
      return;
    }

    // Room is currently playing
    const remainingHumans = room.seats.filter((s, idx) => idx !== seatIdx && !s.isBot);
    if (remainingHumans.length === 0) {
      cleanupRoom(code);
      return;
    }

    reassignHostIfNeeded(room, seatIdx);

    const alreadyFinished =
      room.gameId === "tlmb" &&
      Array.isArray(room.state?.seatFinishedOrder) &&
      room.state.seatFinishedOrder.includes(seatIdx);
    if (alreadyFinished) {
      const finishedInfo = {
        seat: seatIdx,
        userId: seat.userId,
        name: seat.name,
        elo: seat.elo,
      };
      seat.abandonedUser = null;
      seat.finishedUser = finishedInfo;
      convertSeatToBot(room, seatIdx, { keepName: `${finishedInfo.name} (Bot)` });
      broadcastRoom(room);
      scheduleBotTurn(room);
      scheduleTurnTimeout(room);
      return;
    }

    // In 2-player rooms across all 5 games, leaving mid-game settles immediately as resign.
    if (room.seats.length === 2) {
      const res = applyGameAction(room, seatIdx, { kind: "resign" });
      if (res.ok) {
        convertSeatToBot(room, seatIdx);
        broadcastRoom(room);
        return;
      }
    }

    // Multi-player (3-4p) mid-game leave: preserve quitter identity for abandonment Elo penalty.
    const abandonedInfo = {
      seat: seatIdx,
      userId: seat.userId,
      name: seat.name,
      elo: seat.elo,
    };
    seat.finishedUser = null;
    seat.abandonedUser = abandonedInfo;
    convertSeatToBot(room, seatIdx, { keepName: `${abandonedInfo.name} (Bot)` });

    if (["ludo", "tlmb"].includes(room.gameId)) {
      const res = applyGameAction(room, seatIdx, { kind: "resign" });
      if (res.ok) return;
    }

    broadcastRoom(room);
    scheduleBotTurn(room);
    scheduleTurnTimeout(room);
  }

  function leavePreviousRoom(userId, keepCode = null) {
    const prevCode = userActiveRoom.get(userId);
    if (prevCode && prevCode !== keepCode) {
      removeUserFromRoom(userId, prevCode, { notifySockets: true });
    }
  }

  function makeHumanSeat(account, gameId, seatIdx, ws) {
    const u = lookupUser(account.id) || account;
    const rating = getUserGameRating(account.id, gameId);
    return {
      seat: seatIdx,
      userId: account.id,
      name: u.name || account.name || "Người chơi",
      username: u.username || account.username || "",
      avatar: avatarUrl(u),
      elo: rating.elo,
      isBot: false,
      connected: true,
      consecutiveTimeouts: 0,
      abandonedUser: null,
      finishedUser: null,
      sockets: new Set(ws ? [ws] : []),
    };
  }

  function pruneInvitesForUser(userId) {
    const bucket = pendingInvites.get(userId);
    if (!bucket) return [];
    const now = Date.now();
    const active = [];
    for (const [key, inv] of [...bucket.entries()]) {
      const room = rooms.get(inv.code);
      const valid =
        inv.expiresAt > now &&
        room &&
        room.status === "waiting" &&
        room.seats.length < room.maxPlayers &&
        !isBlocked(userId, inv.from.id) &&
        lookupUser(inv.from.id)?.suspended === 0;
      if (!valid) {
        bucket.delete(key);
      } else {
        active.push(inv);
      }
    }
    if (!bucket.size) pendingInvites.delete(userId);
    return active.sort((a, b) => b.created - a.created);
  }

  function storePendingInvite(targetUserId, invite) {
    let bucket = pendingInvites.get(targetUserId);
    if (!bucket) {
      bucket = new Map();
      pendingInvites.set(targetUserId, bucket);
    }
    const key = `${invite.code}:${invite.from.id}`;
    bucket.set(key, invite);
    if (bucket.size > 20) {
      const oldestKey = bucket.keys().next().value;
      if (oldestKey) bucket.delete(oldestKey);
    }
  }

  // ==================== WebSocket Handler ====================
  function handle(ws, m, account) {
    const type = typeof m?.type === "string" ? m.type : "";
    if (!type.startsWith("game-")) return false;

    const actor = account || (ws.authRequest && social?.authenticate?.(ws.authRequest)) || { id: ws.userId, name: ws.name };
    const err = (message) => safeSend(ws, { type: "game-error", message });

    if (!actor || !actor.id) {
      err("Vui lòng đăng nhập.");
      return true;
    }

    if (type === "game-create") {
      const gameId = typeof m.gameId === "string" ? m.gameId.trim() : "";
      const game = resolveGame(gameId);
      if (!game || !game.meta) {
        err("Trò chơi không hợp lệ.");
        return true;
      }
      if (rooms.size >= MAX_ROOMS) {
        err("Hệ thống phòng chơi đang quá tải. Vui lòng thử lại sau.");
        return true;
      }
      const mode = ["bot", "private", "public"].includes(m.mode) ? m.mode : "bot";
      const minP = game.meta.minPlayers || 2;
      const maxP = game.meta.maxPlayers || 2;
      const requestedMax = Number.isInteger(m.maxPlayers) ? Math.max(minP, Math.min(maxP, m.maxPlayers)) : maxP;
      const code = generateRoomCode();
      if (!code) {
        err("Không tạo được mã phòng. Vui lòng thử lại.");
        return true;
      }
      leavePreviousRoom(actor.id);
      const options = normalizeOptions(game.meta, m.options, m.botLevel);
      const room = {
        code,
        gameId: game.meta.id,
        gameName: game.meta.name,
        mode,
        status: "waiting",
        hostSeat: 0,
        minPlayers: minP,
        maxPlayers: requestedMax,
        seats: [makeHumanSeat(actor, game.meta.id, 0, ws)],
        options,
        state: null,
        result: null,
        matchRecorded: false,
        botConsecutiveSteps: 0,
        turnDeadline: null,
        botTimer: null,
        disconnectTimer: null,
        turnTimer: null,
        createdAt: Date.now(),
        updatedAt: Date.now(),
      };
      rooms.set(code, room);
      attachSeatSocket(room, 0, ws);

      if (mode === "bot") {
        fillBots(room);
        startMatch(room);
      } else {
        broadcastRoom(room);
      }
      return true;
    }

    if (type === "game-join") {
      const code = String(m.code || "").trim();
      if (!/^\d{4,6}$/.test(code)) {
        err("Mã phòng không hợp lệ.");
        return true;
      }
      const room = rooms.get(code);
      if (!room) {
        err("Không tìm thấy phòng chơi.");
        return true;
      }
      const existingSeat = findSeatByUserId(room, actor.id);
      if (existingSeat >= 0) {
        const wasConnected = room.seats[existingSeat].connected;
        attachSeatSocket(room, existingSeat, ws);
        if (!wasConnected) broadcastRoom(room);
        else sendSeatState(room, existingSeat, ws);
        if (room.status === "playing") {
          scheduleBotTurn(room);
          scheduleTurnTimeout(room);
        }
        return true;
      }
      if (room.status !== "waiting") {
        err("Phòng đã bắt đầu hoặc kết thúc.");
        return true;
      }
      if (room.seats.length >= room.maxPlayers) {
        err("Phòng đã đủ người chơi.");
        return true;
      }
      for (const s of room.seats) {
        if (!s.isBot && s.userId && isBlocked(actor.id, s.userId)) {
          err("Không thể tham gia phòng này.");
          return true;
        }
      }
      leavePreviousRoom(actor.id, code);
      const newSeatIdx = room.seats.length;
      room.seats.push(makeHumanSeat(actor, room.gameId, newSeatIdx, ws));
      attachSeatSocket(room, newSeatIdx, ws);
      room.updatedAt = Date.now();
      broadcastRoom(room);
      return true;
    }

    if (type === "game-quick") {
      const gameId = typeof m.gameId === "string" ? m.gameId.trim() : "";
      const game = resolveGame(gameId);
      if (!game || !game.meta) {
        err("Trò chơi không hợp lệ.");
        return true;
      }
      // Find an open public room for this game
      let candidate = null;
      for (const r of rooms.values()) {
        if (r.mode !== "public" || r.status !== "waiting" || r.gameId !== game.meta.id) continue;
        if (r.seats.length >= r.maxPlayers) continue;
        if (findSeatByUserId(r, actor.id) >= 0) {
          candidate = r;
          break;
        }
        if (r.seats.some((s) => !s.isBot && s.userId && isBlocked(actor.id, s.userId))) continue;
        candidate = r;
        break;
      }
      if (candidate) {
        const existingSeat = findSeatByUserId(candidate, actor.id);
        if (existingSeat >= 0) {
          attachSeatSocket(candidate, existingSeat, ws);
          sendSeatState(candidate, existingSeat, ws);
          return true;
        }
        leavePreviousRoom(actor.id, candidate.code);
        const seatIdx = candidate.seats.length;
        candidate.seats.push(makeHumanSeat(actor, candidate.gameId, seatIdx, ws));
        attachSeatSocket(candidate, seatIdx, ws);
        candidate.updatedAt = Date.now();
        if (candidate.seats.length >= candidate.maxPlayers) {
          startMatch(candidate);
        } else {
          broadcastRoom(candidate);
        }
        return true;
      }
      // Create a new public room if none available
      return handle(ws, { type: "game-create", gameId: game.meta.id, mode: "public", maxPlayers: m.maxPlayers, options: m.options }, actor);
    }

    if (type === "game-fill-bots") {
      const code = String(m.code || ws.gameRoom || userActiveRoom.get(actor.id) || "").trim();
      const room = rooms.get(code);
      if (!room) {
        err("Không tìm thấy phòng chơi.");
        return true;
      }
      const mySeat = findSeatByUserId(room, actor.id);
      if (mySeat < 0) {
        err("Bạn không ở trong phòng này.");
        return true;
      }
      if (mySeat !== room.hostSeat) {
        err("Chỉ chủ phòng được thêm Bot.");
        return true;
      }
      if (room.status !== "waiting") {
        err("Phòng đã bắt đầu.");
        return true;
      }
      fillBots(room);
      room.updatedAt = Date.now();
      if (m.start === true) {
        startMatch(room);
      } else {
        broadcastRoom(room);
      }
      return true;
    }

    if (type === "game-start") {
      const code = String(m.code || ws.gameRoom || userActiveRoom.get(actor.id) || "").trim();
      const room = rooms.get(code);
      if (!room) {
        err("Không tìm thấy phòng chơi.");
        return true;
      }
      const mySeat = findSeatByUserId(room, actor.id);
      if (mySeat < 0) {
        err("Bạn không ở trong phòng này.");
        return true;
      }
      if (mySeat !== room.hostSeat) {
        err("Chỉ chủ phòng được bắt đầu ván đấu.");
        return true;
      }
      if (room.status !== "waiting") {
        err("Ván đấu đã bắt đầu.");
        return true;
      }
      if (room.seats.length < room.minPlayers) {
        err(`Cần ít nhất ${room.minPlayers} người chơi để bắt đầu.`);
        return true;
      }
      const started = startMatch(room);
      if (started.error) err(started.error);
      return true;
    }

    if (type === "game-action") {
      const code = String(m.code || ws.gameRoom || userActiveRoom.get(actor.id) || "").trim();
      const room = rooms.get(code);
      if (!room) {
        err("Không tìm thấy phòng chơi.");
        return true;
      }
      const mySeat = findSeatByUserId(room, actor.id);
      if (mySeat < 0) {
        err("Bạn không ở trong phòng này.");
        return true;
      }
      if (!m.action || typeof m.action !== "object" || Array.isArray(m.action)) {
        err("Hành động không hợp lệ.");
        return true;
      }
      attachSeatSocket(room, mySeat, ws);
      const outcome = applyGameAction(room, mySeat, m.action, { fromBot: false });
      if (outcome.error) err(outcome.error);
      return true;
    }

    if (type === "game-rematch") {
      const code = String(m.code || ws.gameRoom || userActiveRoom.get(actor.id) || "").trim();
      const room = rooms.get(code);
      if (!room) {
        err("Không tìm thấy phòng chơi.");
        return true;
      }
      const mySeat = findSeatByUserId(room, actor.id);
      if (mySeat < 0) {
        err("Bạn không ở trong phòng này.");
        return true;
      }
      if (room.status !== "finished") {
        err("Ván đấu hiện tại chưa kết thúc.");
        return true;
      }
      if (room.seats.length < room.minPlayers) {
        err("Không đủ người chơi để đấu lại.");
        return true;
      }
      attachSeatSocket(room, mySeat, ws);
      const restarted = startMatch(room);
      if (restarted.error) err(restarted.error);
      return true;
    }

    if (type === "game-emote") {
      const code = String(m.code || ws.gameRoom || userActiveRoom.get(actor.id) || "").trim();
      const room = rooms.get(code);
      if (!room) {
        err("Không tìm thấy phòng chơi.");
        return true;
      }
      const mySeat = findSeatByUserId(room, actor.id);
      if (mySeat < 0) {
        err("Bạn không ở trong phòng này.");
        return true;
      }
      const emote = typeof m.emote === "string" ? m.emote.replace(/[\u0000-\u001f]/g, "").trim().slice(0, 32) : "";
      if (!emote) return true;
      const senderSeat = room.seats[mySeat];
      const payload = {
        type: "game-emote",
        code: room.code,
        seat: mySeat,
        name: senderSeat.name,
        emote,
      };
      for (const s of room.seats) {
        if (s.isBot || !s.userId) continue;
        if (s.userId !== actor.id && isBlocked(s.userId, actor.id)) continue;
        for (const sock of s.sockets) {
          if (isSocketAuthenticated(sock)) safeSend(sock, payload);
        }
      }
      return true;
    }

    if (type === "game-sync") {
      const code = String(m.code || ws.gameRoom || userActiveRoom.get(actor.id) || "").trim();
      const room = rooms.get(code);
      if (!room) {
        err("Không tìm thấy phòng chơi.");
        return true;
      }
      const mySeat = findSeatByUserId(room, actor.id);
      if (mySeat < 0) {
        err("Bạn không ở trong phòng này.");
        return true;
      }
      const wasConnected = room.seats[mySeat].connected;
      attachSeatSocket(room, mySeat, ws);
      if (!wasConnected) broadcastRoom(room);
      else sendSeatState(room, mySeat, ws);
      if (room.status === "playing") {
        scheduleBotTurn(room);
        scheduleTurnTimeout(room);
      }
      return true;
    }

    if (type === "game-leave") {
      const code = String(m.code || ws.gameRoom || userActiveRoom.get(actor.id) || "").trim();
      if (!code || !rooms.has(code)) {
        ws.gameRoom = null;
        safeSend(ws, { type: "game-left", code: code || "" });
        return true;
      }
      removeUserFromRoom(actor.id, code, { notifySockets: true });
      return true;
    }

    err("Yêu cầu trò chơi không được hỗ trợ.");
    return true;
  }

  function disconnect(ws) {
    if (closed || !ws) return;
    const code = ws.gameRoom;
    ws.gameRoom = null;
    if (!code) return;
    const room = rooms.get(code);
    if (!room) return;
    const seatIdx = findSeatByUserId(room, ws.userId);
    if (seatIdx < 0) return;
    const seat = room.seats[seatIdx];
    if (!seat.sockets.delete(ws)) return;
    if (seat.sockets.size > 0) return;

    seat.connected = false;
    if (!hasConnectedHuman(room)) {
      // Pause bots and turn timeouts while nobody is connected
      if (room.botTimer) {
        clearTimeout(room.botTimer);
        room.botTimer = null;
      }
      if (room.turnTimer) {
        clearTimeout(room.turnTimer);
        room.turnTimer = null;
      }
      if (room.status === "finished") {
        cleanupRoom(code);
        return;
      }
      if (!room.disconnectTimer && !closed) {
        room.disconnectTimer = setTimeout(() => {
          room.disconnectTimer = null;
          const current = rooms.get(code);
          if (current && !hasConnectedHuman(current)) {
            cleanupRoom(code);
          }
        }, disconnectGraceMs);
        room.disconnectTimer.unref?.();
      }
    } else {
      broadcastRoom(room);
    }
  }

  function enforce() {
    if (closed) return;
    for (const [code, room] of [...rooms.entries()]) {
      for (const s of [...room.seats]) {
        if (s.isBot || !s.userId) continue;
        const u = lookupUser(s.userId);
        if (!u || u.suspended) {
          removeUserFromRoom(s.userId, code, { notifySockets: true });
          continue;
        }
        for (const sock of [...s.sockets]) {
          if (!isSocketAuthenticated(sock)) disconnect(sock);
        }
      }
    }
  }

  // ==================== HTTP REST Handler (/api/games/*) ====================
  function sendJson(res, status, data) {
    const body = JSON.stringify(data);
    res.writeHead(status, {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
    });
    res.end(body);
  }

  async function api(req, res, path) {
    const cleanPath = path || new URL(req.url, "http://localhost").pathname;
    if (cleanPath !== "/api/games" && !cleanPath.startsWith("/api/games/")) return false;

    const gate = social?.securityMonitor?.evaluateRequestGate?.(req, cleanPath);
    if (gate && !gate.allowed) {
      res._securityGateBlocked = true;
      res.writeHead(gate.status || 429, {
        "Content-Type": "application/json; charset=utf-8",
        "Cache-Control": "no-store",
        "Retry-After": String(gate.retryAfter || 60),
      });
      res.end(JSON.stringify({ error: gate.error, mitigationId: gate.mitigationId, retryAfter: gate.retryAfter }));
      return true;
    }

    if (req.method !== "GET" && req.method !== "HEAD") {
      if (!checkSameOrigin(req)) {
        sendJson(res, 403, { error: "Origin không hợp lệ." });
        return true;
      }
      if (!(req.headers["content-type"] || "").startsWith("application/json")) {
        sendJson(res, 415, { error: "Cần Content-Type application/json." });
        return true;
      }
    }

    const me = social?.authenticate?.(req);
    if (!me) {
      sendJson(res, 401, { error: "Vui lòng đăng nhập." });
      return true;
    }

    const urlObj = new URL(req.url, "http://localhost");

    // 1. GET /api/games/catalog
    if (cleanPath === "/api/games/catalog") {
      if (req.method !== "GET") {
        sendJson(res, 405, { error: "Phương thức không được hỗ trợ." });
        return true;
      }
      const perGameOnline = new Map();
      const perGameOpenRooms = new Map();
      const onlineHumans = new Set();
      for (const r of rooms.values()) {
        if (r.status === "finished") continue;
        if (r.mode === "public" && r.status === "waiting" && r.seats.length < r.maxPlayers) {
          perGameOpenRooms.set(r.gameId, (perGameOpenRooms.get(r.gameId) || 0) + 1);
        }
        for (const s of r.seats) {
          if (!s.isBot && s.userId && s.connected) {
            onlineHumans.add(s.userId);
            perGameOnline.set(r.gameId, (perGameOnline.get(r.gameId) || 0) + 1);
          }
        }
      }
      const games = catalog.map((entry) => {
        const g = entry?.meta || entry;
        return {
          ...g,
          online: perGameOnline.get(g.id) || 0,
          openRooms: perGameOpenRooms.get(g.id) || 0,
        };
      });
      const activeCode = userActiveRoom.get(me.id);
      const active = activeCode ? rooms.get(activeCode) : null;
      const activeRoom =
        active && active.status !== "finished"
          ? { code: active.code, gameId: active.gameId, gameName: active.gameName, status: active.status }
          : null;
      const invites = pruneInvitesForUser(me.id);
      sendJson(res, 200, {
        games,
        totalOnline: onlineHumans.size,
        myStats: getUserAggregateStats(me.id, "all"),
        activeRoom,
        invites,
      });
      return true;
    }

    // 2. GET /api/games/leaderboard?game=all&scope=friends
    if (cleanPath === "/api/games/leaderboard") {
      if (req.method !== "GET") {
        sendJson(res, 405, { error: "Phương thức không được hỗ trợ." });
        return true;
      }
      const rawGame = (urlObj.searchParams.get("game") || "all").trim();
      const gameFilter = rawGame === "all" || resolveGame(rawGame) ? rawGame : "all";
      const rawScope = (urlObj.searchParams.get("scope") || "friends").trim();
      const scope = rawScope === "global" ? "global" : "friends";

      const candidateIds = new Set([me.id]);
      if (scope === "friends") {
        try {
          const friendRows = database
            .prepare(
              "SELECT CASE WHEN low_id=? THEN high_id ELSE low_id END AS friend_id FROM friendships WHERE (low_id=? OR high_id=?) AND status='accepted'"
            )
            .all(me.id, me.id, me.id);
          for (const row of friendRows) {
            if (row?.friend_id && !isBlocked(me.id, row.friend_id)) {
              candidateIds.add(row.friend_id);
            }
          }
        } catch {
          // Table might not exist in minimal unit test DBs
        }
      } else {
        const topRows =
          gameFilter === "all"
            ? database.prepare("SELECT DISTINCT user_id FROM game_ratings ORDER BY elo DESC LIMIT 100").all()
            : database.prepare("SELECT user_id FROM game_ratings WHERE game_id=? ORDER BY elo DESC LIMIT 100").all(gameFilter);
        for (const row of topRows) {
          if (row?.user_id && !isBlocked(me.id, row.user_id)) {
            candidateIds.add(row.user_id);
          }
        }
      }

      const entries = [];
      for (const uid of candidateIds) {
        const u = lookupUser(uid);
        if (!u || u.suspended) continue;
        if (uid !== me.id && isBlocked(me.id, uid)) continue;
        const stats = getUserAggregateStats(uid, gameFilter);
        entries.push({
          userId: u.id,
          name: u.name,
          username: u.username,
          avatar: avatarUrl(u),
          elo: stats.elo,
          wins: stats.wins,
          losses: stats.losses,
          draws: stats.draws,
          streak: stats.streak,
          bestStreak: stats.bestStreak,
          isMe: u.id === me.id,
        });
      }

      entries.sort(
        (a, b) =>
          b.elo - a.elo ||
          b.wins - a.wins ||
          b.streak - a.streak ||
          String(a.name || "").localeCompare(String(b.name || ""), "vi")
      );
      const trimmed = scope === "global" ? entries.slice(0, 50) : entries;
      const fullRankIdx = entries.findIndex((e) => e.userId === me.id);
      const myRank = fullRankIdx >= 0 ? fullRankIdx + 1 : null;

      sendJson(res, 200, { game: gameFilter, scope, entries: trimmed, myRank });
      return true;
    }

    // 3. GET /api/games/rooms?game=<id>
    if (cleanPath === "/api/games/rooms") {
      if (req.method !== "GET") {
        sendJson(res, 405, { error: "Phương thức không được hỗ trợ." });
        return true;
      }
      const gameParam = (urlObj.searchParams.get("game") || "").trim();
      const list = [];
      for (const r of rooms.values()) {
        if (r.mode !== "public" || r.status !== "waiting") continue;
        if (r.seats.length >= r.maxPlayers) continue;
        if (gameParam && gameParam !== "all" && r.gameId !== gameParam) continue;
        const host = r.seats[r.hostSeat];
        if (!host || host.isBot) continue;
        const hostUser = lookupUser(host.userId);
        if (!hostUser || hostUser.suspended) continue;
        if (r.seats.some((s) => !s.isBot && s.userId && isBlocked(me.id, s.userId))) continue;
        list.push({
          code: r.code,
          gameId: r.gameId,
          gameName: r.gameName,
          hostName: host.name,
          players: r.seats.length,
          maxPlayers: r.maxPlayers,
          status: r.status,
        });
      }
      list.sort((a, b) => b.players - a.players);
      sendJson(res, 200, { rooms: list });
      return true;
    }

    // 4. POST /api/games/rooms/:code/invite
    const inviteMatch = cleanPath.match(/^\/api\/games\/rooms\/(\d{4,6})\/invite$/);
    if (inviteMatch) {
      if (req.method !== "POST") {
        sendJson(res, 405, { error: "Chỉ hỗ trợ POST." });
        return true;
      }
      const code = inviteMatch[1];
      const room = rooms.get(code);
      if (!room) {
        sendJson(res, 404, { error: "Không tìm thấy phòng chơi." });
        return true;
      }
      const mySeat = findSeatByUserId(room, me.id);
      if (mySeat < 0) {
        sendJson(res, 403, { error: "Bạn không ở trong phòng chơi này." });
        return true;
      }
      if (room.status === "finished") {
        sendJson(res, 400, { error: "Phòng chơi đã kết thúc." });
        return true;
      }

      // Simple per-user invite rate limit (30/min)
      const now = Date.now();
      let bucket = inviteRateLimits.get(me.id);
      if (!bucket || now - bucket.time > 60000) {
        bucket = { time: now, count: 0 };
        inviteRateLimits.set(me.id, bucket);
      }
      if (++bucket.count > 30) {
        sendJson(res, 429, { error: "Bạn gửi lời mời quá nhanh. Vui lòng thử lại sau một phút." });
        return true;
      }
      if (inviteRateLimits.size > 5000) {
        for (const [k, v] of inviteRateLimits) {
          if (now - v.time > 60000) inviteRateLimits.delete(k);
        }
      }

      let body;
      try {
        body = await readJsonBody(req, 8192);
      } catch (err) {
        sendJson(res, err.status || 400, { error: err.message });
        return true;
      }

      const targetUserId = typeof body.targetUserId === "string"
        ? body.targetUserId.trim()
        : typeof body.userId === "string"
          ? body.userId.trim()
          : "";
      const groupId = typeof body.groupId === "string" ? body.groupId.trim() : "";

      if (!targetUserId && !groupId) {
        sendJson(res, 400, { error: "Chọn bạn bè hoặc nhóm để gửi lời mời." });
        return true;
      }

      const fromProfile = {
        id: me.id,
        name: me.name,
        username: me.username,
        avatar: avatarUrl(me),
      };
      const invitedUsers = [];
      let groupMessageId = null;

      if (targetUserId) {
        if (targetUserId === me.id) {
          sendJson(res, 400, { error: "Không thể tự mời chính mình." });
          return true;
        }
        const target = lookupUser(targetUserId);
        if (!target || target.suspended || isBlocked(me.id, targetUserId)) {
          sendJson(res, 404, { error: "Không tìm thấy người dùng." });
          return true;
        }
        const invite = {
          id: randomUUID(),
          code: room.code,
          gameId: room.gameId,
          gameName: room.gameName,
          from: fromProfile,
          created: now,
          expiresAt: now + inviteTtlMs,
        };
        storePendingInvite(targetUserId, invite);
        emitToUser(targetUserId, {
          type: "game-invite",
          code: room.code,
          gameId: room.gameId,
          gameName: room.gameName,
          from: fromProfile,
        });
        sendNotice(targetUserId, me.id, "game_invite", room.code);
        invitedUsers.push(targetUserId);
      }

      if (groupId) {
        const isMember = !!database
          .prepare("SELECT 1 FROM group_members WHERE group_id=? AND user_id=?")
          .get(groupId, me.id);
        if (!isMember) {
          sendJson(res, 404, { error: "Không tìm thấy nhóm." });
          return true;
        }
        const maxCreated = database
          .prepare("SELECT MAX(created) AS t FROM group_messages WHERE group_id=?")
          .get(groupId)?.t || 0;
        const msgTime = Math.max(now, maxCreated + 1);
        groupMessageId = randomUUID();
        const inviteText = `Mời cả nhóm vào chơi ${room.gameName} · Mã phòng: ${room.code}`;
        database
          .prepare("INSERT INTO group_messages(id, group_id, sender, body, created) VALUES(?,?,?,?,?)")
          .run(groupMessageId, groupId, me.id, inviteText, msgTime);

        const members = database
          .prepare("SELECT u.id, u.suspended FROM users u JOIN group_members m ON m.user_id=u.id WHERE m.group_id=?")
          .all(groupId);
        for (const member of members) {
          if (member.id === me.id) {
            emitToUser(me.id, { type: "conversations-changed" });
            continue;
          }
          if (member.suspended || isBlocked(me.id, member.id)) continue;
          const invite = {
            id: randomUUID(),
            code: room.code,
            gameId: room.gameId,
            gameName: room.gameName,
            from: fromProfile,
            groupId,
            created: now,
            expiresAt: now + inviteTtlMs,
          };
          storePendingInvite(member.id, invite);
          emitToUser(member.id, {
            type: "game-invite",
            code: room.code,
            gameId: room.gameId,
            gameName: room.gameName,
            from: fromProfile,
          });
          emitToUser(member.id, { type: "conversations-changed" });
          sendNotice(member.id, me.id, "group_message", groupId);
          invitedUsers.push(member.id);
        }
      }

      sendJson(res, 200, { ok: true, code: room.code, invitedUsers, groupMessageId });
      return true;
    }

    sendJson(res, 404, { error: "Không tìm thấy API trò chơi." });
    return true;
  }

  function close() {
    if (closed) return;
    closed = true;
    for (const code of [...rooms.keys()]) {
      cleanupRoom(code);
    }
    userActiveRoom.clear();
    pendingInvites.clear();
    inviteRateLimits.clear();
  }

  return {
    api,
    handle,
    disconnect,
    enforce,
    close,
    rooms,
  };
}

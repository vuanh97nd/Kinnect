import { test } from "node:test";
import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { WebSocket } from "ws";
import { createApp } from "../server.js";
import { createGameHub } from "../lib/games/hub.js";

async function startTestServer() {
  const app = createApp({ dbPath: ":memory:", gameBotDelayMs: 10 });
  await new Promise((resolve) => app.server.listen(0, "127.0.0.1", resolve));
  const port = app.server.address().port;
  const origin = `http://127.0.0.1:${port}`;
  const wsOrigin = `ws://127.0.0.1:${port}`;
  return {
    app,
    origin,
    wsOrigin,
    async close() {
      app.gameHub?.close();
      const closing = [...app.wss.clients].map(
        (client) =>
          new Promise((resolve) => {
            if (client.readyState === WebSocket.CLOSED) return resolve();
            client.once("close", resolve);
            try { client.terminate(); } catch { resolve(); }
          })
      );
      await Promise.all(closing);
      await new Promise((resolve) => app.wss.close(resolve));
      app.server.closeAllConnections?.();
      await new Promise((resolve) => app.server.close(resolve));
      app.social.close();
    },
  };
}

async function registerUser(origin, username, name) {
  const res = await fetch(`${origin}/api/register`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Origin: origin },
    body: JSON.stringify({ username, password: "password123", name, agree18: true, acceptPrivacyNotice: true }),
  });
  assert.equal(res.status, 200, `register ${username} failed`);
  const cookie = res.headers.get("set-cookie")?.split(";")[0];
  assert.ok(cookie, "expected session cookie");
  const data = await res.json();
  return { user: data.user, cookie };
}

function connectWs(wsOrigin, origin, cookie) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(wsOrigin, { headers: { Cookie: cookie, Origin: origin } });
    const queue = [];
    const waiters = [];

    ws.on("message", (raw) => {
      const msg = JSON.parse(raw.toString("utf8"));
      for (let i = 0; i < waiters.length; i++) {
        if (waiters[i].pred(msg)) {
          const w = waiters.splice(i, 1)[0];
          clearTimeout(w.timer);
          w.resolve(msg);
          return;
        }
      }
      queue.push(msg);
    });

    ws.waitFor = (pred, timeoutMs = 4000, label = "ws message") => {
      const idx = queue.findIndex(pred);
      if (idx >= 0) return Promise.resolve(queue.splice(idx, 1)[0]);
      return new Promise((res, rej) => {
        const timer = setTimeout(() => {
          const pos = waiters.findIndex((w) => w.resolve === res);
          if (pos >= 0) waiters.splice(pos, 1);
          rej(new Error(`Timeout waiting for ${label}`));
        }, timeoutMs);
        timer.unref?.();
        waiters.push({ pred, resolve: res, timer });
      });
    };

    ws.sendJson = (obj) => ws.send(JSON.stringify(obj));

    ws.once("open", () => resolve(ws));
    ws.once("error", reject);
  });
}

async function makeFriends(origin, a, b) {
  const r1 = await fetch(`${origin}/api/users/${b.user.id}/friend-request`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Cookie: a.cookie, Origin: origin },
    body: JSON.stringify({}),
  });
  assert.equal(r1.status, 200);
  const r2 = await fetch(`${origin}/api/users/${a.user.id}/friend-request/respond`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Cookie: b.cookie, Origin: origin },
    body: JSON.stringify({ action: "accept" }),
  });
  assert.equal(r2.status, 200);
}

test("GET /api/games/catalog enforces auth, lists 5 games, and contains zero 2D strings", async () => {
  const srv = await startTestServer();
  try {
    const unauth = await fetch(`${srv.origin}/api/games/catalog`);
    assert.equal(unauth.status, 401);

    const alice = await registerUser(srv.origin, "alice_cat", "Alice");
    const res = await fetch(`${srv.origin}/api/games/catalog`, {
      headers: { Cookie: alice.cookie },
    });
    assert.equal(res.status, 200);
    const body = await res.json();
    const rawJson = JSON.stringify(body);
    assert.ok(!/\b2D\b/i.test(rawJson), `Catalog must not contain "2D": ${rawJson}`);

    assert.equal(body.games.length, 5);
    const ids = body.games.map((g) => g.id);
    for (const expected of ["caro", "chess", "ludo", "tlmb", "phom"]) {
      assert.ok(ids.includes(expected), `Missing game ${expected}`);
    }
    assert.equal(typeof body.totalOnline, "number");
    assert.deepEqual(body.myStats, { elo: 1200, wins: 0, losses: 0, draws: 0, streak: 0, bestStreak: 0 });
    assert.equal(body.activeRoom, null);
    assert.deepEqual(body.invites, []);
  } finally {
    await srv.close();
  }
});

test("Bot match end-to-end over WebSocket: create, human move, bot auto-reply, finish, Elo & match saved", async () => {
  const srv = await startTestServer();
  let ws;
  try {
    const alice = await registerUser(srv.origin, "alice_bot", "Alice Bot");
    ws = await connectWs(srv.wsOrigin, srv.origin, alice.cookie);
    await ws.waitFor((m) => m.type === "welcome");

    ws.sendJson({ type: "game-create", gameId: "caro", mode: "bot" });
    const startMsg = await ws.waitFor((m) => m.type === "game-state" && m.room.status === "playing", 4000, "bot start");
    const code = startMsg.room.code;
    assert.match(code, /^\d{4,6}$/);
    assert.equal(startMsg.room.gameId, "caro");
    assert.equal(startMsg.room.mySeat, 0);
    assert.equal(startMsg.room.seats.length, 2);
    assert.equal(startMsg.room.seats[0].isBot, false);
    assert.equal(startMsg.room.seats[1].isBot, true);
    assert.equal(startMsg.room.state.turn, 0);

    // Check activeRoom reported in catalog
    const catRes = await fetch(`${srv.origin}/api/games/catalog`, { headers: { Cookie: alice.cookie } });
    const cat = await catRes.json();
    assert.equal(cat.activeRoom?.code, code);
    assert.equal(cat.totalOnline, 1);

    // Human plays center (7, 7)
    ws.sendJson({ type: "game-action", code, action: { kind: "place", r: 7, c: 7 } });
    const afterHuman = await ws.waitFor(
      (m) => m.type === "game-state" && m.room.code === code && m.room.state.moveCount === 1,
      4000,
      "after human move"
    );
    assert.equal(afterHuman.room.state.board[7][7], 1);
    assert.equal(afterHuman.room.state.turn, 1);

    // Bot responds automatically
    const afterBot = await ws.waitFor(
      (m) => m.type === "game-state" && m.room.code === code && m.room.state.moveCount === 2,
      4000,
      "after bot reply"
    );
    assert.equal(afterBot.room.state.turn, 0);
    assert.ok(afterBot.room.state.lastMove, "bot should record lastMove");

    // Finish match (resign) -> Elo & game_matches saved in SQLite
    ws.sendJson({ type: "game-action", code, action: { kind: "resign" } });
    const finished = await ws.waitFor(
      (m) => m.type === "game-state" && m.room.code === code && m.room.status === "finished",
      4000,
      "bot finish"
    );
    assert.ok(finished.room.result, "expected match result");
    assert.deepEqual(finished.room.result.winnerSeats, [1]);

    const rating = srv.app.social.db
      .prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='caro'")
      .get(alice.user.id);
    assert.ok(rating, "expected rating row");
    assert.equal(rating.elo, 1196);
    assert.equal(rating.losses, 1);
    assert.equal(rating.wins, 0);

    const matchRow = srv.app.social.db
      .prepare("SELECT * FROM game_matches WHERE code=?")
      .get(code);
    assert.ok(matchRow, "expected match row");
    assert.equal(matchRow.game_id, "caro");
    assert.equal(matchRow.mode, "bot");
    assert.equal(matchRow.winner_user_id, null);
  } finally {
    ws?.close();
    await srv.close();
  }
});

test("Two-player private room: join by code, host start, anti-cheat, win Elo K=24, emote, rematch, reconnect sync", async () => {
  const srv = await startTestServer();
  let wsA, wsB, wsB2;
  try {
    const alice = await registerUser(srv.origin, "alice_pvp", "Alice PvP");
    const bob = await registerUser(srv.origin, "bob_pvp", "Bob PvP");
    wsA = await connectWs(srv.wsOrigin, srv.origin, alice.cookie);
    wsB = await connectWs(srv.wsOrigin, srv.origin, bob.cookie);
    await wsA.waitFor((m) => m.type === "welcome");
    await wsB.waitFor((m) => m.type === "welcome");

    // Host creates private Caro room
    wsA.sendJson({ type: "game-create", gameId: "caro", mode: "private" });
    const created = await wsA.waitFor((m) => m.type === "game-state" && m.room.status === "waiting");
    const code = created.room.code;
    assert.equal(created.room.mode, "private");
    assert.equal(created.room.seats.length, 1);

    // Private room must NOT be listed in public /api/games/rooms
    const pubList = await (await fetch(`${srv.origin}/api/games/rooms?game=caro`, { headers: { Cookie: bob.cookie } })).json();
    assert.equal(pubList.rooms.length, 0);

    // Bob joins by code
    wsB.sendJson({ type: "game-join", code });
    const [joinA, joinB] = await Promise.all([
      wsA.waitFor((m) => m.type === "game-state" && m.room.seats.length === 2),
      wsB.waitFor((m) => m.type === "game-state" && m.room.seats.length === 2),
    ]);
    assert.equal(joinA.room.mySeat, 0);
    assert.equal(joinB.room.mySeat, 1);
    assert.equal(joinB.room.status, "waiting");

    // Anti-cheat: non-host cannot start
    wsB.sendJson({ type: "game-start", code });
    const startErr = await wsB.waitFor((m) => m.type === "game-error");
    assert.ok(startErr.message.length > 0);

    // Host starts
    wsA.sendJson({ type: "game-start", code });
    const [playA, playB] = await Promise.all([
      wsA.waitFor((m) => m.type === "game-state" && m.room.status === "playing"),
      wsB.waitFor((m) => m.type === "game-state" && m.room.status === "playing"),
    ]);
    assert.equal(playA.room.state.turn, 0);
    assert.equal(playB.room.state.turn, 0);

    // Anti-cheat: Bob tries to move out of turn
    wsB.sendJson({ type: "game-action", code, action: { kind: "place", r: 7, c: 7 } });
    const turnErr = await wsB.waitFor((m) => m.type === "game-error");
    assert.ok(turnErr.message.length > 0);

    // Alternating moves: Alice builds 5 in a row at row 7, cols 3..7; Bob plays row 8, cols 3..6
    const moves = [
      [wsA, 7, 3, 1],
      [wsB, 8, 3, 2],
      [wsA, 7, 4, 3],
      [wsB, 8, 4, 4],
      [wsA, 7, 5, 5],
      [wsB, 8, 5, 6],
      [wsA, 7, 6, 7],
      [wsB, 8, 6, 8],
    ];
    for (const [sock, r, c, count] of moves) {
      sock.sendJson({ type: "game-action", code, action: { kind: "place", r, c } });
      await Promise.all([
        wsA.waitFor((m) => m.type === "game-state" && m.room.state.moveCount === count),
        wsB.waitFor((m) => m.type === "game-state" && m.room.state.moveCount === count),
      ]);
    }

    // Anti-cheat: Alice tries occupied cell (8, 6)
    wsA.sendJson({ type: "game-action", code, action: { kind: "place", r: 8, c: 6 } });
    const dupErr = await wsA.waitFor((m) => m.type === "game-error");
    assert.ok(dupErr.message.length > 0);

    // Winning 5th move by Alice at (7, 7)
    wsA.sendJson({ type: "game-action", code, action: { kind: "place", r: 7, c: 7 } });
    const [finA, finB] = await Promise.all([
      wsA.waitFor((m) => m.type === "game-state" && m.room.status === "finished"),
      wsB.waitFor((m) => m.type === "game-state" && m.room.status === "finished"),
    ]);
    assert.deepEqual(finA.room.result.winnerSeats, [0]);
    assert.equal(finB.room.result.draw, false);

    // Verify K=24 Elo update (+12 / -12)
    const rA = srv.app.social.db.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='caro'").get(alice.user.id);
    const rB = srv.app.social.db.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='caro'").get(bob.user.id);
    assert.equal(rA.elo, 1212);
    assert.equal(rA.wins, 1);
    assert.equal(rA.streak, 1);
    assert.equal(rB.elo, 1188);
    assert.equal(rB.losses, 1);
    assert.equal(rB.streak, 0);

    // Emote broadcast
    wsA.sendJson({ type: "game-emote", code, emote: "👏" });
    const emoteMsg = await wsB.waitFor((m) => m.type === "game-emote" && m.code === code);
    assert.equal(emoteMsg.seat, 0);
    assert.equal(emoteMsg.emote, "👏");
    assert.equal(emoteMsg.name, "Alice PvP");

    // Rematch
    wsA.sendJson({ type: "game-rematch", code });
    const [remA, remB] = await Promise.all([
      wsA.waitFor((m) => m.type === "game-state" && m.room.status === "playing" && m.room.state.moveCount === 0),
      wsB.waitFor((m) => m.type === "game-state" && m.room.status === "playing" && m.room.state.moveCount === 0),
    ]);
    assert.equal(remA.room.result, null);
    assert.equal(remB.room.state.moveCount, 0);

    // Disconnect & reconnect via game-sync
    wsB.close();
    await wsA.waitFor((m) => m.type === "game-state" && m.room.seats[1].connected === false);

    wsB2 = await connectWs(srv.wsOrigin, srv.origin, bob.cookie);
    await wsB2.waitFor((m) => m.type === "welcome");
    wsB2.sendJson({ type: "game-sync", code });
    const synced = await wsB2.waitFor((m) => m.type === "game-state" && m.room.code === code);
    assert.equal(synced.room.mySeat, 1);
    assert.equal(synced.room.status, "playing");
    assert.equal(synced.room.seats[1].connected, true);
  } finally {
    wsA?.close();
    wsB?.close();
    wsB2?.close();
    await srv.close();
  }
});

test("Card game anti-cheat viewFor isolates private hands per seat over WebSocket", async () => {
  const srv = await startTestServer();
  let wsA, wsB;
  try {
    const alice = await registerUser(srv.origin, "alice_tlmb", "Alice TLMB");
    const bob = await registerUser(srv.origin, "bob_tlmb", "Bob TLMB");
    wsA = await connectWs(srv.wsOrigin, srv.origin, alice.cookie);
    wsB = await connectWs(srv.wsOrigin, srv.origin, bob.cookie);
    await wsA.waitFor((m) => m.type === "welcome");
    await wsB.waitFor((m) => m.type === "welcome");

    wsA.sendJson({ type: "game-create", gameId: "tlmb", mode: "private", maxPlayers: 2 });
    const created = await wsA.waitFor((m) => m.type === "game-state");
    const code = created.room.code;

    wsB.sendJson({ type: "game-join", code });
    await Promise.all([
      wsA.waitFor((m) => m.type === "game-state" && m.room.seats.length === 2),
      wsB.waitFor((m) => m.type === "game-state" && m.room.seats.length === 2),
    ]);

    wsA.sendJson({ type: "game-start", code });
    const [stA, stB] = await Promise.all([
      wsA.waitFor((m) => m.type === "game-state" && m.room.status === "playing"),
      wsB.waitFor((m) => m.type === "game-state" && m.room.status === "playing"),
    ]);

    assert.equal(stA.room.state.myHand.length, 13);
    assert.equal(stB.room.state.myHand.length, 13);
    assert.equal(stA.room.state.revealedHands, null);
    assert.equal(stB.room.state.revealedHands, null);
    const setA = new Set(stA.room.state.myHand);
    for (const card of stB.room.state.myHand) {
      assert.ok(!setA.has(card), "seat 0 and seat 1 hands must be disjoint");
    }
  } finally {
    wsA?.close();
    wsB?.close();
    await srv.close();
  }
});

test("Public rooms, quick match, friend/group invite, CSRF check, and friends leaderboard", async () => {
  const srv = await startTestServer();
  let wsA, wsB;
  try {
    const alice = await registerUser(srv.origin, "alice_soc", "Alice Social");
    const bob = await registerUser(srv.origin, "bob_soc", "Bob Social");
    await makeFriends(srv.origin, alice, bob);

    wsA = await connectWs(srv.wsOrigin, srv.origin, alice.cookie);
    wsB = await connectWs(srv.wsOrigin, srv.origin, bob.cookie);
    await wsA.waitFor((m) => m.type === "welcome");
    await wsB.waitFor((m) => m.type === "welcome");

    // Create private room and test invite to friend + group
    wsA.sendJson({ type: "game-create", gameId: "chess", mode: "private" });
    const created = await wsA.waitFor((m) => m.type === "game-state" && m.room.status === "waiting");
    const code = created.room.code;

    // CSRF origin check on POST
    const badOrigin = await fetch(`${srv.origin}/api/games/rooms/${code}/invite`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Cookie: alice.cookie, Origin: "https://evil.example" },
      body: JSON.stringify({ targetUserId: bob.user.id }),
    });
    assert.equal(badOrigin.status, 403);

    // Direct friend invite
    const invitePromise = wsB.waitFor((m) => m.type === "game-invite" && m.code === code);
    const invRes = await fetch(`${srv.origin}/api/games/rooms/${code}/invite`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Cookie: alice.cookie, Origin: srv.origin },
      body: JSON.stringify({ targetUserId: bob.user.id }),
    });
    assert.equal(invRes.status, 200);
    const wsInvite = await invitePromise;
    assert.equal(wsInvite.gameId, "chess");
    assert.equal(wsInvite.from.id, alice.user.id);

    // Pending invite appears in Bob's catalog
    const bobCat = await (await fetch(`${srv.origin}/api/games/catalog`, { headers: { Cookie: bob.cookie } })).json();
    assert.ok(bobCat.invites.some((i) => i.code === code && i.from.id === alice.user.id));

    // Create a group chat and send group game invite
    const grpRes = await fetch(`${srv.origin}/api/groups`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Cookie: alice.cookie, Origin: srv.origin },
      body: JSON.stringify({ name: "Hội Cờ Vua", members: [bob.user.id] }),
    });
    assert.equal(grpRes.status, 201);
    const { group } = await grpRes.json();

    const grpInvRes = await fetch(`${srv.origin}/api/games/rooms/${code}/invite`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Cookie: alice.cookie, Origin: srv.origin },
      body: JSON.stringify({ groupId: group.id }),
    });
    assert.equal(grpInvRes.status, 200);
    const grpInvBody = await grpInvRes.json();
    assert.ok(grpInvBody.groupMessageId);

    const msgsRes = await fetch(`${srv.origin}/api/groups/${group.id}/messages`, {
      headers: { Cookie: bob.cookie },
    });
    const { messages } = await msgsRes.json();
    assert.ok(messages.some((msg) => msg.body.includes(code) && msg.body.includes("Cờ Vua") && !/\b2D\b/i.test(msg.body)));

    // Leave private room & test public room + game-quick + leaderboard
    wsA.sendJson({ type: "game-leave", code });
    await wsA.waitFor((m) => m.type === "game-left");

    wsA.sendJson({ type: "game-create", gameId: "caro", mode: "public" });
    const pubCreated = await wsA.waitFor((m) => m.type === "game-state" && m.room.mode === "public");
    const pubCode = pubCreated.room.code;

    const openRooms = await (await fetch(`${srv.origin}/api/games/rooms?game=caro`, { headers: { Cookie: bob.cookie } })).json();
    assert.equal(openRooms.rooms.length, 1);
    assert.equal(openRooms.rooms[0].code, pubCode);
    assert.equal(openRooms.rooms[0].players, 1);

    // Bob uses game-quick -> joins & auto-starts 2-player public room
    wsB.sendJson({ type: "game-quick", gameId: "caro" });
    await Promise.all([
      wsA.waitFor((m) => m.type === "game-state" && m.room.code === pubCode && m.room.status === "playing"),
      wsB.waitFor((m) => m.type === "game-state" && m.room.code === pubCode && m.room.status === "playing"),
    ]);

    // Bob resigns -> Alice wins (+12 Elo), Bob loses (-12 Elo)
    wsB.sendJson({ type: "game-action", code: pubCode, action: { kind: "resign" } });
    await Promise.all([
      wsA.waitFor((m) => m.type === "game-state" && m.room.status === "finished"),
      wsB.waitFor((m) => m.type === "game-state" && m.room.status === "finished"),
    ]);

    // Friends Leaderboard
    const lbRes = await fetch(`${srv.origin}/api/games/leaderboard?game=all&scope=friends`, {
      headers: { Cookie: alice.cookie },
    });
    assert.equal(lbRes.status, 200);
    const lb = await lbRes.json();
    assert.equal(lb.myRank, 1);
    assert.equal(lb.entries.length, 2);
    assert.equal(lb.entries[0].userId, alice.user.id);
    assert.equal(lb.entries[0].elo, 1212);
    assert.equal(lb.entries[0].wins, 1);
    assert.equal(lb.entries[0].streak, 1);
    assert.equal(lb.entries[0].isMe, true);
    assert.equal(lb.entries[1].userId, bob.user.id);
    assert.equal(lb.entries[1].elo, 1188);
    assert.equal(lb.entries[1].losses, 1);
    assert.equal(lb.entries[1].isMe, false);
  } finally {
    wsA?.close();
    wsB?.close();
    await srv.close();
  }
});

test("Private room game-fill-bots fills seats with Bots and blocked users cannot invite or join", async () => {
  const srv = await startTestServer();
  let wsA, wsB;
  try {
    const alice = await registerUser(srv.origin, "alice_fill", "Alice Fill");
    const bob = await registerUser(srv.origin, "bob_fill", "Bob Fill");

    // Alice blocks Bob
    const blk = await fetch(`${srv.origin}/api/users/${bob.user.id}/block`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Cookie: alice.cookie, Origin: srv.origin },
      body: JSON.stringify({}),
    });
    assert.equal(blk.status, 200);

    wsA = await connectWs(srv.wsOrigin, srv.origin, alice.cookie);
    wsB = await connectWs(srv.wsOrigin, srv.origin, bob.cookie);
    await wsA.waitFor((m) => m.type === "welcome");
    await wsB.waitFor((m) => m.type === "welcome");

    wsA.sendJson({ type: "game-create", gameId: "ludo", mode: "private", maxPlayers: 3 });
    const created = await wsA.waitFor((m) => m.type === "game-state" && m.room.status === "waiting");
    const code = created.room.code;

    // Blocked user cannot be invited and cannot join
    const invBlocked = await fetch(`${srv.origin}/api/games/rooms/${code}/invite`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Cookie: alice.cookie, Origin: srv.origin },
      body: JSON.stringify({ targetUserId: bob.user.id }),
    });
    assert.equal(invBlocked.status, 404);

    wsB.sendJson({ type: "game-join", code });
    const joinErr = await wsB.waitFor((m) => m.type === "game-error");
    assert.ok(joinErr.message.length > 0);

    // Host fills remaining 2 seats with Bots and starts
    wsA.sendJson({ type: "game-fill-bots", code });
    const filled = await wsA.waitFor((m) => m.type === "game-state" && m.room.seats.length === 3);
    assert.equal(filled.room.status, "waiting");
    assert.equal(filled.room.seats[1].isBot, true);
    assert.equal(filled.room.seats[2].isBot, true);

    wsA.sendJson({ type: "game-start", code });
    const playing = await wsA.waitFor((m) => m.type === "game-state" && m.room.status === "playing");
    assert.equal(playing.room.state.phase, "roll");
    assert.equal(playing.room.state.turn, 0);
  } finally {
    wsA?.close();
    wsB?.close();
    await srv.close();
  }
});

test("All 5 games launch cleanly in Bot mode and chain Bot actions without hanging", async () => {
  const srv = await startTestServer();
  let ws;
  try {
    const alice = await registerUser(srv.origin, "alice_all5", "Alice All5");
    ws = await connectWs(srv.wsOrigin, srv.origin, alice.cookie);
    await ws.waitFor((m) => m.type === "welcome");

    for (const gameId of ["caro", "chess", "ludo", "tlmb", "phom"]) {
      ws.sendJson({ type: "game-create", gameId, mode: "bot" });
      const started = await ws.waitFor(
        (m) => m.type === "game-state" && m.room.gameId === gameId && (m.room.status === "playing" || m.room.status === "finished"),
        4000,
        `bot start ${gameId}`
      );
      assert.equal(started.room.mySeat, 0);
      assert.ok(started.room.state && typeof started.room.state === "object");

      // Make one legal opening action in Chess and Ludo to verify hub + bot integration
      if (gameId === "chess" && started.room.status === "playing") {
        ws.sendJson({ type: "game-action", code: started.room.code, action: { kind: "move", from: "e2", to: "e4" } });
        const botReplied = await ws.waitFor(
          (m) => m.type === "game-state" && m.room.code === started.room.code && m.room.state.moveCount >= 2,
          4000,
          "chess bot reply"
        );
        assert.equal(botReplied.room.state.turn, 0);
      } else if (gameId === "ludo" && started.room.status === "playing") {
        ws.sendJson({ type: "game-action", code: started.room.code, action: { kind: "roll" } });
        const afterRoll = await ws.waitFor(
          (m) => m.type === "game-state" && m.room.code === started.room.code && (m.room.state.dice !== null || m.room.state.turn !== 0),
          4000,
          "ludo roll"
        );
        assert.ok(afterRoll.room.state);
      }

      ws.sendJson({ type: "game-leave", code: started.room.code });
      await ws.waitFor((m) => m.type === "game-left" && m.code === started.room.code, 4000, `leave ${gameId}`);
    }
  } finally {
    ws?.close();
    await srv.close();
  }
});

function createHubTestHarness(turnTimeoutMs = 45, disconnectGraceMs = 30000) {
  const db = new DatabaseSync(":memory:");
  db.exec(`
    CREATE TABLE users(
      id TEXT PRIMARY KEY,
      username TEXT NOT NULL,
      name TEXT NOT NULL,
      avatar TEXT,
      avatar_updated_at INTEGER DEFAULT 1,
      created INTEGER DEFAULT 1,
      suspended INTEGER DEFAULT 0
    );
  `);
  const users = new Map();
  const addUser = (id, username, name) => {
    db.prepare("INSERT INTO users(id, username, name) VALUES(?, ?, ?)").run(id, username, name);
    users.set(id, { id, username, name, avatar: null, suspended: 0 });
  };
  const social = {
    db,
    user: (id) => users.get(id) || null,
    blocked: () => false,
    authenticate: () => null,
  };
  const hub = createGameHub({ db, social, botDelayMs: 5, turnTimeoutMs, disconnectGraceMs });
  const makeSock = (userId) => {
    const msgs = [];
    return {
      readyState: 1,
      userId,
      name: users.get(userId)?.name || userId,
      msgs,
      send(raw) {
        msgs.push(JSON.parse(raw));
      },
    };
  };
  return { db, hub, addUser, makeSock };
}

async function waitUntil(pred, timeoutMs = 2000, label = "condition") {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (pred()) return;
    await new Promise((r) => setTimeout(r, 10));
  }
  throw new Error(`Timeout waiting for ${label}`);
}

test("BUG-T1-002: turnTimeoutMs resolves idle turns across Caro, Chess, Ludo, TLMB, Phỏm, preserves deadline on sync, and cleans up timers", async () => {
  const h = createHubTestHarness(45);
  try {
    h.addUser("u1", "u1", "Alice");
    h.addUser("u2", "u2", "Bob");
    h.addUser("u3", "u3", "Charlie");

    // 1. Caro 2p idle -> auto-resign + Elo update + turnTimer cleared
    const ws1 = h.makeSock("u1");
    const ws2 = h.makeSock("u2");
    h.hub.handle(ws1, { type: "game-create", gameId: "caro", mode: "private" }, { id: "u1", name: "Alice" });
    const caroCode = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code: caroCode }, { id: "u2", name: "Bob" });
    h.hub.handle(ws1, { type: "game-start", code: caroCode }, { id: "u1", name: "Alice" });
    const caroRoom = h.hub.rooms.get(caroCode);
    assert.ok(caroRoom.turnTimer, "turnTimer should be scheduled on match start");

    await waitUntil(() => caroRoom.status === "finished", 1500, "caro timeout finish");
    assert.deepEqual(caroRoom.result.winnerSeats, [1]);
    assert.equal(caroRoom.turnTimer, null);
    assert.equal(h.db.prepare("SELECT elo FROM game_ratings WHERE user_id='u1' AND game_id='caro'").get().elo, 1188);
    assert.equal(h.db.prepare("SELECT elo FROM game_ratings WHERE user_id='u2' AND game_id='caro'").get().elo, 1212);

    // 2. Chess 2p idle -> auto-resign
    h.hub.handle(ws1, { type: "game-create", gameId: "chess", mode: "private" }, { id: "u1", name: "Alice" });
    const chessCode = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code: chessCode }, { id: "u2", name: "Bob" });
    h.hub.handle(ws1, { type: "game-start", code: chessCode }, { id: "u1", name: "Alice" });
    const chessRoom = h.hub.rooms.get(chessCode);
    await waitUntil(() => chessRoom.status === "finished", 1500, "chess timeout finish");
    assert.deepEqual(chessRoom.result.winnerSeats, [1]);

    // 3. Ludo 3p idle in 'move' phase -> resigns seat 0 and advances turn cleanly
    const ws3 = h.makeSock("u3");
    h.hub.handle(ws1, { type: "game-create", gameId: "ludo", mode: "private", maxPlayers: 3 }, { id: "u1", name: "Alice" });
    const ludoCode = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code: ludoCode }, { id: "u2", name: "Bob" });
    h.hub.handle(ws3, { type: "game-join", code: ludoCode }, { id: "u3", name: "Charlie" });
    h.hub.handle(ws1, { type: "game-start", code: ludoCode }, { id: "u1", name: "Alice" });
    const ludoRoom = h.hub.rooms.get(ludoCode);
    ludoRoom.state.phase = "move";
    ludoRoom.state.dice = 6;
    ludoRoom.state.movableTokens = [0];
    await waitUntil(() => ludoRoom.state.resigned[0] === true && ludoRoom.state.turn !== 0, 1500, "ludo 3p timeout advance");
    assert.equal(ludoRoom.status, "playing");
    assert.equal(ludoRoom.state.phase, "roll");

    // 4. TLMB 2p: 1st timeout on lead plays 3S, 1st on follow passes, human action resets consecutiveTimeouts, 2nd consecutive resigns
    h.hub.handle(ws1, { type: "game-create", gameId: "tlmb", mode: "private", maxPlayers: 2 }, { id: "u1", name: "Alice" });
    const tlmbCode = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code: tlmbCode }, { id: "u2", name: "Bob" });
    h.hub.handle(ws1, { type: "game-start", code: tlmbCode }, { id: "u1", name: "Alice" });
    const tlmbRoom = h.hub.rooms.get(tlmbCode);
    const firstStarter = tlmbRoom.state.turn;
    const secondSeat = 1 - firstStarter;
    await waitUntil(() => tlmbRoom.state.mustInclude3S === false && tlmbRoom.state.turn === secondSeat, 1500, "tlmb lead 3S timeout");
    assert.ok(tlmbRoom.state.currentTrick, "3S lead should create currentTrick");
    assert.equal(tlmbRoom.seats[firstStarter].consecutiveTimeouts, 1);
    // Genuine human pass by secondSeat resets secondSeat.consecutiveTimeouts (remains 0) and leads back to firstStarter;
    // then a genuine human play by firstStarter resets firstStarter.consecutiveTimeouts back to 0!
    const starterWs = firstStarter === 0 ? ws1 : ws2;
    const secondWs = secondSeat === 0 ? ws1 : ws2;
    h.hub.handle(secondWs, { type: "game-action", code: tlmbCode, action: { kind: "pass" } }, { id: secondWs.userId });
    assert.equal(tlmbRoom.state.turn, firstStarter);
    const leadCard = tlmbRoom.state.hands[firstStarter][0];
    const msgsBeforePlay = starterWs.msgs.length;
    h.hub.handle(starterWs, { type: "game-action", code: tlmbCode, action: { kind: "play", cards: [leadCard] } }, { id: starterWs.userId });
    const playErrors = starterWs.msgs.slice(msgsBeforePlay).filter((m) => m.type === "game-error");
    assert.deepEqual(playErrors, [], `unexpected play error: ${JSON.stringify(playErrors)} (status=${tlmbRoom.status}, trick=${JSON.stringify(tlmbRoom.state.currentTrick)})`);
    assert.equal(tlmbRoom.seats[firstStarter].consecutiveTimeouts, 0, "genuine human move must reset consecutiveTimeouts");
    // Now let secondWs manually pass (keeping secondSeat.consecutiveTimeouts === 0), then firstStarter times out twice (auto-play, then secondSeat auto-pass, then firstStarter resigns)
    h.hub.handle(secondWs, { type: "game-action", code: tlmbCode, action: { kind: "pass" } }, { id: secondWs.userId });
    await waitUntil(() => tlmbRoom.status === "finished", 1500, "tlmb 2nd consecutive timeout resign");
    assert.equal(tlmbRoom.state.winnerSeat, secondSeat);

    // 5. Phỏm: discard timeout, draw_or_eat timeout, round-4 meld_send (with unmelded eaten card) timeout, and empty-deck fallback
    h.hub.handle(ws1, { type: "game-create", gameId: "phom", mode: "private", maxPlayers: 3 }, { id: "u1", name: "Alice" });
    const phomCode = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code: phomCode }, { id: "u2", name: "Bob" });
    h.hub.handle(ws3, { type: "game-join", code: phomCode }, { id: "u3", name: "Charlie" });
    h.hub.handle(ws1, { type: "game-start", code: phomCode }, { id: "u1", name: "Alice" });
    const phomRoom = h.hub.rooms.get(phomCode);
    // Ensure deterministic non-finished state in round 4 meld_send with partial meld + unmelded eaten card
    if (phomRoom.status === "playing") {
      await waitUntil(() => phomRoom.state.turn === 1 && phomRoom.state.phase === "draw_or_eat", 1500, "phom seat 0 discard timeout");
      await waitUntil(() => phomRoom.state.turn === 2 && phomRoom.state.phase === "draw_or_eat", 1500, "phom seat 1 draw+discard timeout");
    }

    // Force round 4 meld_send with unmelded eaten card + partial meld to verify timeout auto-melds & finishes turn cleanly
    h.hub.handle(ws1, { type: "game-create", gameId: "phom", mode: "private", maxPlayers: 3 }, { id: "u1", name: "Alice" });
    const phomMeldCode = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code: phomMeldCode }, { id: "u2", name: "Bob" });
    h.hub.handle(ws3, { type: "game-join", code: phomMeldCode }, { id: "u3", name: "Charlie" });
    h.hub.handle(ws1, { type: "game-start", code: phomMeldCode }, { id: "u1", name: "Alice" });
    const pmRoom = h.hub.rooms.get(phomMeldCode);
    pmRoom.status = "playing";
    pmRoom.state.finished = false;
    pmRoom.state.round = 4;
    pmRoom.state.turn = 0;
    pmRoom.state.phase = "meld_send";
    pmRoom.state.turnsCompleted = [3, 3, 3];
    pmRoom.state.hands = [
      ["5S", "5C", "5H", "2D"],
      ["7S", "7C", "7D", "9H"],
      ["KS", "KC", "KD", "4S"],
    ];
    pmRoom.state.eaten = [["5H"], [], []];
    pmRoom.state.eatenFrom = [[2], [], []];
    pmRoom.state.melds = [[["8S", "8C", "8D"]], [], []];
    pmRoom.state.hasMelded = [true, false, false];
    // Reschedule via game-sync and verify game-sync does NOT reset turnDeadline
    const origDeadline = pmRoom.turnDeadline;
    h.hub.handle(ws1, { type: "game-sync", code: phomMeldCode }, { id: "u1", name: "Alice" });
    assert.equal(pmRoom.turnDeadline, origDeadline, "game-sync must not reset turnDeadline");

    await waitUntil(() => pmRoom.state.turn === 1 && pmRoom.state.turnsCompleted[0] === 4, 1500, "phom round-4 meld_send timeout");
    assert.equal(pmRoom.state.melds[0].length, 2, "unmelded eaten card 5H meld must be laid down on timeout");

    // 6. Empty deck + non-eatable discard in phom must not stall
    pmRoom.state.phase = "draw_or_eat";
    pmRoom.state.deck = [];
    pmRoom.state.lastDiscard = null;
    pmRoom.turnDeadline = Date.now() + 20;
    h.hub.handle(ws2, { type: "game-sync", code: phomMeldCode }, { id: "u2", name: "Bob" });
    await waitUntil(() => pmRoom.status === "finished", 1500, "phom empty-deck fallback finishes cleanly");

    // 7. Disconnect all humans clears turnTimer; close clears remaining rooms
    h.hub.handle(ws1, { type: "game-create", gameId: "caro", mode: "private" }, { id: "u1", name: "Alice" });
    const dcCode = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code: dcCode }, { id: "u2", name: "Bob" });
    h.hub.handle(ws1, { type: "game-start", code: dcCode }, { id: "u1", name: "Alice" });
    const dcRoom = h.hub.rooms.get(dcCode);
    assert.ok(dcRoom.turnTimer);
    h.hub.disconnect(ws1);
    assert.ok(dcRoom.turnTimer, "turnTimer stays active while ws2 is still connected");
    h.hub.disconnect(ws2);
    assert.equal(dcRoom.turnTimer, null, "turnTimer must clear when no humans remain connected");
  } finally {
    h.hub.close();
  }
});

test("BUG-T1-003: 2p TLMB & Phỏm mid-game leave settles resign Elo and cleans seat; 3p Ludo/TLMB/Phỏm quitters pay abandonment Elo loss", async () => {
  const srv = await startTestServer();
  let wsA, wsB, wsC;
  try {
    const alice = await registerUser(srv.origin, "alice_quit", "Alice Quit");
    const bob = await registerUser(srv.origin, "bob_quit", "Bob Quit");
    const charlie = await registerUser(srv.origin, "charlie_quit", "Charlie Quit");
    wsA = await connectWs(srv.wsOrigin, srv.origin, alice.cookie);
    wsB = await connectWs(srv.wsOrigin, srv.origin, bob.cookie);
    wsC = await connectWs(srv.wsOrigin, srv.origin, charlie.cookie);
    await wsA.waitFor((m) => m.type === "welcome");
    await wsB.waitFor((m) => m.type === "welcome");
    await wsC.waitFor((m) => m.type === "welcome");

    // 1. 2-human TLMB mid-game leave -> immediate resign win/loss + clean Bot seat
    wsA.sendJson({ type: "game-create", gameId: "tlmb", mode: "private", maxPlayers: 2 });
    const tlmbCreated = await wsA.waitFor((m) => m.type === "game-state" && m.room.gameId === "tlmb", 4000, "tlmb create");
    const tlmbCode = tlmbCreated.room.code;
    wsB.sendJson({ type: "game-join", code: tlmbCode });
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === tlmbCode && m.room.seats.length === 2, 4000, "tlmb join");
    wsA.sendJson({ type: "game-start", code: tlmbCode });
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === tlmbCode && m.room.status === "playing", 4000, "tlmb start");

    wsA.sendJson({ type: "game-leave", code: tlmbCode });
    await wsA.waitFor((m) => m.type === "game-left" && m.code === tlmbCode, 4000, "tlmb leave ack");
    const tlmbFin = await wsB.waitFor(
      (m) => m.type === "game-state" && m.room.code === tlmbCode && m.room.status === "finished" && m.room.seats[0].isBot === true,
      4000,
      "tlmb 2p leave finish"
    );
    assert.deepEqual(tlmbFin.room.result.winnerSeats, [1]);
    assert.equal(tlmbFin.room.hostSeat, 1);
    assert.equal(tlmbFin.room.seats[0].userId, null);

    const rAliceTlmb = srv.app.social.db.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='tlmb'").get(alice.user.id);
    const rBobTlmb = srv.app.social.db.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='tlmb'").get(bob.user.id);
    assert.equal(rAliceTlmb.elo, 1188);
    assert.equal(rAliceTlmb.losses, 1);
    assert.equal(rBobTlmb.elo, 1212);
    assert.equal(rBobTlmb.wins, 1);

    // 2. 2-human Phỏm mid-game leave -> immediate resign win/loss
    wsA.sendJson({ type: "game-create", gameId: "phom", mode: "private", maxPlayers: 2 });
    const phomCreated = await wsA.waitFor(
      (m) => m.type === "game-state" && m.room.gameId === "phom" && m.room.status === "waiting" && m.room.seats.length === 1,
      4000,
      "phom2 create"
    );
    const phomCode = phomCreated.room.code;
    wsB.sendJson({ type: "game-join", code: phomCode });
    await Promise.all([
      wsA.waitFor((m) => m.type === "game-state" && m.room.code === phomCode && m.room.seats.length === 2, 4000, "phom2 A join"),
      wsB.waitFor((m) => m.type === "game-state" && m.room.code === phomCode && m.room.seats.length === 2, 4000, "phom2 B join"),
    ]);
    wsA.sendJson({ type: "game-start", code: phomCode });
    const phomStart = await wsB.waitFor(
      (m) => m.type === "game-state" && m.room.code === phomCode && (m.room.status === "playing" || m.room.status === "finished"),
      4000,
      "phom2 start"
    );
    if (phomStart.room.status === "playing") {
      wsA.sendJson({ type: "game-leave", code: phomCode });
      await wsA.waitFor((m) => m.type === "game-left" && m.code === phomCode, 4000, "phom2 leave ack");
      const phomFin = await wsB.waitFor(
        (m) => m.type === "game-state" && m.room.code === phomCode && m.room.status === "finished" && m.room.seats[0].isBot === true,
        4000,
        "phom2 leave finish"
      );
      assert.deepEqual(phomFin.room.result.winnerSeats, [1]);
      const rAlicePhom = srv.app.social.db.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='phom'").get(alice.user.id);
      const rBobPhom = srv.app.social.db.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='phom'").get(bob.user.id);
      assert.equal(rAlicePhom.elo, 1188);
      assert.equal(rBobPhom.elo, 1212);
    }

    // 3. 3-player Phỏm mid-game leave -> replacement Bot finishes; quitter ranks last & loses Elo even if Bot places #1
    wsA.sendJson({ type: "game-create", gameId: "phom", mode: "private", maxPlayers: 3 });
    const p3Created = await wsA.waitFor(
      (m) =>
        m.type === "game-state" &&
        m.room.gameId === "phom" &&
        m.room.status === "waiting" &&
        m.room.maxPlayers === 3 &&
        m.room.seats.length === 1,
      4000,
      "phom3 create"
    );
    const p3Code = p3Created.room.code;
    wsB.sendJson({ type: "game-join", code: p3Code });
    wsC.sendJson({ type: "game-join", code: p3Code });
    await Promise.all([
      wsB.waitFor((m) => m.type === "game-state" && m.room.code === p3Code && m.room.seats.length === 3, 4000, "phom3 B join"),
      wsC.waitFor((m) => m.type === "game-state" && m.room.code === p3Code && m.room.seats.length === 3, 4000, "phom3 C join"),
    ]);
    wsA.sendJson({ type: "game-start", code: p3Code });
    await wsB.waitFor(
      (m) => m.type === "game-state" && m.room.code === p3Code && (m.room.status === "playing" || m.room.status === "finished"),
      4000,
      "phom3 start"
    );

    const p3Room = srv.app.gameHub.rooms.get(p3Code);
    // Ensure non-instant-U playing state where seat 0 (replacement Bot) would rank #1 on Charlie resign
    p3Room.status = "playing";
    p3Room.matchRecorded = false;
    p3Room.result = null;
    p3Room.state.finished = false;
    p3Room.state.winnerSeat = null;
    p3Room.state.winType = null;
    p3Room.state.turn = 1;
    p3Room.state.phase = "discard";
    p3Room.state.hands = [
      ["AS", "2S", "3S"],
      ["5D", "6D", "7D", "9S", "10S", "JS", "QC", "AH", "3H"],
      ["4C", "6C", "8H", "10H", "JH", "QH", "AD", "2D", "9D"],
    ];

    const aliceBeforePhom = srv.app.social.db.prepare("SELECT elo, losses FROM game_ratings WHERE user_id=? AND game_id='phom'").get(alice.user.id)?.elo ?? 1200;
    wsA.sendJson({ type: "game-leave", code: p3Code });
    await wsA.waitFor((m) => m.type === "game-left" && m.code === p3Code, 4000, "phom3 leave ack");
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === p3Code && m.room.seats[0].isBot === true, 4000, "phom3 seat0 bot");

    // Seat 0 (replacement Bot) ranks #1 on Charlie resign, yet Alice still loses Elo!
    wsC.sendJson({ type: "game-action", code: p3Code, action: { kind: "resign" } });
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === p3Code && m.room.status === "finished", 4000, "phom3 finish");
    const aliceAfterPhom = srv.app.social.db.prepare("SELECT elo, losses FROM game_ratings WHERE user_id=? AND game_id='phom'").get(alice.user.id);
    assert.ok(aliceAfterPhom.elo < aliceBeforePhom, "3p Phỏm quitter must lose Elo");
    assert.ok(aliceAfterPhom.losses >= 1);

    const p3Match = srv.app.social.db.prepare("SELECT * FROM game_matches WHERE code=?").get(p3Code);
    const p3Players = JSON.parse(p3Match.players_json);
    assert.equal(p3Players[0].abandoned, true);
    assert.equal(p3Players[0].abandonedByUserId, alice.user.id);
    assert.equal(p3Players[0].winner, false);

    // 4. 3-player Ludo mid-game leave -> resigns seat 0, continues for Bob & Charlie, then settles Alice loss
    wsA.sendJson({ type: "game-create", gameId: "ludo", mode: "private", maxPlayers: 3 });
    const l3Created = await wsA.waitFor((m) => m.type === "game-state" && m.room.gameId === "ludo" && m.room.status === "waiting", 4000, "ludo3 create");
    const l3Code = l3Created.room.code;
    wsB.sendJson({ type: "game-join", code: l3Code });
    wsC.sendJson({ type: "game-join", code: l3Code });
    await wsC.waitFor((m) => m.type === "game-state" && m.room.code === l3Code && m.room.seats.length === 3, 4000, "ludo3 join");
    wsA.sendJson({ type: "game-start", code: l3Code });
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === l3Code && m.room.status === "playing", 4000, "ludo3 start");

    wsA.sendJson({ type: "game-leave", code: l3Code });
    await wsA.waitFor((m) => m.type === "game-left" && m.code === l3Code, 4000, "ludo3 leave ack");
    const l3Cont = await wsB.waitFor((m) => m.type === "game-state" && m.room.code === l3Code && m.room.seats[0].isBot === true, 4000, "ludo3 seat0 bot");
    assert.equal(l3Cont.room.status, "playing");
    assert.deepEqual(l3Cont.room.state.lastEvent, { kind: "resign", seat: 0 });
    assert.equal(srv.app.gameHub.rooms.get(l3Code).state.resigned[0], true);

    wsC.sendJson({ type: "game-action", code: l3Code, action: { kind: "resign" } });
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === l3Code && m.room.status === "finished", 4000, "ludo3 finish");
    const aliceLudo = srv.app.social.db.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='ludo'").get(alice.user.id);
    assert.ok(aliceLudo.elo < 1200);
    assert.equal(aliceLudo.losses, 1);

    // 5. 3-player TLMB mid-game leave -> resigns seat 0, continues for Bob & Charlie, then settles Alice loss
    wsA.sendJson({ type: "game-create", gameId: "tlmb", mode: "private", maxPlayers: 3 });
    const t3Created = await wsA.waitFor(
      (m) =>
        m.type === "game-state" &&
        m.room.gameId === "tlmb" &&
        m.room.status === "waiting" &&
        m.room.maxPlayers === 3 &&
        m.room.seats.length === 1,
      4000,
      "tlmb3 create"
    );
    const t3Code = t3Created.room.code;
    wsB.sendJson({ type: "game-join", code: t3Code });
    wsC.sendJson({ type: "game-join", code: t3Code });
    await wsC.waitFor((m) => m.type === "game-state" && m.room.code === t3Code && m.room.seats.length === 3, 4000, "tlmb3 join");
    wsA.sendJson({ type: "game-start", code: t3Code });
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === t3Code && m.room.status === "playing", 4000, "tlmb3 start");

    const aliceTlmbBefore = srv.app.social.db.prepare("SELECT elo FROM game_ratings WHERE user_id=? AND game_id='tlmb'").get(alice.user.id).elo;
    wsA.sendJson({ type: "game-leave", code: t3Code });
    await wsA.waitFor((m) => m.type === "game-left" && m.code === t3Code, 4000, "tlmb3 leave ack");
    const t3Cont = await wsB.waitFor((m) => m.type === "game-state" && m.room.code === t3Code && m.room.seats[0].isBot === true, 4000, "tlmb3 seat0 bot");
    assert.equal(t3Cont.room.status, "playing");
    assert.deepEqual(t3Cont.room.state.lastEvent, { kind: "resign", seat: 0 });
    assert.equal(srv.app.gameHub.rooms.get(t3Code).state.resigned[0], true);

    wsC.sendJson({ type: "game-action", code: t3Code, action: { kind: "resign" } });
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === t3Code && m.room.status === "finished", 4000, "tlmb3 finish");
    const aliceTlmbAfter = srv.app.social.db.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='tlmb'").get(alice.user.id);
    assert.ok(aliceTlmbAfter.elo < aliceTlmbBefore);
    assert.equal(aliceTlmbAfter.losses, 2);
  } finally {
    wsA?.close();
    wsB?.close();
    wsC?.close();
    await srv.close();
  }
});

test("BUG-T1-004: leaving a finished room scrubs departing human metadata, reassigns hostSeat, and allows clean Bot rematch", async () => {
  const srv = await startTestServer();
  let wsA, wsB;
  try {
    const alice = await registerUser(srv.origin, "alice_fin", "Alice Fin");
    const bob = await registerUser(srv.origin, "bob_fin", "Bob Fin");
    wsA = await connectWs(srv.wsOrigin, srv.origin, alice.cookie);
    wsB = await connectWs(srv.wsOrigin, srv.origin, bob.cookie);
    await wsA.waitFor((m) => m.type === "welcome");
    await wsB.waitFor((m) => m.type === "welcome");

    wsA.sendJson({ type: "game-create", gameId: "caro", mode: "private" });
    const created = await wsA.waitFor((m) => m.type === "game-state" && m.room.status === "waiting");
    const code = created.room.code;

    wsB.sendJson({ type: "game-join", code });
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === code && m.room.seats.length === 2);

    wsA.sendJson({ type: "game-start", code });
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === code && m.room.status === "playing");

    wsA.sendJson({ type: "game-action", code, action: { kind: "resign" } });
    await Promise.all([
      wsA.waitFor((m) => m.type === "game-state" && m.room.code === code && m.room.status === "finished"),
      wsB.waitFor((m) => m.type === "game-state" && m.room.code === code && m.room.status === "finished"),
    ]);

    const aliceRatingBefore = srv.app.social.db.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='caro'").get(alice.user.id);

    // Host Alice leaves finished room
    wsA.sendJson({ type: "game-leave", code });
    await wsA.waitFor((m) => m.type === "game-left" && m.code === code);

    const afterLeave = await wsB.waitFor(
      (m) => m.type === "game-state" && m.room.code === code && m.room.seats[0].isBot === true
    );
    assert.equal(afterLeave.room.hostSeat, 1, "hostSeat must reassign to remaining human Bob");
    assert.equal(afterLeave.room.seats[0].userId, null);
    assert.equal(afterLeave.room.seats[0].username, "");
    assert.equal(afterLeave.room.seats[0].avatar, null);
    assert.equal(afterLeave.room.seats[0].elo, 1200);
    assert.ok(afterLeave.room.seats[0].name.startsWith("Bot "), `Expected Bot name, got ${afterLeave.room.seats[0].name}`);

    // Bob initiates rematch -> clean Human vs Bot match with zero ghost messages/Elo to Alice
    let ghostSeen = false;
    wsA.on("message", (raw) => {
      const msg = JSON.parse(raw.toString("utf8"));
      if (msg.room?.code === code) ghostSeen = true;
    });

    wsB.sendJson({ type: "game-rematch", code });
    const rematch = await wsB.waitFor(
      (m) => m.type === "game-state" && m.room.code === code && m.room.status === "playing"
    );
    assert.equal(rematch.room.hostSeat, 1);
    assert.equal(rematch.room.seats[0].isBot, true);
    assert.equal(rematch.room.seats[0].userId, null);

    // Finish rematch via resign by Bob -> Alice's rating must remain unchanged
    wsB.sendJson({ type: "game-action", code, action: { kind: "resign" } });
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === code && m.room.status === "finished");
    const aliceRatingAfter = srv.app.social.db.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='caro'").get(alice.user.id);
    assert.deepEqual(aliceRatingAfter, aliceRatingBefore, "departed Alice rating must not change on rematch");
    assert.equal(ghostSeen, false, "departed Alice must receive zero messages during rematch");
  } finally {
    wsA?.close();
    wsB?.close();
    await srv.close();
  }
});

test("BUG-T1-003: multi-quitter 3p TLMB & Ludo (equal and unequal Elo) penalizes all quitters and never yields >= 0 Elo", async () => {
  const h = createHubTestHarness(5000);
  try {
    h.addUser("u1", "u1", "Alice");
    h.addUser("u2", "u2", "Bob");
    h.addUser("u3", "u3", "Charlie");

    const seedRating = (userId, gameId, elo) => {
      h.db
        .prepare(
          `INSERT INTO game_ratings(user_id, game_id, elo, wins, losses, draws, streak, best_streak, updated)
           VALUES(?, ?, ?, 0, 0, 0, 0, 0, 1)
           ON CONFLICT(user_id, game_id) DO UPDATE SET elo = excluded.elo`
        )
        .run(userId, gameId, elo);
    };

    const scenarios = [
      { gameId: "tlmb", elos: [1200, 1200, 1200], label: "tlmb equal" },
      { gameId: "ludo", elos: [1200, 1200, 1200], label: "ludo equal" },
      { gameId: "tlmb", elos: [1000, 1400, 1400], label: "tlmb unequal" },
      { gameId: "ludo", elos: [1000, 1400, 1400], label: "ludo unequal" },
      { gameId: "tlmb", elos: [100, 2000, 2000], label: "tlmb MIN_ELO floor" },
    ];

    for (const sc of scenarios) {
      seedRating("u1", sc.gameId, sc.elos[0]);
      seedRating("u2", sc.gameId, sc.elos[1]);
      seedRating("u3", sc.gameId, sc.elos[2]);

      const ws1 = h.makeSock("u1");
      const ws2 = h.makeSock("u2");
      const ws3 = h.makeSock("u3");

      h.hub.handle(ws1, { type: "game-create", gameId: sc.gameId, mode: "private", maxPlayers: 3 }, { id: "u1", name: "Alice" });
      const code = ws1.gameRoom;
      h.hub.handle(ws2, { type: "game-join", code }, { id: "u2", name: "Bob" });
      h.hub.handle(ws3, { type: "game-join", code }, { id: "u3", name: "Charlie" });
      h.hub.handle(ws1, { type: "game-start", code }, { id: "u1", name: "Alice" });

      const room = h.hub.rooms.get(code);
      assert.equal(room.status, "playing", `${sc.label}: match should start`);

      // Seat 0 quits first, Seat 1 quits second -> Seat 2 wins
      h.hub.handle(ws1, { type: "game-leave", code }, { id: "u1", name: "Alice" });
      assert.equal(room.status, "playing", `${sc.label}: 2 active players remain`);
      h.hub.handle(ws2, { type: "game-leave", code }, { id: "u2", name: "Bob" });
      assert.equal(room.status, "finished", `${sc.label}: match should finish when 1 active player remains`);

      const d0 = room.result.eloChanges[0].delta;
      const d1 = room.result.eloChanges[1].delta;
      const d2 = room.result.eloChanges[2].delta;

      if (sc.elos[0] > 100) {
        assert.ok(d0 < 0, `${sc.label}: quitter u1 must strictly lose Elo, got ${d0}`);
      } else {
        assert.equal(d0, 0, `${sc.label}: MIN_ELO quitter u1 must stay at floor (delta=0), got ${d0}`);
      }
      assert.ok(d1 < 0, `${sc.label}: quitter u2 must strictly lose Elo, got ${d1}`);
      assert.ok(d2 > 0, `${sc.label}: winner u3 must gain Elo, got ${d2}`);

      const matchRow = h.db.prepare("SELECT * FROM game_matches WHERE code=? ORDER BY created DESC LIMIT 1").get(code);
      assert.equal(matchRow.winner_user_id, "u3", `${sc.label}: winner_user_id must be u3`);
      const summary = JSON.parse(matchRow.players_json);
      assert.equal(summary[0].abandoned, true);
      assert.equal(summary[1].abandoned, true);
      assert.equal(summary[2].abandoned, false);
      assert.equal(summary[2].winner, true);

      h.hub.handle(ws3, { type: "game-leave", code }, { id: "u3", name: "Charlie" });
    }
  } finally {
    h.hub.close();
  }
});

test("BUG-T1-003: 3p TLMB 1st-place finisher leaving early keeps win, winner_user_id, and positive Elo while seat becomes Bot for rematch", async () => {
  const srv = await startTestServer();
  let wsA, wsB, wsC;
  try {
    const alice = await registerUser(srv.origin, "alice_fin1st", "Alice First");
    const bob = await registerUser(srv.origin, "bob_fin2nd", "Bob Second");
    const charlie = await registerUser(srv.origin, "charlie_fin3rd", "Charlie Third");

    wsA = await connectWs(srv.wsOrigin, srv.origin, alice.cookie);
    wsB = await connectWs(srv.wsOrigin, srv.origin, bob.cookie);
    wsC = await connectWs(srv.wsOrigin, srv.origin, charlie.cookie);
    await wsA.waitFor((m) => m.type === "welcome");
    await wsB.waitFor((m) => m.type === "welcome");
    await wsC.waitFor((m) => m.type === "welcome");

    wsA.sendJson({ type: "game-create", gameId: "tlmb", mode: "private", maxPlayers: 3 });
    const created = await wsA.waitFor((m) => m.type === "game-state" && m.room.gameId === "tlmb", 4000, "tlmb3 fin create");
    const code = created.room.code;

    wsB.sendJson({ type: "game-join", code });
    wsC.sendJson({ type: "game-join", code });
    await wsC.waitFor((m) => m.type === "game-state" && m.room.code === code && m.room.seats.length === 3, 4000, "tlmb3 fin join");

    wsA.sendJson({ type: "game-start", code });
    await Promise.all([
      wsB.waitFor((m) => m.type === "game-state" && m.room.code === code && m.room.status === "playing", 4000, "tlmb3 fin start B"),
      wsC.waitFor((m) => m.type === "game-state" && m.room.code === code && m.room.status === "playing", 4000, "tlmb3 fin start C"),
    ]);

    // Set deterministic endgame state where Seat 0 (Alice) plays final card 4S to finish 1st
    const room = srv.app.gameHub.rooms.get(code);
    room.state.turn = 0;
    room.state.leadSeat = 0;
    room.state.currentTrick = null;
    room.state.passedSeats = [];
    room.state.mustInclude3S = false;
    room.state.hands = [["4S"], ["5S", "6H"], ["7S", "8H"]];

    wsA.sendJson({ type: "game-action", code, action: { kind: "play", cards: ["4S"] } });
    await wsB.waitFor(
      (m) => m.type === "game-state" && m.room.code === code && Array.isArray(m.room.state?.seatFinishedOrder) && m.room.state.seatFinishedOrder[0] === 0,
      4000,
      "alice finishes 1st"
    );
    assert.equal(room.status, "playing");

    // Alice legitimately finished 1st and leaves early while Bob & Charlie finish 2nd/3rd
    wsA.sendJson({ type: "game-leave", code });
    await wsA.waitFor((m) => m.type === "game-left" && m.code === code, 4000, "alice early leave ack");
    const afterLeave = await wsB.waitFor(
      (m) => m.type === "game-state" && m.room.code === code && m.room.seats[0].isBot === true,
      4000,
      "seat 0 converted to bot after 1st place leave"
    );
    assert.equal(afterLeave.room.status, "playing");
    assert.equal(afterLeave.room.seats[0].userId, null);
    assert.equal(afterLeave.room.hostSeat, 1, "hostSeat should reassign to remaining human Bob");

    // Bob plays 5S, Charlie passes, Bob plays 6H to finish 2nd
    wsB.sendJson({ type: "game-action", code, action: { kind: "play", cards: ["5S"] } });
    await wsC.waitFor((m) => m.type === "game-state" && m.room.code === code && m.room.state?.turn === 2, 4000, "bob play 5S");
    wsC.sendJson({ type: "game-action", code, action: { kind: "pass" } });
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === code && m.room.state?.turn === 1 && m.room.state?.currentTrick === null, 4000, "charlie pass reset");
    wsB.sendJson({ type: "game-action", code, action: { kind: "play", cards: ["6H"] } });

    const finState = await wsB.waitFor(
      (m) => m.type === "game-state" && m.room.code === code && m.room.status === "finished",
      4000,
      "tlmb3 finish after 2nd place"
    );
    assert.deepEqual(finState.room.result.winnerSeats, [0]);
    assert.ok(finState.room.result.eloChanges[0].delta > 0, `1st-place finisher Alice must gain Elo, got ${finState.room.result.eloChanges[0].delta}`);

    const matchRow = srv.app.social.db.prepare("SELECT * FROM game_matches WHERE code=?").get(code);
    assert.equal(matchRow.winner_user_id, alice.user.id, "winner_user_id must credit 1st-place finisher Alice");
    const players = JSON.parse(matchRow.players_json);
    assert.equal(players[0].userId, alice.user.id);
    assert.equal(players[0].abandoned, false);
    assert.equal(players[0].isBot, false);
    assert.equal(players[0].winner, true);
    assert.ok(players[0].eloDelta > 0);

    const aliceRatingAfter = srv.app.social.db.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='tlmb'").get(alice.user.id);
    assert.ok(aliceRatingAfter.elo > 1200);
    assert.equal(aliceRatingAfter.wins, 1);
    assert.equal(aliceRatingAfter.losses, 0);

    // Subsequent rematch keeps Seat 0 as Bot and never touches departed Alice's rating
    wsB.sendJson({ type: "game-rematch", code });
    const rematchState = await wsB.waitFor(
      (m) => m.type === "game-state" && m.room.code === code && m.room.status === "playing",
      4000,
      "rematch start"
    );
    assert.equal(rematchState.room.seats[0].isBot, true);
    assert.equal(rematchState.room.seats[0].userId, null);

    wsC.sendJson({ type: "game-action", code, action: { kind: "resign" } });
    wsB.sendJson({ type: "game-action", code, action: { kind: "resign" } });
    await wsB.waitFor((m) => m.type === "game-state" && m.room.code === code && m.room.status === "finished", 4000, "rematch finish");
    const aliceRatingAfterRematch = srv.app.social.db.prepare("SELECT * FROM game_ratings WHERE user_id=? AND game_id='tlmb'").get(alice.user.id);
    assert.deepEqual(aliceRatingAfterRematch, aliceRatingAfter, "rematch must not alter departed Alice's rating");
  } finally {
    wsA?.close();
    wsB?.close();
    wsC?.close();
    await srv.close();
  }
});

test("BUG-M1-006: 3p TLMB turn-0 leave by 3S holder lets Bot and timed human turns continue cleanly without crash or false forfeit", async () => {
  const h = createHubTestHarness(45);
  try {
    h.addUser("u1", "u1", "Alice");
    h.addUser("u2", "u2", "Bob");
    h.addUser("u3", "u3", "Charlie");

    const ws1 = h.makeSock("u1");
    const ws2 = h.makeSock("u2");
    const ws3 = h.makeSock("u3");

    // 1. 2 humans + 1 Bot: Seat 1 (Bob) holds 3S on turn 0 and leaves -> mustInclude3S clears, Bot at Seat 2 plays cleanly
    h.hub.handle(ws1, { type: "game-create", gameId: "tlmb", mode: "private", maxPlayers: 3 }, { id: "u1", name: "Alice" });
    const botRoomCode = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code: botRoomCode }, { id: "u2", name: "Bob" });
    h.hub.handle(ws1, { type: "game-fill-bots", code: botRoomCode }, { id: "u1", name: "Alice" });
    h.hub.handle(ws1, { type: "game-start", code: botRoomCode }, { id: "u1", name: "Alice" });
    const botRoom = h.hub.rooms.get(botRoomCode);
    assert.equal(botRoom.seats[2].isBot, true);

    botRoom.state.hands = [
      ["4S", "7C", "9D"],
      ["3S", "6S", "8C"],
      ["5S", "10D", "JH"],
    ];
    botRoom.state.turn = 1;
    botRoom.state.leadSeat = 1;
    botRoom.state.mustInclude3S = true;
    botRoom.state.currentTrick = null;
    botRoom.state.passedSeats = [];

    const origError = console.error;
    const botErrors = [];
    console.error = (...args) => {
      if (String(args[0] || "").includes("[GAME BOT ERROR]")) {
        botErrors.push(args.map(String).join(" "));
      }
      origError(...args);
    };
    try {
      h.hub.handle(ws2, { type: "game-leave", code: botRoomCode }, { id: "u2", name: "Bob" });
      assert.equal(botRoom.state.mustInclude3S, false, "mustInclude3S must clear when 3S holder leaves");
      assert.equal(botRoom.state.turn, 2, "turn should advance to Bot at Seat 2");

      await waitUntil(
        () => botRoom.state.currentTrick !== null && botRoom.state.turn === 0,
        1500,
        "Bot at Seat 2 plays cleanly after 3S holder leaves"
      );
      assert.deepEqual(botErrors, [], `Expected zero bot errors, got: ${JSON.stringify(botErrors)}`);
      assert.equal(botRoom.status, "playing");
      assert.equal(botRoom.state.resigned[0], false);

      // Cleanly finish remaining human vs bots room
      h.hub.handle(ws1, { type: "game-action", code: botRoomCode, action: { kind: "resign" } }, { id: "u1", name: "Alice" });
      assert.equal(botRoom.status, "finished");
    } finally {
      console.error = origError;
    }

    // 2. 3 humans with turnTimeoutMs=45: Seat 2 (Charlie) holds 3S on turn 0 and leaves -> Seat 0 (Alice) auto-plays cleanly on 1st timeout instead of forced resign
    h.hub.handle(ws1, { type: "game-create", gameId: "tlmb", mode: "private", maxPlayers: 3 }, { id: "u1", name: "Alice" });
    const p3Code = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code: p3Code }, { id: "u2", name: "Bob" });
    h.hub.handle(ws3, { type: "game-join", code: p3Code }, { id: "u3", name: "Charlie" });
    h.hub.handle(ws1, { type: "game-start", code: p3Code }, { id: "u1", name: "Alice" });
    const p3Room = h.hub.rooms.get(p3Code);

    p3Room.state.hands = [
      ["4S", "7C", "9D"],
      ["5S", "8C", "KD"],
      ["3S", "6S", "QH"],
    ];
    p3Room.state.turn = 2;
    p3Room.state.leadSeat = 2;
    p3Room.state.mustInclude3S = true;
    p3Room.state.currentTrick = null;
    p3Room.state.passedSeats = [];

    h.hub.handle(ws3, { type: "game-leave", code: p3Code }, { id: "u3", name: "Charlie" });
    assert.equal(p3Room.state.mustInclude3S, false);
    assert.equal(p3Room.state.turn, 0);

    await waitUntil(
      () => p3Room.state.turn === 1 && p3Room.state.currentTrick !== null,
      1500,
      "Seat 0 first timeout auto-plays 4S cleanly"
    );
    assert.equal(p3Room.status, "playing");
    assert.equal(p3Room.state.resigned[0], false, "innocent Seat 0 must NOT be resigned on 1st timeout");
    assert.deepEqual(p3Room.state.currentTrick.cards, ["4S"]);

    // Seat 1 (Bob) beats 4S with 5S and finishes match cleanly when Seat 0 resigns
    const ws2MsgsBefore = ws2.msgs.length;
    h.hub.handle(ws2, { type: "game-action", code: p3Code, action: { kind: "play", cards: ["5S"] } }, { id: "u2", name: "Bob" });
    const ws2Errs = ws2.msgs.slice(ws2MsgsBefore).filter((m) => m.type === "game-error");
    assert.deepEqual(ws2Errs, []);
    h.hub.handle(ws1, { type: "game-action", code: p3Code, action: { kind: "resign" } }, { id: "u1", name: "Alice" });
    assert.equal(p3Room.status, "finished");
  } finally {
    h.hub.close();
  }
});

test("T5-02: multi-tab same-user WS game-sync retains live socket when stale socket disconnects", () => {
  const h = createHubTestHarness(5000);
  try {
    h.addUser("u1", "u1", "Alice");
    h.addUser("u2", "u2", "Bob");
    const ws1 = h.makeSock("u1");
    const ws1Tab2 = h.makeSock("u1");
    const ws2 = h.makeSock("u2");

    h.hub.handle(ws1, { type: "game-create", gameId: "caro", mode: "private" }, { id: "u1", name: "Alice" });
    const code = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code }, { id: "u2", name: "Bob" });
    h.hub.handle(ws1, { type: "game-start", code }, { id: "u1", name: "Alice" });

    const room = h.hub.rooms.get(code);
    assert.equal(room.seats[0].sockets.has(ws1), true);
    assert.equal(room.seats[0].connected, true);

    // Second tab attaches via game-sync
    h.hub.handle(ws1Tab2, { type: "game-sync", code }, { id: "u1", name: "Alice" });
    assert.equal(room.seats[0].sockets.has(ws1), true);
    assert.equal(room.seats[0].sockets.has(ws1Tab2), true);
    assert.equal(room.seats[0].sockets.size, 2);

    // Disconnecting stale ws1 keeps ws1Tab2 connected and room timers intact
    h.hub.disconnect(ws1);
    assert.equal(room.seats[0].sockets.has(ws1), false);
    assert.equal(room.seats[0].sockets.has(ws1Tab2), true);
    assert.equal(room.seats[0].sockets.size, 1);
    assert.equal(room.seats[0].connected, true);
    assert.equal(room.disconnectTimer, null);
    assert.ok(room.turnTimer, "turnTimer must stay active while ws1Tab2 remains connected");
  } finally {
    h.hub.close();
  }
});

test("T5-02: disconnectGraceMs timer is cancelled on human reconnect before expiry", async () => {
  const h = createHubTestHarness(5000, 70);
  try {
    h.addUser("u1", "u1", "Alice");
    h.addUser("u2", "u2", "Bob");
    const ws1 = h.makeSock("u1");
    const ws2 = h.makeSock("u2");

    h.hub.handle(ws1, { type: "game-create", gameId: "caro", mode: "private" }, { id: "u1", name: "Alice" });
    const code = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code }, { id: "u2", name: "Bob" });
    h.hub.handle(ws1, { type: "game-start", code }, { id: "u1", name: "Alice" });

    const room = h.hub.rooms.get(code);
    assert.equal(room.status, "playing");

    // Both humans disconnect -> disconnectGraceMs timer starts
    h.hub.disconnect(ws1);
    h.hub.disconnect(ws2);
    assert.equal(room.seats[0].connected, false);
    assert.equal(room.seats[1].connected, false);
    assert.ok(room.disconnectTimer, "disconnectTimer should be scheduled when all humans disconnect");

    // One human reconnects before 70ms expires
    await new Promise((r) => setTimeout(r, 20));
    const ws1Reconnect = h.makeSock("u1");
    h.hub.handle(ws1Reconnect, { type: "game-sync", code }, { id: "u1", name: "Alice" });
    assert.equal(room.seats[0].connected, true);
    assert.equal(room.disconnectTimer, null, "disconnectTimer must be cleared on reconnect");

    // Wait well past original disconnectGraceMs -> room must stay alive and playing
    await new Promise((r) => setTimeout(r, 110));
    assert.equal(h.hub.rooms.has(code), true, "room must remain alive after reconnect");
    assert.equal(h.hub.rooms.get(code).status, "playing");
  } finally {
    h.hub.close();
  }
});

test("T5-02: 3-player Phỏm consecutive AFK turn timeouts finish match cleanly without stalling on meld_send", async () => {
  const h = createHubTestHarness(25, 30000);
  try {
    h.addUser("u1", "u1", "Alice");
    h.addUser("u2", "u2", "Bob");
    h.addUser("u3", "u3", "Charlie");
    const ws1 = h.makeSock("u1");
    const ws2 = h.makeSock("u2");
    const ws3 = h.makeSock("u3");

    h.hub.handle(ws1, { type: "game-create", gameId: "phom", mode: "private", maxPlayers: 3 }, { id: "u1", name: "Alice" });
    const code = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code }, { id: "u2", name: "Bob" });
    h.hub.handle(ws3, { type: "game-join", code }, { id: "u3", name: "Charlie" });
    h.hub.handle(ws1, { type: "game-start", code }, { id: "u1", name: "Alice" });

    const room = h.hub.rooms.get(code);
    // Deterministic non-instant-Ù hands across all 3 seats + ample deck for 4 rounds
    room.status = "playing";
    room.matchRecorded = false;
    room.result = null;
    room.state.finished = false;
    room.state.winnerSeat = null;
    room.state.winType = null;
    room.state.round = 1;
    room.state.turn = 0;
    room.state.phase = "discard";
    room.state.turnsCompleted = [0, 0, 0];
    room.state.hands = [
      ["2S", "4C", "6D", "8H", "10S", "QC", "KD", "3H", "5C", "7D"],
      ["2C", "4D", "6H", "8S", "10C", "QD", "KH", "3D", "5H"],
      ["2D", "4H", "6S", "8C", "10D", "QH", "KS", "3C", "5S"],
    ];
    room.state.eaten = [[], [], []];
    room.state.eatenFrom = [[], [], []];
    room.state.melds = [[], [], []];
    room.state.hasMelded = [false, false, false];
    room.state.discards = [[], [], []];
    room.state.lastDiscard = null;
    room.state.deck = [
      "AS", "AC", "AD", "AH", "7S", "7C", "7H", "9S", "9C", "9D",
      "9H", "JS", "JC", "JD", "JH", "QS", "KC", "2H", "4S", "6C",
    ];
    room.turnDeadline = Date.now() + 25;
    h.hub.handle(ws1, { type: "game-sync", code }, { id: "u1", name: "Alice" });

    await waitUntil(() => room.status === "finished", 3000, "3p Phỏm all-AFK timeout finish");
    assert.equal(room.state.finished, true);
    assert.equal(room.turnTimer, null, "turnTimer must be cleared on finish");
    assert.ok(room.result && Array.isArray(room.result.rankings) && room.result.rankings.length === 3);
    assert.ok(room.state.turnsCompleted.every((t) => t >= 4) || room.state.winnerSeat !== null);
  } finally {
    h.hub.close();
  }
});

test("T5-05: 3-player Phỏm hub rejects stranding send after partial meld and completes bot takeover on leave without deadlock", async () => {
  const h = createHubTestHarness(5000, 30000);
  const origError = console.error;
  const botErrors = [];
  console.error = (...args) => {
    if (String(args[0] || "").includes("[GAME BOT ERROR]")) {
      botErrors.push(args.map(String).join(" "));
    }
    origError(...args);
  };
  try {
    h.addUser("u1", "u1", "Alice");
    h.addUser("u2", "u2", "Bob");
    h.addUser("u3", "u3", "Charlie");
    const ws1 = h.makeSock("u1");
    const ws2 = h.makeSock("u2");
    const ws3 = h.makeSock("u3");

    h.hub.handle(ws1, { type: "game-create", gameId: "phom", mode: "private", maxPlayers: 3 }, { id: "u1", name: "Alice" });
    const code = ws1.gameRoom;
    h.hub.handle(ws2, { type: "game-join", code }, { id: "u2", name: "Bob" });
    h.hub.handle(ws3, { type: "game-join", code }, { id: "u3", name: "Charlie" });
    h.hub.handle(ws1, { type: "game-start", code }, { id: "u1", name: "Alice" });

    const room = h.hub.rooms.get(code);
    room.status = "playing";
    room.matchRecorded = false;
    room.result = null;
    room.state.finished = false;
    room.state.winnerSeat = null;
    room.state.winType = null;
    room.state.round = 4;
    room.state.turn = 0;
    room.state.phase = "meld_send";
    room.state.turnsCompleted = [3, 4, 4];
    room.state.hands = [
      ["5S", "6S", "7S", "9H", "9D", "9C", "KD"],
      ["2C", "4D"],
      ["3C", "8D"],
    ];
    room.state.eaten = [["5S", "9H"], [], []];
    room.state.eatenFrom = [[2, 2], [], []];
    room.state.melds = [[], [["6H", "6D", "6C"]], [["2S", "2D", "2H"]]];
    room.state.hasMelded = [false, true, true];
    room.state.discards = [[], [], []];
    room.state.lastDiscard = null;
    room.state.deck = ["4S", "7C", "10D", "JS"];

    // Partial manual meld by seat 0
    h.hub.handle(ws1, { type: "game-action", code, action: { kind: "meld", melds: [["9H", "9D", "9C"]] } }, { id: "u1", name: "Alice" });
    assert.deepEqual(room.state.hands[0], ["5S", "6S", "7S", "KD"]);

    // Attempt stranding send of 6S -> rejected with game-error and room state stays uncorrupted
    const msgsBefore = ws1.msgs.length;
    h.hub.handle(ws1, { type: "game-action", code, action: { kind: "send", card: "6S", targetSeat: 1, meldIndex: 0 } }, { id: "u1", name: "Alice" });
    const errs = ws1.msgs.slice(msgsBefore).filter((m) => m.type === "game-error");
    assert.equal(errs.length, 1);
    assert.match(errs[0].message, /Không được gửi lá bài làm vỡ phỏm đã ăn/);
    assert.deepEqual(room.state.hands[0], ["5S", "6S", "7S", "KD"]);
    assert.deepEqual(room.state.melds[1], [["6H", "6D", "6C"]]);

    // Seat 0 quits -> replacement Bot melds [5S, 6S, 7S], finishes turn, and completes match cleanly
    h.hub.handle(ws1, { type: "game-leave", code }, { id: "u1", name: "Alice" });
    assert.equal(room.seats[0].isBot, true);

    await waitUntil(() => room.status === "finished", 2500, "3p Phỏm bot takeover finish after rejected stranding send");
    assert.equal(room.state.finished, true);
    assert.equal(room.turnTimer, null);
    assert.equal(room.botTimer, null);
    assert.deepEqual(botErrors, [], `Expected zero [GAME BOT ERROR], got: ${JSON.stringify(botErrors)}`);
  } finally {
    console.error = origError;
    h.hub.close();
  }
});

import test from 'node:test';
import assert from 'node:assert/strict';

import { GAMES, GAME_CATALOG, getGame, caro, chess, ludo, tlmb, phom } from '../lib/games/index.js';

// Deterministic PRNG (Mulberry32) for repeatable simulations
function makeRng(seed) {
  let s = seed >>> 0;
  return () => {
    s = (s + 0x6d2b79f5) >>> 0;
    let t = Math.imul(s ^ (s >>> 15), 1 | s);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

// ============================================================================
// 0. CATALOG & INDEX CONTRACT
// ============================================================================
test('index exports GAMES, GAME_CATALOG, getGame with clean Vietnamese names (zero "2D")', () => {
  assert.equal(GAME_CATALOG.length, 5);
  const ids = GAME_CATALOG.map((g) => g.id);
  assert.deepEqual(ids, ['caro', 'chess', 'ludo', 'tlmb', 'phom']);

  for (const meta of GAME_CATALOG) {
    const mod = getGame(meta.id);
    assert.ok(mod, `getGame(${meta.id}) should exist`);
    assert.equal(GAMES[meta.id], mod);
    assert.equal(typeof mod.create, 'function');
    assert.equal(typeof mod.apply, 'function');
    assert.equal(typeof mod.botMove, 'function');
    assert.equal(typeof mod.viewFor, 'function');
    assert.equal(typeof mod.result, 'function');

    const serialized = JSON.stringify(meta);
    assert.equal(/\b2D\b/i.test(serialized), false, `Catalog ${meta.id} must not contain "2D"`);
  }

  // Also accept array of seat objects in create()
  const seatsArr = [{ seat: 0, name: 'A' }, { seat: 1, name: 'B' }];
  assert.equal(caro.create(seatsArr).playerCount, 2);
  assert.equal(chess.create(seatsArr).playerCount, 2);
  assert.equal(ludo.create(seatsArr).playerCount, 2);
  assert.equal(tlmb.create(seatsArr).playerCount, 2);
  assert.equal(phom.create(seatsArr).playerCount, 2);

  assert.equal(getGame('unknown'), null);
  assert.equal(getGame(null), null);
});

// ============================================================================
// 1. CỜ CARO
// ============================================================================
test('Caro: 5-in-a-row win, winLine length, full-board draw, and resign', () => {
  const state = caro.create(2, { blockTwoEnds: true });
  assert.equal(caro.result(state), null);

  // Seat 0 builds horizontal 5 at row 7, cols 3..7; Seat 1 plays row 0
  const moves = [
    [0, 7, 3], [1, 0, 0],
    [0, 7, 4], [1, 0, 1],
    [0, 7, 5], [1, 0, 2],
    [0, 7, 6], [1, 0, 3],
    [0, 7, 7]
  ];
  for (const [seat, r, c] of moves) {
    caro.apply(state, seat, { kind: 'place', r, c });
  }

  assert.equal(state.finished, true);
  assert.equal(state.winnerSeat, 0);
  assert.equal(state.winLine.length, 5);

  const view = caro.viewFor(state, 0);
  assert.equal(view.size, 15);
  assert.equal(view.finished, true);
  assert.equal(view.winnerSeat, 0);
  assert.equal(view.winLine.length, 5);
  assert.deepEqual(view.lastMove, { r: 7, c: 7 });

  const res = caro.result(state);
  assert.deepEqual(res.winnerSeats, [0]);
  assert.equal(res.draw, false);
  assert.deepEqual(res.rankings, [0, 1]);

  // Invalid move after finish throws
  assert.throws(() => caro.apply(state, 1, { kind: 'place', r: 1, c: 1 }));

  // Resign test
  const sResign = caro.create(2);
  caro.apply(sResign, 0, { kind: 'resign' });
  assert.equal(sResign.finished, true);
  assert.equal(sResign.winnerSeat, 1);
  assert.deepEqual(caro.result(sResign).rankings, [1, 0]);

  // Draw on full board (4x4 periodic tiling has max run <= 3 in all 4 directions)
  const tile = [
    [1, 1, 2, 2],
    [2, 2, 1, 1],
    [1, 2, 2, 1],
    [2, 1, 1, 2]
  ];
  const sDraw = caro.create(2, { blockTwoEnds: false });
  for (let r = 0; r < 15; r += 1) {
    for (let c = 0; c < 15; c += 1) {
      if (r === 14 && c === 14) continue;
      sDraw.board[r][c] = tile[r % 4][c % 4];
    }
  }
  sDraw.moveCount = 224;
  sDraw.turn = 0; // places 1 at (14,14) where tile[2][2] = 2 (neither 1 nor 2 makes 5)
  caro.apply(sDraw, 0, { kind: 'place', r: 14, c: 14 });
  assert.equal(sDraw.finished, true);
  assert.equal(sDraw.draw, true);
  assert.deepEqual(caro.result(sDraw).winnerSeats, []);
});

test('Caro: Vietnamese 2-end block rule (blocked 5 does NOT win, 6+ or unblocked wins)', () => {
  // With blockTwoEnds: true
  const sBlocked = caro.create(2, { blockTwoEnds: true });
  caro.apply(sBlocked, 0, { kind: 'place', r: 7, c: 3 });
  caro.apply(sBlocked, 1, { kind: 'place', r: 7, c: 2 });
  caro.apply(sBlocked, 0, { kind: 'place', r: 7, c: 4 });
  caro.apply(sBlocked, 1, { kind: 'place', r: 7, c: 8 });
  caro.apply(sBlocked, 0, { kind: 'place', r: 7, c: 5 });
  caro.apply(sBlocked, 1, { kind: 'place', r: 0, c: 0 });
  caro.apply(sBlocked, 0, { kind: 'place', r: 7, c: 6 });
  caro.apply(sBlocked, 1, { kind: 'place', r: 0, c: 1 });
  caro.apply(sBlocked, 0, { kind: 'place', r: 7, c: 7 }); // 5 in a row blocked on BOTH ends!

  assert.equal(sBlocked.finished, false, 'Blocked-2-ends 5-in-a-row must NOT win');
  assert.equal(sBlocked.winnerSeat, null);

  // With blockTwoEnds: false, the exact same position DOES win
  const sFree = caro.create(2, { blockTwoEnds: false });
  caro.apply(sFree, 0, { kind: 'place', r: 7, c: 3 });
  caro.apply(sFree, 1, { kind: 'place', r: 7, c: 2 });
  caro.apply(sFree, 0, { kind: 'place', r: 7, c: 4 });
  caro.apply(sFree, 1, { kind: 'place', r: 7, c: 8 });
  caro.apply(sFree, 0, { kind: 'place', r: 7, c: 5 });
  caro.apply(sFree, 1, { kind: 'place', r: 0, c: 0 });
  caro.apply(sFree, 0, { kind: 'place', r: 7, c: 6 });
  caro.apply(sFree, 1, { kind: 'place', r: 0, c: 1 });
  caro.apply(sFree, 0, { kind: 'place', r: 7, c: 7 });

  assert.equal(sFree.finished, true);
  assert.equal(sFree.winnerSeat, 0);

  // 6-in-a-row wins even if capped on both ends under blockTwoEnds: true
  const sSix = caro.create(2, { blockTwoEnds: true });
  caro.apply(sSix, 0, { kind: 'place', r: 7, c: 3 });
  caro.apply(sSix, 1, { kind: 'place', r: 7, c: 2 });
  caro.apply(sSix, 0, { kind: 'place', r: 7, c: 4 });
  caro.apply(sSix, 1, { kind: 'place', r: 7, c: 9 });
  caro.apply(sSix, 0, { kind: 'place', r: 7, c: 5 });
  caro.apply(sSix, 1, { kind: 'place', r: 0, c: 0 });
  caro.apply(sSix, 0, { kind: 'place', r: 7, c: 7 });
  caro.apply(sSix, 1, { kind: 'place', r: 0, c: 1 });
  caro.apply(sSix, 0, { kind: 'place', r: 7, c: 8 });
  caro.apply(sSix, 1, { kind: 'place', r: 0, c: 2 });
  caro.apply(sSix, 0, { kind: 'place', r: 7, c: 6 }); // Connects to 6 in a row!
  assert.equal(sSix.finished, true);
  assert.equal(sSix.winLine.length, 6);
});

test('Caro: Bot AI detects immediate win, blocks 4-in-a-row, and completes full bot vs bot match', () => {
  // Threat blocking test
  const threat = caro.create(2, { blockTwoEnds: true });
  caro.apply(threat, 0, { kind: 'place', r: 7, c: 5 });
  caro.apply(threat, 1, { kind: 'place', r: 0, c: 0 });
  caro.apply(threat, 0, { kind: 'place', r: 7, c: 6 });
  caro.apply(threat, 1, { kind: 'place', r: 0, c: 1 });
  caro.apply(threat, 0, { kind: 'place', r: 7, c: 7 });
  caro.apply(threat, 1, { kind: 'place', r: 0, c: 2 });
  caro.apply(threat, 0, { kind: 'place', r: 7, c: 8 });
  const defense = caro.botMove(threat, 1);
  assert.ok(
    (defense.r === 7 && defense.c === 4) || (defense.r === 7 && defense.c === 9),
    `Bot must block 4-in-a-row, played (${defense.r},${defense.c})`
  );

  // Full bot vs bot match
  const state = caro.create(2, { blockTwoEnds: true });
  let steps = 0;
  while (!state.finished && steps < 225) {
    const move = caro.botMove(state, state.turn);
    assert.ok(move, 'Bot should return a move');
    caro.apply(state, state.turn, move);
    steps += 1;
  }
  assert.equal(state.finished, true, 'Caro bot vs bot match should finish');
  const res = caro.result(state);
  assert.ok(res !== null);
  assert.equal(typeof res.summary, 'string');
});

// ============================================================================
// 2. CỜ VUA (FIDE CHESS)
// ============================================================================
test('Chess: initial legalMoves, Fool checkmate, and captured tracking', () => {
  const state = chess.create(2);
  const v0 = chess.viewFor(state, 0);
  assert.deepEqual(v0.legalMoves.e2.sort(), ['e3', 'e4']);
  assert.deepEqual(v0.legalMoves.g1.sort(), ['f3', 'h3']);
  assert.equal(v0.inCheck, false);

  // Fool's Mate: 1. f3 e5 2. g4 Qh4#
  chess.apply(state, 0, { kind: 'move', from: 'f2', to: 'f3' });
  chess.apply(state, 1, { kind: 'move', from: 'e7', to: 'e5' });
  chess.apply(state, 0, { kind: 'move', from: 'g2', to: 'g4' });
  chess.apply(state, 1, { kind: 'move', from: 'd8', to: 'h4' });

  assert.equal(state.finished, true);
  assert.equal(state.winnerSeat, 1);
  assert.equal(state.endReason, 'checkmate');
  assert.equal(state.inCheck, true);

  const res = chess.result(state);
  assert.deepEqual(res.winnerSeats, [1]);
  assert.equal(res.draw, false);
  assert.deepEqual(res.rankings, [1, 0]);
});

test('Chess: kingside & queenside castling with attacked-square verification', () => {
  const state = chess.create(2);
  const seq = [
    [0, 'e2', 'e3'], [1, 'd7', 'd5'],
    [0, 'g1', 'f3'], [1, 'b8', 'c6'],
    [0, 'f1', 'e2'], [1, 'c8', 'f5'],
    [0, 'e1', 'g1'], // White kingside castling O-O
    [1, 'd8', 'd7'],
    [0, 'a2', 'a3'],
    [1, 'e8', 'c8']  // Black queenside castling O-O-O
  ];
  for (const [seat, from, to] of seq) {
    chess.apply(state, seat, { kind: 'move', from, to });
  }

  assert.equal(state.board[7][6], 'wK');
  assert.equal(state.board[7][5], 'wR');
  assert.equal(state.board[0][2], 'bK');
  assert.equal(state.board[0][3], 'bR');

  // Castling through an attacked square must be forbidden
  const attacked = chess.create(2);
  attacked.board = Array.from({ length: 8 }, () => new Array(8).fill(''));
  attacked.board[7][4] = 'wK';
  attacked.board[7][7] = 'wR';
  attacked.board[0][4] = 'bK';
  attacked.board[0][5] = 'bR'; // Attacks f1
  const view = chess.viewFor(attacked, 0);
  assert.equal((view.legalMoves.e1 || []).includes('g1'), false, 'Cannot castle through attacked f1');
  assert.throws(() => chess.apply(attacked, 0, { kind: 'move', from: 'e1', to: 'g1' }));
});

test('Chess: en passant capture (including pin guard) and pawn promotion (default q & explicit n)', () => {
  const ep = chess.create(2);
  chess.apply(ep, 0, { kind: 'move', from: 'e2', to: 'e4' });
  chess.apply(ep, 1, { kind: 'move', from: 'a7', to: 'a6' });
  chess.apply(ep, 0, { kind: 'move', from: 'e4', to: 'e5' });
  chess.apply(ep, 1, { kind: 'move', from: 'd7', to: 'd5' });

  const v = chess.viewFor(ep, 0);
  assert.ok(v.legalMoves.e5.includes('d6'), 'En passant d6 should be in legalMoves');
  chess.apply(ep, 0, { kind: 'move', from: 'e5', to: 'd6' });
  assert.equal(ep.board[2][3], 'wP');
  assert.equal(ep.board[3][3], '', 'Captured black pawn on d5 must be removed');
  assert.deepEqual(ep.captured.w, ['bP']);

  // En passant horizontal pin check: wK on a5, wP on d5, bP on e5 (just moved e7-e5), bR on h5
  const epPin = chess.create(2);
  epPin.board = Array.from({ length: 8 }, () => new Array(8).fill(''));
  epPin.board[3][0] = 'wK'; // a5
  epPin.board[3][3] = 'wP'; // d5
  epPin.board[3][4] = 'bP'; // e5
  epPin.board[3][7] = 'bR'; // h5
  epPin.board[0][0] = 'bK'; // a8
  epPin.enPassant = { r: 2, c: 4 }; // e6
  epPin.castling = { wK: false, wQ: false, bK: false, bQ: false };
  const pinView = chess.viewFor(epPin, 0);
  assert.equal((pinView.legalMoves.d5 || []).includes('e6'), false, 'Pinned en passant must be rejected');

  // Promotion test (default queen & underpromotion to knight)
  const pr = chess.create(2);
  pr.board = Array.from({ length: 8 }, () => new Array(8).fill(''));
  pr.board[7][4] = 'wK'; // e1
  pr.board[1][0] = 'bK'; // a7 (not on 8th rank so e8=Q does not check!)
  pr.board[1][4] = 'wP'; // e7 -> e8
  pr.board[6][7] = 'bP'; // h2 -> h1
  pr.castling = { wK: false, wQ: false, bK: false, bQ: false };

  chess.apply(pr, 0, { kind: 'move', from: 'e7', to: 'e8' }); // default promotion = 'q'
  assert.equal(pr.board[0][4], 'wQ');

  chess.apply(pr, 1, { kind: 'move', from: 'h2', to: 'h1', promotion: 'n' });
  assert.equal(pr.board[7][7], 'bN');
});

test('Chess: stalemate, insufficient material, and 50-move draw detection', () => {
  const stale = chess.create(2);
  stale.board = Array.from({ length: 8 }, () => new Array(8).fill(''));
  stale.board[0][7] = 'bK'; // h8
  stale.board[2][6] = 'wK'; // g6
  stale.board[2][5] = 'wQ'; // f6
  stale.castling = { wK: false, wQ: false, bK: false, bQ: false };
  chess.apply(stale, 0, { kind: 'move', from: 'f6', to: 'f7' });
  assert.equal(stale.finished, true);
  assert.equal(stale.draw, true);
  assert.equal(stale.endReason, 'stalemate');

  // Insufficient material (K+B vs K after capturing last pawn)
  const insuf = chess.create(2);
  insuf.board = Array.from({ length: 8 }, () => new Array(8).fill(''));
  insuf.board[7][4] = 'wK';
  insuf.board[5][4] = 'wB';
  insuf.board[0][4] = 'bK';
  insuf.board[4][3] = 'bP';
  insuf.castling = { wK: false, wQ: false, bK: false, bQ: false };
  chess.apply(insuf, 0, { kind: 'move', from: 'e3', to: 'd4' });
  assert.equal(insuf.finished, true);
  assert.equal(insuf.draw, true);
  assert.equal(insuf.endReason, 'insufficient_material');

  // 50-move rule (100 half-moves without pawn move or capture)
  const fifty = chess.create(2);
  fifty.halfMoveClock = 99;
  chess.apply(fifty, 0, { kind: 'move', from: 'g1', to: 'f3' });
  assert.equal(fifty.finished, true);
  assert.equal(fifty.draw, true);
  assert.equal(fifty.endReason, 'fifty_move_rule');
});

test('Chess: Bot AI finds mate-in-1 and plays clean bot vs bot sequence', () => {
  const m1 = chess.create(2);
  m1.board = Array.from({ length: 8 }, () => new Array(8).fill(''));
  m1.board[0][7] = 'bK';
  m1.board[2][6] = 'wK';
  m1.board[1][0] = 'wR';
  m1.castling = { wK: false, wQ: false, bK: false, bQ: false };
  const mateMove = chess.botMove(m1, 0);
  assert.equal(mateMove.from, 'a7');
  assert.equal(mateMove.to, 'a8');
  chess.apply(m1, 0, mateMove);
  assert.equal(m1.finished, true);
  assert.equal(m1.endReason, 'checkmate');

  // Bot vs bot stability (40 plies without error)
  const game = chess.create(2);
  for (let ply = 0; ply < 40 && !game.finished; ply += 1) {
    const move = chess.botMove(game, game.turn);
    assert.ok(move, `Bot move at ply ${ply} should exist`);
    chess.apply(game, game.turn, move);
  }
  assert.ok(game.moveCount > 0);
});

// ============================================================================
// 3. CỜ CÁ NGỰA (LUDO)
// ============================================================================
test('Ludo: exitRule, extraTurn on 6, triple-6 forfeit, kick event, and home climb to win', () => {
  const queue = [1, 6, 6, 6, 3];
  let idx = 0;
  const rng = () => ((queue[idx++] ?? 1) - 0.5) / 6;

  // Test 6only refuses exit on 1
  const s6Only = ludo.create(2, { exitRule: '6only', rng: () => 0.05 });
  ludo.apply(s6Only, 0, { kind: 'roll' });
  assert.equal(s6Only.tokens[0][0], -1);
  assert.equal(s6Only.turn, 1, 'With 6only, rolling 1 has no move and passes turn');

  // Test 1or6 exits on 1, then seat 1 rolls three 6s -> triple-6 forfeit!
  const s = ludo.create(2, { exitRule: '1or6', rng });
  ludo.apply(s, 0, { kind: 'roll' }); // dice = 1
  assert.equal(s.phase, 'move');
  assert.deepEqual(s.movableTokens, [0, 1, 2, 3]);
  ludo.apply(s, 0, { kind: 'move', token: 0 });
  assert.equal(s.tokens[0][0], 0);
  assert.equal(s.turn, 1);

  ludo.apply(s, 1, { kind: 'roll' }); // 6 (1st)
  assert.equal(s.extraTurn, true);
  ludo.apply(s, 1, { kind: 'move', token: 0 });
  assert.equal(s.turn, 1);
  assert.equal(s.tokens[1][0], 0);

  ludo.apply(s, 1, { kind: 'roll' }); // 6 (2nd)
  ludo.apply(s, 1, { kind: 'move', token: 0 });
  assert.equal(s.turn, 1);
  assert.equal(s.tokens[1][0], 6);

  const r3 = ludo.apply(s, 1, { kind: 'roll' }); // 6 (3rd consecutive -> forfeit!)
  assert.equal(r3.events.some((e) => e.kind === 'triple_six'), true);
  assert.equal(s.turn, 0);

  // Kick test
  const sk = ludo.create(2, { exitRule: '1or6', rng: () => (2 - 0.5) / 6 });
  sk.tokens[0][0] = 12; // global 12
  sk.tokens[1][0] = 0;  // global 14
  ludo.apply(sk, 0, { kind: 'roll' });
  const kickRes = ludo.apply(sk, 0, { kind: 'move', token: 0 });
  assert.equal(sk.tokens[1][0], -1, 'Kicked opponent token returns to yard (-1)');
  const kickEv = kickRes.events.find((e) => e.kind === 'kick');
  assert.ok(kickEv, 'Kick event must be emitted');
  assert.equal(kickEv.victimSeat, 1);
  assert.equal(kickEv.victimToken, 0);

  // Home column climb to win (6->5->4->3)
  const sh = ludo.create(2, { exitRule: '1or6', rng: () => (3 - 0.5) / 6 });
  sh.tokens[0] = [61, 60, 59, 55];
  const viewBefore = ludo.viewFor(sh, 0);
  assert.equal(viewBefore.globalPos[0][0], 106);
  assert.equal(viewBefore.globalPos[0][1], 105);
  assert.equal(viewBefore.globalPos[0][2], 104);

  ludo.apply(sh, 0, { kind: 'roll' }); // rolls 3 -> lands on 58 (step 3)
  assert.deepEqual(sh.movableTokens, [3]);
  ludo.apply(sh, 0, { kind: 'move', token: 3 });
  assert.equal(sh.tokens[0][3], 58);
  assert.equal(sh.finished, true);
  assert.equal(sh.winnerSeat, 0);
  assert.deepEqual(ludo.result(sh).winnerSeats, [0]);

  // Verify jumping over own token in home column is blocked
  const sj = ludo.create(2, { exitRule: '1or6', rng: () => (4 - 0.5) / 6 });
  sj.tokens[0] = [58, 56, -1, -1];
  ludo.apply(sj, 0, { kind: 'roll' });
  assert.equal(sj.movableTokens.includes(1), false, 'Cannot jump over own token in home column');
  assert.equal(sj.movableTokens.includes(0), false, '58+4=62 overshoots home end 61');
});

test('Ludo: multi-seed 2/3/4-bot simulations complete cleanly', () => {
  for (const [players, seed] of [[2, 11], [3, 22], [4, 2026], [4, 9999]]) {
    const state = ludo.create(players, { exitRule: '1or6', rng: makeRng(seed) });
    let steps = 0;
    while (!state.finished && steps < 5000) {
      const move = ludo.botMove(state, state.turn);
      assert.ok(move, `Ludo botMove null (${players}p seed=${seed} step=${steps})`);
      ludo.apply(state, state.turn, move);
      steps += 1;
    }
    assert.equal(state.finished, true, `Ludo ${players}p seed=${seed} should finish`);
    const res = ludo.result(state);
    assert.equal(res.winnerSeats.length, 1);
    assert.equal(res.rankings.length, players);
    assert.equal(res.rankings[0], state.winnerSeat);
  }
});

// ============================================================================
// 4. TIẾN LÊN MIỀN BẮC (TLMB)
// ============================================================================
test('TLMB: strict Miền Bắc suit/color/triple/straight matching and Tứ quý chop', () => {
  // Single: strict same suit; 2 vs 2 compares suit S < C < D < H
  assert.equal(tlmb.canBeat(tlmb.classifyCombo(['3S']), tlmb.classifyCombo(['4S'])), true);
  assert.equal(tlmb.canBeat(tlmb.classifyCombo(['3S']), tlmb.classifyCombo(['4H'])), false);
  assert.equal(tlmb.canBeat(tlmb.classifyCombo(['AS']), tlmb.classifyCombo(['2S'])), true);
  assert.equal(tlmb.canBeat(tlmb.classifyCombo(['AS']), tlmb.classifyCombo(['2H'])), false);
  assert.equal(tlmb.canBeat(tlmb.classifyCombo(['2S']), tlmb.classifyCombo(['2C'])), true);
  assert.equal(tlmb.canBeat(tlmb.classifyCombo(['2D']), tlmb.classifyCombo(['2C'])), false);

  // Pair: strict same color (red ♥♦ vs red; black ♠♣ vs black; mixed invalid!)
  assert.equal(tlmb.classifyCombo(['7S', '7H']), null, 'Mixed-color pair is invalid in TLMB');
  assert.equal(tlmb.canBeat(tlmb.classifyCombo(['5S', '5C']), tlmb.classifyCombo(['6S', '6C'])), true);
  assert.equal(tlmb.canBeat(tlmb.classifyCombo(['5S', '5C']), tlmb.classifyCombo(['6D', '6H'])), false);
  assert.equal(tlmb.canBeat(tlmb.classifyCombo(['5D', '5H']), tlmb.classifyCombo(['2D', '2H'])), true);

  // Triple: exact same 3 suits
  assert.equal(
    tlmb.canBeat(tlmb.classifyCombo(['4S', '4C', '4D']), tlmb.classifyCombo(['5S', '5C', '5D'])),
    true
  );
  assert.equal(
    tlmb.canBeat(tlmb.classifyCombo(['4S', '4C', '4D']), tlmb.classifyCombo(['5S', '5C', '5H'])),
    false
  );

  // Straight: same suit, same length, no 2
  assert.equal(tlmb.classifyCombo(['QS', 'KS', 'AS', '2S']), null, 'Straight cannot include 2');
  assert.equal(tlmb.classifyCombo(['3S', '4C', '5S']), null, 'Straight must be same suit');
  assert.equal(
    tlmb.canBeat(tlmb.classifyCombo(['3H', '4H', '5H']), tlmb.classifyCombo(['4H', '5H', '6H'])),
    true
  );
  assert.equal(
    tlmb.canBeat(tlmb.classifyCombo(['3H', '4H', '5H']), tlmb.classifyCombo(['4S', '5S', '6S'])),
    false
  );

  // Tứ quý chops single 2, pair of 2s, and smaller Tứ quý
  const quad3 = tlmb.classifyCombo(['3S', '3C', '3D', '3H']);
  const quad5 = tlmb.classifyCombo(['5S', '5C', '5D', '5H']);
  assert.equal(tlmb.canBeat(tlmb.classifyCombo(['2H']), quad3), true);
  assert.equal(tlmb.canBeat(tlmb.classifyCombo(['2D', '2H']), quad3), true);
  assert.equal(tlmb.canBeat(quad3, quad5), true);
  assert.equal(tlmb.canBeat(quad5, quad3), false);
  assert.equal(tlmb.canBeat(tlmb.classifyCombo(['AH']), quad3), false);

  // Live chop event & thối 2 penalty check
  const sChop = tlmb.create(2, { rng: makeRng(5) });
  sChop.mustInclude3S = false;
  sChop.turn = 0;
  sChop.leadSeat = 0;
  sChop.hands = [['2H', '9S'], ['4S', '4C', '4D', '4H', '3C']];
  tlmb.apply(sChop, 0, { kind: 'play', cards: ['2H'] });
  const chopRes = tlmb.apply(sChop, 1, { kind: 'play', cards: ['4S', '4C', '4D', '4H'] });
  assert.equal(chopRes.events.some((e) => e.kind === 'chop'), true);
  assert.equal(sChop.penalties.some((p) => p.kind === 'bi_chat' && p.seat === 0), true);
});

test('TLMB: mustInclude3S, anti-cheat viewFor leak check, and cannot win by playing 2 on follow', () => {
  const state = tlmb.create(4, { rng: makeRng(777) });

  for (let s = 0; s < 4; s += 1) {
    const view = tlmb.viewFor(state, s);
    assert.equal(view.myHand.length, 13);
    assert.deepEqual(view.handCounts, [13, 13, 13, 13]);
    assert.equal(view.revealedHands, null, 'Opponent hands must not be revealed before finish');

    const serialized = JSON.stringify(view);
    for (let other = 0; other < 4; other += 1) {
      if (other === s) continue;
      for (const secretCard of state.hands[other]) {
        assert.equal(
          serialized.includes(`"${secretCard}"`),
          false,
          `Seat ${s} viewFor leaked seat ${other}'s card ${secretCard}`
        );
      }
    }
  }
  assert.deepEqual(tlmb.viewFor(state, -1).myHand, []);

  // Starter holds 3S and must include 3S on first move
  const starter = state.turn;
  assert.equal(state.mustInclude3S, true);
  assert.ok(state.hands[starter].includes('3S'));
  const non3S = state.hands[starter].find((c) => c !== '3S');
  assert.throws(() => tlmb.apply(state, starter, { kind: 'play', cards: [non3S] }));

  // Cannot win by playing 2 as last card on follow
  const s2 = tlmb.create(2, { rng: makeRng(10) });
  s2.mustInclude3S = false;
  s2.turn = 0;
  s2.leadSeat = 0;
  s2.hands = [['7H', '9S'], ['2H']];
  tlmb.apply(s2, 0, { kind: 'play', cards: ['7H'] });
  assert.throws(
    () => tlmb.apply(s2, 1, { kind: 'play', cards: ['2H'] }),
    /Không được về bằng lá 2/
  );
});

test('TLMB: multi-seed 2/3/4-bot matches complete with rankings and revealedHands on finish', () => {
  for (const [players, seed] of [[2, 100], [3, 200], [4, 4242], [4, 8888], [4, 1337]]) {
    const state = tlmb.create(players, { rng: makeRng(seed) });
    let steps = 0;
    while (!state.finished && steps < 700) {
      const move = tlmb.botMove(state, state.turn);
      assert.ok(move, `TLMB botMove null (${players}p seed=${seed} step=${steps})`);
      tlmb.apply(state, state.turn, move);
      steps += 1;
    }
    assert.equal(state.finished, true, `TLMB ${players}p seed=${seed} should finish`);
    const res = tlmb.result(state);
    assert.equal(res.winnerSeats.length, 1);
    assert.equal(res.rankings.length, players);
    assert.equal(new Set(res.rankings).size, players);

    const endView = tlmb.viewFor(state, 0);
    assert.ok(Array.isArray(endView.revealedHands), 'revealedHands exposed once finished');
    assert.equal(endView.revealedHands.length, players);
  }
});

test('BUG-M1-006 TLMB: turn-0 and out-of-turn resign by 3S holder clears mustInclude3S without breaking botMove or remaining leads', () => {
  // 1. 3p TLMB: 3S holder (Seat 2) resigns on turn 0 -> mustInclude3S becomes false, botMove and non-3S lead succeed
  const s3Turn0 = tlmb.create(3, { rng: makeRng(301) });
  s3Turn0.hands = [
    ['4S', '6C', '8D', '10H'],
    ['5S', '7C', '9D', 'JH'],
    ['3S', '6S', 'QD', 'KH']
  ];
  s3Turn0.turn = 2;
  s3Turn0.leadSeat = 2;
  s3Turn0.mustInclude3S = true;
  s3Turn0.currentTrick = null;
  s3Turn0.passedSeats = [];

  tlmb.apply(s3Turn0, 2, { kind: 'resign' });
  assert.equal(s3Turn0.finished, false);
  assert.equal(s3Turn0.mustInclude3S, false, 'mustInclude3S must clear when 3S holder resigns');
  assert.equal(s3Turn0.turn, 0);
  assert.equal(s3Turn0.leadSeat, 0);

  const botPlay = tlmb.botMove(s3Turn0, 0);
  assert.ok(botPlay && botPlay.kind === 'play' && Array.isArray(botPlay.cards) && botPlay.cards.length > 0);
  tlmb.apply(s3Turn0, 0, { kind: 'play', cards: ['4S'] });
  assert.deepEqual(s3Turn0.currentTrick.cards, ['4S']);

  // 2. 3p TLMB: 3S holder (Seat 2) resigns out-of-turn while Seat 0 holds turn -> mustInclude3S clears
  const s3OutOfTurn = tlmb.create(3, { rng: makeRng(302) });
  s3OutOfTurn.hands = [
    ['4S', '6C', '8D'],
    ['5S', '7C', '9D'],
    ['3S', '6S', 'QD']
  ];
  s3OutOfTurn.turn = 0;
  s3OutOfTurn.leadSeat = 0;
  s3OutOfTurn.mustInclude3S = true;
  s3OutOfTurn.currentTrick = null;
  s3OutOfTurn.passedSeats = [];

  tlmb.apply(s3OutOfTurn, 2, { kind: 'resign' });
  assert.equal(s3OutOfTurn.mustInclude3S, false);
  assert.equal(s3OutOfTurn.turn, 0);
  const botPlayOot = tlmb.botMove(s3OutOfTurn, 0);
  assert.ok(botPlayOot && botPlayOot.kind === 'play');
  tlmb.apply(s3OutOfTurn, 0, { kind: 'play', cards: ['4S'] });
  assert.equal(s3OutOfTurn.turn, 1);

  // 3. 3p TLMB: non-3S holder (Seat 1) resigns out-of-turn while Seat 0 still holds 3S -> mustInclude3S stays true
  const s3NonHolder = tlmb.create(3, { rng: makeRng(303) });
  s3NonHolder.hands = [
    ['3S', '6C', '8D'],
    ['5S', '7C', '9D'],
    ['4S', '6S', 'QD']
  ];
  s3NonHolder.turn = 0;
  s3NonHolder.leadSeat = 0;
  s3NonHolder.mustInclude3S = true;
  s3NonHolder.currentTrick = null;
  s3NonHolder.passedSeats = [];

  tlmb.apply(s3NonHolder, 1, { kind: 'resign' });
  assert.equal(s3NonHolder.mustInclude3S, true, 'mustInclude3S must remain true while an active seat still holds 3S');
  assert.throws(() => tlmb.apply(s3NonHolder, 0, { kind: 'play', cards: ['6C'] }), /3♠/);
  tlmb.apply(s3NonHolder, 0, { kind: 'play', cards: ['3S'] });
  assert.equal(s3NonHolder.mustInclude3S, false);

  // 4. 2p TLMB: turn-0 resign finishes game and keeps mustInclude3S=false
  const s2Turn0 = tlmb.create(2, { rng: makeRng(304) });
  const starter2p = s2Turn0.turn;
  tlmb.apply(s2Turn0, starter2p, { kind: 'resign' });
  assert.equal(s2Turn0.finished, true);
  assert.equal(s2Turn0.mustInclude3S, false);

  // 5. Defensive botMove guard: if mustInclude3S=true on a malformed state lacking 3S in active hand, botMove still returns a valid play
  const sDefensive = tlmb.create(2, { rng: makeRng(305) });
  sDefensive.hands = [['4S', '7C'], ['5S', '8C']];
  sDefensive.turn = 0;
  sDefensive.leadSeat = 0;
  sDefensive.mustInclude3S = true;
  sDefensive.currentTrick = null;
  const fallbackMove = tlmb.botMove(sDefensive, 0);
  assert.ok(fallbackMove && fallbackMove.kind === 'play' && fallbackMove.cards.length > 0);
});

// ============================================================================
// 5. PHỎM (TÁ LẢ)
// ============================================================================
test('Phỏm: valid melds, optimal suggestedMelds, eat validation, discard protection, and anti-cheat viewFor', () => {
  assert.equal(phom.isValidMeld(['7S', '7C', '7H']), true);
  assert.equal(phom.isValidMeld(['AS', '2S', '3S']), true);
  assert.equal(phom.isValidMeld(['QS', 'KS', 'AS']), false, 'Q-K-A is not a valid run in Vietnamese Phỏm');
  assert.equal(phom.isValidMeld(['4H', '5H', '6D']), false);

  // Seat 0 (10 cards): 7S,8S,9S (meld), KC,KD,KH (meld), 5H (discard -> seat 1 eats!), 2C, 4D, 10S
  // Seat 1 (9 cards): 5S,5C (ONLY forms 5S-5C-5H with 5H!), 3D, 4C, 6D, 8C, 9D, JD, QS
  const seat0 = ['7S', '8S', '9S', 'KC', 'KD', 'KH', '5H', '2C', '4D', '10S'];
  const seat1 = ['5S', '5C', '3D', '4C', '6D', '8C', '9D', 'JD', 'QS'];
  const seat2 = ['AC', '2D', '3C', '6S', '7D', '8H', '9C', '10H', 'JC'];
  const seat3 = ['AD', '2H', '3H', '4S', '6C', '7H', '8D', '10C', 'QH'];
  const used = new Set([...seat0, ...seat1, ...seat2, ...seat3]);
  const rest = [];
  for (const r of ['A', '2', '3', '4', '5', '6', '7', '8', '9', '10', 'J', 'Q', 'K']) {
    for (const s of ['S', 'C', 'D', 'H']) {
      const c = `${r}${s}`;
      if (!used.has(c)) rest.push(c);
    }
  }
  const deck = [...seat0, ...seat1, ...seat2, ...seat3, ...rest];
  assert.equal(deck.length, 52);

  const state = phom.create(4, { deck });
  assert.equal(state.phase, 'discard');
  assert.equal(state.turn, 0);
  assert.equal(state.deck.length, 15);

  // Anti-cheat check before finish
  const v0 = phom.viewFor(state, 0);
  assert.equal(v0.myHand.length, 10);
  assert.equal(v0.revealedHands, null);
  assert.equal(v0.deckCount, 15);
  assert.equal(v0.suggestedMelds.length, 2, 'Seat 0 should have 2 suggested melds');
  const s0Json = JSON.stringify(v0);
  for (const oppCard of seat1) {
    assert.equal(s0Json.includes(`"${oppCard}"`), false, `Seat 0 viewFor leaked seat 1 card ${oppCard}`);
  }
  for (const deckCard of rest) {
    assert.equal(s0Json.includes(`"${deckCard}"`), false, `Seat 0 viewFor leaked deck card ${deckCard}`);
  }
  assert.deepEqual(phom.viewFor(state, -1).myHand, []);

  // Seat 0 discards 5H -> Seat 1 can eat!
  phom.apply(state, 0, { kind: 'discard', card: '5H' });
  const v1 = phom.viewFor(state, 1);
  assert.equal(v1.turn, 1);
  assert.equal(v1.phase, 'draw_or_eat');
  assert.equal(v1.canEat, true);

  phom.apply(state, 1, { kind: 'eat' });
  assert.deepEqual(state.eaten[1], ['5H']);
  assert.equal(state.phase, 'discard');
  // Seat 1 cannot discard the eaten card 5H or break the eaten meld by discarding 5S!
  assert.throws(() => phom.apply(state, 1, { kind: 'discard', card: '5H' }));
  assert.throws(() => phom.apply(state, 1, { kind: 'discard', card: '5S' }));

  // Discarding an unrelated card succeeds
  phom.apply(state, 1, { kind: 'discard', card: 'QS' });
  assert.equal(state.turn, 2);
});

test('Phỏm: instant Ù, Ù tròn, Ù khan, Đền làng (3 eaten), and round 4 meld + send', () => {
  const buildDeck = (s0, s1) => {
    const used = new Set([...s0, ...s1]);
    const rest = [];
    for (const r of ['A', '2', '3', '4', '5', '6', '7', '8', '9', '10', 'J', 'Q', 'K']) {
      for (const s of ['S', 'C', 'D', 'H']) {
        const c = `${r}${s}`;
        if (!used.has(c)) rest.push(c);
      }
    }
    return [...s0, ...s1, ...rest];
  };

  // 1. Ù tròn at deal (10 cards all meld)
  const sTron = phom.create(2, {
    deck: buildDeck(
      ['AS', '2S', '3S', '5H', '6H', '7H', 'KS', 'KC', 'KD', 'KH'],
      ['2C', '2D', '4C', '6D', '8C', '9S', '10D', 'JC', 'QH']
    )
  });
  assert.equal(sTron.finished, true);
  assert.equal(sTron.winnerSeat, 0);
  assert.equal(sTron.winType, 'u_tron');

  // 2. Ù after discarding 1 junk card
  const sU = phom.create(2, {
    deck: buildDeck(
      ['AS', '2S', '3S', '5H', '6H', '7H', 'KS', 'KC', 'KD', '9C'],
      ['2C', '2D', '4C', '6D', '8C', '9S', '10D', 'JC', 'QH']
    )
  });
  assert.equal(sU.finished, false);
  phom.apply(sU, 0, { kind: 'discard', card: '9C' });
  assert.equal(sU.finished, true);
  assert.equal(sU.winnerSeat, 0);
  assert.equal(sU.winType, 'u');

  // 3. Ù khan at deal
  const uKhanHand = ['AS', '4S', '7S', '10S', '2C', '5C', '8C', 'JC', 'KH'];
  assert.equal(phom.isUKhan(uKhanHand), true);
  const sKhan = phom.create(2, {
    deck: buildDeck(['3H', '3D', '5H', '6H', '9D', '9H', 'QD', 'QH', 'AD', '2D'], uKhanHand)
  });
  assert.equal(sKhan.finished, true);
  assert.equal(sKhan.winnerSeat, 1);
  assert.equal(sKhan.winType, 'u_khan');

  // 4. Đền làng: Seat 1 eats 3 cards from Seat 0 across 3 turns and goes Ù
  const sDen = phom.create(2, {
    deck: buildDeck(
      ['4H', '7H', '10H', '2S', '2C', '6C', '8D', '9C', 'QD', 'KS'],
      ['4S', '4C', '7S', '7C', '10S', '10C', '3D', '8C', 'JC']
    )
  });
  phom.apply(sDen, 0, { kind: 'discard', card: '4H' });
  phom.apply(sDen, 1, { kind: 'eat' });
  phom.apply(sDen, 1, { kind: 'discard', card: 'JC' });

  phom.apply(sDen, 0, { kind: 'draw' });
  phom.apply(sDen, 0, { kind: 'discard', card: '7H' });
  phom.apply(sDen, 1, { kind: 'eat' });
  phom.apply(sDen, 1, { kind: 'discard', card: '8C' });

  phom.apply(sDen, 0, { kind: 'draw' });
  phom.apply(sDen, 0, { kind: 'discard', card: '10H' });
  phom.apply(sDen, 1, { kind: 'eat' });
  phom.apply(sDen, 1, { kind: 'discard', card: '3D' });

  assert.equal(sDen.finished, true);
  assert.equal(sDen.winnerSeat, 1);
  assert.equal(sDen.winType, 'u_den');
  assert.equal(sDen.denSeat, 0);

  // 5. Explicit round-4 meld + send + finish_turn
  const sSend = phom.create(2, { rng: makeRng(50) });
  sSend.round = 4;
  sSend.turn = 0;
  sSend.phase = 'meld_send';
  sSend.turnsCompleted = [3, 3];
  sSend.hands = [
    ['5S', '5C', '5D', '2H', '9C'], // Seat 0 will meld [5S,5C,5D]
    ['3S', '4S', '5H', '8S', '8C', '8D', '2D'] // Seat 1 will meld [8S,8C,8D] and send 5H to seat 0's meld 0!
  ];
  sSend.eaten = [[], []];
  sSend.melds = [[], []];
  sSend.hasMelded = [false, false];

  phom.apply(sSend, 0, { kind: 'meld', melds: null }); // auto-melds [5S,5C,5D]
  assert.deepEqual(sSend.melds[0], [['5S', '5C', '5D']]);
  phom.apply(sSend, 0, { kind: 'finish_turn' });

  assert.equal(sSend.turn, 1);
  assert.equal(sSend.phase, 'draw_or_eat');
  phom.apply(sSend, 1, { kind: 'draw' });
  phom.apply(sSend, 1, { kind: 'discard', card: '2D' });
  assert.equal(sSend.phase, 'meld_send');
  phom.apply(sSend, 1, { kind: 'meld', melds: [['8S', '8C', '8D']] });
  phom.apply(sSend, 1, { kind: 'send', card: '5H', targetSeat: 0, meldIndex: 0 });
  assert.equal(sSend.melds[0][0].length, 4);
  assert.ok(sSend.melds[0][0].includes('5H'));
  phom.apply(sSend, 1, { kind: 'finish_turn' });

  assert.equal(sSend.finished, true);
  assert.ok(Array.isArray(sSend.scores));
});

test('Phỏm: multi-seed 2/3/4-bot matches complete cleanly without throwing', () => {
  for (const [players, seed] of [[2, 11], [3, 22], [4, 101], [4, 202], [4, 303], [4, 404], [4, 505], [4, 909]]) {
    const state = phom.create(players, { rng: makeRng(seed) });
    let steps = 0;
    while (!state.finished && steps < 250) {
      const move = phom.botMove(state, state.turn);
      assert.ok(move, `Phỏm botMove null (${players}p seed=${seed} step=${steps})`);
      phom.apply(state, state.turn, move);
      steps += 1;
    }
    assert.equal(state.finished, true, `Phỏm ${players}p seed=${seed} should finish`);
    const res = phom.result(state);
    assert.equal(res.winnerSeats.length, 1);
    assert.equal(res.rankings.length, players);
    assert.equal(new Set(res.rankings).size, players);

    const endView = phom.viewFor(state, 0);
    assert.ok(Array.isArray(endView.scores));
    assert.equal(endView.scores.length, players);
    assert.ok(Array.isArray(endView.revealedHands));
    assert.equal(endView.revealedHands.length, players);
  }
});

test('BUG-T1-005 Phỏm: rejects empty melds, continues botMove after partial manual meld, and detects u_den on send win', () => {
  // 1. Reject empty action.melds ([]) and empty auto-meld (0 melds on hand)
  const sEmpty = phom.create(2, { rng: makeRng(61) });
  sEmpty.round = 4;
  sEmpty.turn = 0;
  sEmpty.phase = 'meld_send';
  sEmpty.turnsCompleted = [3, 3];
  sEmpty.hands = [['2S', '4C', '7D', '9H'], ['3S', '6C', '8D', 'JH']];
  sEmpty.eaten = [[], []];
  sEmpty.melds = [[], []];
  sEmpty.hasMelded = [false, false];
  assert.throws(() => phom.apply(sEmpty, 0, { kind: 'meld', melds: [] }), /Danh sách phỏm hạ không hợp lệ/);
  assert.throws(() => phom.apply(sEmpty, 0, { kind: 'meld', melds: null }), /Không có phỏm hợp lệ để hạ/);

  // 2. Partial manual meld with unmelded eaten card -> hasMelded stays false and botMove melds remaining eaten meld before finish_turn
  const sPartial = phom.create(2, { rng: makeRng(62) });
  sPartial.round = 4;
  sPartial.turn = 1;
  sPartial.phase = 'meld_send';
  sPartial.turnsCompleted = [4, 3];
  sPartial.hands = [
    ['9C', 'JD'],
    ['5S', '5C', '5H', '8S', '8C', '8D', '2D']
  ];
  sPartial.eaten = [[], ['5H']];
  sPartial.eatenFrom = [[], [0]];
  sPartial.melds = [[['2S', '2C', '2H']], []];
  sPartial.hasMelded = [true, false];

  phom.apply(sPartial, 1, { kind: 'meld', melds: [['8S', '8C', '8D']] });
  assert.deepEqual(sPartial.melds[1], [['8S', '8C', '8D']]);
  assert.equal(sPartial.hasMelded[1], false, 'hasMelded must stay false while eaten card 5H remains in hand');

  let steps = 0;
  while (sPartial.turn === 1 && !sPartial.finished && steps < 10) {
    const move = phom.botMove(sPartial, 1);
    assert.ok(move);
    phom.apply(sPartial, 1, move);
    steps += 1;
  }
  assert.equal(sPartial.finished, true);
  assert.equal(sPartial.melds[1].length, 2, 'botMove must meld remaining eaten meld [5S,5C,5H]');

  // 3. Partial manual meld with 0 eaten cards and 2 melds on hand -> botMove still melds 2nd meld
  const sTwoMelds = phom.create(2, { rng: makeRng(63) });
  sTwoMelds.round = 4;
  sTwoMelds.turn = 0;
  sTwoMelds.phase = 'meld_send';
  sTwoMelds.turnsCompleted = [3, 3];
  sTwoMelds.hands = [['5S', '5C', '5D', '8S', '8C', '8D', '2D'], ['3C', '6H', '9D', 'JH']];
  sTwoMelds.eaten = [[], []];
  sTwoMelds.melds = [[], []];
  sTwoMelds.hasMelded = [false, false];

  phom.apply(sTwoMelds, 0, { kind: 'meld', melds: [['5S', '5C', '5D']] });
  assert.equal(sTwoMelds.hasMelded[0], true);
  const nextBot = phom.botMove(sTwoMelds, 0);
  assert.deepEqual(nextBot, { kind: 'meld', melds: null });
  phom.apply(sTwoMelds, 0, nextBot);
  assert.equal(sTwoMelds.melds[0].length, 2);

  // 4. Send win with 3 eaten cards -> u_den + denSeat ranked last
  const sSendDen = phom.create(3, { rng: makeRng(64) });
  sSendDen.round = 4;
  sSendDen.turn = 1;
  sSendDen.phase = 'meld_send';
  sSendDen.turnsCompleted = [4, 3, 3];
  sSendDen.hands = [['9C'], ['2H'], ['KD', 'KH']];
  sSendDen.eaten = [[], ['4H', '7H', '10H'], []];
  sSendDen.eatenFrom = [[], [0, 0, 0], []];
  sSendDen.melds = [
    [['2S', '2C', '2D']],
    [['4S', '4C', '4H'], ['7S', '7C', '7H'], ['10S', '10C', '10H']],
    []
  ];
  sSendDen.hasMelded = [true, true, false];

  phom.apply(sSendDen, 1, { kind: 'send', card: '2H', targetSeat: 0, meldIndex: 0 });
  assert.equal(sSendDen.finished, true);
  assert.equal(sSendDen.winnerSeat, 1);
  assert.equal(sSendDen.winType, 'u_den');
  assert.equal(sSendDen.denSeat, 0);
  assert.equal(sSendDen.lastEvent.winType, 'u_den');
  assert.equal(sSendDen.lastEvent.denSeat, 0);
  assert.equal(sSendDen.rankings[sSendDen.rankings.length - 1], 0);
});

test('T5-02 Phỏm: discard rejects throwing away a card required to complete a meld for an eaten card', () => {
  const s = phom.create(2, { rng: makeRng(71) });
  s.round = 1;
  s.turn = 0;
  s.phase = 'draw_or_eat';
  s.turnsCompleted = [0, 1];
  s.hands = [
    ['3H', '4H', '9C', 'JD', 'KS', '2D', '7S', '8C', 'QC'],
    ['2S', '5C', '6D', '8S', '10C', 'JH', 'QD', 'KH', 'AS']
  ];
  s.eaten = [[], []];
  s.eatenFrom = [[], []];
  s.melds = [[], []];
  s.hasMelded = [false, false];
  s.discards = [[], ['5H']];
  s.lastDiscard = { seat: 1, card: '5H' };

  phom.apply(s, 0, { kind: 'eat' });
  assert.equal(s.phase, 'discard');
  assert.deepEqual(s.eaten[0], ['5H']);

  // Throwing 3H or 4H would strand the eaten 5H without a valid meld
  assert.throws(
    () => phom.apply(s, 0, { kind: 'discard', card: '4H' }),
    /Không được đánh lá làm vỡ phỏm đã ăn/
  );
  assert.throws(
    () => phom.apply(s, 0, { kind: 'discard', card: '3H' }),
    /Không được đánh lá làm vỡ phỏm đã ăn/
  );
  // Throwing eaten card itself is also blocked
  assert.throws(
    () => phom.apply(s, 0, { kind: 'discard', card: '5H' }),
    /Không được đánh lá bài đã ăn/
  );

  // Discarding an unrelated card succeeds
  phom.apply(s, 0, { kind: 'discard', card: '9C' });
  assert.equal(s.turn, 1);
  assert.equal(s.lastDiscard.card, '9C');
});

test('T5-02 Chess: horizontal discovered-check en passant, K+B vs K+B same/opposite-color bishops, and invalid promotion', () => {
  // 1. Horizontal discovered-check en passant pin (KPp4r on 5th rank: wK a5, wP b5, bP c5, bR h5)
  const epPin = chess.create(2);
  epPin.board = Array.from({ length: 8 }, () => new Array(8).fill(''));
  epPin.board[3][0] = 'wK'; // a5
  epPin.board[3][1] = 'wP'; // b5
  epPin.board[3][2] = 'bP'; // c5
  epPin.board[3][7] = 'bR'; // h5
  epPin.board[0][4] = 'bK'; // e8
  epPin.enPassant = { r: 2, c: 2 }; // c6
  epPin.castling = { wK: false, wQ: false, bK: false, bQ: false };

  const epView = chess.viewFor(epPin, 0);
  assert.equal((epView.legalMoves.b5 || []).includes('c6'), false, 'KPp4r horizontal pin must forbid b5xc6 e.p.');
  assert.throws(
    () => chess.apply(epPin, 0, { kind: 'move', from: 'b5', to: 'c6' }),
    /Nước đi không hợp lệ/
  );

  // 2. K+B vs K+B same-color bishops -> immediate insufficient material draw
  const sameColor = chess.create(2);
  sameColor.board = Array.from({ length: 8 }, () => new Array(8).fill(''));
  sameColor.board[7][4] = 'wK'; // e1
  sameColor.board[6][3] = 'wB'; // d2 (dark square: r=6, c=3 -> (6+3)%2=1)
  sameColor.board[0][4] = 'bK'; // e8
  sameColor.board[2][1] = 'bB'; // b6 (dark square: r=2, c=1 -> (2+1)%2=1)
  sameColor.castling = { wK: false, wQ: false, bK: false, bQ: false };
  chess.apply(sameColor, 0, { kind: 'move', from: 'd2', to: 'e3' }); // e3: r=5, c=4 -> (5+4)%2=1 (still dark)
  assert.equal(sameColor.finished, true);
  assert.equal(sameColor.draw, true);
  assert.equal(sameColor.endReason, 'insufficient_material');

  // 3. K+B vs K+B opposite-color bishops -> NOT insufficient material (mate is theoretically possible)
  const oppColor = chess.create(2);
  oppColor.board = Array.from({ length: 8 }, () => new Array(8).fill(''));
  oppColor.board[7][4] = 'wK'; // e1
  oppColor.board[6][3] = 'wB'; // d2 (dark square: (6+3)%2=1)
  oppColor.board[0][4] = 'bK'; // e8
  oppColor.board[2][2] = 'bB'; // c6 (light square: (2+2)%2=0)
  oppColor.castling = { wK: false, wQ: false, bK: false, bQ: false };
  chess.apply(oppColor, 0, { kind: 'move', from: 'd2', to: 'e3' });
  assert.equal(oppColor.finished, false);
  assert.equal(oppColor.draw, false);

  // 4. Invalid promotion piece ('k') rejected
  const badPromo = chess.create(2);
  badPromo.board = Array.from({ length: 8 }, () => new Array(8).fill(''));
  badPromo.board[7][4] = 'wK';
  badPromo.board[1][0] = 'bK';
  badPromo.board[1][4] = 'wP';
  badPromo.castling = { wK: false, wQ: false, bK: false, bQ: false };
  assert.throws(
    () => chess.apply(badPromo, 0, { kind: 'move', from: 'e7', to: 'e8', promotion: 'k' }),
    /Quân phong cấp không hợp lệ/
  );
});

test('T5-05 Phỏm: send rejects breaking unmelded eaten-card feasibility after partial manual meld', () => {
  const s = phom.create(2, { rng: makeRng(81) });
  s.round = 4;
  s.turn = 0;
  s.phase = 'meld_send';
  s.turnsCompleted = [3, 4];
  s.hands = [
    ['5S', '6S', '7S', '9H', '9D', '9C', 'KD'],
    ['2C', '4D', '8C', 'JH']
  ];
  s.eaten = [['5S', '9H'], []];
  s.eatenFrom = [[1, 1], []];
  s.melds = [[], [['6H', '6D', '6C']]];
  s.hasMelded = [false, true];

  // Partial manual meld clears 9H but leaves eaten 5S pending with [5S, 6S, 7S]
  phom.apply(s, 0, { kind: 'meld', melds: [['9H', '9D', '9C']] });
  assert.deepEqual(s.hands[0], ['5S', '6S', '7S', 'KD']);
  assert.equal(s.hasMelded[0], false);

  // Attempting to send 6S to seat 1's 6H-6D-6C meld would strand eaten 5S -> must throw & leave state unchanged
  assert.throws(
    () => phom.apply(s, 0, { kind: 'send', card: '6S', targetSeat: 1, meldIndex: 0 }),
    /Không được gửi lá bài làm vỡ phỏm đã ăn/
  );
  assert.deepEqual(s.hands[0], ['5S', '6S', '7S', 'KD']);
  assert.deepEqual(s.melds[1], [['6H', '6D', '6C']]);

  // Melding the remaining eaten-card phỏm [5S, 6S, 7S] and finish_turn completes cleanly
  phom.apply(s, 0, { kind: 'meld', melds: [['5S', '6S', '7S']] });
  assert.deepEqual(s.hands[0], ['KD']);
  assert.equal(s.hasMelded[0], true);
  phom.apply(s, 0, { kind: 'finish_turn' });
  assert.equal(s.finished, true);
  assert.deepEqual(s.scores, [13, 25]);
});

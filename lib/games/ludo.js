export const meta = {
  id: 'ludo',
  name: 'Cờ Cá Ngựa',
  category: 'party',
  badge: 'Vui nhộn',
  minPlayers: 2,
  maxPlayers: 4,
  tagline: 'Xúc xắc 4 màu · Đá ngựa về chuồng',
  rules: [
    {
      key: 'exitRule',
      label: 'Luật ra quân',
      default: '1or6',
      options: [
        { value: '1or6', label: 'Đổ 1 hoặc 6' },
        { value: '6only', label: 'Chỉ đổ 6' }
      ]
    }
  ]
};

const RING_SIZE = 56;
const SEAT_OFFSET = 14;
const HOME_START = 56; // step 1
const HOME_END = 61;   // step 6
const TOKENS_PER_SEAT = 4;
const WIN_SLOTS = [61, 60, 59, 58]; // 4 highest home slots (steps 6, 5, 4, 3)

function resolvePlayerCount(seats) {
  const count = Array.isArray(seats) ? seats.length : (typeof seats === 'number' ? seats : 4);
  if (!Number.isInteger(count) || count < 2 || count > 4) {
    throw new Error('Cờ Cá Ngựa yêu cầu từ 2 đến 4 người chơi');
  }
  return count;
}

function toGlobalPos(seat, rel) {
  if (rel < 0) return -1;
  if (rel < RING_SIZE) return (seat * SEAT_OFFSET + rel) % RING_SIZE;
  const step = rel - (RING_SIZE - 1); // 56 -> 1, ..., 61 -> 6
  return 100 + seat * 10 + step;
}

function buildGlobalPosMatrix(tokens) {
  return tokens.map((seatTokens, seat) => seatTokens.map((rel) => toGlobalPos(seat, rel)));
}

function hasWon(seatTokens) {
  const occupied = new Set(seatTokens);
  return WIN_SLOTS.every((slot) => occupied.has(slot));
}

function highestAvailableHomeSlot(seatTokens) {
  const occupied = new Set(seatTokens);
  for (let rel = HOME_END; rel >= HOME_START; rel -= 1) {
    if (!occupied.has(rel)) return rel;
  }
  return HOME_START - 1;
}

function canExitYard(exitRule, dice) {
  if (exitRule === '6only') return dice === 6;
  return dice === 1 || dice === 6;
}

function findTokenAtGlobal(state, globalPos) {
  if (globalPos < 0 || globalPos >= RING_SIZE) return null;
  for (let s = 0; s < state.playerCount; s += 1) {
    if (state.resigned[s]) continue;
    for (let t = 0; t < TOKENS_PER_SEAT; t += 1) {
      const rel = state.tokens[s][t];
      if (rel >= 0 && rel < RING_SIZE && toGlobalPos(s, rel) === globalPos) {
        return { seat: s, token: t, rel };
      }
    }
  }
  return null;
}

function canTokenMove(state, seat, tokenIdx, dice) {
  if (!Number.isInteger(dice) || dice < 1 || dice > 6) return false;
  const seatTokens = state.tokens[seat];
  const rel = seatTokens[tokenIdx];

  // Exiting yard
  if (rel === -1) {
    if (!canExitYard(state.exitRule, dice)) return false;
    // Cannot exit if own token is already on start square (rel === 0)
    for (let i = 0; i < TOKENS_PER_SEAT; i += 1) {
      if (i !== tokenIdx && seatTokens[i] === 0) return false;
    }
    return true;
  }

  const nextRel = rel + dice;
  if (nextRel > HOME_END) return false;

  // Moving inside home column
  if (rel >= HOME_START) {
    for (let r = rel + 1; r <= nextRel; r += 1) {
      if (seatTokens.includes(r)) return false;
    }
    return nextRel <= highestAvailableHomeSlot(seatTokens);
  }

  // Moving on shared ring (0..55), possibly entering home column (56..61)
  const ringCheckEnd = Math.min(nextRel - 1, RING_SIZE - 1);
  for (let r = rel + 1; r <= ringCheckEnd; r += 1) {
    const g = toGlobalPos(seat, r);
    if (findTokenAtGlobal(state, g)) return false;
  }

  if (nextRel < RING_SIZE) {
    // Landing on shared ring: cannot land on own token
    const targetGlobal = toGlobalPos(seat, nextRel);
    const occupant = findTokenAtGlobal(state, targetGlobal);
    if (occupant && occupant.seat === seat) return false;
    return true;
  }

  // Entering home column (56..61)
  for (let r = HOME_START; r <= nextRel; r += 1) {
    if (seatTokens.includes(r)) return false;
  }
  return nextRel <= highestAvailableHomeSlot(seatTokens);
}

function computeMovableTokens(state, seat, dice) {
  const movable = [];
  for (let t = 0; t < TOKENS_PER_SEAT; t += 1) {
    if (canTokenMove(state, seat, t, dice)) {
      movable.push(t);
    }
  }
  return movable;
}

function nextActiveSeat(state, fromSeat) {
  for (let step = 1; step <= state.playerCount; step += 1) {
    const candidate = (fromSeat + step) % state.playerCount;
    if (!state.resigned[candidate]) return candidate;
  }
  return fromSeat;
}

function rollDie(rng) {
  const raw = typeof rng === 'function' ? rng() : Math.random();
  const clamped = Math.max(0, Math.min(0.999999999, Number(raw) || 0));
  return Math.floor(clamped * 6) + 1;
}

export function create(seats = 4, options = {}) {
  const playerCount = resolvePlayerCount(seats);
  const exitRule = options?.exitRule === '6only' ? '6only' : '1or6';

  return {
    playerCount,
    phase: 'roll',
    turn: 0,
    dice: null,
    extraTurn: false,
    consecutiveSixes: 0,
    exitRule,
    tokens: Array.from({ length: playerCount }, () => new Array(TOKENS_PER_SEAT).fill(-1)),
    resigned: new Array(playerCount).fill(false),
    movableTokens: [],
    lastEvent: null,
    finished: false,
    winnerSeat: null,
    endReason: null,
    _rng: typeof options?.rng === 'function' ? options.rng : null
  };
}

export function apply(state, seat, action) {
  if (!state || typeof state !== 'object') {
    throw new Error('Trạng thái trò chơi không hợp lệ');
  }
  if (state.finished) {
    throw new Error('Ván đấu đã kết thúc');
  }
  if (!Number.isInteger(seat) || seat < 0 || seat >= state.playerCount) {
    throw new Error('Ghế người chơi không hợp lệ');
  }
  if (state.resigned[seat]) {
    throw new Error('Người chơi này đã rời ván');
  }
  if (!action || typeof action !== 'object') {
    throw new Error('Hành động không hợp lệ');
  }

  if (action.kind === 'resign') {
    state.resigned[seat] = true;
    state.tokens[seat] = new Array(TOKENS_PER_SEAT).fill(-1);
    const active = [];
    for (let s = 0; s < state.playerCount; s += 1) {
      if (!state.resigned[s]) active.push(s);
    }
    const ev = { kind: 'resign', seat };
    const events = [ev];
    state.lastEvent = ev;

    if (active.length <= 1) {
      state.finished = true;
      state.winnerSeat = active.length === 1 ? active[0] : null;
      state.endReason = 'resign';
      state.phase = 'roll';
      state.movableTokens = [];
      state.extraTurn = false;
      events.push({ kind: 'win', seat: state.winnerSeat, reason: 'resign' });
    } else if (state.turn === seat) {
      state.turn = nextActiveSeat(state, seat);
      state.phase = 'roll';
      state.dice = null;
      state.movableTokens = [];
      state.extraTurn = false;
      state.consecutiveSixes = 0;
    }
    return { state, events };
  }

  if (seat !== state.turn) {
    throw new Error('Chưa tới lượt của bạn');
  }

  if (action.kind === 'roll') {
    if (state.phase !== 'roll') {
      throw new Error('Bạn cần chọn quân cờ để đi trước khi tung xúc xắc tiếp');
    }

    const dice = rollDie(state._rng);
    state.dice = dice;
    const events = [{ kind: 'roll', seat, dice }];

    if (dice === 6) {
      state.consecutiveSixes += 1;
      if (state.consecutiveSixes >= 3) {
        const forfeitEv = { kind: 'triple_six', seat, dice: 6 };
        state.consecutiveSixes = 0;
        state.extraTurn = false;
        state.movableTokens = [];
        state.phase = 'roll';
        state.turn = nextActiveSeat(state, seat);
        state.lastEvent = forfeitEv;
        events.push(forfeitEv);
        return { state, events };
      }
    } else {
      state.consecutiveSixes = 0;
    }

    const movable = computeMovableTokens(state, seat, dice);
    if (movable.length === 0) {
      const noMoveEv = { kind: 'no_move', seat, dice };
      state.movableTokens = [];
      state.extraTurn = false;
      state.consecutiveSixes = 0;
      state.phase = 'roll';
      state.turn = nextActiveSeat(state, seat);
      state.lastEvent = noMoveEv;
      events.push(noMoveEv);
      return { state, events };
    }

    state.movableTokens = movable;
    state.extraTurn = dice === 6;
    state.phase = 'move';
    state.lastEvent = events[0];
    return { state, events };
  }

  if (action.kind === 'move') {
    if (state.phase !== 'move') {
      throw new Error('Bạn cần tung xúc xắc trước khi di chuyển');
    }
    const token = action.token;
    if (!Number.isInteger(token) || token < 0 || token >= TOKENS_PER_SEAT) {
      throw new Error('Quân cờ không hợp lệ');
    }
    if (!state.movableTokens.includes(token)) {
      throw new Error('Quân cờ này không thể di chuyển với số xúc xắc hiện tại');
    }

    const prevRel = state.tokens[seat][token];
    const nextRel = prevRel === -1 ? 0 : prevRel + state.dice;
    const events = [];

    let kicked = null;
    if (nextRel < RING_SIZE) {
      const targetGlobal = toGlobalPos(seat, nextRel);
      const occupant = findTokenAtGlobal(state, targetGlobal);
      if (occupant && occupant.seat !== seat) {
        state.tokens[occupant.seat][occupant.token] = -1;
        kicked = {
          kind: 'kick',
          seat,
          token,
          victimSeat: occupant.seat,
          victimToken: occupant.token,
          pos: targetGlobal
        };
      }
    }

    state.tokens[seat][token] = nextRel;

    if (kicked) {
      events.push(kicked);
      state.lastEvent = kicked;
    } else if (prevRel === -1) {
      const exitEv = { kind: 'exit', seat, token, pos: toGlobalPos(seat, nextRel) };
      events.push(exitEv);
      state.lastEvent = exitEv;
    } else if (nextRel >= HOME_START) {
      const homeEv = { kind: 'home', seat, token, step: nextRel - (RING_SIZE - 1) };
      events.push(homeEv);
      state.lastEvent = homeEv;
    } else {
      const moveEv = { kind: 'move', seat, token, from: prevRel, to: nextRel, pos: toGlobalPos(seat, nextRel) };
      events.push(moveEv);
      state.lastEvent = moveEv;
    }

    if (hasWon(state.tokens[seat])) {
      state.finished = true;
      state.winnerSeat = seat;
      state.endReason = 'home_complete';
      state.phase = 'roll';
      state.movableTokens = [];
      state.extraTurn = false;
      events.push({ kind: 'win', seat });
      return { state, events };
    }

    const keepTurn = state.extraTurn;
    state.extraTurn = false;
    state.movableTokens = [];
    state.phase = 'roll';
    if (!keepTurn) {
      state.consecutiveSixes = 0;
      state.turn = nextActiveSeat(state, seat);
    }

    return { state, events };
  }

  throw new Error('Hành động Cờ Cá Ngựa không được hỗ trợ');
}

function countThreatsBehind(state, seat, globalPos) {
  if (globalPos < 0 || globalPos >= RING_SIZE) return 0;
  let threats = 0;
  for (let d = 1; d <= 6; d += 1) {
    const checkPos = (globalPos - d + RING_SIZE) % RING_SIZE;
    const occ = findTokenAtGlobal(state, checkPos);
    if (occ && occ.seat !== seat) {
      threats += 1;
    }
  }
  return threats;
}

export function botMove(state, seat) {
  if (!state || state.finished || state.turn !== seat) {
    return null;
  }
  if (state.phase === 'roll') {
    return { kind: 'roll' };
  }
  if (state.phase !== 'move' || state.movableTokens.length === 0) {
    return null;
  }

  const dice = state.dice;
  const seatTokens = state.tokens[seat];
  const highestSlot = highestAvailableHomeSlot(seatTokens);
  const activeOnBoard = seatTokens.filter((r) => r >= 0 && r < RING_SIZE).length;

  let bestToken = state.movableTokens[0];
  let bestScore = -Infinity;

  for (const token of state.movableTokens) {
    const rel = seatTokens[token];
    const nextRel = rel === -1 ? 0 : rel + dice;
    let score = 0;

    // 1. Exact landing on highest available home slot (locks winning slot)
    if (nextRel >= HOME_START && nextRel === highestSlot) {
      score += 1200;
    }

    // 2. Kicking opponent token
    if (nextRel < RING_SIZE) {
      const targetG = toGlobalPos(seat, nextRel);
      const occ = findTokenAtGlobal(state, targetG);
      if (occ && occ.seat !== seat) {
        score += 850 + occ.rel * 6;
      }
    }

    // 3. Entering home column from ring
    if (rel >= 0 && rel < RING_SIZE && nextRel >= HOME_START) {
      score += 650 + (nextRel - HOME_START) * 45;
    }

    // 4. Climbing inside home column
    if (rel >= HOME_START) {
      score += 520 + (nextRel - HOME_START) * 40;
    }

    // 5. Exiting yard
    if (rel === -1) {
      score += activeOnBoard === 0 ? 580 : 420;
    }

    // 6. Escape danger / avoid walking into danger on shared ring
    if (rel >= 0 && rel < RING_SIZE) {
      const currentDanger = countThreatsBehind(state, seat, toGlobalPos(seat, rel));
      score += currentDanger * 160;
    }
    if (nextRel >= 0 && nextRel < RING_SIZE) {
      const nextDanger = countThreatsBehind(state, seat, toGlobalPos(seat, nextRel));
      score -= nextDanger * 130;
    }

    // 7. Advance front-most token
    if (rel >= 0) {
      score += rel * 4;
    }

    if (score > bestScore) {
      bestScore = score;
      bestToken = token;
    }
  }

  return { kind: 'move', token: bestToken };
}

export function viewFor(state, _seat) {
  return {
    phase: state.phase,
    turn: state.turn,
    dice: state.dice,
    extraTurn: state.extraTurn,
    exitRule: state.exitRule,
    tokens: state.tokens.map((row) => [...row]),
    globalPos: buildGlobalPosMatrix(state.tokens),
    movableTokens: [...state.movableTokens],
    lastEvent: state.lastEvent ? { ...state.lastEvent } : null,
    finished: state.finished,
    winnerSeat: state.winnerSeat
  };
}

export function result(state) {
  if (!state || !state.finished) return null;

  const progressOf = (s) => {
    if (state.resigned[s]) return -1000;
    let total = 0;
    for (const rel of state.tokens[s]) {
      if (rel >= HOME_START) total += 100 + rel;
      else if (rel >= 0) total += rel + 1;
    }
    return total;
  };

  const seats = Array.from({ length: state.playerCount }, (_, i) => i);
  seats.sort((a, b) => {
    if (a === state.winnerSeat) return -1;
    if (b === state.winnerSeat) return 1;
    if (state.resigned[a] !== state.resigned[b]) return state.resigned[a] ? 1 : -1;
    return progressOf(b) - progressOf(a);
  });

  return {
    winnerSeats: state.winnerSeat !== null ? [state.winnerSeat] : [],
    draw: state.winnerSeat === null,
    rankings: seats,
    summary: state.endReason === 'resign'
      ? 'Chiến thắng do đối thủ rời ván'
      : 'Đưa đủ 4 quân về chuồng đích'
  };
}

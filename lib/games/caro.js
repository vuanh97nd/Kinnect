export const meta = {
  id: 'caro',
  name: 'Cờ Caro',
  category: 'board',
  badge: 'Phổ biến',
  minPlayers: 2,
  maxPlayers: 2,
  tagline: 'Bàn 15×15 · Chặn 2 đầu chuẩn Việt Nam',
  rules: [
    { key: 'blockTwoEnds', label: 'Chặn 2 đầu', default: true }
  ]
};

const BOARD_SIZE = 15;
const DIRS = [
  [0, 1],
  [1, 0],
  [1, 1],
  [1, -1]
];

function resolvePlayerCount(seats) {
  const count = Array.isArray(seats) ? seats.length : (typeof seats === 'number' ? seats : 2);
  if (!Number.isInteger(count) || count !== 2) {
    throw new Error('Cờ Caro yêu cầu đúng 2 người chơi');
  }
  return count;
}

function inBounds(r, c) {
  return r >= 0 && r < BOARD_SIZE && c >= 0 && c < BOARD_SIZE;
}

function createEmptyBoard() {
  return Array.from({ length: BOARD_SIZE }, () => new Array(BOARD_SIZE).fill(0));
}

function findWinningLine(board, r, c, piece, blockTwoEnds) {
  const opp = piece === 1 ? 2 : 1;
  for (const [dr, dc] of DIRS) {
    const back = [];
    let nr = r - dr;
    let nc = c - dc;
    while (inBounds(nr, nc) && board[nr][nc] === piece) {
      back.push({ r: nr, c: nc });
      nr -= dr;
      nc -= dc;
    }
    back.reverse();

    const forward = [];
    let fr = r + dr;
    let fc = c + dc;
    while (inBounds(fr, fc) && board[fr][fc] === piece) {
      forward.push({ r: fr, c: fc });
      fr += dr;
      fc += dc;
    }

    const line = [...back, { r, c }, ...forward];
    if (line.length >= 5) {
      if (!blockTwoEnds || line.length >= 6) {
        return line;
      }
      const beforeR = line[0].r - dr;
      const beforeC = line[0].c - dc;
      const afterR = line[line.length - 1].r + dr;
      const afterC = line[line.length - 1].c + dc;
      const blockedBefore = inBounds(beforeR, beforeC) && board[beforeR][beforeC] === opp;
      const blockedAfter = inBounds(afterR, afterC) && board[afterR][afterC] === opp;
      if (!(blockedBefore && blockedAfter)) {
        return line;
      }
    }
  }
  return null;
}

export function create(seats = 2, options = {}) {
  const playerCount = resolvePlayerCount(seats);
  const blockTwoEnds = options?.blockTwoEnds !== false;
  return {
    size: BOARD_SIZE,
    playerCount,
    board: createEmptyBoard(),
    turn: 0,
    lastMove: null,
    winLine: null,
    moveCount: 0,
    blockTwoEnds,
    finished: false,
    winnerSeat: null,
    draw: false,
    endReason: null
  };
}

export function apply(state, seat, action) {
  if (!state || typeof state !== 'object') {
    throw new Error('Trạng thái ván đấu không hợp lệ');
  }
  if (state.finished) {
    throw new Error('Ván đấu đã kết thúc');
  }
  if (!Number.isInteger(seat) || seat < 0 || seat >= state.playerCount) {
    throw new Error('Ghế người chơi không hợp lệ');
  }
  if (!action || typeof action !== 'object') {
    throw new Error('Hành động không hợp lệ');
  }

  if (action.kind === 'resign') {
    state.finished = true;
    state.winnerSeat = 1 - seat;
    state.draw = false;
    state.endReason = 'resign';
    return {
      state,
      events: [{ kind: 'resign', seat, winnerSeat: state.winnerSeat }]
    };
  }

  if (action.kind !== 'place') {
    throw new Error('Hành động Cờ Caro không được hỗ trợ');
  }

  if (seat !== state.turn) {
    throw new Error('Chưa tới lượt của bạn');
  }

  const { r, c } = action;
  if (!Number.isInteger(r) || !Number.isInteger(c) || !inBounds(r, c)) {
    throw new Error('Tọa độ nước đi nằm ngoài bàn cờ');
  }
  if (state.board[r][c] !== 0) {
    throw new Error('Ô này đã có quân cờ');
  }

  const piece = seat + 1;
  state.board[r][c] = piece;
  state.moveCount += 1;
  state.lastMove = { r, c };

  const events = [{ kind: 'place', seat, r, c }];
  const winLine = findWinningLine(state.board, r, c, piece, state.blockTwoEnds);
  if (winLine) {
    state.winLine = winLine;
    state.finished = true;
    state.winnerSeat = seat;
    state.draw = false;
    state.endReason = 'five_in_row';
    events.push({ kind: 'win', seat, winLine: winLine.map((p) => ({ ...p })) });
  } else if (state.moveCount >= BOARD_SIZE * BOARD_SIZE) {
    state.finished = true;
    state.winnerSeat = null;
    state.draw = true;
    state.endReason = 'board_full';
    events.push({ kind: 'draw', reason: 'board_full' });
  } else {
    state.turn = 1 - seat;
  }

  return { state, events };
}

function evaluateAxis(board, r, c, dr, dc, piece, blockTwoEnds) {
  const opp = piece === 1 ? 2 : 1;

  // Count contiguous stones after placing `piece` at (r, c), plus one-gap extensions
  let negCount = 0;
  let nr = r - dr;
  let nc = c - dc;
  while (inBounds(nr, nc) && board[nr][nc] === piece) {
    negCount += 1;
    nr -= dr;
    nc -= dc;
  }
  const negEmpty = inBounds(nr, nc) && board[nr][nc] === 0;
  const negOpp = inBounds(nr, nc) && board[nr][nc] === opp;

  let negGapRun = 0;
  let negGapOpen = false;
  if (negEmpty) {
    let gr = nr - dr;
    let gc = nc - dc;
    while (inBounds(gr, gc) && board[gr][gc] === piece) {
      negGapRun += 1;
      gr -= dr;
      gc -= dc;
    }
    negGapOpen = inBounds(gr, gc) && board[gr][gc] === 0;
  }

  let posCount = 0;
  let pr = r + dr;
  let pc = c + dc;
  while (inBounds(pr, pc) && board[pr][pc] === piece) {
    posCount += 1;
    pr += dr;
    pc += dc;
  }
  const posEmpty = inBounds(pr, pc) && board[pr][pc] === 0;
  const posOpp = inBounds(pr, pc) && board[pr][pc] === opp;

  let posGapRun = 0;
  let posGapOpen = false;
  if (posEmpty) {
    let gr = pr + dr;
    let gc = pc + dc;
    while (inBounds(gr, gc) && board[gr][gc] === piece) {
      posGapRun += 1;
      gr += dr;
      gc += dc;
    }
    posGapOpen = inBounds(gr, gc) && board[gr][gc] === 0;
  }

  const run = 1 + negCount + posCount;
  const openEnds = (negEmpty ? 1 : 0) + (posEmpty ? 1 : 0);

  // Check if winning 5+
  if (run >= 5) {
    if (!blockTwoEnds || run >= 6 || !(negOpp && posOpp)) {
      return { score: 1000000, threat: 'win' };
    }
    return { score: 120, threat: 'none' };
  }

  // Check total available space along this axis (must fit >= 5 to ever win)
  let span = run;
  for (let step = 1; step <= 4; step += 1) {
    const tr = nr - dr * (step - 1);
    const tc = nc - dc * (step - 1);
    if (!inBounds(tr, tc) || board[tr][tc] === opp) break;
    span += 1;
  }
  for (let step = 1; step <= 4; step += 1) {
    const tr = pr + dr * (step - 1);
    const tc = pc + dc * (step - 1);
    if (!inBounds(tr, tc) || board[tr][tc] === opp) break;
    span += 1;
  }
  if (span < 5) {
    return { score: 2, threat: 'none' };
  }

  // Direct patterns
  if (run === 4) {
    if (openEnds === 2) return { score: 120000, threat: 'open4' };
    if (openEnds === 1) {
      // Under blockTwoEnds, a half-open 4 whose open end is immediately capped by opp next is still a forcing 4
      // unless the other end is opp AND the cell beyond the open end is opp (making it a blocked 5).
      const onlyR = negEmpty ? nr : pr;
      const onlyC = negEmpty ? nc : pc;
      const beyondR = negEmpty ? nr - dr : pr + dr;
      const beyondC = negEmpty ? nc - dc : pc + dc;
      const otherBlockedByOpp = negEmpty ? posOpp : negOpp;
      const beyondOpp = inBounds(beyondR, beyondC) && board[beyondR][beyondC] === opp;
      if (blockTwoEnds && otherBlockedByOpp && beyondOpp) {
        return { score: 400, threat: 'none' };
      }
      if (inBounds(onlyR, onlyC)) {
        return { score: 14000, threat: 'half4' };
      }
    }
    return { score: 20, threat: 'none' };
  }

  // Broken 4 patterns (e.g. XXX_X or XX_XX)
  const bestBroken = Math.max(run + negGapRun, run + posGapRun);
  if (bestBroken >= 4) {
    const useNeg = run + negGapRun >= run + posGapRun;
    const farOpen = useNeg ? negGapOpen : posGapOpen;
    const nearOpen = useNeg ? posEmpty : negEmpty;
    if (farOpen && nearOpen) {
      return { score: 13500, threat: 'half4' };
    }
    return { score: 9500, threat: 'half4' };
  }

  if (run === 3) {
    if (openEnds === 2) return { score: 9000, threat: 'open3' };
    if (openEnds === 1) return { score: 900, threat: 'none' };
    return { score: 15, threat: 'none' };
  }

  // Broken open 3 (e.g. _XX_X_)
  if (bestBroken === 3) {
    const useNeg = run + negGapRun >= run + posGapRun;
    const farOpen = useNeg ? negGapOpen : posGapOpen;
    const nearOpen = useNeg ? posEmpty : negEmpty;
    if (farOpen && nearOpen) {
      return { score: 6200, threat: 'open3' };
    }
    if (farOpen || nearOpen) {
      return { score: 600, threat: 'none' };
    }
  }

  if (run === 2) {
    if (openEnds === 2) return { score: 520, threat: 'none' };
    if (openEnds === 1) return { score: 90, threat: 'none' };
  }

  return { score: 15 * openEnds, threat: 'none' };
}

function scoreMoveForPiece(board, r, c, piece, blockTwoEnds) {
  let total = 0;
  let open4Count = 0;
  let half4Count = 0;
  let open3Count = 0;

  for (const [dr, dc] of DIRS) {
    const res = evaluateAxis(board, r, c, dr, dc, piece, blockTwoEnds);
    total += res.score;
    if (res.threat === 'open4') open4Count += 1;
    else if (res.threat === 'half4') half4Count += 1;
    else if (res.threat === 'open3') open3Count += 1;
  }

  // Fork bonuses
  if (open4Count >= 1) total += 50000;
  if (half4Count >= 2) total += 90000;
  if (half4Count >= 1 && open3Count >= 1) total += 65000;
  if (open3Count >= 2) total += 45000;

  return total;
}

function getCandidateMoves(board) {
  const candidates = [];
  const seen = new Uint8Array(BOARD_SIZE * BOARD_SIZE);
  let hasStones = false;

  for (let r = 0; r < BOARD_SIZE; r += 1) {
    for (let c = 0; c < BOARD_SIZE; c += 1) {
      if (board[r][c] !== 0) {
        hasStones = true;
        for (let dr = -2; dr <= 2; dr += 1) {
          for (let dc = -2; dc <= 2; dc += 1) {
            const nr = r + dr;
            const nc = c + dc;
            if (!inBounds(nr, nc) || board[nr][nc] !== 0) continue;
            const idx = nr * BOARD_SIZE + nc;
            if (!seen[idx]) {
              seen[idx] = 1;
              candidates.push({ r: nr, c: nc });
            }
          }
        }
      }
    }
  }

  if (!hasStones) {
    return [{ r: 7, c: 7 }];
  }
  if (candidates.length === 0) {
    for (let r = 0; r < BOARD_SIZE; r += 1) {
      for (let c = 0; c < BOARD_SIZE; c += 1) {
        if (board[r][c] === 0) candidates.push({ r, c });
      }
    }
  }
  return candidates;
}

export function botMove(state, seat) {
  if (!state || state.finished || state.turn !== seat) {
    return null;
  }
  const myPiece = seat + 1;
  const oppPiece = myPiece === 1 ? 2 : 1;
  const board = state.board;

  if (state.moveCount === 0) {
    return { kind: 'place', r: 7, c: 7 };
  }

  const candidates = getCandidateMoves(board);

  // 1. Immediate win check
  for (const { r, c } of candidates) {
    board[r][c] = myPiece;
    const win = findWinningLine(board, r, c, myPiece, state.blockTwoEnds);
    board[r][c] = 0;
    if (win) {
      return { kind: 'place', r, c };
    }
  }

  // 2. Immediate opponent win block check
  const urgentBlocks = [];
  for (const { r, c } of candidates) {
    board[r][c] = oppPiece;
    const oppWin = findWinningLine(board, r, c, oppPiece, state.blockTwoEnds);
    board[r][c] = 0;
    if (oppWin) {
      urgentBlocks.push({ r, c });
    }
  }

  const pool = urgentBlocks.length > 0 ? urgentBlocks : candidates;
  let best = pool[0];
  let bestScore = -Infinity;

  for (const { r, c } of pool) {
    const attack = scoreMoveForPiece(board, r, c, myPiece, state.blockTwoEnds);
    const defense = scoreMoveForPiece(board, r, c, oppPiece, state.blockTwoEnds);
    const centerBias = (14 - (Math.abs(r - 7) + Math.abs(c - 7))) * 4;
    const total = attack * 1.08 + defense * 0.96 + centerBias;
    if (total > bestScore) {
      bestScore = total;
      best = { r, c };
    }
  }

  return { kind: 'place', r: best.r, c: best.c };
}

export function viewFor(state, _seat) {
  return {
    size: state.size,
    board: state.board.map((row) => [...row]),
    turn: state.turn,
    lastMove: state.lastMove ? { ...state.lastMove } : null,
    winLine: state.winLine ? state.winLine.map((p) => ({ ...p })) : null,
    moveCount: state.moveCount,
    blockTwoEnds: state.blockTwoEnds,
    finished: state.finished,
    winnerSeat: state.winnerSeat
  };
}

export function result(state) {
  if (!state || !state.finished) return null;
  if (state.draw) {
    return {
      winnerSeats: [],
      draw: true,
      rankings: [0, 1],
      summary: 'Hòa cờ — bàn cờ đã kín'
    };
  }
  const loser = 1 - state.winnerSeat;
  return {
    winnerSeats: [state.winnerSeat],
    draw: false,
    rankings: [state.winnerSeat, loser],
    summary: state.endReason === 'resign' ? 'Thắng do đối thủ xin thua' : 'Thắng 5 quân liên tiếp'
  };
}

export const meta = {
  id: 'chess',
  name: 'Cờ Vua',
  category: 'board',
  badge: 'Trí tuệ',
  minPlayers: 2,
  maxPlayers: 2,
  tagline: 'Bàn 8×8 · Chuẩn FIDE đầy đủ',
  rules: []
};

const FILES = 'abcdefgh';
const VALID_PROMOS = new Set(['q', 'r', 'b', 'n']);

const PIECE_VALUES = {
  P: 100,
  N: 320,
  B: 330,
  R: 500,
  Q: 900,
  K: 20000
};

// Piece-square tables from White's perspective (row 0 = rank 8, row 7 = rank 1)
const PST = {
  P: [
    [0, 0, 0, 0, 0, 0, 0, 0],
    [50, 50, 50, 50, 50, 50, 50, 50],
    [10, 10, 20, 30, 30, 20, 10, 10],
    [5, 5, 10, 25, 25, 10, 5, 5],
    [0, 0, 0, 22, 22, 0, 0, 0],
    [5, -5, -10, 0, 0, -10, -5, 5],
    [5, 10, 10, -20, -20, 10, 10, 5],
    [0, 0, 0, 0, 0, 0, 0, 0]
  ],
  N: [
    [-50, -40, -30, -30, -30, -30, -40, -50],
    [-40, -20, 0, 0, 0, 0, -20, -40],
    [-30, 0, 10, 15, 15, 10, 0, -30],
    [-30, 5, 15, 20, 20, 15, 5, -30],
    [-30, 0, 15, 20, 20, 15, 0, -30],
    [-30, 5, 10, 15, 15, 10, 5, -30],
    [-40, -20, 0, 5, 5, 0, -20, -40],
    [-50, -40, -30, -30, -30, -30, -40, -50]
  ],
  B: [
    [-20, -10, -10, -10, -10, -10, -10, -20],
    [-10, 0, 0, 0, 0, 0, 0, -10],
    [-10, 0, 5, 10, 10, 5, 0, -10],
    [-10, 5, 5, 10, 10, 5, 5, -10],
    [-10, 0, 10, 10, 10, 10, 0, -10],
    [-10, 10, 10, 10, 10, 10, 10, -10],
    [-10, 5, 0, 0, 0, 0, 5, -10],
    [-20, -10, -10, -10, -10, -10, -10, -20]
  ],
  R: [
    [0, 0, 0, 0, 0, 0, 0, 0],
    [5, 10, 10, 10, 10, 10, 10, 5],
    [-5, 0, 0, 0, 0, 0, 0, -5],
    [-5, 0, 0, 0, 0, 0, 0, -5],
    [-5, 0, 0, 0, 0, 0, 0, -5],
    [-5, 0, 0, 0, 0, 0, 0, -5],
    [-5, 0, 0, 0, 0, 0, 0, -5],
    [0, 0, 0, 5, 5, 0, 0, 0]
  ],
  Q: [
    [-20, -10, -10, -5, -5, -10, -10, -20],
    [-10, 0, 0, 0, 0, 0, 0, -10],
    [-10, 0, 5, 5, 5, 5, 0, -10],
    [-5, 0, 5, 5, 5, 5, 0, -5],
    [0, 0, 5, 5, 5, 5, 0, -5],
    [-10, 5, 5, 5, 5, 5, 0, -10],
    [-10, 0, 5, 0, 0, 0, 0, -10],
    [-20, -10, -10, -5, -5, -10, -10, -20]
  ],
  K: [
    [-30, -40, -40, -50, -50, -40, -40, -30],
    [-30, -40, -40, -50, -50, -40, -40, -30],
    [-30, -40, -40, -50, -50, -40, -40, -30],
    [-30, -40, -40, -50, -50, -40, -40, -30],
    [-20, -30, -30, -40, -40, -30, -30, -20],
    [-10, -20, -20, -20, -20, -20, -20, -10],
    [20, 20, 0, 0, 0, 0, 20, 20],
    [20, 30, 10, 0, 0, 10, 30, 20]
  ]
};

const KNIGHT_OFFSETS = [
  [-2, -1], [-2, 1], [-1, -2], [-1, 2],
  [1, -2], [1, 2], [2, -1], [2, 1]
];
const KING_OFFSETS = [
  [-1, -1], [-1, 0], [-1, 1], [0, -1],
  [0, 1], [1, -1], [1, 0], [1, 1]
];
const BISHOP_DIRS = [[-1, -1], [-1, 1], [1, -1], [1, 1]];
const ROOK_DIRS = [[-1, 0], [1, 0], [0, -1], [0, 1]];
const QUEEN_DIRS = [...BISHOP_DIRS, ...ROOK_DIRS];

function resolvePlayerCount(seats) {
  const count = Array.isArray(seats) ? seats.length : (typeof seats === 'number' ? seats : 2);
  if (!Number.isInteger(count) || count !== 2) {
    throw new Error('Cờ Vua yêu cầu đúng 2 người chơi');
  }
  return count;
}

function inBounds(r, c) {
  return r >= 0 && r < 8 && c >= 0 && c < 8;
}

function toSquare(r, c) {
  return FILES[c] + String(8 - r);
}

function parseSquare(sq) {
  if (typeof sq !== 'string' || sq.length !== 2) return null;
  const c = FILES.indexOf(sq[0].toLowerCase());
  const rank = Number(sq[1]);
  if (c < 0 || !Number.isInteger(rank) || rank < 1 || rank > 8) return null;
  return { r: 8 - rank, c };
}

function colorOf(piece) {
  return piece ? piece[0] : '';
}

function typeOf(piece) {
  return piece ? piece[1] : '';
}

function seatColor(seat) {
  return seat === 0 ? 'w' : 'b';
}

function oppColor(color) {
  return color === 'w' ? 'b' : 'w';
}

function createInitialBoard() {
  return [
    ['bR', 'bN', 'bB', 'bQ', 'bK', 'bB', 'bN', 'bR'],
    ['bP', 'bP', 'bP', 'bP', 'bP', 'bP', 'bP', 'bP'],
    ['', '', '', '', '', '', '', ''],
    ['', '', '', '', '', '', '', ''],
    ['', '', '', '', '', '', '', ''],
    ['', '', '', '', '', '', '', ''],
    ['wP', 'wP', 'wP', 'wP', 'wP', 'wP', 'wP', 'wP'],
    ['wR', 'wN', 'wB', 'wQ', 'wK', 'wB', 'wN', 'wR']
  ];
}

function cloneBoard(board) {
  return board.map((row) => [...row]);
}

function findKing(board, color) {
  const target = color + 'K';
  for (let r = 0; r < 8; r += 1) {
    for (let c = 0; c < 8; c += 1) {
      if (board[r][c] === target) return { r, c };
    }
  }
  return null;
}

function isSquareAttacked(board, r, c, byColor) {
  // Pawn attacks
  const pawnRow = byColor === 'w' ? r + 1 : r - 1;
  const pawnPiece = byColor + 'P';
  if (inBounds(pawnRow, c - 1) && board[pawnRow][c - 1] === pawnPiece) return true;
  if (inBounds(pawnRow, c + 1) && board[pawnRow][c + 1] === pawnPiece) return true;

  // Knight attacks
  const knightPiece = byColor + 'N';
  for (const [dr, dc] of KNIGHT_OFFSETS) {
    const nr = r + dr;
    const nc = c + dc;
    if (inBounds(nr, nc) && board[nr][nc] === knightPiece) return true;
  }

  // King attacks
  const kingPiece = byColor + 'K';
  for (const [dr, dc] of KING_OFFSETS) {
    const nr = r + dr;
    const nc = c + dc;
    if (inBounds(nr, nc) && board[nr][nc] === kingPiece) return true;
  }

  // Diagonal rays (Bishop / Queen)
  const bishopPiece = byColor + 'B';
  const queenPiece = byColor + 'Q';
  for (const [dr, dc] of BISHOP_DIRS) {
    let nr = r + dr;
    let nc = c + dc;
    while (inBounds(nr, nc)) {
      const p = board[nr][nc];
      if (p) {
        if (p === bishopPiece || p === queenPiece) return true;
        break;
      }
      nr += dr;
      nc += dc;
    }
  }

  // Orthogonal rays (Rook / Queen)
  const rookPiece = byColor + 'R';
  for (const [dr, dc] of ROOK_DIRS) {
    let nr = r + dr;
    let nc = c + dc;
    while (inBounds(nr, nc)) {
      const p = board[nr][nc];
      if (p) {
        if (p === rookPiece || p === queenPiece) return true;
        break;
      }
      nr += dr;
      nc += dc;
    }
  }

  return false;
}

function isKingInCheck(board, color) {
  const king = findKing(board, color);
  if (!king) return false;
  return isSquareAttacked(board, king.r, king.c, oppColor(color));
}

function generatePseudoMoves(board, color, castling, enPassant) {
  const moves = [];
  const enemy = oppColor(color);
  const pawnDir = color === 'w' ? -1 : 1;
  const startRow = color === 'w' ? 6 : 1;
  const promoRow = color === 'w' ? 0 : 7;

  for (let r = 0; r < 8; r += 1) {
    for (let c = 0; c < 8; c += 1) {
      const piece = board[r][c];
      if (!piece || colorOf(piece) !== color) continue;
      const type = typeOf(piece);

      if (type === 'P') {
        const oneR = r + pawnDir;
        if (inBounds(oneR, c) && board[oneR][c] === '') {
          if (oneR === promoRow) {
            moves.push({ fr: r, fc: c, tr: oneR, tc: c, isPromotion: true });
          } else {
            moves.push({ fr: r, fc: c, tr: oneR, tc: c });
            const twoR = r + pawnDir * 2;
            if (r === startRow && board[twoR][c] === '') {
              moves.push({ fr: r, fc: c, tr: twoR, tc: c, doublePush: true });
            }
          }
        }

        for (const dc of [-1, 1]) {
          const nc = c + dc;
          if (!inBounds(oneR, nc)) continue;
          const target = board[oneR][nc];
          if (target && colorOf(target) === enemy) {
            if (oneR === promoRow) {
              moves.push({ fr: r, fc: c, tr: oneR, tc: nc, isPromotion: true, capture: target });
            } else {
              moves.push({ fr: r, fc: c, tr: oneR, tc: nc, capture: target });
            }
          } else if (enPassant && enPassant.r === oneR && enPassant.c === nc) {
            const epTarget = board[r][nc];
            if (epTarget === enemy + 'P') {
              moves.push({ fr: r, fc: c, tr: oneR, tc: nc, enPassant: true, capture: epTarget });
            }
          }
        }
      } else if (type === 'N') {
        for (const [dr, dc] of KNIGHT_OFFSETS) {
          const nr = r + dr;
          const nc = c + dc;
          if (!inBounds(nr, nc)) continue;
          const target = board[nr][nc];
          if (!target || colorOf(target) === enemy) {
            moves.push({ fr: r, fc: c, tr: nr, tc: nc, capture: target || null });
          }
        }
      } else if (type === 'B' || type === 'R' || type === 'Q') {
        const dirs = type === 'B' ? BISHOP_DIRS : (type === 'R' ? ROOK_DIRS : QUEEN_DIRS);
        for (const [dr, dc] of dirs) {
          let nr = r + dr;
          let nc = c + dc;
          while (inBounds(nr, nc)) {
            const target = board[nr][nc];
            if (!target) {
              moves.push({ fr: r, fc: c, tr: nr, tc: nc });
            } else {
              if (colorOf(target) === enemy) {
                moves.push({ fr: r, fc: c, tr: nr, tc: nc, capture: target });
              }
              break;
            }
            nr += dr;
            nc += dc;
          }
        }
      } else if (type === 'K') {
        for (const [dr, dc] of KING_OFFSETS) {
          const nr = r + dr;
          const nc = c + dc;
          if (!inBounds(nr, nc)) continue;
          const target = board[nr][nc];
          if (!target || colorOf(target) === enemy) {
            moves.push({ fr: r, fc: c, tr: nr, tc: nc, capture: target || null });
          }
        }

        // Castling
        const homeRow = color === 'w' ? 7 : 0;
        if (r === homeRow && c === 4 && !isSquareAttacked(board, homeRow, 4, enemy)) {
          const kRight = color === 'w' ? castling.wK : castling.bK;
          if (
            kRight &&
            board[homeRow][7] === color + 'R' &&
            board[homeRow][5] === '' &&
            board[homeRow][6] === '' &&
            !isSquareAttacked(board, homeRow, 5, enemy) &&
            !isSquareAttacked(board, homeRow, 6, enemy)
          ) {
            moves.push({ fr: homeRow, fc: 4, tr: homeRow, tc: 6, castle: 'K' });
          }

          const qRight = color === 'w' ? castling.wQ : castling.bQ;
          if (
            qRight &&
            board[homeRow][0] === color + 'R' &&
            board[homeRow][1] === '' &&
            board[homeRow][2] === '' &&
            board[homeRow][3] === '' &&
            !isSquareAttacked(board, homeRow, 3, enemy) &&
            !isSquareAttacked(board, homeRow, 2, enemy)
          ) {
            moves.push({ fr: homeRow, fc: 4, tr: homeRow, tc: 2, castle: 'Q' });
          }
        }
      }
    }
  }

  return moves;
}

function executeMoveOnPosition(board, castling, move, promotion = 'q') {
  const nextBoard = cloneBoard(board);
  const nextCastling = { ...castling };
  const piece = nextBoard[move.fr][move.fc];
  const color = colorOf(piece);
  const type = typeOf(piece);
  let captured = nextBoard[move.tr][move.tc] || null;

  nextBoard[move.fr][move.fc] = '';
  if (move.enPassant) {
    captured = nextBoard[move.fr][move.tc];
    nextBoard[move.fr][move.tc] = '';
  }

  if (move.isPromotion) {
    nextBoard[move.tr][move.tc] = color + promotion.toUpperCase();
  } else {
    nextBoard[move.tr][move.tc] = piece;
  }

  if (move.castle === 'K') {
    nextBoard[move.fr][5] = nextBoard[move.fr][7];
    nextBoard[move.fr][7] = '';
  } else if (move.castle === 'Q') {
    nextBoard[move.fr][3] = nextBoard[move.fr][0];
    nextBoard[move.fr][0] = '';
  }

  // Update castling rights
  if (type === 'K') {
    if (color === 'w') {
      nextCastling.wK = false;
      nextCastling.wQ = false;
    } else {
      nextCastling.bK = false;
      nextCastling.bQ = false;
    }
  }
  if ((move.fr === 7 && move.fc === 0) || (move.tr === 7 && move.tc === 0)) nextCastling.wQ = false;
  if ((move.fr === 7 && move.fc === 7) || (move.tr === 7 && move.tc === 7)) nextCastling.wK = false;
  if ((move.fr === 0 && move.fc === 0) || (move.tr === 0 && move.tc === 0)) nextCastling.bQ = false;
  if ((move.fr === 0 && move.fc === 7) || (move.tr === 0 && move.tc === 7)) nextCastling.bK = false;

  const nextEnPassant = move.doublePush
    ? { r: (move.fr + move.tr) / 2, c: move.fc }
    : null;

  return { board: nextBoard, castling: nextCastling, enPassant: nextEnPassant, captured };
}

function generateLegalMoves(board, color, castling, enPassant) {
  const pseudo = generatePseudoMoves(board, color, castling, enPassant);
  const legal = [];
  for (const move of pseudo) {
    const sim = executeMoveOnPosition(board, castling, move, 'q');
    if (!isKingInCheck(sim.board, color)) {
      legal.push(move);
    }
  }
  return legal;
}

function buildLegalMovesMap(legalMoves) {
  const map = {};
  for (const m of legalMoves) {
    const fromSq = toSquare(m.fr, m.fc);
    const toSq = toSquare(m.tr, m.tc);
    if (!map[fromSq]) map[fromSq] = [];
    if (!map[fromSq].includes(toSq)) map[fromSq].push(toSq);
  }
  return map;
}

function isInsufficientMaterial(board) {
  const pieces = [];
  for (let r = 0; r < 8; r += 1) {
    for (let c = 0; c < 8; c += 1) {
      const p = board[r][c];
      if (!p || typeOf(p) === 'K') continue;
      pieces.push({ p, type: typeOf(p), color: colorOf(p), sqColor: (r + c) % 2 });
    }
  }
  if (pieces.length === 0) return true; // K vs K
  if (pieces.length === 1 && (pieces[0].type === 'N' || pieces[0].type === 'B')) return true; // K+B/N vs K
  if (
    pieces.length === 2 &&
    pieces[0].type === 'B' &&
    pieces[1].type === 'B' &&
    pieces[0].color !== pieces[1].color &&
    pieces[0].sqColor === pieces[1].sqColor
  ) {
    return true; // K+B vs K+B same color bishops
  }
  return false;
}

function positionKey(board, turn, castling, enPassant) {
  const rows = board.map((r) => r.map((c) => c || '.').join(',')).join('/');
  const cast = `${castling.wK ? 'K' : ''}${castling.wQ ? 'Q' : ''}${castling.bK ? 'k' : ''}${castling.bQ ? 'q' : ''}`;
  const ep = enPassant ? toSquare(enPassant.r, enPassant.c) : '-';
  return `${rows}|${turn}|${cast}|${ep}`;
}

export function create(seats = 2, _options = {}) {
  const playerCount = resolvePlayerCount(seats);
  const board = createInitialBoard();
  const castling = { wK: true, wQ: true, bK: true, bQ: true };
  const enPassant = null;
  const key = positionKey(board, 0, castling, enPassant);

  return {
    playerCount,
    board,
    turn: 0, // 0 = White, 1 = Black
    castling,
    enPassant,
    inCheck: false,
    lastMove: null,
    captured: { w: [], b: [] },
    moveCount: 0,
    halfMoveClock: 0,
    positionCounts: { [key]: 1 },
    finished: false,
    winnerSeat: null,
    draw: false,
    endReason: null
  };
}

export function apply(state, seat, action) {
  if (!state || typeof state !== 'object') {
    throw new Error('Trạng thái ván cờ không hợp lệ');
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

  if (action.kind !== 'move') {
    throw new Error('Hành động Cờ Vua không được hỗ trợ');
  }
  if (seat !== state.turn) {
    throw new Error('Chưa tới lượt của bạn');
  }

  const fromPos = parseSquare(action.from);
  const toPos = parseSquare(action.to);
  if (!fromPos || !toPos) {
    throw new Error('Tọa độ ô cờ không hợp lệ');
  }

  let promo = 'q';
  if (action.promotion !== undefined && action.promotion !== null && action.promotion !== '') {
    const pLower = String(action.promotion).toLowerCase();
    if (!VALID_PROMOS.has(pLower)) {
      throw new Error('Quân phong cấp không hợp lệ');
    }
    promo = pLower;
  }

  const color = seatColor(seat);
  const legal = generateLegalMoves(state.board, color, state.castling, state.enPassant);
  const matched = legal.find(
    (m) => m.fr === fromPos.r && m.fc === fromPos.c && m.tr === toPos.r && m.tc === toPos.c
  );
  if (!matched) {
    throw new Error('Nước đi không hợp lệ theo luật Cờ Vua');
  }

  const movingPiece = state.board[matched.fr][matched.fc];
  const next = executeMoveOnPosition(state.board, state.castling, matched, promo);

  state.board = next.board;
  state.castling = next.castling;
  state.enPassant = next.enPassant;
  state.moveCount += 1;
  state.lastMove = {
    from: toSquare(matched.fr, matched.fc),
    to: toSquare(matched.tr, matched.tc)
  };

  if (next.captured) {
    state.captured[color].push(next.captured);
  }

  if (typeOf(movingPiece) === 'P' || next.captured) {
    state.halfMoveClock = 0;
  } else {
    state.halfMoveClock += 1;
  }

  const nextTurn = 1 - seat;
  const nextColor = seatColor(nextTurn);
  state.turn = nextTurn;
  state.inCheck = isKingInCheck(state.board, nextColor);

  const key = positionKey(state.board, nextTurn, state.castling, state.enPassant);
  state.positionCounts[key] = (state.positionCounts[key] || 0) + 1;

  const events = [
    {
      kind: 'move',
      seat,
      from: state.lastMove.from,
      to: state.lastMove.to,
      piece: movingPiece,
      captured: next.captured,
      castle: matched.castle || null,
      enPassant: Boolean(matched.enPassant),
      promotion: matched.isPromotion ? promo : null,
      inCheck: state.inCheck
    }
  ];

  const nextLegal = generateLegalMoves(state.board, nextColor, state.castling, state.enPassant);
  if (nextLegal.length === 0) {
    state.finished = true;
    if (state.inCheck) {
      state.winnerSeat = seat;
      state.draw = false;
      state.endReason = 'checkmate';
      events.push({ kind: 'checkmate', winnerSeat: seat });
    } else {
      state.winnerSeat = null;
      state.draw = true;
      state.endReason = 'stalemate';
      events.push({ kind: 'draw', reason: 'stalemate' });
    }
  } else if (isInsufficientMaterial(state.board)) {
    state.finished = true;
    state.winnerSeat = null;
    state.draw = true;
    state.endReason = 'insufficient_material';
    events.push({ kind: 'draw', reason: 'insufficient_material' });
  } else if (state.halfMoveClock >= 100) {
    state.finished = true;
    state.winnerSeat = null;
    state.draw = true;
    state.endReason = 'fifty_move_rule';
    events.push({ kind: 'draw', reason: 'fifty_move_rule' });
  } else if (state.positionCounts[key] >= 3) {
    state.finished = true;
    state.winnerSeat = null;
    state.draw = true;
    state.endReason = 'threefold_repetition';
    events.push({ kind: 'draw', reason: 'threefold_repetition' });
  }

  return { state, events };
}

function evaluateBoard(board, perspectiveColor) {
  let whiteScore = 0;
  for (let r = 0; r < 8; r += 1) {
    for (let c = 0; c < 8; c += 1) {
      const p = board[r][c];
      if (!p) continue;
      const col = colorOf(p);
      const t = typeOf(p);
      const pstRow = col === 'w' ? r : 7 - r;
      const val = PIECE_VALUES[t] + PST[t][pstRow][c];
      if (col === 'w') whiteScore += val;
      else whiteScore -= val;
    }
  }
  return perspectiveColor === 'w' ? whiteScore : -whiteScore;
}

function orderMoves(board, moves) {
  return [...moves].sort((a, b) => {
    const scoreOf = (m) => {
      let s = 0;
      if (m.capture) {
        const victim = PIECE_VALUES[typeOf(m.capture)] || 100;
        const attacker = PIECE_VALUES[typeOf(board[m.fr][m.fc])] || 100;
        s += 1000 + victim * 10 - attacker;
      }
      if (m.isPromotion) s += 900;
      if (m.castle) s += 80;
      return s;
    };
    return scoreOf(b) - scoreOf(a);
  });
}

function alphaBeta(board, castling, enPassant, color, depth, alpha, beta, ply) {
  const legal = generateLegalMoves(board, color, castling, enPassant);
  if (legal.length === 0) {
    if (isKingInCheck(board, color)) {
      return -100000 + ply;
    }
    return 0; // stalemate
  }
  if (isInsufficientMaterial(board)) {
    return 0;
  }
  if (depth <= 0) {
    return evaluateBoard(board, color);
  }

  const ordered = orderMoves(board, legal);
  const nextColor = oppColor(color);
  let best = -Infinity;

  for (const move of ordered) {
    const next = executeMoveOnPosition(board, castling, move, 'q');
    const score = -alphaBeta(next.board, next.castling, next.enPassant, nextColor, depth - 1, -beta, -alpha, ply + 1);
    if (score > best) best = score;
    if (best > alpha) alpha = best;
    if (alpha >= beta) break;
  }

  return best;
}

export function botMove(state, seat) {
  if (!state || state.finished || state.turn !== seat) {
    return null;
  }
  const color = seatColor(seat);
  const nextColor = oppColor(color);
  const legal = generateLegalMoves(state.board, color, state.castling, state.enPassant);
  if (legal.length === 0) return null;

  const ordered = orderMoves(state.board, legal);
  let bestMove = ordered[0];
  let bestScore = -Infinity;
  let alpha = -Infinity;
  const beta = Infinity;

  for (const move of ordered) {
    const next = executeMoveOnPosition(state.board, state.castling, move, 'q');
    // Depth-2 search: current move (ply 1) + opponent response (depth 1 -> ply 2) + quiet leaf evaluation
    let score = -alphaBeta(next.board, next.castling, next.enPassant, nextColor, 1, -beta, -alpha, 1);

    // Discourage passive repetition unless clearly behind (defending for a draw)
    const key = positionKey(next.board, 1 - seat, next.castling, next.enPassant);
    const reps = state.positionCounts[key] || 0;
    if (reps >= 2 && score > -150) {
      score -= 250;
    } else if (reps >= 1 && score > -100) {
      score -= 45;
    }

    if (score > bestScore) {
      bestScore = score;
      bestMove = move;
    }
    if (score > alpha) alpha = score;
  }

  const action = {
    kind: 'move',
    from: toSquare(bestMove.fr, bestMove.fc),
    to: toSquare(bestMove.tr, bestMove.tc)
  };
  if (bestMove.isPromotion) {
    action.promotion = 'q';
  }
  return action;
}

export function viewFor(state, _seat) {
  const color = seatColor(state.turn);
  const legal = state.finished
    ? []
    : generateLegalMoves(state.board, color, state.castling, state.enPassant);

  return {
    board: cloneBoard(state.board),
    turn: state.turn,
    inCheck: state.inCheck,
    legalMoves: buildLegalMovesMap(legal),
    lastMove: state.lastMove ? { ...state.lastMove } : null,
    captured: {
      w: [...state.captured.w],
      b: [...state.captured.b]
    },
    moveCount: state.moveCount,
    finished: state.finished,
    winnerSeat: state.winnerSeat,
    endReason: state.endReason
  };
}

export function result(state) {
  if (!state || !state.finished) return null;
  if (state.draw) {
    const reasonText = {
      stalemate: 'Hòa cờ — hết nước đi hợp lệ',
      insufficient_material: 'Hòa cờ — không đủ lực chiếu bí',
      fifty_move_rule: 'Hòa cờ — luật 50 nước',
      threefold_repetition: 'Hòa cờ — lặp lại thế cờ 3 lần'
    }[state.endReason] || 'Hòa cờ';
    return {
      winnerSeats: [],
      draw: true,
      rankings: [0, 1],
      summary: reasonText
    };
  }
  const loser = 1 - state.winnerSeat;
  const sideLabel = state.winnerSeat === 0 ? 'Trắng' : 'Đen';
  return {
    winnerSeats: [state.winnerSeat],
    draw: false,
    rankings: [state.winnerSeat, loser],
    summary: state.endReason === 'resign'
      ? `${sideLabel} thắng do đối thủ xin thua`
      : `${sideLabel} thắng chiếu bí`
  };
}

export const meta = {
  id: 'phom',
  name: 'Phỏm',
  category: 'cards',
  badge: 'Đấu trí',
  minPlayers: 2,
  maxPlayers: 4,
  tagline: '4 vòng · Ăn, hạ phỏm, gửi bài & Ù',
  rules: []
};

const RANKS = ['A', '2', '3', '4', '5', '6', '7', '8', '9', '10', 'J', 'Q', 'K'];
const SUITS = ['S', 'C', 'D', 'H'];
const RANK_VAL = Object.fromEntries(RANKS.map((r, i) => [r, i + 1])); // A=1 .. K=13
const SUIT_IDX = Object.fromEntries(SUITS.map((s, i) => [s, i]));

function resolvePlayerCount(seats) {
  const count = Array.isArray(seats) ? seats.length : (typeof seats === 'number' ? seats : 4);
  if (!Number.isInteger(count) || count < 2 || count > 4) {
    throw new Error('Phỏm yêu cầu từ 2 đến 4 người chơi');
  }
  return count;
}

function parseCard(card) {
  if (typeof card !== 'string' || card.length < 2 || card.length > 3) return null;
  const suit = card[card.length - 1];
  const rank = card.slice(0, -1);
  if (!(rank in RANK_VAL) || !(suit in SUIT_IDX)) return null;
  const val = RANK_VAL[rank];
  const suitIdx = SUIT_IDX[suit];
  return { card, rank, suit, val, suitIdx, order: val * 4 + suitIdx };
}

function cardValue(card) {
  const p = parseCard(card);
  return p ? p.val : 0;
}

function sortCards(cards) {
  return [...cards].sort((a, b) => parseCard(a).order - parseCard(b).order);
}

function createDeck() {
  const deck = [];
  for (const r of RANKS) {
    for (const s of SUITS) {
      deck.push(`${r}${s}`);
    }
  }
  return deck;
}

function shuffleDeck(deck, rng) {
  const arr = [...deck];
  const rand = typeof rng === 'function' ? rng : Math.random;
  for (let i = arr.length - 1; i > 0; i -= 1) {
    const j = Math.floor(Math.max(0, Math.min(0.999999999, rand())) * (i + 1));
    [arr[i], arr[j]] = [arr[j], arr[i]];
  }
  return arr;
}

export function isValidMeld(cards) {
  if (!Array.isArray(cards) || cards.length < 3) return false;
  const parsed = [];
  const seen = new Set();
  for (const c of cards) {
    if (seen.has(c)) return false;
    const p = parseCard(c);
    if (!p) return false;
    seen.add(c);
    parsed.push(p);
  }

  // Phỏm ngang (Set): 3 or 4 cards of identical rank
  if (parsed.length <= 4 && parsed.every((c) => c.val === parsed[0].val)) {
    return true;
  }

  // Phỏm dọc (Run): 3+ consecutive cards of identical suit (A..K)
  const suit = parsed[0].suitIdx;
  if (!parsed.every((c) => c.suitIdx === suit)) return false;
  parsed.sort((a, b) => a.val - b.val);
  for (let i = 1; i < parsed.length; i += 1) {
    if (parsed[i].val !== parsed[i - 1].val + 1) return false;
  }
  return true;
}

export function isUKhan(hand) {
  if (!Array.isArray(hand) || hand.length < 9) return false;
  const parsed = hand.map(parseCard);
  for (let i = 0; i < parsed.length; i += 1) {
    for (let j = i + 1; j < parsed.length; j += 1) {
      if (parsed[i].val === parsed[j].val) return false;
      if (parsed[i].suitIdx === parsed[j].suitIdx && Math.abs(parsed[i].val - parsed[j].val) <= 2) {
        return false;
      }
    }
  }
  return true;
}

export function findOptimalMelds(hand, requiredEaten = [], options = {}) {
  const strictSeparateEaten = options.strictSeparateEaten !== false;
  const cards = sortCards(hand);
  const n = cards.length;
  const parsed = cards.map(parseCard);
  const idxMap = new Map(cards.map((c, i) => [c, i]));
  const totalPoints = parsed.reduce((acc, p) => acc + p.val, 0);

  let reqMask = 0;
  const reqIndices = new Set();
  for (const c of requiredEaten) {
    if (idxMap.has(c)) {
      const idx = idxMap.get(c);
      reqMask |= 1 << idx;
      reqIndices.add(idx);
    }
  }

  const candidates = [];
  const candidateSeen = new Set();

  const addCandidate = (indices) => {
    let mask = 0;
    let pts = 0;
    let eatenCount = 0;
    for (const idx of indices) {
      mask |= 1 << idx;
      pts += parsed[idx].val;
      if (reqIndices.has(idx)) eatenCount += 1;
    }
    if (strictSeparateEaten && eatenCount > 1) return;
    if (candidateSeen.has(mask)) return;
    candidateSeen.add(mask);
    candidates.push({ mask, indices: [...indices], pts, count: indices.length });
  };

  // Sets (3 or 4 of a kind)
  const byVal = new Map();
  for (let i = 0; i < n; i += 1) {
    const v = parsed[i].val;
    if (!byVal.has(v)) byVal.set(v, []);
    byVal.get(v).push(i);
  }
  for (const group of byVal.values()) {
    if (group.length === 3) {
      addCandidate(group);
    } else if (group.length === 4) {
      addCandidate(group);
      for (let skip = 0; skip < 4; skip += 1) {
        addCandidate(group.filter((_, idx) => idx !== skip));
      }
    }
  }

  // Runs (3+ consecutive same suit)
  const bySuit = [[], [], [], []];
  for (let i = 0; i < n; i += 1) {
    bySuit[parsed[i].suitIdx].push(i);
  }
  for (const suitIndices of bySuit) {
    suitIndices.sort((a, b) => parsed[a].val - parsed[b].val);
    for (let i = 0; i < suitIndices.length; i += 1) {
      const run = [suitIndices[i]];
      for (let j = i + 1; j < suitIndices.length; j += 1) {
        if (parsed[suitIndices[j]].val === parsed[run[run.length - 1]].val + 1) {
          run.push(suitIndices[j]);
          if (run.length >= 3) {
            addCandidate(run);
          }
        } else {
          break;
        }
      }
    }
  }

  // Prefer higher-point melds first for faster pruning
  candidates.sort((a, b) => b.pts - a.pts || b.count - a.count);

  let bestFeasible = false;
  let bestDeadwood = Infinity;
  let bestMeldedCount = -1;
  let bestChosen = [];
  const chosen = [];

  function dfs(startIdx, usedMask, meldedPts, meldedCount) {
    if ((usedMask & reqMask) === reqMask) {
      const deadwood = totalPoints - meldedPts;
      if (
        !bestFeasible ||
        deadwood < bestDeadwood ||
        (deadwood === bestDeadwood && meldedCount > bestMeldedCount)
      ) {
        bestFeasible = true;
        bestDeadwood = deadwood;
        bestMeldedCount = meldedCount;
        bestChosen = [...chosen];
      }
    }

    for (let i = startIdx; i < candidates.length; i += 1) {
      const cand = candidates[i];
      if ((usedMask & cand.mask) !== 0) continue;
      chosen.push(cand);
      dfs(i + 1, usedMask | cand.mask, meldedPts + cand.pts, meldedCount + cand.count);
      chosen.pop();
    }
  }

  dfs(0, 0, 0, 0);

  if (!bestFeasible) {
    return {
      feasible: false,
      melds: [],
      deadwood: totalPoints,
      meldedCards: 0
    };
  }

  return {
    feasible: true,
    melds: bestChosen.map((c) => sortCards(c.indices.map((idx) => cards[idx]))),
    deadwood: bestDeadwood,
    meldedCards: bestMeldedCount
  };
}

function prevSeatOf(state, seat) {
  return (seat - 1 + state.playerCount) % state.playerCount;
}

function canSeatEat(state, seat) {
  if (state.finished || state.phase !== 'draw_or_eat' || state.turn !== seat) return false;
  if (!state.lastDiscard) return false;
  if (state.lastDiscard.seat !== prevSeatOf(state, seat)) return false;

  const card = state.lastDiscard.card;
  if (state.hands[seat].includes(card)) return false;

  const testHand = [...state.hands[seat], card];
  const testEaten = [...state.eaten[seat], card];
  const sol = findOptimalMelds(testHand, testEaten, { strictSeparateEaten: true });
  return sol.feasible;
}

function finalizeUWin(state, winnerSeat, winType, denSeat = null) {
  const scores = state.hands.map((hand, s) => {
    if (s === winnerSeat) return 0;
    return hand.reduce((sum, c) => sum + cardValue(c), 0);
  });

  const others = [];
  for (let s = 0; s < state.playerCount; s += 1) {
    if (s !== winnerSeat) others.push(s);
  }
  others.sort((a, b) => {
    if (denSeat !== null) {
      if (a === denSeat) return 1;
      if (b === denSeat) return -1;
    }
    return scores[a] - scores[b] || a - b;
  });

  state.scores = scores;
  state.rankings = [winnerSeat, ...others];
  state.winnerSeat = winnerSeat;
  state.winType = winType;
  state.denSeat = denSeat;
  state.finished = true;
}

function finalizeByPoints(state) {
  const scores = state.hands.map((hand) => hand.reduce((sum, c) => sum + cardValue(c), 0));
  const seats = Array.from({ length: state.playerCount }, (_, i) => i);

  seats.sort((a, b) => {
    const momA = state.melds[a].length === 0 ? 1 : 0;
    const momB = state.melds[b].length === 0 ? 1 : 0;
    if (momA !== momB) return momA - momB;
    if (scores[a] !== scores[b]) return scores[a] - scores[b];
    return a - b;
  });

  const allMom = seats.every((s) => state.melds[s].length === 0);
  state.scores = scores;
  state.rankings = seats;
  state.winnerSeat = seats[0];
  state.winType = allMom ? 'mom_all' : 'points';
  state.finished = true;
}

export function create(seats = 4, options = {}) {
  const playerCount = resolvePlayerCount(seats);
  const deck = Array.isArray(options?.deck) && options.deck.length === 52
    ? [...options.deck]
    : shuffleDeck(createDeck(), options?.rng);

  let cursor = 0;
  const hands = [];
  for (let s = 0; s < playerCount; s += 1) {
    const count = s === 0 ? 10 : 9;
    hands.push(sortCards(deck.slice(cursor, cursor + count)));
    cursor += count;
  }
  const remainingDeck = deck.slice(cursor);

  const state = {
    playerCount,
    phase: 'discard', // Seat 0 starts with 10 cards and discards first
    round: 1,
    turn: 0,
    deck: remainingDeck,
    hands,
    discards: Array.from({ length: playerCount }, () => []),
    eaten: Array.from({ length: playerCount }, () => []),
    eatenFrom: Array.from({ length: playerCount }, () => []),
    melds: Array.from({ length: playerCount }, () => []),
    hasMelded: new Array(playerCount).fill(false),
    turnsCompleted: new Array(playerCount).fill(0),
    lastDiscard: null,
    scores: null,
    rankings: null,
    finished: false,
    winnerSeat: null,
    winType: null,
    denSeat: null,
    lastEvent: null
  };

  // Check instant Ù tròn (seat 0 with 10 cards) or instant Ù (other seats with 9 cards)
  for (let s = 0; s < playerCount; s += 1) {
    const sol = findOptimalMelds(state.hands[s], [], { strictSeparateEaten: true });
    if (sol.feasible && sol.deadwood === 0 && sol.melds.length > 0) {
      state.melds[s] = sol.melds;
      state.hands[s] = [];
      const wt = s === 0 ? 'u_tron' : 'u';
      state.lastEvent = { kind: 'u', seat: s, winType: wt };
      finalizeUWin(state, s, wt);
      return state;
    }
  }

  // Check instant Ù khan (no pairs and no same-suit cards within rank distance 2)
  for (let s = 0; s < playerCount; s += 1) {
    if (isUKhan(state.hands[s])) {
      state.lastEvent = { kind: 'u', seat: s, winType: 'u_khan' };
      finalizeUWin(state, s, 'u_khan');
      return state;
    }
  }

  return state;
}

export function apply(state, seat, action) {
  if (!state || typeof state !== 'object') {
    throw new Error('Trạng thái ván Phỏm không hợp lệ');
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
    const others = [];
    for (let s = 0; s < state.playerCount; s += 1) {
      if (s !== seat) others.push(s);
    }
    state.scores = state.hands.map((hand, s) =>
      s === seat ? 999 : hand.reduce((sum, c) => sum + cardValue(c), 0)
    );
    others.sort((a, b) => state.scores[a] - state.scores[b] || a - b);
    state.rankings = [...others, seat];
    state.winnerSeat = others[0];
    state.winType = 'resign';
    state.finished = true;
    const ev = { kind: 'resign', seat, winnerSeat: state.winnerSeat };
    state.lastEvent = ev;
    return { state, events: [ev] };
  }

  if (seat !== state.turn) {
    throw new Error('Chưa tới lượt của bạn');
  }

  const events = [];

  if (action.kind === 'draw') {
    if (state.phase !== 'draw_or_eat') {
      throw new Error('Hiện không thể bốc nọc');
    }
    if (state.deck.length === 0) {
      throw new Error('Nọc đã hết bài');
    }

    const drawn = state.deck.shift();
    state.hands[seat] = sortCards([...state.hands[seat], drawn]);
    const drawEv = { kind: 'draw', seat };
    events.push(drawEv);
    state.lastEvent = drawEv;

    // Check instant Ù tròn (all 10 cards form valid melds)
    const sol = findOptimalMelds(state.hands[seat], state.eaten[seat], { strictSeparateEaten: true });
    if (sol.feasible && sol.deadwood === 0 && sol.melds.length > 0) {
      state.melds[seat] = sol.melds;
      state.hands[seat] = [];
      const wt = state.eaten[seat].length >= 3 ? 'u_den' : 'u_tron';
      const denSeat = wt === 'u_den' ? state.eatenFrom[seat][state.eatenFrom[seat].length - 1] : null;
      finalizeUWin(state, seat, wt, denSeat);
      const uEv = { kind: 'u', seat, winType: wt, denSeat };
      events.push(uEv);
      state.lastEvent = uEv;
      return { state, events };
    }

    state.phase = 'discard';
    return { state, events };
  }

  if (action.kind === 'eat') {
    if (state.phase !== 'draw_or_eat') {
      throw new Error('Hiện không thể ăn bài');
    }
    if (!canSeatEat(state, seat)) {
      throw new Error('Lá bài rác trước đó không tạo thành phỏm hợp lệ');
    }

    const { seat: fromSeat, card } = state.lastDiscard;
    const prevDiscards = state.discards[fromSeat];
    const idx = prevDiscards.lastIndexOf(card);
    if (idx >= 0) prevDiscards.splice(idx, 1);

    state.hands[seat] = sortCards([...state.hands[seat], card]);
    state.eaten[seat].push(card);
    state.eatenFrom[seat].push(fromSeat);
    state.lastDiscard = null;

    const eatEv = { kind: 'eat', seat, fromSeat, card };
    events.push(eatEv);
    state.lastEvent = eatEv;

    // Check instant Ù tròn / Ù đền (all 10 cards form melds)
    const sol = findOptimalMelds(state.hands[seat], state.eaten[seat], { strictSeparateEaten: true });
    if (sol.feasible && sol.deadwood === 0 && sol.melds.length > 0) {
      state.melds[seat] = sol.melds;
      state.hands[seat] = [];
      const wt = state.eaten[seat].length >= 3 ? 'u_den' : 'u_tron';
      const denSeat = wt === 'u_den' ? fromSeat : null;
      finalizeUWin(state, seat, wt, denSeat);
      const uEv = { kind: 'u', seat, winType: wt, denSeat };
      events.push(uEv);
      state.lastEvent = uEv;
      return { state, events };
    }

    state.phase = 'discard';
    return { state, events };
  }

  if (action.kind === 'discard') {
    if (state.phase !== 'discard') {
      throw new Error('Bạn phải bốc hoặc ăn bài trước khi đánh rác');
    }
    const card = action.card;
    if (typeof card !== 'string' || !state.hands[seat].includes(card)) {
      throw new Error('Lá bài không có trong tay bạn');
    }
    if (state.eaten[seat].includes(card)) {
      throw new Error('Không được đánh lá bài đã ăn');
    }

    const remaining = state.hands[seat].filter((c) => c !== card);
    if (state.eaten[seat].length > 0) {
      const check = findOptimalMelds(remaining, state.eaten[seat], { strictSeparateEaten: true });
      if (!check.feasible) {
        throw new Error('Không được đánh lá làm vỡ phỏm đã ăn');
      }
    }

    state.hands[seat] = remaining;
    state.discards[seat].push(card);
    state.lastDiscard = { seat, card };

    const discardEv = { kind: 'discard', seat, card };
    events.push(discardEv);
    state.lastEvent = discardEv;

    // Check instant Ù (all 9 remaining cards form valid melds with 0 deadwood)
    const sol = findOptimalMelds(state.hands[seat], state.eaten[seat], { strictSeparateEaten: true });
    if (sol.feasible && sol.deadwood === 0 && sol.melds.length > 0) {
      state.melds[seat] = sol.melds;
      state.hands[seat] = [];
      const ate3 = state.eaten[seat].length >= 3;
      const wt = ate3 ? 'u_den' : 'u';
      const denSeat = ate3 ? state.eatenFrom[seat][state.eatenFrom[seat].length - 1] : null;
      finalizeUWin(state, seat, wt, denSeat);
      const uEv = { kind: 'u', seat, winType: wt, denSeat };
      events.push(uEv);
      state.lastEvent = uEv;
      return { state, events };
    }

    if (state.round < 4) {
      state.turnsCompleted[seat] += 1;
      const nextSeat = (seat + 1) % state.playerCount;
      state.turn = nextSeat;
      state.round = state.turnsCompleted[nextSeat] + 1;
      state.phase = 'draw_or_eat';
    } else {
      state.phase = 'meld_send';
    }

    return { state, events };
  }

  if (action.kind === 'meld') {
    if (state.phase !== 'meld_send') {
      throw new Error('Chỉ được hạ phỏm ở vòng 4 sau khi đánh rác');
    }

    const hand = state.hands[seat];
    const handSet = new Set(hand);
    const pendingEaten = state.eaten[seat].filter((c) => handSet.has(c));

    let chosenMelds;
    if (action.melds === null || action.melds === undefined) {
      let sol = findOptimalMelds(hand, pendingEaten, { strictSeparateEaten: true });
      if (!sol.feasible) {
        sol = findOptimalMelds(hand, pendingEaten, { strictSeparateEaten: false });
      }
      chosenMelds = sol.melds;
      if (chosenMelds.length === 0) {
        throw new Error('Không có phỏm hợp lệ để hạ');
      }
    } else {
      if (!Array.isArray(action.melds) || action.melds.length === 0) {
        throw new Error('Danh sách phỏm hạ không hợp lệ');
      }
      const used = new Set();
      chosenMelds = [];
      for (const m of action.melds) {
        if (!isValidMeld(m)) {
          throw new Error('Phỏm hạ không hợp lệ');
        }
        for (const c of m) {
          if (!handSet.has(c)) {
            throw new Error('Phỏm chứa lá bài không có trong tay');
          }
          if (used.has(c)) {
            throw new Error('Không được dùng trùng 1 lá cho hai phỏm');
          }
          used.add(c);
        }
        chosenMelds.push(sortCards(m));
      }

      const remHand = hand.filter((c) => !used.has(c));
      const remEaten = pendingEaten.filter((c) => !used.has(c));
      if (remEaten.length > 0) {
        const check = findOptimalMelds(remHand, remEaten, { strictSeparateEaten: false });
        if (!check.feasible) {
          throw new Error('Phải hạ phỏm chứa toàn bộ các lá bài đã ăn');
        }
      }
    }

    const meldedSet = new Set(chosenMelds.flat());
    state.hands[seat] = hand.filter((c) => !meldedSet.has(c));
    for (const m of chosenMelds) {
      state.melds[seat].push(m);
    }
    const remainingEaten = state.eaten[seat].filter((c) => state.hands[seat].includes(c));
    state.hasMelded[seat] = remainingEaten.length === 0;

    const meldEv = { kind: 'meld', seat, melds: chosenMelds.map((m) => [...m]) };
    events.push(meldEv);
    state.lastEvent = meldEv;

    if (state.hands[seat].length === 0 && state.melds[seat].length > 0) {
      const ate3 = state.eaten[seat].length >= 3;
      const wt = ate3 ? 'u_den' : 'u';
      const denSeat = ate3 ? state.eatenFrom[seat][state.eatenFrom[seat].length - 1] : null;
      finalizeUWin(state, seat, wt, denSeat);
      const uEv = { kind: 'u', seat, winType: wt, denSeat };
      events.push(uEv);
      state.lastEvent = uEv;
    }

    return { state, events };
  }

  if (action.kind === 'send') {
    if (state.phase !== 'meld_send') {
      throw new Error('Chỉ được gửi bài trong giai đoạn hạ phỏm');
    }
    if (state.melds[seat].length === 0) {
      throw new Error('Bạn chưa có phỏm nên không thể gửi bài');
    }
    const { card, targetSeat, meldIndex } = action;
    if (typeof card !== 'string' || !state.hands[seat].includes(card)) {
      throw new Error('Lá bài gửi không có trong tay bạn');
    }
    if (state.eaten[seat].includes(card)) {
      throw new Error('Không được gửi lá bài đã ăn');
    }
    if (!Number.isInteger(targetSeat) || targetSeat < 0 || targetSeat >= state.playerCount) {
      throw new Error('Người nhận gửi bài không hợp lệ');
    }
    if (!Number.isInteger(meldIndex) || meldIndex < 0 || meldIndex >= state.melds[targetSeat].length) {
      throw new Error('Phỏm nhận gửi bài không tồn tại');
    }

    const targetMeld = state.melds[targetSeat][meldIndex];
    const extended = [...targetMeld, card];
    if (!isValidMeld(extended)) {
      throw new Error('Lá bài không thể ghép vào phỏm này');
    }

    const hand = state.hands[seat];
    const remaining = hand.filter((c) => c !== card);
    const remEaten = (state.eaten[seat] || []).filter((c) => remaining.includes(c));
    if (remEaten.length > 0 && !findOptimalMelds(remaining, remEaten, { strictSeparateEaten: false }).feasible) {
      throw new Error('Không được gửi lá bài làm vỡ phỏm đã ăn');
    }

    state.hands[seat] = remaining;
    state.melds[targetSeat][meldIndex] = sortCards(extended);

    const sendEv = { kind: 'send', seat, card, targetSeat, meldIndex };
    events.push(sendEv);
    state.lastEvent = sendEv;

    if (state.hands[seat].length === 0) {
      const ate3 = state.eaten[seat].length >= 3;
      const wt = ate3 ? 'u_den' : 'u';
      const denSeat =
        ate3 && state.eatenFrom[seat].length > 0
          ? state.eatenFrom[seat][state.eatenFrom[seat].length - 1]
          : null;
      finalizeUWin(state, seat, wt, denSeat);
      const uEv = { kind: 'u', seat, winType: wt, denSeat };
      events.push(uEv);
      state.lastEvent = uEv;
    }

    return { state, events };
  }

  if (action.kind === 'finish_turn') {
    if (state.phase !== 'meld_send') {
      throw new Error('Hiện không thể kết thúc lượt hạ phỏm');
    }

    const unmeldedEaten = state.eaten[seat].filter((c) => state.hands[seat].includes(c));
    if (unmeldedEaten.length > 0) {
      throw new Error('Bạn phải hạ phỏm chứa toàn bộ lá bài đã ăn trước khi kết thúc lượt');
    }

    state.hasMelded[seat] = true;
    state.turnsCompleted[seat] += 1;

    const doneEv = { kind: 'finish_turn', seat };
    events.push(doneEv);
    state.lastEvent = doneEv;

    if (state.turnsCompleted.every((t) => t >= 4)) {
      finalizeByPoints(state);
      const endEv = {
        kind: 'finish',
        winnerSeat: state.winnerSeat,
        winType: state.winType,
        scores: [...state.scores]
      };
      events.push(endEv);
      state.lastEvent = endEv;
    } else {
      const nextSeat = (seat + 1) % state.playerCount;
      state.turn = nextSeat;
      state.round = state.turnsCompleted[nextSeat] + 1;
      state.phase = 'draw_or_eat';
    }

    return { state, events };
  }

  throw new Error('Hành động Phỏm không được hỗ trợ');
}

function countCaSynergy(remainingCards) {
  const parsed = remainingCards.map(parseCard);
  let bonus = 0;
  for (let i = 0; i < parsed.length; i += 1) {
    for (let j = i + 1; j < parsed.length; j += 1) {
      if (parsed[i].val === parsed[j].val) {
        bonus += 7;
      } else if (parsed[i].suitIdx === parsed[j].suitIdx) {
        const diff = Math.abs(parsed[i].val - parsed[j].val);
        if (diff === 1) bonus += 8;
        else if (diff === 2) bonus += 4;
      }
    }
  }
  return bonus;
}

export function botMove(state, seat) {
  if (!state || state.finished || state.turn !== seat) {
    return null;
  }

  if (state.phase === 'draw_or_eat') {
    if (canSeatEat(state, seat)) {
      return { kind: 'eat' };
    }
    return { kind: 'draw' };
  }

  if (state.phase === 'discard') {
    const hand = state.hands[seat];
    const eatenSet = new Set(state.eaten[seat]);

    let bestCard = null;
    let bestScore = -Infinity;

    for (const card of hand) {
      if (eatenSet.has(card)) continue;
      const remaining = hand.filter((c) => c !== card);
      const sol = findOptimalMelds(remaining, state.eaten[seat], { strictSeparateEaten: true });
      if (state.eaten[seat].length > 0 && !sol.feasible) continue;

      if (sol.feasible && sol.deadwood === 0 && sol.melds.length > 0) {
        return { kind: 'discard', card };
      }

      const meldedSet = new Set(sol.melds.flat());
      const deadCards = remaining.filter((c) => !meldedSet.has(c));
      const caBonus = countCaSynergy(deadCards);
      // Lower deadwood, more melded cards, stronger cạ among remaining deadwood, discard high isolated cards
      const score = -sol.deadwood * 12 + sol.meldedCards * 45 + caBonus * 2 + cardValue(card) * 1.5;

      if (score > bestScore) {
        bestScore = score;
        bestCard = card;
      }
    }

    if (!bestCard) {
      bestCard = hand.find((c) => !eatenSet.has(c)) || hand[hand.length - 1];
    }
    return { kind: 'discard', card: bestCard };
  }

  if (state.phase === 'meld_send') {
    const hand = state.hands[seat];
    const pendingEaten = state.eaten[seat].filter((c) => hand.includes(c));

    let sol = findOptimalMelds(hand, pendingEaten, { strictSeparateEaten: true });
    if (!sol.feasible && pendingEaten.length > 0) {
      sol = findOptimalMelds(hand, pendingEaten, { strictSeparateEaten: false });
    }
    if (sol.feasible && sol.melds.length > 0) {
      return { kind: 'meld', melds: null };
    }

    // Try sending highest-value card to any valid meld on table
    if (state.melds[seat].length > 0 && hand.length > 0) {
      const eatenSet = new Set(state.eaten[seat]);
      const sortedDesc = [...hand].sort((a, b) => cardValue(b) - cardValue(a));
      for (const card of sortedDesc) {
        if (eatenSet.has(card)) continue;
        if (pendingEaten.length > 0) {
          const remaining = hand.filter((c) => c !== card);
          const remEaten = pendingEaten.filter((c) => remaining.includes(c));
          if (remEaten.length > 0 && !findOptimalMelds(remaining, remEaten, { strictSeparateEaten: false }).feasible) {
            continue;
          }
        }
        for (let targetSeat = 0; targetSeat < state.playerCount; targetSeat += 1) {
          for (let meldIndex = 0; meldIndex < state.melds[targetSeat].length; meldIndex += 1) {
            if (isValidMeld([...state.melds[targetSeat][meldIndex], card])) {
              return { kind: 'send', card, targetSeat, meldIndex };
            }
          }
        }
      }
    }

    return { kind: 'finish_turn' };
  }

  return null;
}

export function viewFor(state, seat) {
  const validSeat = Number.isInteger(seat) && seat >= 0 && seat < state.playerCount;
  let suggestedMelds = [];
  if (validSeat && !state.finished) {
    const hand = state.hands[seat];
    const pendingEaten = state.eaten[seat].filter((c) => hand.includes(c));
    let sol = findOptimalMelds(hand, pendingEaten, { strictSeparateEaten: true });
    if (!sol.feasible) {
      sol = findOptimalMelds(hand, pendingEaten, { strictSeparateEaten: false });
    }
    suggestedMelds = sol.melds;
  }

  return {
    phase: state.phase,
    round: state.round,
    turn: state.turn,
    deckCount: state.deck.length,
    myHand: validSeat ? [...state.hands[seat]] : [],
    handCounts: state.hands.map((h) => h.length),
    discards: state.discards.map((d) => [...d]),
    eaten: state.eaten.map((e) => [...e]),
    melds: state.melds.map((ms) => ms.map((m) => [...m])),
    canEat: validSeat ? canSeatEat(state, seat) : false,
    lastDiscard: state.lastDiscard ? { ...state.lastDiscard } : null,
    suggestedMelds,
    scores: state.scores ? [...state.scores] : null,
    finished: state.finished,
    winnerSeat: state.winnerSeat,
    winType: state.winType,
    lastEvent: state.lastEvent ? { ...state.lastEvent } : null,
    revealedHands: state.finished ? state.hands.map((h) => [...h]) : null
  };
}

export function result(state) {
  if (!state || !state.finished) return null;

  const summaryMap = {
    u: 'Thắng Ù Phỏm',
    u_tron: 'Thắng Ù tròn (10 lá)',
    u_khan: 'Thắng Ù khan',
    u_den: 'Thắng Ù đền làng (ăn 3 cây)',
    mom_all: 'Cả bàn bị cháy — thắng theo điểm rác thấp nhất',
    resign: 'Thắng do đối thủ xin thua',
    points: 'Thắng tính điểm rác sau 4 vòng'
  };

  return {
    winnerSeats: state.winnerSeat !== null ? [state.winnerSeat] : [],
    draw: false,
    rankings: state.rankings ? [...state.rankings] : [state.winnerSeat],
    summary: summaryMap[state.winType] || 'Kết thúc ván Phỏm'
  };
}

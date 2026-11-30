export const meta = {
  id: 'tlmb',
  name: 'Tiến Lên Miền Bắc',
  category: 'cards',
  badge: 'Kinh điển',
  minPlayers: 2,
  maxPlayers: 4,
  tagline: 'Đồng chất, cùng màu · Tứ quý chặt 2',
  rules: []
};

const RANKS = ['3', '4', '5', '6', '7', '8', '9', '10', 'J', 'Q', 'K', 'A', '2'];
const SUITS = ['S', 'C', 'D', 'H'];
const RANK_MAP = Object.fromEntries(RANKS.map((r, i) => [r, i]));
const SUIT_MAP = Object.fromEntries(SUITS.map((s, i) => [s, i]));
const TWO_RANK = RANK_MAP['2']; // 12

function resolvePlayerCount(seats) {
  const count = Array.isArray(seats) ? seats.length : (typeof seats === 'number' ? seats : 4);
  if (!Number.isInteger(count) || count < 2 || count > 4) {
    throw new Error('Tiến Lên Miền Bắc yêu cầu từ 2 đến 4 người chơi');
  }
  return count;
}

function parseCard(card) {
  if (typeof card !== 'string' || card.length < 2 || card.length > 3) return null;
  const suit = card[card.length - 1];
  const rank = card.slice(0, -1);
  if (!(rank in RANK_MAP) || !(suit in SUIT_MAP)) return null;
  const rankIdx = RANK_MAP[rank];
  const suitIdx = SUIT_MAP[suit];
  const color = suitIdx < 2 ? 'black' : 'red';
  return { card, rank, suit, rankIdx, suitIdx, color, order: rankIdx * 4 + suitIdx };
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

export function classifyCombo(cards) {
  if (!Array.isArray(cards) || cards.length === 0) return null;
  const parsed = [];
  const seen = new Set();
  for (const c of cards) {
    if (seen.has(c)) return null;
    const p = parseCard(c);
    if (!p) return null;
    seen.add(c);
    parsed.push(p);
  }
  parsed.sort((a, b) => a.order - b.order);
  const len = parsed.length;

  // Single
  if (len === 1) {
    const c = parsed[0];
    return {
      type: 'single',
      rank: c.rankIdx,
      suit: c.suitIdx,
      color: c.color,
      isTwo: c.rankIdx === TWO_RANK,
      length: 1
    };
  }

  // Pair: strict Miền Bắc — same rank AND same color (♥♦ red or ♠♣ black)
  if (len === 2) {
    if (parsed[0].rankIdx === parsed[1].rankIdx && parsed[0].color === parsed[1].color) {
      return {
        type: 'pair',
        rank: parsed[0].rankIdx,
        color: parsed[0].color,
        isTwo: parsed[0].rankIdx === TWO_RANK,
        length: 2
      };
    }
    return null;
  }

  // Triple: 3 cards of same rank, tracks exact 3-suit bitmask
  if (len === 3 && parsed.every((c) => c.rankIdx === parsed[0].rankIdx)) {
    const suitMask = parsed.reduce((mask, c) => mask | (1 << c.suitIdx), 0);
    return {
      type: 'triple',
      rank: parsed[0].rankIdx,
      suitMask,
      isTwo: parsed[0].rankIdx === TWO_RANK,
      length: 3
    };
  }

  // Quad (Tứ quý): 4 cards of same rank
  if (len === 4 && parsed.every((c) => c.rankIdx === parsed[0].rankIdx)) {
    return {
      type: 'quad',
      rank: parsed[0].rankIdx,
      isTwo: parsed[0].rankIdx === TWO_RANK,
      length: 4
    };
  }

  // Straight (Sảnh đồng chất): length >= 3, no 2, exact same suit, consecutive ranks
  if (len >= 3) {
    const suit = parsed[0].suitIdx;
    let validStraight = true;
    for (let i = 0; i < len; i += 1) {
      if (parsed[i].rankIdx === TWO_RANK || parsed[i].suitIdx !== suit) {
        validStraight = false;
        break;
      }
      if (i > 0 && parsed[i].rankIdx !== parsed[i - 1].rankIdx + 1) {
        validStraight = false;
        break;
      }
    }
    if (validStraight) {
      return {
        type: 'straight',
        rank: parsed[len - 1].rankIdx,
        minRank: parsed[0].rankIdx,
        suit,
        isTwo: false,
        length: len
      };
    }
  }

  return null;
}

export function canBeat(prevCombo, nextCombo) {
  if (!nextCombo) return false;
  if (!prevCombo) return true;

  if (prevCombo.type === 'single') {
    if (nextCombo.type === 'quad') {
      return Boolean(prevCombo.isTwo);
    }
    if (nextCombo.type !== 'single') return false;
    if (prevCombo.isTwo) {
      return nextCombo.isTwo && nextCombo.suit > prevCombo.suit;
    }
    return nextCombo.suit === prevCombo.suit && nextCombo.rank > prevCombo.rank;
  }

  if (prevCombo.type === 'pair') {
    if (nextCombo.type === 'quad') {
      return Boolean(prevCombo.isTwo);
    }
    if (nextCombo.type !== 'pair') return false;
    return nextCombo.color === prevCombo.color && nextCombo.rank > prevCombo.rank;
  }

  if (prevCombo.type === 'triple') {
    return (
      nextCombo.type === 'triple' &&
      nextCombo.suitMask === prevCombo.suitMask &&
      nextCombo.rank > prevCombo.rank
    );
  }

  if (prevCombo.type === 'straight') {
    return (
      nextCombo.type === 'straight' &&
      nextCombo.length === prevCombo.length &&
      nextCombo.suit === prevCombo.suit &&
      nextCombo.rank > prevCombo.rank
    );
  }

  if (prevCombo.type === 'quad') {
    return nextCombo.type === 'quad' && nextCombo.rank > prevCombo.rank;
  }

  return false;
}

function isTwoCard(card) {
  const p = parseCard(card);
  return Boolean(p && p.rankIdx === TWO_RANK);
}

function getActiveSeats(state) {
  const active = [];
  for (let s = 0; s < state.playerCount; s += 1) {
    if (!state.seatFinishedOrder.includes(s) && !state.resigned[s] && state.hands[s].length > 0) {
      active.push(s);
    }
  }
  return active;
}

function nextActiveSeatAfter(state, fromSeat, excludePassed = false) {
  for (let step = 1; step <= state.playerCount; step += 1) {
    const cand = (fromSeat + step) % state.playerCount;
    if (state.seatFinishedOrder.includes(cand) || state.resigned[cand] || state.hands[cand].length === 0) {
      continue;
    }
    if (excludePassed && state.passedSeats.includes(cand)) {
      continue;
    }
    return cand;
  }
  return -1;
}

function collectEndPenalties(state, seat) {
  const hand = state.hands[seat];
  if (!hand || hand.length === 0) return;

  const twos = hand.filter(isTwoCard);
  if (twos.length > 0) {
    state.penalties.push({
      seat,
      kind: 'thoi_2',
      cards: twos
    });
  }

  const byRank = new Map();
  for (const c of hand) {
    const p = parseCard(c);
    if (!byRank.has(p.rankIdx)) byRank.set(p.rankIdx, []);
    byRank.get(p.rankIdx).push(c);
  }
  for (const [rankIdx, group] of byRank.entries()) {
    if (group.length === 4 && rankIdx !== TWO_RANK) {
      state.penalties.push({
        seat,
        kind: 'thoi_tu_quy',
        cards: sortCards(group)
      });
    }
  }
}

function finalizeGame(state) {
  const remaining = [];
  for (let s = 0; s < state.playerCount; s += 1) {
    if (!state.seatFinishedOrder.includes(s) && !state.resigned[s]) {
      remaining.push(s);
    }
  }
  remaining.sort((a, b) => state.hands[a].length - state.hands[b].length);
  for (const s of remaining) {
    collectEndPenalties(state, s);
    state.seatFinishedOrder.push(s);
  }
  for (let s = 0; s < state.playerCount; s += 1) {
    if (!state.seatFinishedOrder.includes(s)) {
      state.seatFinishedOrder.push(s);
    }
  }

  state.finished = true;
  state.winnerSeat = state.seatFinishedOrder[0] ?? null;
  state.currentTrick = null;
  state.passedSeats = [];
  state.mustInclude3S = false;
}

export function create(seats = 4, options = {}) {
  const playerCount = resolvePlayerCount(seats);
  const deck = Array.isArray(options?.deck) && options.deck.length >= playerCount * 13
    ? [...options.deck]
    : shuffleDeck(createDeck(), options?.rng);

  const hands = Array.from({ length: playerCount }, (_, seat) =>
    sortCards(deck.slice(seat * 13, (seat + 1) * 13))
  );

  // Determine starter: seat with 3S, else seat with globally lowest card
  let leadSeat = 0;
  let mustInclude3S = false;
  let found3S = false;
  for (let s = 0; s < playerCount; s += 1) {
    if (hands[s].includes('3S')) {
      leadSeat = s;
      mustInclude3S = true;
      found3S = true;
      break;
    }
  }
  if (!found3S) {
    let minOrder = Infinity;
    for (let s = 0; s < playerCount; s += 1) {
      const firstOrder = parseCard(hands[s][0]).order;
      if (firstOrder < minOrder) {
        minOrder = firstOrder;
        leadSeat = s;
      }
    }
  }

  return {
    playerCount,
    hands,
    turn: leadSeat,
    leadSeat,
    currentTrick: null,
    passedSeats: [],
    seatFinishedOrder: [],
    resigned: new Array(playerCount).fill(false),
    mustInclude3S,
    lastEvent: null,
    finished: false,
    winnerSeat: null,
    penalties: []
  };
}

export function apply(state, seat, action) {
  if (!state || typeof state !== 'object') {
    throw new Error('Trạng thái ván bài không hợp lệ');
  }
  if (state.finished) {
    throw new Error('Ván đấu đã kết thúc');
  }
  if (!Number.isInteger(seat) || seat < 0 || seat >= state.playerCount) {
    throw new Error('Ghế người chơi không hợp lệ');
  }
  if (state.resigned[seat] || state.seatFinishedOrder.includes(seat)) {
    throw new Error('Người chơi này đã kết thúc ván');
  }
  if (!action || typeof action !== 'object') {
    throw new Error('Hành động không hợp lệ');
  }

  if (action.kind === 'resign') {
    state.resigned[seat] = true;
    const ev = { kind: 'resign', seat };
    state.lastEvent = ev;
    const events = [ev];
    const active = getActiveSeats(state);
    if (state.mustInclude3S && !active.some((s) => state.hands[s]?.includes('3S'))) {
      state.mustInclude3S = false;
    }
    if (active.length <= 1) {
      finalizeGame(state);
      events.push({ kind: 'finish', winnerSeat: state.winnerSeat, order: [...state.seatFinishedOrder] });
      return { state, events };
    }
    if (state.turn === seat) {
      if (state.currentTrick && state.currentTrick.seat === seat) {
        state.currentTrick = null;
        state.passedSeats = [];
        const nextLead = nextActiveSeatAfter(state, seat, false);
        state.leadSeat = nextLead;
        state.turn = nextLead;
      } else {
        const nextTurn = nextActiveSeatAfter(state, seat, true);
        if (nextTurn === -1 || (state.currentTrick && nextTurn === state.currentTrick.seat)) {
          const winner = state.currentTrick && active.includes(state.currentTrick.seat)
            ? state.currentTrick.seat
            : nextActiveSeatAfter(state, seat, false);
          state.currentTrick = null;
          state.passedSeats = [];
          state.leadSeat = winner;
          state.turn = winner;
        } else {
          if (!state.currentTrick) {
            state.leadSeat = nextTurn;
          }
          state.turn = nextTurn;
        }
      }
    }
    return { state, events };
  }

  if (seat !== state.turn) {
    throw new Error('Chưa tới lượt của bạn');
  }

  if (action.kind === 'pass') {
    if (!state.currentTrick) {
      throw new Error('Bạn đang cầm cái, không thể bỏ lượt');
    }
    if (!state.passedSeats.includes(seat)) {
      state.passedSeats.push(seat);
    }

    const passEv = { kind: 'pass', seat };
    const events = [passEv];
    state.lastEvent = passEv;

    const active = getActiveSeats(state);
    const trickOwner = state.currentTrick.seat;
    const ownerActive = active.includes(trickOwner);

    const remainingUnpassed = active.filter((s) => !state.passedSeats.includes(s));
    if (ownerActive && remainingUnpassed.length === 1 && remainingUnpassed[0] === trickOwner) {
      state.currentTrick = null;
      state.passedSeats = [];
      state.leadSeat = trickOwner;
      state.turn = trickOwner;
      events.push({ kind: 'trick_reset', leadSeat: trickOwner });
    } else if (!ownerActive && remainingUnpassed.length === 0) {
      const nextLead = nextActiveSeatAfter(state, trickOwner, false);
      state.currentTrick = null;
      state.passedSeats = [];
      state.leadSeat = nextLead;
      state.turn = nextLead;
      events.push({ kind: 'trick_reset', leadSeat: nextLead });
    } else {
      const nextTurn = nextActiveSeatAfter(state, seat, true);
      if (nextTurn === -1) {
        const nextLead = ownerActive ? trickOwner : nextActiveSeatAfter(state, trickOwner, false);
        state.currentTrick = null;
        state.passedSeats = [];
        state.leadSeat = nextLead;
        state.turn = nextLead;
        events.push({ kind: 'trick_reset', leadSeat: nextLead });
      } else {
        state.turn = nextTurn;
      }
    }

    return { state, events };
  }

  if (action.kind === 'play') {
    if (!Array.isArray(action.cards) || action.cards.length === 0) {
      throw new Error('Bạn phải chọn ít nhất 1 lá bài');
    }

    const hand = state.hands[seat];
    const handSet = new Set(hand);
    const seen = new Set();
    for (const c of action.cards) {
      if (typeof c !== 'string' || !handSet.has(c)) {
        throw new Error('Lá bài không có trong tay bạn');
      }
      if (seen.has(c)) {
        throw new Error('Không được chọn trùng lá bài');
      }
      seen.add(c);
    }

    const combo = classifyCombo(action.cards);
    if (!combo) {
      throw new Error('Bộ bài không hợp lệ theo luật Tiến Lên Miền Bắc');
    }

    if (state.mustInclude3S && !seen.has('3S')) {
      throw new Error('Lượt đầu tiên phải đánh kèm lá 3♠');
    }

    const prevTrick = state.currentTrick;
    if (prevTrick && !canBeat(prevTrick.combo, combo)) {
      throw new Error('Bộ bài không chặt được lượt trước theo chuẩn Miền Bắc');
    }

    const emptiesHand = action.cards.length === hand.length;
    const containsTwo = action.cards.some(isTwoCard);
    let forcedTwoPenalty = false;
    if (emptiesHand && containsTwo) {
      if (prevTrick !== null) {
        throw new Error('Không được về bằng lá 2');
      }
      forcedTwoPenalty = true;
    }

    const sortedPlayed = sortCards(action.cards);
    state.hands[seat] = hand.filter((c) => !seen.has(c));
    if (state.mustInclude3S) {
      state.mustInclude3S = false;
    }

    const events = [];
    const isChop =
      prevTrick !== null &&
      combo.type === 'quad' &&
      (prevTrick.combo.isTwo || prevTrick.combo.type === 'quad');

    if (isChop) {
      state.penalties.push({
        seat: prevTrick.seat,
        bySeat: seat,
        kind: 'bi_chat',
        cards: [...prevTrick.cards]
      });
      const chopEv = {
        kind: 'chop',
        seat,
        victimSeat: prevTrick.seat,
        cards: sortedPlayed,
        combo
      };
      events.push(chopEv);
      state.lastEvent = chopEv;
    } else {
      const playEv = { kind: 'play', seat, cards: sortedPlayed, combo };
      events.push(playEv);
      state.lastEvent = playEv;
    }

    if (forcedTwoPenalty) {
      state.penalties.push({
        seat,
        kind: 've_bang_2',
        cards: sortedPlayed
      });
    }

    state.currentTrick = { seat, cards: sortedPlayed, combo };

    if (state.hands[seat].length === 0) {
      state.seatFinishedOrder.push(seat);
      events.push({ kind: 'seat_finished', seat, rank: state.seatFinishedOrder.length });
      const active = getActiveSeats(state);
      if (active.length <= 1) {
        finalizeGame(state);
        events.push({ kind: 'finish', winnerSeat: state.winnerSeat, order: [...state.seatFinishedOrder] });
        return { state, events };
      }
    }

    const active = getActiveSeats(state);
    const remainingUnpassed = active.filter((s) => !state.passedSeats.includes(s));

    if (state.hands[seat].length > 0 && remainingUnpassed.length === 1 && remainingUnpassed[0] === seat) {
      // Everyone else already passed earlier in this trick
      state.currentTrick = null;
      state.passedSeats = [];
      state.leadSeat = seat;
      state.turn = seat;
      events.push({ kind: 'trick_reset', leadSeat: seat });
    } else if (state.hands[seat].length === 0 && remainingUnpassed.length === 0) {
      const nextLead = nextActiveSeatAfter(state, seat, false);
      state.currentTrick = null;
      state.passedSeats = [];
      state.leadSeat = nextLead;
      state.turn = nextLead;
      events.push({ kind: 'trick_reset', leadSeat: nextLead });
    } else {
      const nextTurn = nextActiveSeatAfter(state, seat, true);
      if (nextTurn === -1) {
        const nextLead = active.includes(seat) ? seat : nextActiveSeatAfter(state, seat, false);
        state.currentTrick = null;
        state.passedSeats = [];
        state.leadSeat = nextLead;
        state.turn = nextLead;
        events.push({ kind: 'trick_reset', leadSeat: nextLead });
      } else {
        state.turn = nextTurn;
      }
    }

    return { state, events };
  }

  throw new Error('Hành động Tiến Lên Miền Bắc không được hỗ trợ');
}

function generateAllCombos(hand) {
  const parsed = hand.map(parseCard).sort((a, b) => a.order - b.order);
  const combos = [];

  // Singles
  for (const c of parsed) {
    combos.push({ cards: [c.card], combo: classifyCombo([c.card]) });
  }

  // Group by rank for pairs, triples, quads
  const byRank = new Map();
  for (const c of parsed) {
    if (!byRank.has(c.rankIdx)) byRank.set(c.rankIdx, []);
    byRank.get(c.rankIdx).push(c);
  }

  for (const group of byRank.values()) {
    // Pairs (strict same color)
    const blacks = group.filter((c) => c.color === 'black');
    const reds = group.filter((c) => c.color === 'red');
    if (blacks.length === 2) {
      const cards = [blacks[0].card, blacks[1].card];
      combos.push({ cards, combo: classifyCombo(cards) });
    }
    if (reds.length === 2) {
      const cards = [reds[0].card, reds[1].card];
      combos.push({ cards, combo: classifyCombo(cards) });
    }

    // Triples
    if (group.length === 3) {
      const cards = group.map((c) => c.card);
      combos.push({ cards, combo: classifyCombo(cards) });
    } else if (group.length === 4) {
      for (let skip = 0; skip < 4; skip += 1) {
        const cards = group.filter((_, idx) => idx !== skip).map((c) => c.card);
        combos.push({ cards, combo: classifyCombo(cards) });
      }
      const quadCards = group.map((c) => c.card);
      combos.push({ cards: quadCards, combo: classifyCombo(quadCards) });
    }
  }

  // Same-suit straights (no 2, length >= 3)
  const bySuit = [[], [], [], []];
  for (const c of parsed) {
    if (c.rankIdx !== TWO_RANK) {
      bySuit[c.suitIdx].push(c);
    }
  }
  for (const suitCards of bySuit) {
    suitCards.sort((a, b) => a.rankIdx - b.rankIdx);
    for (let i = 0; i < suitCards.length; i += 1) {
      const run = [suitCards[i]];
      for (let j = i + 1; j < suitCards.length; j += 1) {
        if (suitCards[j].rankIdx === run[run.length - 1].rankIdx + 1) {
          run.push(suitCards[j]);
          if (run.length >= 3) {
            const cards = run.map((c) => c.card);
            combos.push({ cards, combo: classifyCombo(cards) });
          }
        } else {
          break;
        }
      }
    }
  }

  return combos;
}

export function botMove(state, seat) {
  if (!state || state.finished || state.turn !== seat) {
    return null;
  }

  const hand = state.hands[seat];
  if (!hand || hand.length === 0) return null;

  const allCombos = generateAllCombos(hand);
  const quadRanks = new Set();
  for (const item of allCombos) {
    if (item.combo.type === 'quad') quadRanks.add(item.combo.rank);
  }

  if (!state.currentTrick) {
    let legal = allCombos;
    if (state.mustInclude3S && hand.includes('3S')) {
      legal = legal.filter((item) => item.cards.includes('3S'));
    }
    if (legal.length === 0) {
      legal = allCombos;
    }
    if (legal.length === 0) {
      return null;
    }

    // Immediate clean win (without ending on 2)
    const cleanWin = legal.find((item) => item.cards.length === hand.length && !item.combo.isTwo);
    if (cleanWin) {
      return { kind: 'play', cards: cleanWin.cards };
    }

    // If hand has a 2 plus 1 other combo that wins right after, play the 2 first so we don't end with 2!
    const nonTwos = hand.filter((c) => !isTwoCard(c));
    if (nonTwos.length > 0 && nonTwos.length < hand.length && hand.length <= 4 && !state.mustInclude3S) {
      const twoPlay = legal.find((item) => item.combo.isTwo && item.cards.length < hand.length);
      if (twoPlay && classifyCombo(nonTwos)) {
        return { kind: 'play', cards: twoPlay.cards };
      }
    }

    // Score leading plays: prefer shedding longer low combos, avoid breaking quads or leaving only 2s
    let best = legal[0];
    let bestScore = -Infinity;
    for (const item of legal) {
      const { combo, cards } = item;
      const remaining = hand.filter((c) => !cards.includes(c));
      const leavesOnlyTwos = remaining.length > 0 && remaining.every(isTwoCard);
      const breaksQuad = combo.type !== 'quad' && cards.some((c) => quadRanks.has(parseCard(c).rankIdx));

      let score = 0;
      if (combo.type === 'straight') score += 60 + combo.length * 14 - combo.rank * 3;
      else if (combo.type === 'triple') score += 50 - combo.rank * 3;
      else if (combo.type === 'pair') score += 35 - combo.rank * 3;
      else if (combo.type === 'quad') score += 10 - combo.rank * 2;
      else score += 15 - combo.rank * 4 - (combo.suit || 0);

      if (combo.isTwo) score -= 90;
      if (leavesOnlyTwos) score -= 200;
      if (breaksQuad) score -= 45;

      if (score > bestScore) {
        bestScore = score;
        best = item;
      }
    }
    return { kind: 'play', cards: best.cards };
  }

  // Following an existing trick
  const beating = allCombos.filter((item) => {
    if (!canBeat(state.currentTrick.combo, item.combo)) return false;
    if (item.cards.length === hand.length && item.cards.some(isTwoCard)) return false;
    return true;
  });

  if (beating.length === 0) {
    return { kind: 'pass' };
  }

  // Immediate win on follow
  const winFollow = beating.find((item) => item.cards.length === hand.length);
  if (winFollow) {
    return { kind: 'play', cards: winFollow.cards };
  }

  // Always chop a 2 with Tứ quý if available
  const chopMove = beating.find((item) => item.combo.type === 'quad' && state.currentTrick.combo.isTwo);
  if (chopMove) {
    return { kind: 'play', cards: chopMove.cards };
  }

  // Sort beating moves from weakest to strongest, penalizing breaking quads or leaving only 2s
  beating.sort((a, b) => {
    const cost = (item) => {
      const remaining = hand.filter((c) => !item.cards.includes(c));
      let c = item.combo.rank * 10 + (item.combo.suit || 0);
      if (item.combo.isTwo) c += 120;
      if (item.combo.type === 'quad') c += 200;
      if (item.combo.type !== 'quad' && item.cards.some((card) => quadRanks.has(parseCard(card).rankIdx))) c += 80;
      if (remaining.length > 0 && remaining.every(isTwoCard)) c += 250;
      return c;
    };
    return cost(a) - cost(b);
  });

  const chosen = beating[0];
  // Avoid spending a 2 too early when hand is still large and trick isn't urgent
  const minOppCards = Math.min(
    ...state.hands.map((h, s) => (s === seat || h.length === 0 ? 99 : h.length))
  );
  if (chosen.combo.isTwo && hand.length > 7 && minOppCards > 3 && !state.currentTrick.combo.isTwo) {
    return { kind: 'pass' };
  }

  return { kind: 'play', cards: chosen.cards };
}

export function viewFor(state, seat) {
  const validSeat = Number.isInteger(seat) && seat >= 0 && seat < state.playerCount;
  return {
    turn: state.turn,
    leadSeat: state.leadSeat,
    currentTrick: state.currentTrick
      ? {
          seat: state.currentTrick.seat,
          cards: [...state.currentTrick.cards],
          combo: { ...state.currentTrick.combo }
        }
      : null,
    passedSeats: [...state.passedSeats],
    myHand: validSeat ? [...state.hands[seat]] : [],
    handCounts: state.hands.map((h) => h.length),
    seatFinishedOrder: [...state.seatFinishedOrder],
    mustInclude3S: state.mustInclude3S,
    lastEvent: state.lastEvent ? { ...state.lastEvent } : null,
    finished: state.finished,
    winnerSeat: state.winnerSeat,
    revealedHands: state.finished ? state.hands.map((h) => [...h]) : null,
    penalties: state.penalties.map((p) => ({ ...p, cards: p.cards ? [...p.cards] : undefined }))
  };
}

export function result(state) {
  if (!state || !state.finished) return null;
  const rankings = [...state.seatFinishedOrder];
  const thoiCount = state.penalties.filter((p) => p.kind === 'thoi_2' || p.kind === 'thoi_tu_quy').length;
  const summary = thoiCount > 0
    ? 'Về nhất Tiến Lên Miền Bắc (có phạt thối)'
    : 'Về nhất Tiến Lên Miền Bắc';

  return {
    winnerSeats: state.winnerSeat !== null ? [state.winnerSeat] : [],
    draw: false,
    rankings,
    summary
  };
}

import * as caro from './caro.js';
import * as chess from './chess.js';
import * as ludo from './ludo.js';
import * as tlmb from './tlmb.js';
import * as phom from './phom.js';

export const GAMES = Object.freeze({
  caro,
  chess,
  ludo,
  tlmb,
  phom
});

export const GAME_CATALOG = Object.freeze([
  caro.meta,
  chess.meta,
  ludo.meta,
  tlmb.meta,
  phom.meta
]);

export function getGame(id) {
  if (typeof id !== 'string') return null;
  const key = id.trim().toLowerCase();
  return Object.prototype.hasOwnProperty.call(GAMES, key) ? GAMES[key] : null;
}

export { caro, chess, ludo, tlmb, phom };

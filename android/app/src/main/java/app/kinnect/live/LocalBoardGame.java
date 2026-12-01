package app.kinnect.live;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.json.JSONArray;
import org.json.JSONObject;

/** Offline rules and bots. Snapshots use the same fields as the online Canvas boards. */
abstract class LocalBoardGame {
  static final int PLAYING = -2;
  final int players;
  int turn;
  int winner = PLAYING;
  String cue = "";

  LocalBoardGame(int players) {
    this.players = players;
  }

  abstract boolean act(JSONObject action);
  abstract boolean bot();
  abstract JSONObject boardState();

  final JSONObject snapshot() {
    JSONObject state = boardState();
    try {
      state.put("turn", turn);
      state.put("finished", winner != PLAYING);
      state.put("winnerSeat", winner);
    } catch (org.json.JSONException e) {
      throw new IllegalStateException(e);
    }
    return state;
  }

  private static JSONArray rows(int[][] matrix) {
    JSONArray result = new JSONArray();
    for (int[] row : matrix) {
      JSONArray values = new JSONArray();
      for (int value : row) values.put(value);
      result.put(values);
    }
    return result;
  }

  static final class Caro extends LocalBoardGame {
    private static final int SIZE = 15;
    private static final int[][] AXES = {{0, 1}, {1, 0}, {1, 1}, {1, -1}};
    private final int[][] board = new int[SIZE][SIZE];
    private final boolean blockTwoEnds;
    private int moves;
    private JSONObject lastMove;
    private JSONArray winLine;

    Caro(boolean blockTwoEnds) {
      super(2);
      this.blockTwoEnds = blockTwoEnds;
    }

    @Override boolean act(JSONObject action) {
      return "place".equals(action.optString("kind"))
          && place(action.optInt("r", -1), action.optInt("c", -1));
    }

    private boolean place(int r, int c) {
      if (winner != PLAYING || !inside(r, c) || board[r][c] != 0) return false;
      int piece = turn + 1;
      board[r][c] = piece;
      moves++;
      cue = "stone";
      lastMove = NativeSocket.json("r", r, "c", c);
      for (int[] axis : AXES) {
        int dr = axis[0], dc = axis[1];
        int back = run(r, c, -dr, -dc, piece);
        int ahead = run(r, c, dr, dc, piece);
        if (!wins(r, c, dr, dc, back, ahead, piece)) continue;
        winLine = new JSONArray();
        for (int i = -back; i <= ahead; i++) {
          winLine.put(NativeSocket.json("r", r + i * dr, "c", c + i * dc));
        }
        winner = turn;
        return true;
      }
      if (moves == SIZE * SIZE) winner = -1;
      else turn = 1 - turn;
      return true;
    }

    @Override boolean bot() {
      int best = Integer.MIN_VALUE, bestR = -1, bestC = -1;
      for (int r = 0; r < SIZE; r++) for (int c = 0; c < SIZE; c++) {
        if (board[r][c] != 0) continue;
        int attack = threat(r, c, 2), defend = threat(r, c, 1);
        int score = attack >= 100000 ? 1000000
            : defend >= 100000 ? 500000 : attack * 10 + defend * 9;
        score -= Math.abs(r - SIZE / 2) + Math.abs(c - SIZE / 2);
        if (score > best) {
          best = score;
          bestR = r;
          bestC = c;
        }
      }
      return place(bestR, bestC);
    }

    private int threat(int r, int c, int piece) {
      int score = 0;
      for (int[] axis : AXES) {
        int dr = axis[0], dc = axis[1];
        int back = run(r, c, -dr, -dc, piece);
        int ahead = run(r, c, dr, dc, piece);
        if (wins(r, c, dr, dc, back, ahead, piece)) return 100000;
        int openings = (empty(r - (back + 1) * dr, c - (back + 1) * dc) ? 1 : 0)
            + (empty(r + (ahead + 1) * dr, c + (ahead + 1) * dc) ? 1 : 0);
        int length = back + ahead + 1;
        score += openings * (length >= 4 ? 900 : length == 3 ? 95 : length == 2 ? 12 : 1);
      }
      return score;
    }

    private boolean wins(int r, int c, int dr, int dc, int back, int ahead, int piece) {
      int length = back + ahead + 1;
      return length >= 6 || (length == 5 && (!blockTwoEnds
          || !blocked(r - (back + 1) * dr, c - (back + 1) * dc, piece)
          || !blocked(r + (ahead + 1) * dr, c + (ahead + 1) * dc, piece)));
    }

    private int run(int r, int c, int dr, int dc, int piece) {
      int count = 0;
      while (inside(r += dr, c += dc) && board[r][c] == piece) count++;
      return count;
    }

    private boolean empty(int r, int c) { return inside(r, c) && board[r][c] == 0; }
    private boolean blocked(int r, int c, int piece) {
      return inside(r, c) && board[r][c] == 3 - piece;
    }

    private static boolean inside(int r, int c) {
      return r >= 0 && r < SIZE && c >= 0 && c < SIZE;
    }

    @Override JSONObject boardState() {
      return NativeSocket.json("size", SIZE, "board", rows(board), "moveCount", moves,
          "lastMove", lastMove, "winLine", winLine, "blockTwoEnds", blockTwoEnds);
    }
  }

  /** Basic capture-the-king variant, including automatic queen promotion. */
  static final class Chess extends LocalBoardGame {
    private static final int PAWN = 1, KNIGHT = 2, BISHOP = 3, ROOK = 4, QUEEN = 5, KING = 6;
    private static final String PIECES = " PNBRQK";
    private static final int[] VALUE = {0, 100, 320, 330, 500, 900, 100000};
    private final int[] board = new int[64];
    private final JSONArray whiteCaptures = new JSONArray(), blackCaptures = new JSONArray();
    private final Map<String, Integer> repetitions = new HashMap<>();
    private Move lastMove;
    private int quietMoves;

    Chess() {
      super(2);
      int[] back = {ROOK, KNIGHT, BISHOP, QUEEN, KING, BISHOP, KNIGHT, ROOK};
      for (int c = 0; c < 8; c++) {
        board[c] = -back[c];
        board[8 + c] = -PAWN;
        board[48 + c] = PAWN;
        board[56 + c] = back[c];
      }
      repetitions.put(position(), 1);
    }

    @Override boolean act(JSONObject action) {
      if (!"move".equals(action.optString("kind")) || winner != PLAYING) return false;
      int from = square(action.optString("from")), to = square(action.optString("to"));
      if (from < 0 || to < 0 || board[from] * side() <= 0 || !legalMove(from, to, side())) return false;
      play(new Move(from, to));
      return true;
    }

    @Override boolean bot() {
      Move best = null;
      int bestScore = Integer.MIN_VALUE;
      for (Move move : moves(-1)) {
        int piece = board[move.from], captured = board[move.to];
        int promoted = promoted(piece, move.to);
        int score = VALUE[Math.abs(captured)] + VALUE[Math.abs(promoted)] - VALUE[Math.abs(piece)];
        board[move.from] = 0;
        board[move.to] = promoted;
        int reply = 0;
        for (Move response : moves(1)) {
          int gain = VALUE[Math.abs(board[response.to])];
          if (response.to < 8 && board[response.from] == PAWN) gain += VALUE[QUEEN] - VALUE[PAWN];
          reply = Math.max(reply, gain);
        }
        board[move.from] = piece;
        board[move.to] = captured;
        score = score * 12 - reply * 10;
        score += center(move.to) * 3 - center(move.from);
        if (score > bestScore) {
          best = move;
          bestScore = score;
        }
      }
      if (best == null) return false;
      play(best);
      return true;
    }

    private void play(Move move) {
      int piece = board[move.from], captured = board[move.to];
      board[move.from] = 0;
      board[move.to] = promoted(piece, move.to);
      lastMove = move;
      cue = captured == 0 ? "chessMove" : "chessCapture";
      if (captured != 0) (turn == 0 ? whiteCaptures : blackCaptures).put(pieceName(captured));
      if (Math.abs(captured) == KING) {
        winner = turn;
        return;
      }
      quietMoves = captured != 0 || Math.abs(piece) == PAWN ? 0 : quietMoves + 1;
      turn = 1 - turn;
      String key = position();
      Integer seen = repetitions.get(key);
      int count = seen == null ? 1 : seen + 1;
      repetitions.put(key, count);
      if (count >= 3 || quietMoves >= 100) {
        winner = -1;
        return;
      }
      if (moves(side()).isEmpty()) winner = inCheck(side()) ? (1 - turn) : -1;
    }

    private String position() { return Arrays.toString(board) + turn; }
    private int side() { return turn == 0 ? 1 : -1; }
    private static int promoted(int piece, int to) {
      return (piece == PAWN && to < 8) || (piece == -PAWN && to >= 56) ? piece * QUEEN : piece;
    }
    private static int center(int sq) {
      return 14 - Math.abs(2 * (sq / 8) - 7) - Math.abs(2 * (sq % 8) - 7);
    }

    private boolean legalMove(int from, int to, int side) {
      if (!canMove(from, to)) return false;
      int piece = board[from], captured = board[to];
      board[from] = 0;
      board[to] = promoted(piece, to);
      boolean safe = !inCheck(side);
      board[from] = piece;
      board[to] = captured;
      return safe;
    }

    private List<Move> moves(int side) {
      List<Move> result = new ArrayList<>();
      for (int from = 0; from < 64; from++) {
        if (board[from] * side <= 0) continue;
        for (int to = 0; to < 64; to++) if (legalMove(from, to, side)) result.add(new Move(from, to));
      }
      return result;
    }

    private boolean canMove(int from, int to) {
      int piece = board[from], target = board[to];
      if (from == to || piece * target > 0) return false;
      int dr = to / 8 - from / 8, dc = to % 8 - from % 8;
      int ar = Math.abs(dr), ac = Math.abs(dc);
      switch (Math.abs(piece)) {
        case PAWN:
          int forward = piece > 0 ? -1 : 1;
          if (ac == 1) return dr == forward && target != 0;
          if (dc != 0 || target != 0) return false;
          return dr == forward || (dr == 2 * forward && from / 8 == (piece > 0 ? 6 : 1)
              && board[from + 8 * forward] == 0);
        case KNIGHT: return ar * ac == 2;
        case KING: return ar <= 1 && ac <= 1;
        case BISHOP: if (ar != ac) return false; break;
        case ROOK: if (dr != 0 && dc != 0) return false; break;
        case QUEEN: if (dr != 0 && dc != 0 && ar != ac) return false; break;
        default: return false;
      }
      int step = Integer.signum(dr) * 8 + Integer.signum(dc);
      for (int at = from + step; at != to; at += step) if (board[at] != 0) return false;
      return true;
    }

    private boolean inCheck() {
      return inCheck(side());
    }

    private boolean inCheck(int s) {
      int ownKing = s * KING;
      for (int to = 0; to < board.length; to++) {
        if (board[to] != ownKing) continue;
        for (int from = 0; from < board.length; from++) {
          if (board[from] * s < 0 && canMove(from, to)) return true;
        }
      }
      return false;
    }

    @Override JSONObject boardState() {
      JSONArray grid = new JSONArray();
      for (int r = 0; r < 8; r++) {
        JSONArray row = new JSONArray();
        for (int c = 0; c < 8; c++) row.put(pieceName(board[r * 8 + c]));
        grid.put(row);
      }
      Map<String, JSONArray> targets = new HashMap<>();
      if (turn == 0 && winner == PLAYING) {
        for (Move move : moves(1)) {
          String from = squareName(move.from);
          JSONArray list = targets.get(from);
          if (list == null) {
            list = new JSONArray();
            targets.put(from, list);
          }
          list.put(squareName(move.to));
        }
      }
      JSONObject last = lastMove == null ? null
          : NativeSocket.json("from", squareName(lastMove.from), "to", squareName(lastMove.to));
      return NativeSocket.json("board", grid, "legalMoves", new JSONObject(targets), "lastMove", last,
          "inCheck", winner == PLAYING && inCheck(),
          "captured", NativeSocket.json("w", whiteCaptures, "b", blackCaptures));
    }

    private static String pieceName(int piece) {
      return piece == 0 ? "" : (piece > 0 ? "w" : "b") + PIECES.charAt(Math.abs(piece));
    }
    private static String squareName(int at) { return "" + (char) ('a' + at % 8) + (8 - at / 8); }
    private static int square(String sq) {
      if (sq.length() != 2 || sq.charAt(0) < 'a' || sq.charAt(0) > 'h'
          || sq.charAt(1) < '1' || sq.charAt(1) > '8') return -1;
      return ('8' - sq.charAt(1)) * 8 + sq.charAt(0) - 'a';
    }

    private static final class Move {
      final int from, to;
      Move(int from, int to) { this.from = from; this.to = to; }
    }
  }

  static final class Ludo extends LocalBoardGame {
    private static final int RING = 56, HOME_END = 61;
    private final Random random;
    private final boolean sixOnly;
    private final int[][] tokens;
    private final List<Integer> movable = new ArrayList<>();
    private int dice, sixes;
    private JSONObject event;

    Ludo(int players, boolean sixOnly, Random random) {
      super(players);
      this.sixOnly = sixOnly;
      this.random = random;
      tokens = new int[players][4];
      for (int[] row : tokens) Arrays.fill(row, -1);
    }

    @Override boolean act(JSONObject action) {
      if (winner != PLAYING) return false;
      switch (action.optString("kind")) {
        case "roll": return roll();
        case "move": return move(action.optInt("token", -1));
        default: return false;
      }
    }

    private boolean roll() {
      if (!movable.isEmpty()) return false;
      dice = 1 + random.nextInt(6);
      cue = "dice";
      sixes = dice == 6 ? sixes + 1 : 0;
      if (sixes == 3) {
        event = NativeSocket.json("kind", "triple_six", "seat", turn, "dice", dice);
        nextTurn();
      } else {
        for (int t = 0; t < 4; t++) if (canMove(t)) movable.add(t);
        event = NativeSocket.json("kind", movable.isEmpty() ? "no_move" : "roll", "seat", turn, "dice", dice);
        if (movable.isEmpty()) nextTurn();
      }
      return true;
    }

    private boolean canMove(int token) {
      int current = tokens[turn][token];
      if (current < 0) {
        return (dice == 6 || (!sixOnly && dice == 1)) && !ownAt(0);
      }
      int target = current + dice;
      if (target > HOME_END) return false;
      for (int p = current + 1; p < target && p < RING; p++) {
        if (occupant(global(turn, p)) >= 0) return false;
      }
      for (int p = Math.max(current + 1, RING); p <= target; p++) {
        if (ownAt(p)) return false;
      }
      return !ownAt(target);
    }

    private boolean move(int token) {
      if (!movable.contains(token)) return false;
      int target = tokens[turn][token] < 0 ? 0 : tokens[turn][token] + dice;
      int hit = target < RING ? occupant(global(turn, target)) : -1;
      if (hit >= 0) tokens[hit / 4][hit % 4] = -1;
      tokens[turn][token] = target;
      movable.clear();
      cue = hit < 0 ? "ludoStep" : "ludoKick";
      String kind = hit >= 0 ? "kick" : target == 0 ? "exit" : target >= RING ? "home" : "move";
      event = NativeSocket.json("kind", kind, "seat", turn, "token", token);
      if (ownAt(58) && ownAt(59) && ownAt(60) && ownAt(61)) winner = turn;
      else if (dice != 6) nextTurn();
      return true;
    }

    @Override boolean bot() {
      if (movable.isEmpty()) return roll();
      int best = -1, bestScore = Integer.MIN_VALUE;
      for (int token : movable) {
        int current = tokens[turn][token];
        int target = current < 0 ? 0 : current + dice;
        int score = target >= RING ? 65 + target : current < 0 ? 45 : target;
        if (target < RING && occupant(global(turn, target)) >= 0) score += 90;
        if (score > bestScore) {
          best = token;
          bestScore = score;
        }
      }
      return move(best);
    }

    private boolean ownAt(int pos) {
      for (int token : tokens[turn]) if (token == pos) return true;
      return false;
    }
    private void nextTurn() { turn = (turn + 1) % players; sixes = 0; }
    private static int global(int seat, int relative) {
      if (relative < 0) return -1;
      return relative < RING ? (seat * 14 + relative) % RING : 100 + seat * 10 + relative - 55;
    }
    private int occupant(int pos) {
      for (int s = 0; s < players; s++) for (int t = 0; t < 4; t++) {
        if (global(s, tokens[s][t]) == pos) return s * 4 + t;
      }
      return -1;
    }

    @Override JSONObject boardState() {
      int[][] positions = new int[players][4];
      for (int s = 0; s < players; s++) for (int t = 0; t < 4; t++) positions[s][t] = global(s, tokens[s][t]);
      return NativeSocket.json("tokens", rows(tokens), "globalPos", rows(positions),
          "movableTokens", new JSONArray(movable), "dice", dice, "phase", movable.isEmpty() ? "roll" : "move",
          "exitRule", sixOnly ? "6only" : "1or6", "lastEvent", event,
          "extraTurn", sixes > 0 && movable.isEmpty());
    }
  }
}

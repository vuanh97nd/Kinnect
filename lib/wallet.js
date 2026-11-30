import { createHash, randomUUID } from 'node:crypto';
import { LIVE_GIFTS } from './live-gifts.js';
import { STORE_PACKAGES } from './store-packages.js';

const MIN_WITHDRAWAL_VND = 50000;
const MAX_WITHDRAWAL_VND = 50000000;
const hash = s => createHash('sha256').update(s).digest('hex');

export function createWallet({ db, body, fail, economy, storeVerifier = null, storeAccountId = null, payoutEnabled = false, forceDisablePayout = false, clock = Date.now }) {
  db.exec(`CREATE TABLE IF NOT EXISTS wallet_entries(id TEXT PRIMARY KEY,user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,reference TEXT NOT NULL,kind TEXT NOT NULL,coins INTEGER NOT NULL DEFAULT 0,net_vnd INTEGER NOT NULL DEFAULT 0,creator_vnd INTEGER NOT NULL DEFAULT 0,platform_vnd INTEGER NOT NULL DEFAULT 0,created INTEGER NOT NULL,UNIQUE(user_id,reference));
 CREATE INDEX IF NOT EXISTS wallet_owner ON wallet_entries(user_id,created);`);
  db.exec(`CREATE TABLE IF NOT EXISTS wallet_trial_gifts(user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,request_id TEXT NOT NULL,room_id TEXT NOT NULL,gift_id TEXT NOT NULL,cost INTEGER NOT NULL,created INTEGER NOT NULL,PRIMARY KEY(user_id,request_id));`);
  if (!db.prepare("PRAGMA table_info(wallet_trial_gifts)").all().some(c => c.name === 'recipient_id')) db.exec('ALTER TABLE wallet_trial_gifts ADD COLUMN recipient_id TEXT REFERENCES users(id) ON DELETE SET NULL');
  if (!db.prepare("PRAGMA table_info(wallet_trial_gifts)").all().some(c => c.name === 'quantity')) db.exec('ALTER TABLE wallet_trial_gifts ADD COLUMN quantity INTEGER NOT NULL DEFAULT 1');
  db.exec('CREATE TABLE IF NOT EXISTS mirrored_cloud_users(user_id TEXT PRIMARY KEY);');
  if (economy) db.exec(`DROP TRIGGER IF EXISTS wallet_signup_trial_v1;
 CREATE TRIGGER wallet_signup_trial_v1 AFTER INSERT ON users
 WHEN COALESCE((SELECT json_extract(data,'$.signupBonusEnabled') FROM economy_config WHERE id=1),0)=1
  AND NOT EXISTS (SELECT 1 FROM mirrored_cloud_users WHERE user_id=NEW.id)
 BEGIN INSERT OR IGNORE INTO wallet_entries(id,user_id,reference,kind,coins,net_vnd,creator_vnd,platform_vnd,created)
 SELECT lower(hex(randomblob(16))),NEW.id,'signup-trial-v1','signup_trial',json_extract(data,'$.signupBonusCoins'),0,0,0,NEW.created FROM economy_config WHERE id=1; END;`);
  db.exec("CREATE TABLE IF NOT EXISTS gift_inventory(id TEXT PRIMARY KEY,user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,gift_id TEXT NOT NULL,quantity INTEGER NOT NULL CHECK(quantity>=0),source TEXT NOT NULL,created INTEGER NOT NULL)");
  db.exec(`CREATE TABLE IF NOT EXISTS wallet_play_purchases(token_hash TEXT PRIMARY KEY,user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,product_id TEXT NOT NULL,coins INTEGER NOT NULL,net_vnd INTEGER NOT NULL,state TEXT NOT NULL,created INTEGER NOT NULL);
 CREATE INDEX IF NOT EXISTS wallet_play_owner ON wallet_play_purchases(user_id,created);`);
  db.exec(`CREATE TABLE IF NOT EXISTS wallet_withdrawals(id TEXT PRIMARY KEY,user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,request_id TEXT NOT NULL,amount_vnd INTEGER NOT NULL,from_earnings_vnd INTEGER NOT NULL DEFAULT 0,from_purchased_coins INTEGER NOT NULL DEFAULT 0,bank_name TEXT NOT NULL,account_number TEXT NOT NULL,account_holder TEXT NOT NULL,note TEXT NOT NULL DEFAULT '',status TEXT NOT NULL DEFAULT 'pending',review_note TEXT NOT NULL DEFAULT '',reviewed_by TEXT,created INTEGER NOT NULL,updated INTEGER NOT NULL,UNIQUE(user_id,request_id));
 CREATE INDEX IF NOT EXISTS wallet_withdrawals_owner ON wallet_withdrawals(user_id,created DESC);
 CREATE INDEX IF NOT EXISTS wallet_withdrawals_status ON wallet_withdrawals(status,created DESC);`);

  const purchasedBalance = id => Number(db.prepare("SELECT COALESCE(SUM(coins),0) n FROM wallet_entries WHERE user_id=? AND kind IN ('coin_purchase','live_gift_paid','store_paid','withdrawal_hold','withdrawal_refund')").get(id).n);
  const receivedGiftValue = id => Number(db.prepare("SELECT COALESCE(SUM(cost),0) n FROM wallet_trial_gifts WHERE recipient_id=?").get(id).n);
  const trialBalance = id => Number(db.prepare("SELECT COALESCE(SUM(coins),0) n FROM wallet_entries WHERE user_id=? AND kind IN ('signup_trial','live_gift_trial','live_gift_received_trial','store_trial','admin_trial')").get(id).n) + receivedGiftValue(id);
  const giftName = id => LIVE_GIFTS.find(g => g.id === id)?.name || id;
  const packageName = id => STORE_PACKAGES.find(p => p.id === id)?.name || id;
  const maskAccount = num => { const s = String(num || '').replace(/\s+/g, ''); return s.length <= 4 ? s : '•••• ' + s.slice(-4); };
  const serializeWithdrawal = w => w ? ({ id: w.id, userId: w.user_id, userName: w.user_name || undefined, username: w.username || undefined, amountVnd: Number(w.amount_vnd), fromEarningsVnd: Number(w.from_earnings_vnd), fromPurchasedCoins: Number(w.from_purchased_coins), bankName: w.bank_name, accountNumber: w.account_number, accountNumberMasked: maskAccount(w.account_number), accountHolder: w.account_holder, note: w.note || '', status: w.status, reviewNote: w.review_note || '', created: Number(w.created), updated: Number(w.updated) }) : null;
  const listUserWithdrawals = userId => db.prepare('SELECT * FROM wallet_withdrawals WHERE user_id=? ORDER BY created DESC LIMIT 30').all(userId).map(serializeWithdrawal);
  const topUpReady = () => Boolean(storeVerifier && typeof storeVerifier.enabled === 'function' && storeVerifier.enabled());
  const isPayoutEnabled = () => !forceDisablePayout && Boolean(payoutEnabled === true || process.env.KINNECT_PAYOUT_ENABLED === 'true');

  function spendTrialGift({ userId, requestId, roomId, giftId, quantity = 1, version, recipientId = null }) {
    if (recipientId && recipientId === userId && roomId !== 'private') throw Object.assign(Error('Không thể tự tặng quà cho chính mình.'), { status: 400 });
    if (typeof requestId !== 'string' || !/^[A-Za-z0-9_-]{16,80}$/.test(requestId)) throw Object.assign(Error('Hãy cập nhật ứng dụng để tặng quà bằng xu.'), { status: 400 });
    const qty = Number.isSafeInteger(quantity) && quantity >= 1 && quantity <= 99 ? quantity : 1;
    db.exec('BEGIN IMMEDIATE'); try {
      const { version: current, config } = economy.read(), unit = config.giftPrices[giftId]; if (!config.trialGiftsEnabled || !Number.isSafeInteger(unit)) throw Object.assign(Error('Quà trải nghiệm đang tạm dừng.'), { status: 503 }); const prior = db.prepare('SELECT * FROM wallet_trial_gifts WHERE user_id=? AND request_id=?').get(userId, requestId); if (prior) { if (prior.room_id !== roomId || prior.gift_id !== giftId) throw Object.assign(Error('Yêu cầu quà không khớp.'), { status: 409 }); db.exec('COMMIT'); return { duplicate: true, balance: trialBalance(userId), costCoins: Math.abs(db.prepare("SELECT coins FROM wallet_entries WHERE user_id=? AND reference=?").get(userId, 'trial-gift:' + requestId)?.coins || 0), quantity: prior.quantity || 1, requestId }; }
      if (version !== current) throw Object.assign(Error('Giá quà vừa thay đổi. Mở lại bảng quà.'), { status: 409 });
      const stocks = db.prepare("SELECT id,quantity FROM gift_inventory WHERE user_id=? AND gift_id=? AND source='gifted' AND quantity>0 ORDER BY created,id").all(userId, giftId);
      let fromStock = 0; { let need = qty; for (const s of stocks) { if (need <= 0) break; const use = Math.min(need, s.quantity); fromStock += use; need -= use; } }
      let stockUnit = unit;
      for (const pkg of STORE_PACKAGES) { if (pkg.kind === 'gifts' && Array.isArray(pkg.contents)) { const item = pkg.contents.find(([g]) => g === giftId); if (item) { const fullVal = pkg.contents.reduce((s, [gid, q]) => s + (config.giftPrices[gid] || 0) * q, 0) || 1; stockUnit = Math.min(stockUnit, Math.max(1, Math.floor(pkg.priceCoins * unit / fullVal))); } } }
      const spend = unit * (qty - fromStock), cost = spend + stockUnit * fromStock; if (trialBalance(userId) < spend) throw Object.assign(Error('Chưa đủ xu trải nghiệm.'), { status: 402 }); const at = Date.now();
      if (fromStock > 0) { let need = fromStock; for (const s of stocks) { if (need <= 0) break; const use = Math.min(need, s.quantity); db.prepare('UPDATE gift_inventory SET quantity=quantity-? WHERE id=? AND quantity>=?').run(use, s.id, use); need -= use; } }
      db.prepare('INSERT INTO wallet_entries VALUES(?,?,?,?,?,?,?,?,?)').run(randomUUID(), userId, 'trial-gift:' + requestId, 'live_gift_trial', -spend, 0, 0, 0, at);
      db.prepare('INSERT INTO wallet_trial_gifts(user_id,request_id,room_id,gift_id,cost,created,recipient_id,quantity) VALUES(?,?,?,?,?,?,?,?)').run(userId, requestId, roomId, giftId, cost, at, recipientId, qty); const balance = trialBalance(userId); db.exec('COMMIT'); return { duplicate: false, balance, costCoins: spend, quantity: qty, fromInventory: fromStock > 0, fromInventoryCount: fromStock, requestId };
    } catch (e) { if (db.isTransaction) db.exec('ROLLBACK'); throw e; }
  }
  function enrichEntries(userId, rows) {
    return rows.map(e => {
      const ref = e.reference || ''; let title = '', subtitle = '', category = 'other', currency = 'trial';
      if (e.kind === 'signup_trial') { title = 'Xu chào mừng'; subtitle = 'Tặng khi đăng ký'; category = 'grant'; }
      else if (e.kind === 'admin_trial') { title = 'Xu được tặng'; subtitle = 'Quản trị viên Kinnect'; category = 'grant'; }
      else if (e.kind === 'live_gift_received_trial') { title = 'Nhận quà Live'; subtitle = 'Xu tặng từ người xem'; category = 'grant'; }
      else if (e.kind === 'coin_purchase') { title = 'Nạp xu'; subtitle = 'Google Play · Xu mua'; category = 'topup'; currency = 'purchased'; }
      else if (e.kind === 'withdrawal_hold') { title = 'Yêu cầu rút tiền'; subtitle = 'Tạm giữ chờ chi trả'; category = 'withdraw'; currency = 'vnd'; }
      else if (e.kind === 'withdrawal_refund') { title = 'Hoàn tiền yêu cầu rút'; subtitle = 'Đã hoàn về số dư ví'; category = 'withdraw'; currency = 'vnd'; }
      else if (e.kind === 'live_gift_trial' || e.kind === 'live_gift_paid') {
        currency = e.kind === 'live_gift_paid' ? 'purchased' : 'trial'; category = 'spend';
        const reqId = ref.startsWith('trial-gift:') ? ref.slice(11) : ref;
        const g = db.prepare('SELECT g.gift_id,g.quantity,g.recipient_id,u.name recipientName FROM wallet_trial_gifts g LEFT JOIN users u ON u.id=g.recipient_id WHERE g.user_id=? AND g.request_id=?').get(userId, reqId);
        const qty = g?.quantity > 1 ? ' ×' + g.quantity : '';
        title = g ? ('Tặng ' + giftName(g.gift_id) + qty) : 'Quà Live';
        subtitle = g?.recipientName ? ('Người nhận: ' + g.recipientName) : (currency === 'purchased' ? 'Xu mua' : 'Xu tặng');
      } else if (e.kind === 'store_trial' || e.kind === 'store_paid') {
        currency = e.kind === 'store_paid' ? 'purchased' : 'trial'; category = 'spend';
        const reqId = ref.startsWith('store-package:') ? ref.slice(14) : ref;
        let p = null; try { p = db.prepare('SELECT product_id FROM store_packages WHERE user_id=? AND request_id=?').get(userId, reqId); } catch { }
        title = p ? ('Mua ' + packageName(p.product_id)) : 'Gói cửa hàng';
        subtitle = currency === 'purchased' ? 'Xu mua' : 'Xu tặng';
      } else if (e.kind === 'creator_settlement') {
        currency = 'vnd'; category = 'income'; title = 'Thu nhập quà Live'; subtitle = '75% sau phí nền tảng';
      }
      const { reference, ...rest } = e; return { ...rest, title, subtitle, category, currency };
    });
  }
  function state(userId) {
    const rawEntries = db.prepare('SELECT id,reference,kind,coins,net_vnd AS netVnd,creator_vnd AS creatorVnd,platform_vnd AS platformVnd,created FROM wallet_entries WHERE user_id=? ORDER BY created DESC LIMIT 50').all(userId);
    const entries = enrichEntries(userId, rawEntries);
    const totals = db.prepare('SELECT COALESCE(SUM(creator_vnd),0) earningsVnd FROM wallet_entries WHERE user_id=?').get(userId);
    const rate = economy ? economy.read().config.vndPerCoin : 100, paid = purchasedBalance(userId), trial = trialBalance(userId), coins = trial + paid, earningsVnd = Number(totals.earningsVnd);
    const giftStatsLive = db.prepare("SELECT COALESCE(SUM(cost),0) coins,COALESCE(SUM(COALESCE(quantity,1)),0) count FROM wallet_trial_gifts WHERE recipient_id=?").get(userId);
    const giftStatsSettled = db.prepare("SELECT COALESCE(SUM(coins),0) coins,COUNT(*) count FROM wallet_entries WHERE user_id=? AND kind='live_gift_received_trial'").get(userId);
    const giftedGiftValueCoins = Number(giftStatsLive.coins) + Number(giftStatsSettled.coins), receivedGiftCount = Number(giftStatsLive.count) + Number(giftStatsSettled.count);
    const spendStats = db.prepare("SELECT COALESCE(SUM(CASE WHEN coins<0 AND kind NOT IN ('withdrawal_hold') THEN -coins ELSE 0 END),0) spentCoins,COALESCE(SUM(CASE WHEN coins>0 AND kind NOT IN ('withdrawal_refund') THEN coins ELSE 0 END),0) grantedCoins FROM wallet_entries WHERE user_id=?").get(userId);
    const playReady = topUpReady();
    const payoutReady = isPayoutEnabled();
    const packs = (economy ? economy.packs() : []).map(p => ({ ...p, checkoutEnabled: playReady }));
    const withdrawals = listUserWithdrawals(userId);
    return { coins, earningsVnd, unlimitedCoins: false, totalUsableCoins: coins, giftedGiftValueCoins, receivedGiftCount, spentCoins: Number(spendStats.spentCoins), grantedCoins: Number(spendStats.grantedCoins), purchasedRefundableVnd: Math.max(0, paid * rate), giftIncomeWithdrawableVnd: Math.max(0, earningsVnd), giftedCoins: trial, purchasedCoins: paid, withdrawableVnd: Math.max(0, paid * rate + earningsVnd), coinPolicy: { giftedWithdrawable: false, purchasedGiftIncomeWithdrawable: true, purchasedCoinsDirectWithdrawal: true }, trialCoins: trial, coinPacks: packs, vndPerCoin: rate, entries, withdrawals, minWithdrawalVnd: MIN_WITHDRAWAL_VND, maxWithdrawalVnd: MAX_WITHDRAWAL_VND, creatorPercent: 75, platformPercent: 25, topUpEnabled: playReady, playBillingReady: playReady, accountId: storeAccountId ? storeAccountId(userId) : '', payoutEnabled: payoutReady, currency: 'VND', status: playReady ? (payoutReady ? 'active' : 'topup_active_payout_closed') : 'pending_play_setup' };
  }
  // Internal settlement only: never exposed as an HTTP credit endpoint.
  function recordCreatorSettlement({ userId, reference, netVnd }) {
    if (typeof reference !== 'string' || reference.length < 8 || reference.length > 200 || !Number.isSafeInteger(netVnd) || netVnd <= 0 || netVnd > 100000000) throw Error('Invalid settlement');
    db.exec('BEGIN IMMEDIATE');
    try {
      const prior = db.prepare('SELECT * FROM wallet_entries WHERE user_id=? AND reference=?').get(userId, reference);
      if (prior) { if (prior.net_vnd !== netVnd) throw Error('Settlement reference mismatch'); db.exec('COMMIT'); return state(userId); }
      const creator = Math.floor(netVnd * 75 / 100), platform = netVnd - creator;
      db.prepare('INSERT INTO wallet_entries VALUES(?,?,?,?,?,?,?,?,?)').run(randomUUID(), userId, reference, 'creator_settlement', 0, netVnd, creator, platform, Date.now());
      db.exec('COMMIT');
      return state(userId);
    } catch (e) {
      if (db.isTransaction) db.exec('ROLLBACK');
      throw e;
    }
  }

  const verifyLimits = new Map();
  const inFlightVerify = new Map();
  async function verifyPlayCoinPurchase(userId, productId, purchaseToken) {
    if (typeof productId !== 'string' || !productId || typeof purchaseToken !== 'string' || purchaseToken.length < 8 || purchaseToken.length > 4096) fail(400, 'Giao dịch nạp xu không hợp lệ.');
    if (!topUpReady()) fail(503, 'Google Play thanh toán chưa được bật trên máy chủ.');
    const cfg = economy ? economy.read().config : null;
    const packs = cfg ? cfg.coinPacks.map(coins => ({ id: 'coins_' + coins, playProductId: 'kinnect_coins_' + coins, coins, referenceVnd: coins * cfg.vndPerCoin })) : [];
    const pack = packs.find(p => p.playProductId === productId || p.id === productId);
    if (!pack) fail(400, 'Gói nạp xu không hợp lệ.');
    const canonicalSku = pack.playProductId || ('kinnect_' + pack.id);
    const digest = hash(purchaseToken);
    while (inFlightVerify.has(digest)) {
      try { await inFlightVerify.get(digest); } catch { }
    }
    const prior = db.prepare('SELECT * FROM wallet_play_purchases WHERE token_hash=?').get(digest);
    if (prior) {
      if (prior.user_id !== userId || prior.product_id !== canonicalSku) fail(409, 'Giao dịch đã gắn với tài khoản hoặc gói khác.');
      if (prior.state === 'PURCHASED') return { ok: true, duplicate: true, state: 'PURCHASED', coinsCredited: Number(prior.coins), wallet: state(userId) };
    }
    const task = (async () => {
      const purchase = await storeVerifier.verify(purchaseToken);
      if (storeAccountId && purchase.obfuscatedExternalAccountId !== storeAccountId(userId)) fail(403, 'Giao dịch không thuộc tài khoản Kinnect này.');
      const lines = purchase.productLineItem || [];
      const line = lines.find(p => p.productId === productId || p.productId === canonicalSku);
      if (lines.length !== 1 || !line || Number(line.quantity || 1) !== 1) fail(422, 'Sản phẩm nạp xu không khớp.');
      const purchaseState = purchase.purchaseStateContext?.purchaseState;
      if (purchaseState === 'PENDING') return { ok: false, state: 'PENDING', coinsCredited: 0, wallet: state(userId) };
      if (purchaseState !== 'PURCHASED') fail(422, 'Giao dịch Google Play chưa hoàn tất.');
      if (line.consumptionState === 'CONSUMPTION_STATE_CONSUMED' || line.consumptionState === 'CONSUMED' || (line.refundableQuantity !== undefined && Number(line.refundableQuantity) === 0)) {
        fail(422, 'Giao dịch Google Play đã được hoàn tiền hoặc đã sử dụng.');
      }
      if (!db.prepare('SELECT 1 FROM users WHERE id=? AND suspended=0').get(userId)) fail(401, 'Tài khoản không còn hoạt động.');
      const at = clock();
      let result;
      db.exec('BEGIN IMMEDIATE');
      try {
        const again = db.prepare('SELECT * FROM wallet_play_purchases WHERE token_hash=?').get(digest);
        if (again) {
          if (again.user_id !== userId || again.product_id !== canonicalSku) fail(409, 'Giao dịch đã gắn với tài khoản hoặc gói khác.');
          db.exec('COMMIT');
          return { ok: true, duplicate: true, state: 'PURCHASED', coinsCredited: Number(again.coins), wallet: state(userId) };
        }
        db.prepare('INSERT INTO wallet_play_purchases VALUES(?,?,?,?,?,?,?)').run(digest, userId, canonicalSku, pack.coins, pack.referenceVnd, 'PURCHASED', at);
        db.prepare('INSERT INTO wallet_entries VALUES(?,?,?,?,?,?,?,?,?)').run(randomUUID(), userId, 'play-coin:' + digest, 'coin_purchase', pack.coins, pack.referenceVnd, 0, 0, at);
        db.exec('COMMIT');
        result = { ok: true, duplicate: false, state: 'PURCHASED', coinsCredited: pack.coins, wallet: state(userId) };
      } catch (e) {
        if (db.isTransaction) db.exec('ROLLBACK');
        throw e;
      }
      try {
        if (typeof storeVerifier.consume === 'function') {
          await storeVerifier.consume(line.productId, purchaseToken);
        } else if (purchase.acknowledgementState !== 'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED' && typeof storeVerifier.acknowledge === 'function') {
          await storeVerifier.acknowledge(line.productId, purchaseToken);
        }
      } catch { /* Local credit already committed; client also consumes and retries are idempotent by token_hash. */ }
      return result;
    })();
    inFlightVerify.set(digest, task);
    try { return await task; } finally { if (inFlightVerify.get(digest) === task) inFlightVerify.delete(digest); }
  }

  function requestWithdrawal({ userId, requestId, amountVnd, bankName, accountNumber, accountHolder, note = '' }) {
    const validAmount = typeof amountVnd === 'number' || (typeof amountVnd === 'string' && /^\d+$/.test(amountVnd.trim()));
    const amount = validAmount ? Number(amountVnd) : NaN;
    if (!Number.isSafeInteger(amount) || amount < MIN_WITHDRAWAL_VND || amount > MAX_WITHDRAWAL_VND) {
      fail(400, `Số tiền rút phải từ ${MIN_WITHDRAWAL_VND.toLocaleString('vi-VN')}đ đến ${MAX_WITHDRAWAL_VND.toLocaleString('vi-VN')}đ.`);
    }
    if (typeof bankName !== 'string' || typeof accountNumber !== 'string' || typeof accountHolder !== 'string' || (note !== undefined && note !== null && typeof note !== 'string')) {
      fail(400, 'Thông tin tài khoản nhận tiền không hợp lệ.');
    }
    const cleanText = s => s.replace(/[\u0000-\u001f\u007f]/g, ' ').replace(/\s+/g, ' ').trim();
    const bank = cleanText(bankName);
    const accNum = accountNumber.replace(/[\u0000-\u001f\u007f\s]+/g, '');
    const holder = cleanText(accountHolder);
    const cleanNote = cleanText(note || '').slice(0, 200);
    if (bank.length < 2 || bank.length > 60) fail(400, 'Vui lòng nhập tên ngân hàng hoặc ví nhận tiền hợp lệ.');
    if (!/^[A-Za-z0-9]{4,30}$/.test(accNum)) fail(400, 'Số tài khoản ngân hàng không hợp lệ (4–30 ký tự).');
    if (holder.length < 2 || holder.length > 80) fail(400, 'Vui lòng nhập họ tên chủ tài khoản nhận tiền.');
    const reqId = (typeof requestId === 'string' && /^[A-Za-z0-9_-]{12,80}$/.test(requestId)) ? requestId : ('wd_' + randomUUID().replace(/-/g, ''));

    db.exec('BEGIN IMMEDIATE');
    try {
      const prior = db.prepare('SELECT * FROM wallet_withdrawals WHERE user_id=? AND request_id=?').get(userId, reqId);
      if (prior) {
        if (Number(prior.amount_vnd) !== amount || prior.account_number !== accNum || prior.bank_name !== bank) fail(409, 'Mã yêu cầu rút tiền không khớp.');
        db.exec('COMMIT');
        return { ok: true, duplicate: true, withdrawal: serializeWithdrawal(prior), wallet: state(userId) };
      }
      const pendingCount = Number(db.prepare("SELECT COUNT(*) n FROM wallet_withdrawals WHERE user_id=? AND status='pending'").get(userId).n);
      if (pendingCount >= 5) fail(429, 'Bạn đang có tối đa 5 yêu cầu rút tiền chờ duyệt. Vui lòng đợi xử lý hoặc hủy bớt yêu cầu cũ.');
      const rate = economy ? economy.read().config.vndPerCoin : 100;
      const paid = Math.max(0, purchasedBalance(userId));
      const earnings = Math.max(0, Number(db.prepare('SELECT COALESCE(SUM(creator_vnd),0) n FROM wallet_entries WHERE user_id=?').get(userId).n));
      const available = paid * rate + earnings;
      if (available < amount) fail(402, 'Số dư có thể rút chưa đủ. Xu tặng không thể rút thành tiền mặt.');
      let fromEarnings = Math.min(earnings, amount);
      let fromPurchasedCoins = 0;
      if (amount > earnings) {
        const mod = ((earnings - amount) % rate + rate) % rate;
        fromEarnings = earnings - mod;
        if (fromEarnings < 0) fail(400, `Phần rút từ xu mua phải là bội số của ${rate.toLocaleString('vi-VN')}đ.`);
        const remainder = amount - fromEarnings;
        fromPurchasedCoins = remainder / rate;
        if (!Number.isSafeInteger(fromPurchasedCoins) || paid < fromPurchasedCoins) fail(402, 'Số dư xu mua khả dụng chưa đủ.');
      }
      const id = randomUUID(), at = clock();
      db.prepare('INSERT INTO wallet_withdrawals(id,user_id,request_id,amount_vnd,from_earnings_vnd,from_purchased_coins,bank_name,account_number,account_holder,note,status,review_note,reviewed_by,created,updated) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)')
        .run(id, userId, reqId, amount, fromEarnings, fromPurchasedCoins, bank, accNum, holder, cleanNote, 'pending', '', null, at, at);
      db.prepare('INSERT INTO wallet_entries VALUES(?,?,?,?,?,?,?,?,?)')
        .run(randomUUID(), userId, 'withdraw-hold:' + id, 'withdrawal_hold', -fromPurchasedCoins, -amount, -fromEarnings, 0, at);
      const createdRow = db.prepare('SELECT * FROM wallet_withdrawals WHERE id=?').get(id);
      db.exec('COMMIT');
      return { ok: true, duplicate: false, withdrawal: serializeWithdrawal(createdRow), wallet: state(userId) };
    } catch (e) {
      if (db.isTransaction) db.exec('ROLLBACK');
      throw e;
    }
  }

  function cancelWithdrawal({ userId, withdrawalId }) {
    db.exec('BEGIN IMMEDIATE');
    try {
      const row = db.prepare('SELECT * FROM wallet_withdrawals WHERE id=? AND user_id=?').get(withdrawalId, userId);
      if (!row) fail(404, 'Không tìm thấy yêu cầu rút tiền.');
      if (row.status !== 'pending') fail(409, 'Chỉ có thể hủy yêu cầu rút tiền đang chờ duyệt.');
      const at = clock();
      db.prepare("UPDATE wallet_withdrawals SET status='cancelled',updated=? WHERE id=?").run(at, row.id);
      db.prepare('INSERT INTO wallet_entries VALUES(?,?,?,?,?,?,?,?,?)')
        .run(randomUUID(), userId, 'withdraw-refund:' + row.id, 'withdrawal_refund', Number(row.from_purchased_coins), Number(row.amount_vnd), Number(row.from_earnings_vnd), 0, at);
      const updatedRow = db.prepare('SELECT * FROM wallet_withdrawals WHERE id=?').get(row.id);
      db.exec('COMMIT');
      return { ok: true, withdrawal: serializeWithdrawal(updatedRow), wallet: state(userId) };
    } catch (e) {
      if (db.isTransaction) db.exec('ROLLBACK');
      throw e;
    }
  }

  function reviewWithdrawal({ adminId, withdrawalId, action, reviewNote = '' }) {
    const validActions = { approve: 'approved', paid: 'paid', reject: 'rejected' };
    const nextStatus = validActions[action];
    if (!nextStatus) fail(400, 'Hành động duyệt không hợp lệ.');
    const cleanNote = typeof reviewNote === 'string' ? reviewNote.replace(/[\u0000-\u001f\u007f]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 240) : '';
    db.exec('BEGIN IMMEDIATE');
    try {
      const row = db.prepare('SELECT * FROM wallet_withdrawals WHERE id=?').get(withdrawalId);
      if (!row) fail(404, 'Không tìm thấy yêu cầu rút tiền.');
      if (row.status === 'paid' || row.status === 'rejected' || row.status === 'cancelled') fail(409, 'Yêu cầu rút tiền này đã kết thúc.');
      if (row.status === 'approved' && nextStatus === 'approved') { db.exec('COMMIT'); return { ok: true, withdrawal: serializeWithdrawal(row) }; }
      const at = clock();
      const finalNote = cleanNote || row.review_note || '';
      db.prepare('UPDATE wallet_withdrawals SET status=?,review_note=?,reviewed_by=?,updated=? WHERE id=?').run(nextStatus, finalNote, adminId, at, row.id);
      if (nextStatus === 'rejected') {
        db.prepare('INSERT INTO wallet_entries VALUES(?,?,?,?,?,?,?,?,?)')
          .run(randomUUID(), row.user_id, 'withdraw-refund:' + row.id, 'withdrawal_refund', Number(row.from_purchased_coins), Number(row.amount_vnd), Number(row.from_earnings_vnd), 0, at);
      }
      const updatedRow = db.prepare('SELECT * FROM wallet_withdrawals WHERE id=?').get(row.id);
      db.exec('COMMIT');
      return { ok: true, withdrawal: serializeWithdrawal(updatedRow) };
    } catch (e) {
      if (db.isTransaction) db.exec('ROLLBACK');
      throw e;
    }
  }

  return {
    state, trialBalance, purchasedBalance, spendTrialGift, recordCreatorSettlement, requestWithdrawal, cancelWithdrawal, reviewWithdrawal, verifyPlayCoinPurchase, async route(req, res, path, json, me) {
      if (path === '/api/wallet' && req.method === 'GET') { json(200, state(me.id)); return true; }
      if (path === '/api/wallet/entries' && req.method === 'GET') {
        const u = new URL(req.url, 'http://localhost'), cat = u.searchParams.get('category') || 'all', before = Number(u.searchParams.get('before')) || Date.now() + 1000;
        const categoryWhere = {
          all: '',
          grant: " AND kind IN ('signup_trial','admin_trial','live_gift_received_trial')",
          spend: " AND kind IN ('live_gift_trial','live_gift_paid','store_trial','store_paid')",
          topup: " AND kind='coin_purchase'",
          income: " AND kind='creator_settlement'",
          withdraw: " AND kind IN ('withdrawal_hold','withdrawal_refund')",
          other: " AND kind NOT IN ('signup_trial','admin_trial','live_gift_received_trial','coin_purchase','live_gift_trial','live_gift_paid','store_trial','store_paid','creator_settlement','withdrawal_hold','withdrawal_refund')"
        };
        if (!Object.prototype.hasOwnProperty.call(categoryWhere, cat)) { json(200, { entries: [] }); return true; }
        const raw = db.prepare('SELECT id,reference,kind,coins,net_vnd AS netVnd,creator_vnd AS creatorVnd,platform_vnd AS platformVnd,created FROM wallet_entries WHERE user_id=? AND created<?' + categoryWhere[cat] + ' ORDER BY created DESC LIMIT 50').all(me.id, before);
        const list = enrichEntries(me.id, raw);
        json(200, { entries: list }); return true;
      }
      if (path === '/api/wallet/withdrawals' && req.method === 'GET') {
        const s = state(me.id);
        json(200, { withdrawals: s.withdrawals, withdrawableVnd: s.withdrawableVnd, minWithdrawalVnd: MIN_WITHDRAWAL_VND, maxWithdrawalVnd: MAX_WITHDRAWAL_VND, payoutEnabled: s.payoutEnabled });
        return true;
      }
      if (path === '/api/wallet/withdraw' && req.method === 'POST') {
        if (!isPayoutEnabled()) {
          await body(req, 4096);
          fail(503, 'Tính năng rút tiền hiện chưa hoạt động. Hiện chỉ hỗ trợ nạp xu qua Google Play.');
        }
        const b = await body(req, 4096);
        json(200, requestWithdrawal({ userId: me.id, requestId: b.requestId, amountVnd: b.amountVnd, bankName: b.bankName, accountNumber: b.accountNumber, accountHolder: b.accountHolder, note: b.note }));
        return true;
      }
      const cancelMatch = path.match(/^\/api\/wallet\/withdrawals\/([a-zA-Z0-9-]+)\/cancel$/);
      if (cancelMatch && req.method === 'POST') {
        await body(req, 1024);
        json(200, cancelWithdrawal({ userId: me.id, withdrawalId: cancelMatch[1] }));
        return true;
      }
      if (path === '/api/wallet/top-up/verify' && req.method === 'POST') {
        const now = clock();
        const bucket = verifyLimits.get(me.id) || { at: now, count: 0 };
        if (now - bucket.at >= 60000) { bucket.at = now; bucket.count = 0; }
        bucket.count++; verifyLimits.set(me.id, bucket);
        if (bucket.count > 12) fail(429, 'Vui lòng đợi trước khi xác minh lại.');
        if (verifyLimits.size > 10000) for (const [id, val] of verifyLimits) if (now - val.at > 60000) verifyLimits.delete(id);
        const b = await body(req, 65536);
        try {
          json(200, await verifyPlayCoinPurchase(me.id, b.productId, b.purchaseToken));
        } catch (error) {
          if (error.status) fail(error.status, error.message);
          fail(503, 'Chưa xác minh được giao dịch nạp xu Google Play. Hãy thử khôi phục sau.');
        }
        return true;
      }
      if (path === '/api/admin/withdrawals' && req.method === 'GET') {
        if (me.role !== 'admin') fail(403, 'Chỉ quản trị viên được xem danh sách rút tiền.');
        const u = new URL(req.url, 'http://localhost'), statusFilter = (u.searchParams.get('status') || '').trim();
        const rows = statusFilter
          ? db.prepare('SELECT w.*,u.name user_name,u.username FROM wallet_withdrawals w LEFT JOIN users u ON u.id=w.user_id WHERE w.status=? ORDER BY w.created DESC LIMIT 100').all(statusFilter)
          : db.prepare('SELECT w.*,u.name user_name,u.username FROM wallet_withdrawals w LEFT JOIN users u ON u.id=w.user_id ORDER BY w.created DESC LIMIT 100').all();
        json(200, { withdrawals: rows.map(serializeWithdrawal) }); return true;
      }
      const reviewMatch = path.match(/^\/api\/admin\/withdrawals\/([a-zA-Z0-9-]+)\/review$/);
      if (reviewMatch && req.method === 'POST') {
        if (me.role !== 'admin') fail(403, 'Chỉ quản trị viên được duyệt yêu cầu rút tiền.');
        const b = await body(req, 2048);
        json(200, reviewWithdrawal({ adminId: me.id, withdrawalId: reviewMatch[1], action: b.action, reviewNote: b.reviewNote }));
        return true;
      }
      if (['/api/wallet/top-up', '/api/wallet/buy', '/api/wallet/gift'].includes(path) && req.method === 'POST') {
        await body(req, 4096); fail(503, 'Giao dịch trực tiếp chưa mở. Vui lòng nạp xu qua Google Play.');
      }
      return false;
    }
  };
}

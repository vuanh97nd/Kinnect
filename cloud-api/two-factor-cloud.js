import { createHash } from 'node:crypto';
import { matchTotpStep } from '../lib/two-factor.js';

function hashRecoveryCode(code) {
  const norm = String(code || '').toUpperCase().replace(/[^A-Z0-9]/g, '');
  if (!norm) return '';
  return createHash('sha256').update('kinnect-2fa-recovery:' + norm).digest('hex');
}

async function hasTotpTable(client) {
  const tbl = await client.query(
    "SELECT 1 FROM information_schema.tables WHERE table_schema='kinnect_core' AND table_name='user_totp'"
  );
  return tbl.rows.length > 0;
}

export async function hasUser2fa(client, user) {
  let has2fa = Boolean(user?.profile?.two_factor_enabled || user?.profile?.twoFactorEnabled);
  if (has2fa || !user?.id) return has2fa;
  try {
    if (await hasTotpTable(client)) {
      const totp = await client.query('SELECT enabled FROM kinnect_core.user_totp WHERE user_id=$1', [user.id]);
      if (Number(totp.rows[0]?.enabled) === 1 || totp.rows[0]?.enabled === true) has2fa = true;
    }
  } catch (err) {
    if (err?.code !== '42P01') throw err;
  }
  return has2fa;
}

export async function verifyUser2fa(client, userId, rawCode) {
  const clean = String(rawCode || '').trim();
  if (!clean) return { ok: false, unavailable: false };
  try {
    if (!(await hasTotpTable(client))) {
      return { ok: false, unavailable: true };
    }
    const row = (
      await client.query('SELECT secret, enabled, last_step FROM kinnect_core.user_totp WHERE user_id=$1', [userId])
    ).rows[0];
    if (!row || (Number(row.enabled) !== 1 && row.enabled !== true) || !row.secret) {
      return { ok: false, unavailable: true };
    }
    const matchedStep = matchTotpStep(row.secret, clean, { now: Date.now(), window: 1 });
    if (matchedStep !== null) {
      if (Number(row.last_step ?? -1) === matchedStep) {
        return { ok: false, unavailable: false };
      }
      await client.query('UPDATE kinnect_core.user_totp SET last_step=$1 WHERE user_id=$2', [matchedStep, userId]);
      return { ok: true, unavailable: false };
    }
    const hash = hashRecoveryCode(clean);
    if (!hash) return { ok: false, unavailable: false };
    const recTbl = await client.query(
      "SELECT 1 FROM information_schema.tables WHERE table_schema='kinnect_core' AND table_name='user_totp_recovery'"
    );
    if (!recTbl.rows.length) return { ok: false, unavailable: false };
    const hit = (
      await client.query(
        'UPDATE kinnect_core.user_totp_recovery SET used=1 WHERE user_id=$1 AND code_hash=$2 AND COALESCE(used,0)=0 RETURNING code_hash',
        [userId, hash]
      )
    ).rows[0];
    return { ok: Boolean(hit), unavailable: false };
  } catch (err) {
    if (err?.code === '42P01') return { ok: false, unavailable: true };
    throw err;
  }
}

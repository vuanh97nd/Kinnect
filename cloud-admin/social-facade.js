import { DEFAULT_ECONOMY } from '../lib/economy.js';
import { createTwoFactor } from '../lib/two-factor.js';
export function cloudSocial(db) {
    const one = (q, ...args) => db.prepare(q).get(...args);
    const count = q => { try { return one(q)?.n || 0; } catch { return 0; } };
    const twoFactor = createTwoFactor({ db, body: async () => ({}), fail: (status, msg) => { throw Object.assign(Error(msg), { status }); }, verifyPassword: async () => false, invalidateAuth: () => { } });
    return {
        db, user: id => one('SELECT * FROM users WHERE id=?', id), twoFactor, invalidateAuth: () => { },
        economy: { read() { const row = one('SELECT * FROM economy_config WHERE id=1'); return { version: row?.version || 1, config: { ...DEFAULT_ECONOMY, ...JSON.parse(row?.data || '{}') }, updated: row?.updated || 0 }; } },
        ai: { status() { let settings = {}; try { settings = one('SELECT * FROM ai_settings WHERE id=1') || {}; } catch { } return { ...settings, ready: false, queue: count("SELECT count(*) n FROM ai_jobs WHERE state='queued'"), failed: count("SELECT count(*) n FROM ai_jobs WHERE state='failed'") }; }, configure() { throw Object.assign(Error('Cấu hình AI của app được quản lý tại máy chủ app; không tự áp dụng thay đổi chưa được xác nhận.'), { status: 503 }); } },
        async resetPassword() { throw Object.assign(Error('Cloud identity is required'), { status: 503 }); }
    };
}

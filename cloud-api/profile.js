const parse = (value, fallback) => {
    if (value === null || value === undefined) return fallback;
    let parsed = value;
    if (typeof value === 'string') { try { parsed = JSON.parse(value); } catch { return fallback; } }
    if (parsed === null || parsed === undefined) return fallback;
    if (Array.isArray(fallback)) return Array.isArray(parsed) ? parsed : fallback;
    if (typeof fallback === 'object') return typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : fallback;
    return parsed;
};
const LOCATION_TTL_MS = 24 * 60 * 60 * 1000;
const validCoord = (val, max) => {
    if (val === null || val === undefined || val === '') return false;
    const n = Number(val);
    return Number.isFinite(n) && Math.abs(n) <= max;
};
export function profile(row, own = false) {
    if (!row) return null;
    const p = (row.profile && typeof row.profile === 'object') ? row.profile : {}, visibility = parse(p.profile_visibility, {}), visible = key => own || visibility[key] !== false;
    const avatarUrl = p.avatar ? '/api/users/' + row.id + '/avatar' + (p.avatar_v ? '?v=' + p.avatar_v : '') : null;
    const coverUrl = p.cover ? '/api/users/' + row.id + '/cover' + (p.cover_v ? '?v=' + p.cover_v : '') : null;
    const out = { id: row.id, username: row.username, name: row.name, bio: visible('bio') ? p.bio || '' : '', age: visible('age') ? p.age ?? null : null, city: visible('city') ? p.city || '' : '', lookingFor: visible('lookingFor') ? p.looking_for || '' : '', interests: visible('interests') ? parse(p.interests, []) : [], joinedAt: Number(row.created), isNew: Date.now() - Number(row.created) < 7 * 86400000, avatar: avatarUrl, cover: coverUrl, activityShared: !!p.show_activity, isActive: false, lastActiveAt: p.show_activity ? p.last_active || null : null, storeStyle: '', storeMembership: '' };
    for (const [key, column] of [['gender', 'gender'], ['orientation', 'orientation'], ['communityRole', 'community_role'], ['relationshipRole', 'relationship_role'], ['pronouns', 'pronouns']]) out[key] = (own || p.identity_public) && visible(key) ? p[column] || '' : '';
    const details = parse(p.profile_details, {}); for (const [key, value] of Object.entries(details)) if (visible(key) && !Object.hasOwn(out, key) && !['role', 'password', 'salt', 'suspended', 'profile', 'token'].includes(key)) out[key] = value;
    const hasValidCoords = validCoord(p.latitude, 90) && validCoord(p.longitude, 180);
    const locAt = Number(p.location_at || 0);
    const locFresh = locAt > 0 && (Date.now() - locAt) <= LOCATION_TTL_MS;
    const nearbyOn = p.nearby_enabled !== undefined ? Boolean(p.nearby_enabled) : Boolean(p.show_distance);
    if (own) Object.assign(out, { role: row.role, suspended: row.suspended, discoverable: !!p.discoverable, dmMode: p.dm_mode || 'everyone', identityPublic: !!p.identity_public, showActivity: !!p.show_activity, showDistance: p.show_distance !== 0 && p.show_distance !== false, hasLocation: Boolean(nearbyOn && hasValidCoords && locFresh), locationAt: locFresh ? locAt : null, profileVisibility: visibility, profileDetails: details, profileDob: p.profile_dob || '' });
    return out;
}

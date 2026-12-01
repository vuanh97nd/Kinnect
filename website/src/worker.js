const renderPage = (title, body) => `<!doctype html>
<html lang="vi">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1">
  <meta name="robots" content="noindex,nofollow">
  <meta name="color-scheme" content="light dark">
  <meta name="theme-color" content="#faf9fd" media="(prefers-color-scheme:light)">
  <meta name="theme-color" content="#0d0b14" media="(prefers-color-scheme:dark)">
  <title>${title} — Kinnect</title>
  <style>
    :root{color-scheme:light dark;--bg:#faf9fd;--ink:#1f1d2b;--h:#4f35c2;--a:#5b3fd6;--muted:#6a6478;--line:#e7e2f4}
    @media(prefers-color-scheme:dark){:root{--bg:#0d0b14;--ink:#f4f1fc;--h:#b9a4ff;--a:#c4b5fd;--muted:#ada3c4;--line:rgba(196,181,253,.18)}}
    body{font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;max-width:760px;margin:40px auto;padding:0 20px;line-height:1.65;color:var(--ink);background:var(--bg)}
    h1{font-size:1.75rem;color:var(--h)}h2{font-size:1.15rem;margin-top:1.6rem}a{color:var(--a)}
    .meta{color:var(--muted);font-size:.9rem}
    nav{display:flex;flex-wrap:wrap;gap:12px;margin:0 0 24px;padding-bottom:12px;border-bottom:1px solid var(--line);font-size:.92rem}
  </style>
</head>
<body>
  <nav aria-label="Thông tin pháp lý">
    <a href="/privacy">Quyền riêng tư</a>
    <a href="/terms">Điều khoản</a>
    <a href="/community">Cộng đồng</a>
    <a href="/child-safety">An toàn trẻ em</a>
    <a href="/support">Hỗ trợ</a>
    <a href="/delete-account">Xóa tài khoản</a>
  </nav>
  ${body}
</body>
</html>`;

const PRIVACY_HTML = renderPage("Chính sách quyền riêng tư", `<h1>Chính sách quyền riêng tư — Kinnect (app.kinnect.live)</h1>
  <p class="meta">Cập nhật lần cuối: 28/11/2026 · Liên hệ: <a href="mailto:support@kinnect.com">support@kinnect.com</a></p>
  <p>Ứng dụng <strong>Kinnect</strong> cam kết bảo vệ quyền riêng tư và dữ liệu cá nhân của người dùng theo các nguyên tắc minh bạch và tối thiểu hóa dữ liệu.</p>
  <h2>1. Dữ liệu chúng tôi thu thập</h2>
  <ul>
    <li><strong>Thông tin tài khoản:</strong> tên hiển thị, tên người dùng, ảnh đại diện, thông tin đăng nhập hoặc định danh OAuth (Google/Facebook) khi bạn chọn liên kết.</li>
    <li><strong>Nội dung người dùng tạo:</strong> bài viết, bình luận, tin nhắn, tệp đính kèm và thông tin phòng phát trực tiếp do bạn chủ động gửi hoặc chia sẻ.</li>
    <li><strong>Quyền thiết bị:</strong> Camera và Micrô chỉ được sử dụng khi bạn chủ động gọi thoại/video, phát trực tiếp hoặc quay/chụp nội dung; Vị trí gần đúng chỉ dùng khi bạn bật tính năng chia sẻ khoảng cách.</li>
    <li><strong>Thông báo đẩy &amp; giao dịch:</strong> mã thiết bị Firebase Cloud Messaging (FCM) để nhận thông báo tin nhắn/cuộc gọi, và mã xác minh giao dịch Google Play Billing khi nạp xu.</li>
  </ul>
  <h2>2. Mục đích sử dụng dữ liệu</h2>
  <p>Dữ liệu chỉ được dùng để vận hành các tính năng cốt lõi của ứng dụng (đăng nhập, nhắn tin, gọi thoại/video, bảng tin, quản lý ví xu, phòng chống gian lận và hỗ trợ người dùng). Chúng tôi không bán dữ liệu cá nhân của bạn cho bên thứ ba.</p>
  <h2>3. Bảo mật và lưu trữ</h2>
  <p>Mọi kết nối giữa ứng dụng và máy chủ đều được mã hóa qua HTTPS/WSS. Bạn có thể quản lý quyền riêng tư hoặc xóa tài khoản bất kỳ lúc nào.</p>
  <h2>4. Xóa tài khoản và dữ liệu</h2>
  <p>Bạn có thể xóa tài khoản trực tiếp trong ứng dụng (<em>Tài khoản → Cài đặt → Xóa tài khoản</em>) hoặc xem hướng dẫn tại <a href="/delete-account">/delete-account</a>, hoặc liên hệ <a href="mailto:support@kinnect.com">support@kinnect.com</a>.</p>`);

const DELETE_HTML = renderPage("Xóa tài khoản", `<h1>Yêu cầu xóa tài khoản — Kinnect</h1>
  <p>Để xóa vĩnh viễn tài khoản Kinnect và dữ liệu liên quan:</p>
  <ol>
    <li>Mở ứng dụng <strong>Kinnect</strong> trên thiết bị Android.</li>
    <li>Vào <strong>Tài khoản → Cài đặt và quyền riêng tư → Xóa tài khoản</strong> và xác nhận thao tác.</li>
  </ol>
  <p>Nếu bạn không còn truy cập được vào ứng dụng, vui lòng gửi email yêu cầu xóa tài khoản tới <a href="mailto:support@kinnect.com">support@kinnect.com</a> kèm tên đăng nhập của bạn.</p>`);

const TERMS_HTML = renderPage("Điều khoản sử dụng", `<h1>Điều khoản sử dụng — Kinnect</h1>
  <p class="meta">Phiên bản thử nghiệm nội bộ · Cập nhật: 28/11/2026</p>
  <p>Khi sử dụng Kinnect trong giai đoạn thử nghiệm nội bộ, bạn đồng ý tuân thủ quy tắc ứng xử cộng đồng, không phát tán nội dung vi phạm pháp luật, không gian lận giao dịch và tự bảo mật thông tin đăng nhập.</p>`);

const COMMUNITY_HTML = renderPage("Tiêu chuẩn cộng đồng", `<h1>Tiêu chuẩn cộng đồng — Kinnect</h1>
  <p>Kinnect không chấp nhận nội dung quấy rối, thù ghét, bạo lực, lừa đảo, mạo danh hoặc xâm phạm quyền riêng tư người khác. Nội dung vi phạm có thể bị ẩn hoặc khóa tài khoản theo mức độ.</p>`);

const CHILD_SAFETY_HTML = renderPage("An toàn trẻ em", `<h1>Chính sách an toàn trẻ em — Kinnect</h1>
  <p>Kinnect nghiêm cấm tuyệt đối mọi hành vi bóc lột, xâm hại hoặc đe dọa an toàn trẻ em (CSAE/CSAM). Mọi báo cáo liên quan được ưu tiên xử lý khẩn cấp và báo cáo cơ quan chức năng theo quy định.</p>
  <p>Liên hệ khẩn cấp: <a href="mailto:support@kinnect.com">support@kinnect.com</a>.</p>`);

const SUPPORT_HTML = renderPage("Hỗ trợ người dùng", `<h1>Hỗ trợ — Kinnect</h1>
  <p>Nếu bạn gặp sự cố đăng nhập, khôi phục tài khoản, lỗi kỹ thuật hoặc cần báo cáo vi phạm, vui lòng liên hệ đội ngũ hỗ trợ qua email <a href="mailto:support@kinnect.com">support@kinnect.com</a>.</p>`);

const HTML_ROUTES = {
  "/privacy": PRIVACY_HTML,
  "/delete-account": DELETE_HTML,
  "/terms": TERMS_HTML,
  "/community": COMMUNITY_HTML,
  "/child-safety": CHILD_SAFETY_HTML,
  "/support": SUPPORT_HTML,
};

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname;
    if (request.method === "GET" || request.method === "HEAD") {
      const normalized = path.replace(/\.html$/, "").replace(/\/$/, "") || "/";
      const html = HTML_ROUTES[normalized];
      if (html) {
        return new Response(request.method === "HEAD" ? null : html, {
          status: 200,
          headers: {
            "Content-Type": "text/html; charset=utf-8",
            "Cache-Control": "public, max-age=300",
            "X-Robots-Tag": "noindex, nofollow",
          },
        });
      }
      if (/^\/fgs-[a-z0-9-]+\.mp4$/.test(path) && env.MEDIA_BUCKET) {
        const key = path.slice(1);
        const head = await env.MEDIA_BUCKET.head(key);
        if (head) {
          const total = Number(head.size || 0);
          const headers = new Headers();
          headers.set("Content-Type", head.httpMetadata?.contentType || "video/mp4");
          headers.set("Accept-Ranges", "bytes");
          headers.set("Cache-Control", "public, max-age=3600");
          headers.set("X-Robots-Tag", "noindex, nofollow");
          if (request.method === "HEAD") {
            headers.set("Content-Length", String(total));
            return new Response(null, { status: 200, headers });
          }
          const range = request.headers.get("Range");
          if (range) {
            const m = range.trim().match(/^bytes=(\d*)-(\d*)$/);
            if (m && (m[1] || m[2])) {
              let start, end;
              if (!m[1]) {
                const suffix = Number(m[2]);
                if (!Number.isSafeInteger(suffix) || suffix <= 0 || total <= 0) {
                  headers.set("Content-Range", `bytes */${total}`);
                  return new Response(null, { status: 416, headers });
                }
                start = Math.max(0, total - suffix);
                end = total - 1;
              } else {
                start = Number(m[1]);
                end = m[2] ? Math.min(Number(m[2]), total - 1) : total - 1;
              }
              if (Number.isSafeInteger(start) && Number.isSafeInteger(end) && start >= 0 && start <= end && start < total) {
                const obj = await env.MEDIA_BUCKET.get(key, { range: { offset: start, length: end - start + 1 } });
                if (obj) {
                  headers.set("Content-Range", `bytes ${start}-${end}/${total}`);
                  headers.set("Content-Length", String(end - start + 1));
                  return new Response(obj.body, { status: 206, headers });
                }
              }
            }
            headers.set("Content-Range", `bytes */${total}`);
            return new Response(null, { status: 416, headers });
          }
          const obj = await env.MEDIA_BUCKET.get(key);
          if (obj) {
            headers.set("Content-Length", String(obj.size ?? total));
            return new Response(obj.body, { status: 200, headers });
          }
        }
      }
    }
    return new Response("Not Found", {
      status: 404,
      headers: {
        "Content-Type": "text/plain; charset=utf-8",
        "Cache-Control": "no-store",
        "X-Robots-Tag": "noindex, nofollow",
      },
    });
  },
};

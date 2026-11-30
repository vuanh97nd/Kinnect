"""Sinh các trang website Kinnect vào dist/ từ src/.

Mỗi file trong src/pages/*.html có dòng đầu là JSON (title, description, path, nav),
phần còn lại là nội dung <main>. Thanh trên, chân trang và hộp hướng dẫn thiết bị
dùng chung từ src/layout.html (hoặc landing-layout.html / standalone-layout.html).

Chạy: python build.py
"""
import json
import hashlib
import re
import pathlib
import shutil

ROOT = pathlib.Path(__file__).parent
SRC = ROOT / "src"
DIST = ROOT / "dist"
SITE = "https://kinnect.io.vn"

DIST.mkdir(parents=True, exist_ok=True)
for src_asset in ["home.css", "home.js"]:
    if (SRC / src_asset).is_file():
        shutil.copy2(SRC / src_asset, DIST / src_asset)
NAV = [
    ("privacy", "/privacy", "Quyền riêng tư"),
    ("terms", "/terms", "Điều khoản"),
    ("community", "/community", "Cộng đồng"),
    ("child-safety", "/child-safety", "An toàn trẻ em"),
    ("support", "/support", "Hỗ trợ"),
]

layout = (SRC / "layout.html").read_text(encoding="utf-8")
landing_layout = (SRC / "landing-layout.html").read_text(encoding="utf-8")
standalone_layout = (SRC / "standalone-layout.html").read_text(encoding="utf-8")

sitemap = []
for page in sorted((SRC / "pages").glob("*.html")):
    raw = page.read_text(encoding="utf-8")
    meta, end_idx = json.JSONDecoder().raw_decode(raw.lstrip())
    offset = len(raw) - len(raw.lstrip()) + end_idx
    body = raw[offset:].lstrip("\r\n")
    nav = "".join(
        f'<a href="{href}"{" aria-current=\"page\"" if key == meta.get("nav") else ""}>{label}</a>'
        for key, href, label in NAV
    )
    url = SITE + meta["path"]
    layout_kind = meta.get("layout")
    if layout_kind == "landing-v2":
        page_layout = landing_layout
    elif layout_kind == "standalone":
        page_layout = standalone_layout
    else:
        page_layout = layout
    robots = meta.get("robots", "noindex, nofollow")
    html = (
        page_layout.replace("{{title}}", meta["title"])
        .replace("{{description}}", meta["description"])
        .replace("{{url}}", url)
        .replace("{{robots}}", robots)
        .replace("{{nav}}", nav)
        .replace("{{main}}", body)
    )
    # Version changed assets so existing browsers receive the current design.
    html = re.sub(
        r'((?:src|href)="/)(style\.css|app\.js|home\.css|home\.js|mobile-home\.css)(?:\?v=[^" ]*)?',
        lambda match: match.group(1)
        + match.group(2)
        + "?v="
        + hashlib.sha256((DIST / match.group(2)).read_bytes()).hexdigest()[:12],
        html,
    )
    (DIST / page.name).write_text(html, encoding="utf-8")
    if robots.startswith("noindex"):
        continue
    sitemap.append(url)

(DIST / "sitemap.xml").write_text(
    '<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n'
    + "".join(f"  <url><loc>{u}</loc></url>\n" for u in sitemap)
    + "</urlset>\n",
    encoding="utf-8",
)
print("Đã tạo", len(list((SRC / "pages").glob("*.html"))), "trang;", len(sitemap), "trang trong sitemap")

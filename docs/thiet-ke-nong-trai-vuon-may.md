# Phase 0 · Nông Trại và Khu Vườn Trên Mây

Baseline Git `3fef7bbb`, nhánh `feat/farm-skygarden`. Đặc tả này chốt hợp đồng cho hai mục riêng trong cùng tab **Trò chơi**. Mỗi mục có kho, vàng, trạng thái, bảng xếp hạng và cờ phát hành riêng. Phase 0 cung cấp backend và giữ nguyên các điểm vào trò chơi trên client hiện tại. Màn hình và mục điều hướng dùng API mới thuộc Phase 1.

| Game ID | Tên hiển thị | Cây khởi đầu | Thời gian chín | Thưởng mỗi lần thu |
| --- | --- | --- | --- | --- |
| `farm` | Nông Trại | Củ cải (`radish`) | 60 giây | 1 củ cải, 1 hạt củ cải, 5 vàng game |
| `sky-garden` | Khu Vườn Trên Mây | Quả mây (`cloudberry`) | 90 giây | 1 quả mây, 1 hạt quả mây, 7 vàng game |

Hai hồ sơ đều bắt đầu với hai ô (ID 1 và 2) và một hạt giống tương ứng. Gieo trừ một hạt và tạo một job. Tưới miễn phí một lần cho mỗi job, là điều kiện thu hoạch và giữ nguyên mốc chín. Máy chủ chỉ cho thu khi đã tưới và `now >= ready_at_ms`. Thu xong giải phóng ô, cộng phần thưởng cố định và một điểm tuần. Cây giữ nguyên tiến độ qua lần đóng ứng dụng và qua lần khởi động lại máy chủ. Kiểm tra thời gian lúc đọc hoặc xử lý lệnh, nên Phase 0 chạy được mà không cần tác vụ nền.

## Ranh giới kinh tế

Game dùng vật phẩm và `gold` lưu trong kho riêng theo `(actor_id, game_id)`. Vàng chỉ kiếm từ việc chơi, có giá trị sử dụng nội bộ trong chế độ đã cấp. Cấm mua bằng tiền thật hoặc Xu Kinnect (kể cả Xu tặng), quy đổi, rút, chuyển giữa hai game, đổi ra quyền lợi có giá trị bên ngoài, mua bán giữa người chơi, trả phí tham gia hay đặt cược. Live Gifts, quà Live và số dư ví Kinnect không được đọc hoặc ghi bởi engine, cũng không tạo ưu thế hay phần thưởng trong vườn. Chính sách này thay thế các ý tưởng Xu/Live trong [thiết kế Nông Trại cũ](thiet-ke-game-nong-trai.md) đối với hai chế độ dùng API mới.

Phase 0 khóa toàn bộ đường mua, đổi và rút giá trị cho tính năng này. Việc duyệt bản phát hành thuộc Google Play và App Store. Khi nộp bản phát hành, mô tả đúng cách kiếm và dùng vàng trong ghi chú xét duyệt. [Google Play Payments](https://support.google.com/googleplay/android-developer/answer/9858738), [App Store Review Guidelines §3.1 và §5.3](https://developer.apple.com/app-store/review/guidelines/).

## Dữ liệu và giao dịch

SQLite dùng các bảng `garden_*` trong cơ sở dữ liệu của tiến trình Node, khởi tạo lười ở lần truy cập chế độ đã bật đầu tiên. Postgres dùng schema riêng `kinnect_gardens`, với khóa ngoại tới `kinnect_core.users`. Hai hệ thống cascade theo tài khoản để xóa dữ liệu cùng hồ sơ Kinnect. SQLite lưu số nguyên và JSON dạng TEXT trong bảng STRICT. Postgres dùng BIGINT cho thời gian, số lượng, điểm và phiên bản, INTEGER cho ID ô và trạng thái HTTP, JSONB cho payload sự kiện và phản hồi lưu.

| Bảng | Khóa và dữ liệu chính |
| --- | --- |
| `garden_profiles` | PK `(actor_id, game_id)`. Phiên bản tăng một mỗi lần lệnh đổi vườn thành công. |
| `garden_inventory` | PK `(actor_id, game_id, item_id)`. `CHECK (quantity >= 0)` và lệnh trừ có điều kiện. |
| `garden_slots` | PK `(actor_id, game_id, slot_id)`. `job_id` là job đang chiếm ô hoặc NULL. |
| `garden_jobs` | PK `(actor_id, game_id, job_id)`. Lưu cây, ô, thời gian gieo, chín, tưới, thu. Chỉ mục unique có điều kiện giới hạn một job chưa thu trên mỗi ô. |
| `garden_commands` | UNIQUE `(actor_id, game_id, request_id)`. SHA-256 payload, trạng thái HTTP, JSON phản hồi và thời gian xử lý. |
| `garden_ledger` | PK `(actor_id, game_id, request_id, item_id)`. Mỗi dòng là số lượng tăng/giảm của một vật phẩm do lệnh. Hạt cấp khi tạo hồ sơ là số dư đầu kỳ. |
| `garden_outbox` | PK `(actor_id, game_id, version)`. JSON sự kiện và dấu thời gian phát nullable, chỉ mục sự kiện chờ phát. |
| `garden_weekly_scores` | PK `(actor_id, game_id, week_start_ms)`. Chỉ mục theo game, tuần, điểm giảm dần và tài khoản. |

SQLite dùng `BEGIN IMMEDIATE` và thực thi đồng bộ trên kết nối hiện có. Postgres dùng một kết nối dành riêng cho giao dịch READ COMMITTED, khóa hàng hồ sơ bằng `SELECT … FOR UPDATE` và lấy giờ UTC bằng `clock_timestamp()` sau khi có khóa. SQLite dùng đồng hồ của tiến trình Node; `serverNowMs` và mọi mốc thời gian đều là số mili giây Unix UTC. Job, kho, ledger, điểm, phiên bản, outbox và phản hồi idempotency cùng commit hoặc cùng rollback. Phạm vi khóa của Postgres là một người chơi trong một chế độ. Hai lệnh thu cùng job chỉ có một lệnh đổi trạng thái và cấp thưởng.

Schema Postgres dành cho backend. Migration thu hồi quyền của PUBLIC và các vai trò Data API phổ biến nếu có, bật RLS và cấp quyền chạy cho vai trò backend `kinnect_api` nếu vai trò này đã được tạo. Giữ `kinnect_gardens` ngoài danh sách schema được công khai qua PostgREST/Supabase. Áp migration sau các bảng Kinnect Core, với tài khoản migration có quyền tạo schema và tham chiếu `kinnect_core.users`.

## REST

Tiền tố `/api/games/gardens/:gameId`. Mọi endpoint yêu cầu phiên Kinnect hợp lệ. POST dùng `Content-Type: application/json` và cơ chế kiểm tra nguồn gốc hiện có. Các phản hồi vườn dùng `Cache-Control: no-store`.

| Endpoint | Hợp đồng |
| --- | --- |
| `GET /me` | Khởi tạo nếu cần, trả `{gameId, version, serverNowMs, slots, inventory}`. Mỗi ô là `{slotId, job}`, với `job` là null hoặc `{jobId, cropId, plantedAtMs, readyAtMs, wateredAtMs}`. Mỗi dòng kho là `{itemId, quantity}`. |
| `GET /friends/:userId` | Trả `{gameId, userId, version, serverNowMs, slots}` cho vườn đã khởi tạo của bạn đã chấp nhận kết bạn. Trả 404 nếu thiếu vườn, tài khoản bị đình chỉ, chưa là bạn hoặc có chặn theo một trong hai hướng. |
| `GET /leaderboard?scope=friends` | Phạm vi mặc định là `friends`. Trả `{gameId, scope, serverNowMs, weekStartMs, entries}`. Tối đa 50 người có điểm trong tuần gồm bản thân và bạn đủ điều kiện, xếp theo điểm giảm dần rồi ID tài khoản. Mỗi dòng là `{rank, userId, score}`. Tuần bắt đầu thứ Hai 00:00 UTC. |
| `POST /actions` | Đọc lệnh theo cấu trúc bên dưới. Thành công trả 200 và cùng dạng trạng thái như `GET /me`. |
| `POST /friends/:userId/visit` | Gửi `{}`. Cùng quyền và kết quả với `GET /friends/:userId`, thêm `visited: true`. Chuyến thăm chỉ xem, chưa phát thưởng, ghi lịch sử hay gửi thông báo. |

Lệnh nhận đúng các trường dành cho hành động. Máy chủ từ chối trường thừa, bao gồm thời gian client, ID chủ vườn hay số phần thưởng.

```json
{"requestId":"p-001","action":"plant","slotId":1,"cropId":"radish"}
{"requestId":"w-001","action":"water","slotId":1,"jobId":"p-001"}
{"requestId":"h-001","action":"harvest","slotId":1,"jobId":"p-001"}
```

`requestId` dài 1–96 ký tự ASCII thuộc `[A-Za-z0-9_-]`. Job nhận ID của lệnh gieo để một lệnh cũ không tác động lên cây thay thế. Hash SHA-256 lấy từ JSON chuẩn hóa thứ tự khóa của payload, bỏ `requestId` vì trường này đã nằm trong khóa lưu lệnh. Retry cùng nội dung trả nguyên trạng thái HTTP và nội dung đã lưu, kể cả lỗi nghiệp vụ và mốc `serverNowMs` cũ. Trùng ID với payload khác trả 409 `GARDEN_REQUEST_CONFLICT`. Client dùng ID mới cho lần thử có chủ ý sau 409 `GARDEN_NOT_READY`.

Lỗi vườn dùng `{code, error}` và có thể thêm `serverNowMs` hoặc `readyAtMs`. Phản hồi gồm 400 cho yêu cầu sai định dạng, 401 cho phiên thiếu hoặc hết hạn, 404 cho game không tồn tại/game tắt/vườn bạn không truy cập được, 405 cho sai phương thức, 409 cho xung đột nghiệp vụ (chưa chín, chưa tưới, hết hạt, ô bận, job đã đổi hoặc trùng ID khác payload).

## WebSocket và cờ phát hành

Node gửi `{"type":"garden-updated","gameId":"farm","version":3,"serverNowMs":1796169660000}` sau commit cho các kết nối đang xác thực của chủ vườn. Retry đã lưu và lệnh thất bại không phát sự kiện. Nếu mất kết nối hoặc thấy phiên bản mới hơn, client lấy lại `GET /me`. Phase 0 ghi outbox bền vững và phát trực tiếp theo khả năng của tiến trình Node. Chưa có tiến trình phát lại hay giao sự kiện giữa nhiều máy chủ.

| Biến môi trường | Chế độ |
| --- | --- |
| `KINNECT_GAME_FARM_ENABLED=1` | Nông Trại |
| `KINNECT_GAME_SKY_GARDEN_ENABLED=1` | Khu Vườn Trên Mây |

Mọi giá trị khác, kể cả khi thiếu biến, đều tắt. API trả 404 `GARDEN_DISABLED` cho người dùng đã xác thực. Client dùng cờ tương ứng khi bổ sung mục vào tab Trò chơi. Adapter Postgres nhận `pg.Client` đã kết nối hoặc client lấy riêng từ pool, tương thích Workers/Hyperdrive. Phase 0 phục vụ REST qua Node/SQLite. Khi tích hợp Cloudflare, gắn adapter vào Worker sau lớp xác thực và chọn một nơi ghi có thẩm quyền cho mỗi môi trường trước khi bật cờ. Phase 1 cần kiểm tra tích hợp client, PostgreSQL nhiều kết nối trên staging và cơ chế phát lại outbox trước khi mở rộng triển khai.

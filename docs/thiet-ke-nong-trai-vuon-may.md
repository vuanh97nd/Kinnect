# Phase 1 · Backend Nông Trại và Khu Vườn Trên Mây

Baseline hợp nhất `ff6d7218`. Hai chế độ có kho, vàng, trạng thái, bảng xếp hạng và cờ phát hành riêng. Phase 1 mở rộng hợp đồng backend trên dữ liệu Phase 0.

| Game ID | Tên hiển thị | Cây khởi đầu | Thời gian chín | Thưởng mỗi lần thu |
| --- | --- | --- | --- | --- |
| `farm` | Nông Trại | Củ cải (`radish`) | 60 giây | 1 củ cải, 1 hạt củ cải, 5 vàng game |
| `sky-garden` | Khu Vườn Trên Mây | Quả mây (`cloudberry`) | 90 giây | 1 quả mây, 1 hạt quả mây, 7 vàng game |

Hai hồ sơ đều bắt đầu với hai ô (ID 1 và 2) và một hạt giống tương ứng. Gieo trừ một hạt và tạo một job. Tưới miễn phí một lần cho mỗi job, là điều kiện thu hoạch và giữ nguyên mốc chín. Máy chủ chỉ cho thu khi đã tưới và `now >= ready_at_ms`. Thu xong giải phóng ô, cộng một hạt cùng loại, nông sản, vàng game và một điểm tuần. Cây giữ nguyên tiến độ qua lần đóng ứng dụng và qua lần khởi động lại máy chủ. Máy chủ kiểm tra thời gian lúc đọc hoặc xử lý lệnh.

## Ranh giới kinh tế

Game dùng vật phẩm và `gold` lưu trong kho riêng theo `(actor_id, game_id)`. Vàng chỉ kiếm từ việc chơi, có giá trị sử dụng nội bộ trong chế độ đã cấp. Cấm mua bằng tiền thật hoặc Xu Kinnect (kể cả Xu tặng), quy đổi, rút, chuyển giữa hai game, đổi ra quyền lợi có giá trị bên ngoài, mua bán giữa người chơi, trả phí tham gia hay đặt cược. Live Gifts, quà Live và số dư ví Kinnect không được đọc hoặc ghi bởi engine, cũng không tạo ưu thế hay phần thưởng trong vườn. Chính sách này thay thế các ý tưởng Xu/Live trong [thiết kế Nông Trại cũ](thiet-ke-game-nong-trai.md) đối với hai chế độ dùng API mới.

Phase 1 dùng vàng game để mua hạt Nông Trại, mở tầng mây và nâng cấp chậu. Việc duyệt bản phát hành thuộc Google Play và App Store. Khi nộp bản phát hành, mô tả đúng cách kiếm và dùng vàng trong ghi chú xét duyệt. [Google Play Payments](https://support.google.com/googleplay/android-developer/answer/9858738), [App Store Review Guidelines §3.1 và §5.3](https://developer.apple.com/app-store/review/guidelines/).

## Dữ liệu và giao dịch

SQLite dùng các bảng `garden_*` trong cơ sở dữ liệu của tiến trình Node, khởi tạo lười ở lần truy cập chế độ đã bật đầu tiên. Postgres dùng schema riêng `kinnect_gardens`, với khóa ngoại tới `kinnect_core.users`. Hai hệ thống cascade theo tài khoản để xóa dữ liệu cùng hồ sơ Kinnect. SQLite lưu số nguyên và JSON dạng TEXT trong bảng STRICT. Postgres dùng BIGINT cho thời gian, số lượng, điểm và phiên bản, INTEGER cho ID ô và trạng thái HTTP, JSONB cho payload sự kiện và phản hồi lưu.

| Bảng | Khóa và dữ liệu chính |
| --- | --- |
| `garden_profiles` | PK `(actor_id, game_id)`. Phiên bản tăng một mỗi lần lệnh đổi vườn thành công. |
| `garden_inventory` | PK `(actor_id, game_id, item_id)`. `CHECK (quantity >= 0)` và lệnh trừ có điều kiện. |
| `garden_slots` | PK `(actor_id, game_id, slot_id)`. `job_id` là job đang chiếm ô hoặc NULL. `pot_level` lưu cấp chậu. |
| `garden_jobs` | PK `(actor_id, game_id, job_id)`. Lưu loại job (`crop`, `animal`, `craft`), vật phẩm, ô, trạng thái bọ và các mốc UTC. Chỉ mục unique có điều kiện giới hạn một job chưa thu trên mỗi ô. |
| `garden_order_claims` | PK `(actor_id, game_id, order_id)`. Mỗi chủ vườn chỉ giao mỗi đơn NPC một lần. |
| `garden_commands` | UNIQUE `(actor_id, game_id, request_id)`. SHA-256 payload, trạng thái HTTP, JSON phản hồi và thời gian xử lý. |
| `garden_ledger` | PK `(actor_id, game_id, request_id, item_id)`. Mỗi dòng là số lượng tăng/giảm của một vật phẩm do lệnh. Hạt cấp khi tạo hồ sơ là số dư đầu kỳ. |
| `garden_outbox` | PK `(actor_id, game_id, version)`. JSON sự kiện và dấu thời gian phát nullable, chỉ mục sự kiện chờ phát. |
| `garden_weekly_scores` | PK `(actor_id, game_id, week_start_ms)`. Chỉ mục theo game, tuần, điểm giảm dần và tài khoản. |

SQLite dùng `BEGIN IMMEDIATE` và thực thi đồng bộ trên kết nối hiện có. Postgres dùng một kết nối dành riêng cho giao dịch READ COMMITTED, khóa hàng hồ sơ bằng `SELECT … FOR UPDATE` và lấy giờ UTC bằng `clock_timestamp()` sau khi có khóa. SQLite dùng đồng hồ của tiến trình Node. `serverNowMs` và mọi mốc thời gian đều là số mili giây Unix UTC. Job, kho, lượt giao đơn, ledger, điểm, phiên bản, outbox và phản hồi idempotency cùng commit hoặc cùng rollback. Phạm vi khóa của Postgres là một người chơi trong một chế độ. Hai lệnh thu cùng job chỉ có một lệnh đổi trạng thái và cấp thưởng. Khi nâng từ Phase 0, ô chậu mặc định là đất nung và cây đang trồng giữ nguyên thời gian chín. Farm tạo thêm hai ô chuồng và máy khi chủ vườn truy cập. Các phản hồi idempotency cũ được giữ nguyên.

Schema Postgres dành cho backend. Migration thu hồi quyền của PUBLIC và các vai trò Data API phổ biến nếu có, bật RLS và cấp quyền chạy cho vai trò backend `kinnect_api` nếu vai trò này đã được tạo. Giữ `kinnect_gardens` ngoài danh sách schema được công khai qua PostgREST/Supabase. Áp migration sau các bảng Kinnect Core, với tài khoản migration có quyền tạo schema và tham chiếu `kinnect_core.users`.

## REST

Tiền tố `/api/games/gardens/:gameId`. Mọi endpoint yêu cầu phiên Kinnect hợp lệ. POST dùng `Content-Type: application/json` và cơ chế kiểm tra nguồn gốc hiện có. Các phản hồi vườn dùng `Cache-Control: no-store`.

| Endpoint | Hợp đồng |
| --- | --- |
| `GET /me` | Khởi tạo nếu cần, trả `{gameId, version, revision, serverNowMs, slots, inventory}` cùng trường mở rộng theo chế độ. `revision` bằng `version`. Mỗi ô có `{slotId, job}`, với `job` là null hoặc `{jobId, kind, cropId, plantedAtMs, readyAtMs, wateredAtMs}`. Mỗi dòng kho là `{itemId, quantity}`. |
| `GET /friends/:userId` | Trả `{gameId, userId, version, revision, serverNowMs, slots}` cho vườn đã khởi tạo của bạn đã chấp nhận kết bạn. Trả 404 nếu thiếu vườn, tài khoản bị đình chỉ, chưa là bạn hoặc có chặn theo một trong hai hướng. |
| `GET /leaderboard?scope=friends` | Phạm vi mặc định là `friends`. Trả `{gameId, scope, serverNowMs, weekStartMs, entries}`. Tối đa 50 người có điểm trong tuần gồm bản thân và bạn đủ điều kiện, xếp theo điểm giảm dần rồi ID tài khoản. Mỗi dòng là `{rank, userId, score}`. Tuần bắt đầu thứ Hai 00:00 UTC. |
| `POST /actions` | Đọc lệnh theo cấu trúc bên dưới. Thành công trả 200 và cùng dạng trạng thái như `GET /me`. |
| `POST /friends/:userId/visit` | Gửi `{}`. Cùng quyền và kết quả với `GET /friends/:userId`, thêm `visited: true`. Chuyến thăm chỉ xem, chưa phát thưởng, ghi lịch sử hay gửi thông báo. |

Lệnh nhận đúng các trường dành cho hành động. Máy chủ từ chối trường thừa, bao gồm thời gian client, ID chủ vườn hay số phần thưởng.

```json
{"requestId":"p-001","action":"plant","slotId":1,"cropId":"radish"}
{"requestId":"w-001","action":"water","slotId":1,"jobId":"p-001"}
{"requestId":"h-001","action":"harvest","slotId":1,"jobId":"p-001"}
```

`requestId` dài 1–96 ký tự ASCII thuộc `[A-Za-z0-9_-]`. Job nhận ID của lệnh bắt đầu. Lệnh tưới, bắt bọ hoặc thu dùng ID đó để gắn với đúng job. Hash SHA-256 lấy từ JSON chuẩn hóa thứ tự khóa của payload, bỏ `requestId` vì trường này đã nằm trong khóa lưu lệnh. Retry cùng nội dung trả nguyên trạng thái HTTP và nội dung đã lưu, kể cả lỗi nghiệp vụ và mốc `serverNowMs` cũ. Trùng ID với payload khác trả 409 `GARDEN_REQUEST_CONFLICT`. Client dùng ID mới cho lần thử có chủ ý sau 409 `GARDEN_NOT_READY`.

Lỗi vườn dùng `{code, error}` và có thể thêm `serverNowMs` hoặc `readyAtMs`. Phản hồi gồm 400 cho yêu cầu sai định dạng, 401 cho phiên thiếu hoặc hết hạn, 404 cho game không tồn tại/game tắt/vườn bạn không truy cập được, 405 cho sai phương thức, 409 cho xung đột nghiệp vụ (chưa chín, chưa tưới, hết hạt, ô bận, job đã đổi hoặc trùng ID khác payload).

## Nông Trại

| Cây | `cropId` | Vàng mua một hạt | Thời gian lớn | Vàng thu hoạch |
| --- | --- | ---: | ---: | ---: |
| Củ cải | `radish` | 2 | 60 giây | 5 |
| Cà rốt | `carrot` | 3 | 120 giây | 8 |
| Bắp | `corn` | 4 | 180 giây | 11 |

| Hành động | Trường ngoài `requestId` và `action` | Kết quả |
| --- | --- | --- |
| `buy_seed` | `cropId`, `quantity` tùy chọn (số nguyên 1–100, mặc định 1) | Trừ vàng game và cộng hạt. |
| `feed_animal` | `slotId` tùy chọn, giá trị 101 | Tốn 1 bắp để cho gà ăn. Job sẵn sàng sau 1 giờ. |
| `collect_animal` | `jobId`, `slotId` tùy chọn (101) | Nhận 1 trứng (`animal:egg`). |
| `start_craft` | `slotId` tùy chọn, giá trị 102 | Tốn 1 củ cải và 1 cà rốt. Job sẵn sàng sau 30 phút. |
| `collect_craft` | `jobId`, `slotId` tùy chọn (102) | Nhận 1 súp rau củ (`product:vegetable_soup`). |
| `fulfill_order` | `orderId` | Trừ nông sản, ghi lượt giao và cộng vàng game cùng XP. Đơn đã giao trả 409 `GARDEN_ORDER_FULFILLED` nếu gửi bằng `requestId` mới. |

`GET /me` trả thêm `xp`, `seedShop` (gồm `cropId`, `name`, `growthMs`, `harvestGold`, `priceGold`), `stations.animal` và `stations.craft` (cấu hình, nguyên liệu, sản phẩm, job hiện tại), cùng `orders`. Mỗi đơn có `orderId`, `name`, `items` gồm `{cropId, quantity}`, `rewardGold`, `rewardXp`, `fulfilled`, `canFulfill`. Đơn `market_radish` đổi 1 củ cải lấy 9 vàng và 3 XP. Đơn `harvest_basket` đổi 1 cà rốt và 1 bắp lấy 20 vàng và 7 XP.

## Khu Vườn Trên Mây

Tầng 1 có ô 1 và 2. `unlock_tier` nhận `{tier: 2}`, tốn 14 vàng game để mở ô 3 và 4. `GET /me` trả `tiers` với `tier`, `slotIds`, `costGold`, `unlocked`, `canUnlock`. Mỗi ô trả `tier` và `pot` với cấp, tên, hiệu ứng và giá nâng tiếp theo. `upgrade_pot` nhận `{slotId}` và tăng một cấp khi chậu trống.

| Cấp | Chậu | Giá nâng lên cấp này | Thời gian lớn của quả mây | Nông sản cơ bản |
| ---: | --- | ---: | ---: | ---: |
| 1 | Đất nung (`terracotta`) | 0 | 90 giây | 1 |
| 2 | Gốm (`ceramic`) | 7 | 76,5 giây (giảm 15%) | 1 |
| 3 | Mây bạc (`silver_cloud`) | 14 | 90 giây | 2 |

Mỗi chậu áp dụng hiệu ứng của cấp hiện tại. Mỗi cây mới có `job.hasBug: true`. Dùng `catch_bug` với `{slotId, jobId}` để bỏ bọ, đặt `job.bugCaught: true` và cộng 1 quả khi thu. Phần thưởng bắt bọ cộng dồn với hiệu ứng tăng sản lượng của chậu mây bạc. `water` vẫn là điều kiện thu.

Tên hành động có dấu gạch dưới hoặc dấu gạch ngang đều hợp lệ, chẳng hạn `fulfill_order` và `fulfill-order`. Khi retry, gửi đúng payload ban đầu để giữ nguyên hash của lệnh.

## WebSocket và cờ phát hành

Sau commit, Node gửi `{"type":"garden-updated","gameId":"farm","ownerId":"user-123","revision":3}` tới mọi WebSocket đang mở và xác thực của chủ vườn. Retry đã lưu và lệnh thất bại không phát sự kiện. Client lấy lại `GET /me` khi kết nối lại hoặc thấy revision mới. Node ghi outbox trong giao dịch và gửi trực tiếp từ tiến trình xử lý lệnh. Phát lại outbox và gửi sự kiện giữa nhiều máy chủ nằm ngoài Phase 1.

| Biến môi trường | Chế độ |
| --- | --- |
| `KINNECT_GAME_FARM_ENABLED=1` | Nông Trại |
| `KINNECT_GAME_SKY_GARDEN_ENABLED=1` | Khu Vườn Trên Mây |

Mọi giá trị khác, kể cả khi thiếu biến, đều tắt. API trả 404 `GARDEN_DISABLED` cho người dùng đã xác thực. Client dùng cờ tương ứng khi bổ sung mục vào tab Trò chơi. Adapter Postgres nhận `pg.Client` đã kết nối hoặc client lấy riêng từ pool, tương thích Workers/Hyperdrive. Node phục vụ REST qua SQLite và phục vụ các tệp tĩnh `/v2-games.js`, `/v2-gardens.js`, `/v2-gardens.css` khi có trên đĩa.

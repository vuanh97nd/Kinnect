# Phase 2 · Backend Nông Trại và Khu Vườn Trên Mây

Baseline hợp nhất `ad5d20c4`. Hai chế độ có kho, vàng, trạng thái, bảng xếp hạng và cờ phát hành riêng. Phase 2 bổ sung trợ giúp bạn bè, lời mời Chat, mốc Feed và push.

| Game ID | Tên hiển thị | Cây khởi đầu | Thời gian chín | Thưởng mỗi lần thu |
| --- | --- | --- | --- | --- |
| `farm` | Nông Trại | Củ cải (`radish`) | 60 giây | 1 củ cải, 1 hạt củ cải, 5 vàng game |
| `sky-garden` | Khu Vườn Trên Mây | Quả mây (`cloudberry`) | 90 giây | 1 quả mây, 1 hạt quả mây, 7 vàng game |

Hai hồ sơ đều bắt đầu với hai ô (ID 1 và 2) và một hạt giống tương ứng. Gieo trừ một hạt và tạo một job. Tưới miễn phí một lần cho mỗi job và là điều kiện thu hoạch. Chủ vườn tự tưới thì giữ nguyên mốc chín. Máy chủ chỉ cho thu khi đã tưới và `now >= ready_at_ms`. Thu xong giải phóng ô, cộng một hạt cùng loại, nông sản, vàng game và một điểm tuần. Cây giữ nguyên tiến độ qua lần đóng ứng dụng và qua lần khởi động lại máy chủ. Máy chủ kiểm tra thời gian lúc đọc hoặc xử lý lệnh.

## Ranh giới kinh tế

Game dùng vật phẩm và `gold` lưu trong kho riêng theo `(actor_id, game_id)`. Vàng chỉ kiếm từ việc chơi, có giá trị sử dụng nội bộ trong chế độ đã cấp. Cấm mua bằng tiền thật hoặc Xu Kinnect (kể cả Xu tặng), quy đổi, rút, chuyển giữa hai game, đổi ra quyền lợi có giá trị bên ngoài, mua bán giữa người chơi, trả phí tham gia hay đặt cược. Live Gifts, quà Live và số dư ví Kinnect không được đọc hoặc ghi bởi engine, cũng không tạo ưu thế hay phần thưởng trong vườn. Chính sách này thay thế các ý tưởng Xu/Live trong [thiết kế Nông Trại cũ](thiet-ke-game-nong-trai.md) đối với hai chế độ dùng API mới.

Phase 1 dùng vàng game để mua hạt Nông Trại, mở tầng mây và nâng cấp chậu. Việc duyệt bản phát hành thuộc Google Play và App Store. Khi nộp bản phát hành, mô tả đúng cách kiếm và dùng vàng trong ghi chú xét duyệt. [Google Play Payments](https://support.google.com/googleplay/android-developer/answer/9858738), [App Store Review Guidelines §3.1 và §5.3](https://developer.apple.com/app-store/review/guidelines/).

## Dữ liệu và giao dịch

SQLite dùng các bảng `garden_*` trong cơ sở dữ liệu của tiến trình Node, khởi tạo khi có truy cập đầu tiên hoặc khi worker push chạy với ít nhất một chế độ đã bật. Postgres dùng schema riêng `kinnect_gardens`, với khóa ngoại tới `kinnect_core.users`. Hai hệ thống cascade theo tài khoản để xóa dữ liệu cùng hồ sơ Kinnect. SQLite lưu số nguyên và JSON dạng TEXT trong bảng STRICT. Postgres dùng BIGINT cho thời gian, số lượng, điểm và phiên bản, INTEGER cho ID ô và trạng thái HTTP, JSONB cho payload sự kiện và phản hồi lưu.

| Bảng | Khóa và dữ liệu chính |
| --- | --- |
| `garden_profiles` | PK `(actor_id, game_id)`. Phiên bản tăng khi lệnh đổi vườn thành công. Lưu quyền thăm, quyền thu hộ và tùy chọn push cho từng chế độ. |
| `garden_inventory` | PK `(actor_id, game_id, item_id)`. `CHECK (quantity >= 0)` và lệnh trừ có điều kiện. |
| `garden_slots` | PK `(actor_id, game_id, slot_id)`. `job_id` là job đang chiếm ô hoặc NULL. `pot_level` lưu cấp chậu. |
| `garden_jobs` | PK `(actor_id, game_id, job_id)`. Lưu loại job (`crop`, `animal`, `craft`), vật phẩm, ô, trạng thái bọ và các mốc UTC. Chỉ mục unique có điều kiện giới hạn một job chưa thu trên mỗi ô. |
| `garden_order_claims` | PK `(actor_id, game_id, order_id)`. Mỗi chủ vườn chỉ giao mỗi đơn NPC một lần. |
| `garden_commands` | UNIQUE `(actor_id, game_id, request_id)`. SHA-256 payload, trạng thái HTTP, JSON phản hồi và thời gian xử lý. |
| `garden_ledger` | PK `(actor_id, game_id, request_id, item_id)`. Lưu biến động kho và điểm trợ giúp. Bản ghi `help_points` dùng khóa gắn với chủ vườn và job để chống cộng điểm lặp. |
| `garden_outbox` | PK `(actor_id, game_id, dedupe_key)`. Lưu loại, payload, `due_at_ms`, thời hạn nhận xử lý và thời gian kết thúc xử lý. |
| `garden_weekly_scores` | PK `(actor_id, game_id, week_start_ms)`. Chỉ mục theo game, tuần, điểm giảm dần và tài khoản. |

SQLite dùng `BEGIN IMMEDIATE` và thực thi đồng bộ trên kết nối hiện có. Postgres dùng một kết nối dành riêng cho giao dịch READ COMMITTED, khóa hàng hồ sơ bằng `SELECT … FOR UPDATE` và lấy giờ UTC bằng `clock_timestamp()` sau khi có khóa. SQLite dùng đồng hồ của tiến trình Node. `serverNowMs` và mọi mốc thời gian đều là số mili giây Unix UTC. Job, kho, lượt giao đơn, ledger, điểm, phiên bản, outbox và phản hồi idempotency cùng commit hoặc cùng rollback. Lệnh trợ giúp khóa hai tài khoản theo thứ tự ID để tuần tự hóa giới hạn ngày qua cả hai chế độ, rồi khóa hồ sơ vườn trước khi sửa. Hai lệnh thu cùng job chỉ có một lệnh đổi trạng thái và cấp thưởng. Khi nâng từ Phase 0, ô chậu mặc định là đất nung và cây đang trồng giữ nguyên thời gian chín. Farm tạo thêm hai ô chuồng và máy khi chủ vườn truy cập. Các phản hồi idempotency cũ được giữ nguyên.

Schema Postgres dành cho backend. Migration thu hồi quyền của PUBLIC và các vai trò Data API phổ biến nếu có, bật RLS và cấp quyền chạy cho vai trò backend `kinnect_api` nếu vai trò này đã được tạo. Giữ `kinnect_gardens` ngoài danh sách schema được công khai qua PostgREST/Supabase. Áp migration sau các bảng Kinnect Core, với tài khoản migration có quyền tạo schema và tham chiếu `kinnect_core.users`.

## REST

Tiền tố `/api/games/gardens/:gameId`. Mọi endpoint yêu cầu phiên Kinnect hợp lệ. POST dùng `Content-Type: application/json` và cơ chế kiểm tra nguồn gốc hiện có. Các phản hồi vườn dùng `Cache-Control: no-store`.

| Endpoint | Hợp đồng |
| --- | --- |
| `GET /me` | Khởi tạo nếu cần, trả `{gameId, version, revision, serverNowMs, slots, inventory, privacy, assistance}` cùng trường mở rộng theo chế độ. `revision` bằng `version`. Mỗi ô có `{slotId, job}`, với `job` là null hoặc `{jobId, kind, cropId, plantedAtMs, readyAtMs, wateredAtMs}`. Mỗi dòng kho là `{itemId, quantity}`. |
| `GET /friends/:userId` | Trả `{gameId, userId, version, revision, serverNowMs, slots, allowFriendHelpHarvest}` cho vườn đã khởi tạo của bạn đã chấp nhận kết bạn. Trả 404 nếu thiếu vườn, tài khoản bị đình chỉ, chưa là bạn, có chặn theo một trong hai hướng hoặc chủ vườn tắt quyền thăm. |
| `GET /leaderboard?scope=friends` | Phạm vi mặc định là `friends`. Trả `{gameId, scope, serverNowMs, weekStartMs, entries}`. Tối đa 50 người có điểm trong tuần gồm bản thân và bạn đủ điều kiện, xếp theo điểm giảm dần rồi ID tài khoản. Mỗi dòng là `{rank, userId, score}`. Tuần bắt đầu thứ Hai 00:00 UTC. |
| `POST /actions` | Đọc lệnh theo cấu trúc bên dưới. Thành công trả 200 và cùng dạng trạng thái như `GET /me`. |
| `POST /friends/:userId/visit` | Gửi `{}`. Cùng quyền và kết quả với `GET /friends/:userId`, thêm `visited: true`. Chuyến thăm chỉ xem. Thao tác giúp thành công mới cộng điểm và xếp lịch push. |
| `POST /invite` | Gửi đúng một trong `{targetUserId}` hoặc `{groupId}`. Thành công trả 201 với `{messageId, deepLink}`. |
| `POST /share` | Gửi `{milestoneId}`. Thành công trả 201 với `{id, milestoneId}`, trong đó `id` là ID bài viết. |

Lệnh nhận đúng các trường dành cho hành động. Máy chủ từ chối trường thừa, bao gồm thời gian client và số phần thưởng. Chỉ lệnh trợ giúp nhận `targetUserId`.

```json
{"requestId":"p-001","action":"plant","slotId":1,"cropId":"radish"}
{"requestId":"w-001","action":"water","slotId":1,"jobId":"p-001"}
{"requestId":"h-001","action":"harvest","slotId":1,"jobId":"p-001"}
```

`requestId` dài 1–96 ký tự ASCII thuộc `[A-Za-z0-9_-]`. Job nhận ID của lệnh bắt đầu. Lệnh tưới, bắt bọ hoặc thu dùng ID đó để gắn với đúng job. Hash SHA-256 lấy từ JSON chuẩn hóa thứ tự khóa của payload, bỏ `requestId` vì trường này đã nằm trong khóa lưu lệnh. Retry cùng nội dung trả nguyên trạng thái HTTP và nội dung đã lưu, kể cả lỗi nghiệp vụ và mốc `serverNowMs` cũ. Trùng ID với payload khác trả 409 `GARDEN_REQUEST_CONFLICT`. Client dùng ID mới cho lần thử có chủ ý sau 409 `GARDEN_NOT_READY`. Lệnh trợ giúp kiểm tra lại quyền trước khi đọc kết quả retry.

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

## Trợ giúp, quyền riêng tư và điểm

| Hành động | Trường ngoài `requestId` và `action` | Kết quả |
| --- | --- | --- |
| `water_friend` | `targetUserId`, `slotId`, `jobId` | Tưới một lần và giảm 20% số mili giây còn lại tới mốc chín, làm tròn xuống phần giảm. |
| `catch_bug_friend` | `targetUserId`, `slotId`, `jobId` | Bắt bọ trên cây có bọ ở Khu Vườn Trên Mây. Hiệu ứng sản lượng thuộc chủ vườn. |
| `harvest_friend` | `targetUserId`, `slotId`, `jobId` | Thu cây đã tưới và đã chín. Chủ vườn nhận toàn bộ phần thưởng của vụ thu. |
| `update_privacy` | Một hoặc nhiều giá trị boolean gồm `allowFriendVisit`, `allowFriendHelpHarvest`, `gardenPushEnabled` | Cập nhật cài đặt của chính mình cho game đang chọn. Mặc định cả ba bật. |

Client web hiện tại có thể gửi `water` hoặc `harvest` kèm `targetUserId`. Một người chỉ được giúp mỗi job của một chủ vườn một lần, kể cả đổi loại trợ giúp hoặc gửi `requestId` mới. Mỗi lần thành công cộng 1 điểm trợ giúp và 1 điểm tuần cho người giúp. Giới hạn là 5 điểm mỗi ngày UTC dùng chung hai chế độ. Từ chối trùng job bằng 409 `GARDEN_HELP_ALREADY_RECORDED` và hết lượt bằng 429 `GARDEN_HELP_DAILY_LIMIT`. Phản hồi trạng thái có `privacy` và `assistance: {points, todayPoints, dailyLimit}`. `points` là tổng trong game, `todayPoints` là tổng ngày trên cả hai game.

Bảng xếp hạng lọc những người bạn có vườn cho phép ghé. Tắt quyền thu hộ trả 403 `GARDEN_FRIEND_HARVEST_DISABLED` khi người khác thu hộ. Tắt quyền thăm chặn cả đọc và trợ giúp.

## Chat và Feed

Lời mời trực tiếp yêu cầu quan hệ bạn bè đã chấp nhận, kiểm tra chặn hai chiều và quyền nhận DM. Lời mời nhóm yêu cầu người gửi còn là thành viên và có thành viên đang hoạt động, không chặn nhau với người gửi. Lời mời lưu dưới dạng tin nhắn Chat và phát thông báo theo cơ chế Chat hiện có. Link `/games/:gameId?visit=:userId` dùng cùng kiểm tra và JSON như lượt đọc vườn bạn bè. Thành viên nhóm vẫn cần kết bạn với chủ vườn để mở vườn qua link. Mỗi lần mở link kiểm tra lại trạng thái chặn, kết bạn và quyền thăm tại thời điểm đó.

Chia sẻ dùng nội dung do server tạo và ghi vào mục cộng đồng của Feed. Server kiểm tra mốc của chính tài khoản trong game tương ứng. `first_harvest` cần một job cây đã thu, `first_help` cần điểm trợ giúp trong ledger, `first_order` cần đơn Nông Trại đã giao, và `sky_tier_2` cần đã mở ô tầng 2. Mốc không hợp lệ trả 400. Mốc chưa đạt trả 403 `GARDEN_MILESTONE_NOT_ACHIEVED`.

## WebSocket, push và cờ phát hành

Sau commit, Node gửi `{"type":"garden-updated","gameId":"farm","ownerId":"user-123","revision":3}` tới các WebSocket đang mở và xác thực của chủ vườn. Khi giúp thành công, cả chủ vườn lẫn người giúp nhận revision mới của hồ sơ mình. Retry đã lưu và lệnh thất bại không phát sự kiện. Client lấy lại `GET /me` khi kết nối lại hoặc thấy revision mới.

`crop_ready` đến hạn đúng `ready_at_ms`. Khi bạn tưới đổi hạn, server ghi một sự kiện theo giờ mới. `friend_helped` đến hạn ngay khi ghi nhận lần giúp thành công. Worker Node chạy mỗi 15 giây và gom các sự kiện hợp lệ đến hạn thành một push cho mỗi tài khoản và game qua APNs/FCM. Trước khi gửi, worker kiểm tra tài khoản hoạt động và `gardenPushEnabled`, đối chiếu job còn trong ô và đúng mốc chín, kiểm tra lại quan hệ và quyền vườn cho sự kiện trợ giúp. Bản ghi không còn hợp lệ được kết thúc ngay. Lỗi gửi tạm thời được thử lại sau thời hạn nhận xử lý 60 giây.

Nâng cấp SQLite/Postgres giữ nguyên revision đã lưu và tạo nhắc chín cho các cây đang trồng. WebSocket cập nhật trạng thái theo tiến trình Node đã commit lệnh.

| Biến môi trường | Chế độ |
| --- | --- |
| `KINNECT_GAME_FARM_ENABLED=1` | Nông Trại |
| `KINNECT_GAME_SKY_GARDEN_ENABLED=1` | Khu Vườn Trên Mây |

Mọi giá trị khác, kể cả khi thiếu biến, đều tắt. API trả 404 `GARDEN_DISABLED` cho người dùng đã xác thực. Client dùng cờ tương ứng khi bổ sung mục vào tab Trò chơi. Adapter Postgres nhận `pg.Client` đã kết nối hoặc client lấy riêng từ pool, tương thích Workers/Hyperdrive. Node phục vụ REST qua SQLite và phục vụ các tệp tĩnh `/v2-games.js`, `/v2-gardens.js`, `/v2-gardens.css` khi có trên đĩa.

## Phase 3 · Cloudflare Workers và Postgres

Baseline hợp nhất `4d982431`. Khi `PUBLIC_BASIC_API=true`, Gateway chuyển toàn bộ tiền tố `/api/games/gardens/` qua service binding `CLOUD_API`. Link `/games/:gameId?visit=:userId` dùng cùng route và quyền truy cập của vườn bạn bè. Gateway gửi `GET` và `HEAD` cho ba tệp tĩnh vườn đến `LEGACY_ORIGIN` qua HTTPS, bỏ cookie và thông tin xác thực của người dùng.

Cloud API xác thực cookie `kinnect_session` qua `kinnect_core.sessions` và kiểm tra cờ phát hành cho từng game. Workers dùng chung engine với Node và lưu trạng thái trong `kinnect_gardens`. Lượt đọc phiên và giao dịch vườn chạy trực tiếp trên kết nối Postgres trong giao dịch. HTTP trả `Cache-Control: no-store`. Trước khi bật cờ, áp dụng `cloud-postgres/0007_gardens.sql` và dùng cấu hình Hyperdrive đã [tắt cache truy vấn](https://developers.cloudflare.com/hyperdrive/concepts/query-caching/#disable-caching) cho dữ liệu cần đọc nhất quán. Có thể gắn cấu hình riêng cho vườn qua `GARDENS_HYPERDRIVE` hoặc tắt cache ở cấu hình `HYPERDRIVE` hiện có. Nếu Chat dùng Postgres, tắt cache ở cấu hình `CHAT_HYPERDRIVE` để kiểm tra thành viên và quyền Chat theo dữ liệu hiện tại.

Lời mời Cloud ghi qua luồng Chat hiện có. Bài chia sẻ thành tích ghi vào Feed cộng đồng trên Postgres và được giữ lại khi đồng bộ toàn bộ Feed từ PC. Giao dịch vườn trên Cloud ghi các sự kiện vào outbox. Luồng WebSocket và lịch gửi push vườn mô tả ở trên thuộc backend Node.

Bộ test Phase 3 chạy HTTP Node với SQLite và gọi Gateway cùng Cloud API Worker với Postgres mô phỏng, thực thi SQL trên cơ sở dữ liệu riêng có giao dịch. Bộ test so sánh JSON phản hồi và dữ liệu đã ghi, đồng thời kiểm tra câu lệnh khóa, rollback và retry đồng thời. Kết quả này xác nhận parity trong môi trường test cục bộ.

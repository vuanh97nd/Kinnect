# Nông Trại & Khu Vườn Trên Mây · GDD

**Phạm vi** Web v2, Phase 0–3 · **Cập nhật** 02/12/2026 · [Chỉ mục](#feature-index)

Một khu vườn để ghé vài phút mỗi ngày. Người chơi chạm vào cây, chậu hoặc công trình để chăm sóc, nhận phần thưởng và quay lại khi vụ mới sẵn sàng. Ba ưu tiên là cảnh quan dễ đọc, phản hồi đúng lúc và thao tác thuận tiện bằng cảm ứng, chuột hoặc bàn phím.

## Vòng chơi

- **Nông Trại** Mua hạt → gieo → tưới → chờ chín → thu hoạch → dùng nông sản giao đơn NPC, nuôi gà lấy trứng hoặc nấu súp → trồng vụ tiếp theo.
- **Khu Vườn Trên Mây** Mua hạt → trồng vào chậu → tưới và bắt bọ khi xuất hiện → thu hoạch → nâng chậu hoặc mở tầng mây thứ hai.
- **Cả hai vườn** Ghé bạn, dùng tối đa 5 lượt giúp mỗi ngày theo UTC, xem điểm tuần, gửi lời mời Chat hoặc chia sẻ thành tích qua Feed.

## Feature index

| Feature | Status | Vị trí và hành vi | Docs |
| --- | --- | --- | --- |
| HUD và ngăn kéo | implemented | Bảng tên, vàng, điểm tuần và lượt giúp nổi ở góc trái. Âm thanh và các ngăn kéo giấy da nằm ở cụm góc phải. Huy hiệu Đơn NPC đếm đơn có thể giao. | [Luồng và quyền truy cập](thiet-ke-nong-trai-vuon-may.md) |
| Cảnh tương tác | implemented | Tranh toàn cảnh trải dưới ô đất, chậu, bọ và trạm. Ô hoặc chậu được chọn có quầng sáng và mũi tên. Khay dưới cảnh hiển thị lượng hạt còn lại và gieo bằng một lần chạm. | [Vòng chơi](#vòng-chơi) |
| Phản hồi hành động | implemented | Phản hồi sau xác nhận từ máy chủ. Phần thưởng hiển thị từ dữ liệu phiên chơi và âm thanh lưu tùy chọn theo trình duyệt. | [Art Bible](#art-bible) |

## Art Bible

| Chủ đề | Quy chuẩn |
| --- | --- |
| Nông Trại | Xanh cỏ `#badd7c`, đất nung `#bb6751`, nắng `#fff0bb`, mực xanh đậm `#173b2b`. |
| Vườn Mây | Mây `#f6f1ff`, trời `#d5dcff`, tím nhấn `#6349aa`, mực `#272252`. |
| Hình khối | Góc nhìn ba phần tư từ trên, bo mềm, sáng từ trên trái. Nét bao khoảng 1–1,5% chiều rộng khung công trình, nét phụ mảnh hơn. Bóng elip mềm dưới chân, điểm neo giữa đáy. |
| Phản hồi | Nảy cục bộ 360 ms, hạt và chữ tồn tại tối đa 850 ms. Nước xanh lam, thu hoạch vàng, bọ bật hồng tím. Sao báo chín vẫn hiện ở chế độ giảm chuyển động. |
| Âm sắc | Gieo gọn và trầm, tưới bằng tiếng nước ngắn, thu hoạch ngân lên, bắt bọ bật trầm, giao đơn và mở tầng có hợp âm riêng. Dao động cao độ ±4%, các tiếng dùng chung một gain. |

| Nhóm asset | Kiểm kê |
| --- | --- |
| Phông cảnh | Tranh 16:9 `farm-world.webp`, `sky-world.webp` và lớp mây `stage-clouds.svg`. |
| Vật thể | `farm-barn.png`, `farm-kitchen.png`, `farm-bed.png`, `sky-cloud-tier.png`, `pot-{terracotta,ceramic,silver}.png` và `bug-sprite.png`. |
| Vụ mùa | `crop-{radish,carrot,corn,cloudberry}.png` cho cây chín và khay hạt. Giữ `crop-{seed,sprout,leaf,egg,soup}.svg` cho giai đoạn non và vật phẩm trạm. |
| Hiệu ứng | Khói, sao, bụi nắng và mũi tên chuyển động bằng `transform` và `opacity`. SFX tổng hợp qua Web Audio. |

Web v2 tải tranh và vật thể cùng nguồn từ [bộ minh họa](../public/gardens-assets/) tại baseline `4e4cbecd`.

**Ngân sách thiết kế** Mục tiêu 60 fps (16,7 ms/khung hình), mốc duyệt 1280 px và 390 px, chiều cao nút trong sân tối thiểu 44 px. Tối đa 3 cụm hiệu ứng × 6 hạt, đồng hồ cập nhật mỗi 250 ms. Chế độ giảm chuyển động dùng trạng thái, mũi tên và chữ thưởng tĩnh.

## Decisions

**D-001** Đặt thao tác theo đối tượng ngay dưới cảnh và dùng hộp thoại có quản lý tiêu điểm cho tác vụ ngoài sân chơi. Âm thanh mặc định tắt cho đến khi người chơi bật trên HUD.

## Change log

**0.1 · 02/12/2026** Thiết kế HUD, sân chơi tương tác, phản hồi hành động và Art Bible cho Web v2.

**0.2 · 02/12/2026** Tranh toàn cảnh, HUD nổi nền gỗ, ngăn kéo giấy da và khay hạt một chạm cho Web v2.

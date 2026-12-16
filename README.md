# Zager — Miễn phí 100% trọn đời trên Cloudflare Workers + P2P WebRTC

Kiến trúc tối ưu để chạy **0đ mãi mãi, không cần thẻ tín dụng, không bao giờ bị ngủ**:
1. **Backend (`cloudflare-worker/`)**: Chạy trên **Cloudflare Workers + Durable Objects (SQLite)** — tự động giữ kết nối WebSocket (`wss://`), lưu vĩnh viễn tài khoản, bạn bè, tin nhắn và tệp nhỏ gửi khi offline.
2. **Truyền tệp P2P không giới hạn dung lượng (WebRTC DataChannel)**: Khi gửi tệp lớn (vài GB đến hàng chục GB) lúc cả 2 máy đều online, tệp được truyền **thẳng từ điện thoại này sang điện thoại kia** theo từng khối 32 KB — không tốn dung lượng hay băng thông server.
3. **App Android (`app/`)**: Build tự động ra file `.apk` bằng GitHub Actions (`.github/workflows/build.yml`).

---

## Bước 1: Deploy Server lên Cloudflare (Miễn phí, 2 phút)
Cài Node.js trên máy tính (hoặc chạy trên Termux/Codespaces), mở terminal tại thư mục `cloudflare-worker/`:
```bash
cd cloudflare-worker
npm install
npx wrangler login
npx wrangler deploy
```
Sau khi deploy xong, Cloudflare sẽ hiện đường link dạng:
`https://zager-server.<ten-tai-khoan>.workers.dev`

## Bước 2: Build APK trên GitHub Actions & Kết nối
1. Đẩy toàn bộ mã nguồn lên GitHub → vào tab **Actions → Build Zager APK** → tải file **Zager-debug-apk**.
2. Cài APK lên 2 điện thoại, dán link `https://zager-server....workers.dev` vào ô **Địa chỉ Server Zager** ở Màn hình 1, tạo 2 tài khoản và kết bạn qua `@username`.

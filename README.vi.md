# BubbleMap

**Bản đồ trực tiếp kiểu Android Auto cho màn hình nam châm OPPO Bubble (VBG01), chạy trên mọi điện thoại Android,
không cần root.**

[🇬🇧 English](README.md)

BubbleMap vẽ bản đồ xoay theo hướng đi, kèm lộ trình, lên Bubble. Hướng rẽ của Google Maps cũng hiện trên đó.
Điện thoại khoá màn hình, để trong túi hay gắn trên giá xe, bản đồ vẫn chạy.

<!-- ảnh chụp màn hình sẽ bổ sung sau
| Màn hình chính | Màn hình chính (cuộn xuống) | Trình vá |
|---|---|---|
| ![Màn hình chính](docs/images/vi_main1.png) | ![Lộ trình, hướng rẽ, kiểu bản đồ](docs/images/vi_main2.png) | ![Trình vá](docs/images/vi_patch.png) |
-->

## App làm được gì

- **Bản đồ + lộ trình trên Bubble.** Bản đồ OpenStreetMap xoay theo hướng đi, bám GPS, lộ trình là đường màu xanh,
  kèm quãng đường còn lại. Tắt màn hình vẫn chạy.
- **Hướng rẽ Google Maps.** Lượt rẽ tiếp theo (mũi tên, khoảng cách, tên đường) từ chỉ đường Google Maps hiện ngay
  trên Bubble.
- **Chọn điểm đến một chạm.** Chia sẻ một địa điểm từ Google Maps sang BubbleMap: app tự tính lộ trình xe máy và mở
  chỉ đường xe máy của Google Maps để có giọng nói.
- **Chế độ phản chiếu.** Hoặc phản chiếu một vùng vuông của màn hình điện thoại.
- **Trình vá tích hợp (giống Magisk).** Vá chính bản app OPPO Bubble trên điện thoại của bạn, không cần máy tính.

## Hoạt động thế nào

App của OPPO vốn đã truyền màn hình điện thoại lên Bubble (video H.264 qua Wi-Fi Direct) cho tính năng "xem trước".
BubbleMap vá bản app *của bạn* để phần xem trước hiện hình do BubbleMap vẽ, thay cho màn hình điện thoại. Ghép đôi,
kết nối và bộ mã hoá vẫn là của OPPO. Bản vá còn giữ cho xem trước không bị tắt khi khoá màn hình, và giữ hình ở
giữa khi có camera đang mở.

## Cần gì

- Một chiếc **OPPO Bubble** (mã VBG01).
- Điện thoại **Android 12 trở lên** (arm64). **Không** cần root.
- Đã cài app **"OPPO Bubble"** từ Google Play. Trình vá bắt đầu từ app này.
- **Google Maps** để có giọng nói và hướng rẽ (không bắt buộc, nhưng nên có).
- Dữ liệu di động để tải bản đồ và tìm đường.

## Cài đặt

1. **Cài BubbleMap.** Tải `BubbleMap-x.y.z.apk` ở mục [Releases](../../releases) rồi mở file. Nếu Android hỏi thì cho
   phép trình duyệt hoặc trình quản lý file cài ứng dụng.
2. **Mở BubbleMap**, cho phép *vị trí* và *thông báo*.
3. **Vá app OPPO.** Ở thẻ **App OPPO Bubble**, bấm **Vá app OPPO Bubble…**, rồi:
   1. **Vá app đã cài**. Mất khoảng 10 giây. (Hoặc **Chọn file APK / APKS / XAPK…** nếu bạn có sẵn file.)
   2. **Cài app đã vá**. Nếu được hỏi thì cho phép BubbleMap cài ứng dụng, đồng ý **gỡ bản từ Play Store** (vì khác
      chữ ký), rồi đồng ý cài.
4. **Mở app OPPO Bubble đã vá và ghép đôi lại Bubble** (gỡ bản Play thì mất luôn ghép đôi cũ).
5. **Hướng rẽ:** trong BubbleMap, thẻ **Hướng rẽ Google Maps** → **Cho phép đọc hướng rẽ Google Maps** → bật
   BubbleMap. Nhớ kiểm tra **thông báo của Google Maps đang bật** (Cài đặt → Ứng dụng → Maps → Thông báo).
6. *(Không bắt buộc)* Nếu BubbleMap hiện nút **Cho phép vị trí "luôn luôn"** thì bấm cho phép. Khi đó bản đồ tự hiện
   được cả khi bạn chưa mở BubbleMap.

## Chuyến đi đầu tiên

1. **Chọn điểm đến trong Google Maps.** Tìm địa điểm, mở ra, bấm **Chia sẻ → BubbleMap**. BubbleMap tìm toạ độ, lấy
   lộ trình xe máy và mở chỉ đường Google Maps tới đúng chỗ đó.
2. **Bật Bubble.** Khi **Tự hiện bản đồ…** đang bật (mặc định), chỉ cần bật **xem trước trực tiếp** trong app OPPO
   Bubble. Hoặc bấm **Gửi lên Bubble**, app sẽ mở app OPPO giúp bạn. Đồng ý hộp thoại ghi màn hình của Android: app
   OPPO bắt buộc có bước này, dù ở chế độ bản đồ màn hình của bạn không hề bị ghi.
3. **Khoá máy và lên đường.** Bubble vẫn hiện bản đồ, đường xanh, lượt rẽ tiếp theo và quãng đường còn lại. Đi lệch
   thì BubbleMap tự tìm đường mới. Tới nơi thì lộ trình tự xoá.

## Giải thích màn hình

**Màn hình chính** (từ trên xuống):

| # | Là gì |
|---|---|
| 1 | Trạng thái app OPPO Bubble: chưa cài / bản gốc (cần vá) / ✓ đã vá. |
| 2 | Chế độ: **Bản đồ + lộ trình**, hoặc **Phản chiếu** (một vùng vuông của màn hình; phải mở màn hình). |
| 3 | **Gửi lên Bubble**: cho BubbleMap sẵn sàng và mở app OPPO để bạn bật xem trước. |
| 4 | **Tự hiện bản đồ**: cứ khi app OPPO bắt đầu xem trước là bản đồ hiện lên. |
| 5 | Điểm đến và lộ trình hiện tại (quãng đường, thời gian). **Xoá lộ trình** để bỏ. |
| 6 | Mở luôn chỉ đường Google Maps khi chia sẻ địa điểm (giọng nói + hướng rẽ). |
| 7 | Đọc hướng rẽ Google Maps: bật/tắt, và lượt rẽ tiếp theo. |
| 8 | Kiểu bản đồ. **Dark** tiết kiệm pin Bubble; **Liberty** dễ nhìn nhất dưới nắng. |

**Trình vá:** (1) vá app OPPO đã cài, (2) hoặc vá từ file APK/APKS/XAPK, (3) cài bản vá, (4) hoặc lưu vào
`Download/BubbleMap`.

## Gặp lỗi?

- **Bubble hiện camera chứ không hiện bản đồ:** xem thẻ OPPO có ghi **✓ Đã vá** chưa, và BubbleMap đang *Sẵn sàng*
  (hoặc đã bật tự hiện bản đồ).
- **Ở trong nhà bản đồ không di chuyển:** bình thường thôi, ra ngoài đợi bắt được GPS.
- **Không thấy hướng rẽ:** phải bật quyền đọc thông báo cho BubbleMap, bật thông báo của Google Maps, và Google Maps
  phải đang chỉ đường.
- **Không có lộ trình:** cần dữ liệu di động. Thẻ *Lộ trình* sẽ ghi lỗi là gì.
- **"This OPPO app version isn't supported yet"** (phiên bản app OPPO này chưa được hỗ trợ): OPPO đã đổi app. Mở một issue kèm số phiên bản (Cài đặt → Ứng dụng
  → OPPO Bubble).
- **Google Play đòi cập nhật app OPPO:** Play không cập nhật được bản đã vá (khác chữ ký). Muốn lên phiên bản OPPO
  mới: gỡ bản đã vá, cài bản mới từ Play rồi vá lại.

## Vá bằng máy tính (nâng cao)

`patch/patch.ps1` làm việc giống trình vá trong app nhưng bằng apktool trên Windows: lấy app từ điện thoại qua adb,
vá, rồi ký bằng khoá trong `BubbleMapApp/keystore.properties`. Đó phải là đúng khoá đã ký bản BubbleMap của bạn.
Xem chú thích ở đầu script.

## Tự build

Mở thư mục `BubbleMapApp/` bằng Android Studio, hoặc chạy `gradlew assembleRelease` (JDK 17+). Muốn ký bằng khoá
riêng thì tạo `BubbleMapApp/keystore.properties` với `storeFile`, `storePassword`, `keyAlias`, `keyPassword`.

## Quyền riêng tư

BubbleMap không có tài khoản, quảng cáo hay thống kê. App chỉ kết nối tới:

- **OpenFreeMap** để tải bản đồ (vùng bạn đang xem);
- **Valhalla (FOSSGIS)** để tìm đường (vị trí của bạn và điểm đến);
- **dịch vụ liên kết của Google**, để đọc toạ độ của địa điểm bạn chia sẻ;
- **Nominatim (OpenStreetMap)**, chỉ khi địa điểm được chia sẻ không có toạ độ.

Khoá dùng để ký bản vá được tạo trong Android Keystore và không bao giờ rời khỏi máy bạn.

## ⚠️ Miễn trừ trách nhiệm

- **BubbleMap không liên quan gì đến OPPO hay Google.** "OPPO" và "Bubble" là nhãn hiệu của chủ sở hữu tương ứng.
- **BubbleMap không chứa phần mềm nào của OPPO.** Bạn tự vá bản app OPPO Bubble của chính bạn, trên máy của chính
  bạn, để hai bên chạy được với nhau. **Xin đừng chia sẻ file APK đã vá.**
- **Lạc đường thì tự chịu nha, không phải lỗi tụi mình đâu. 🙂** Bản đồ và lộ trình lấy từ dữ liệu miễn phí do cộng
  đồng đóng góp. Chúng có thể sai, cũ, hoặc chỉ đường rất "sáng tạo". Nếu BubbleMap dắt bạn vào hẻm cụt, ra giữa
  ruộng lúa hay đi đường vòng, tụi mình xin lỗi, nhưng **không chịu trách nhiệm**.
- **Lái xe an toàn.** Luôn tuân thủ biển báo và luật giao thông. Đừng nhìn chằm chằm vào Bubble khi đang chạy: chỉ
  liếc qua, hoặc tấp vào lề rồi hãy xem.
- Phần mềm được cung cấp **nguyên trạng**, không có bất kỳ bảo hành nào (xem [LICENSE](LICENSE)). **Cấm dùng vào mục
  đích thương mại**: xem phần giấy phép bên dưới.

## Ghi công & giấy phép

**Giấy phép: [PolyForm Noncommercial 1.0.0](LICENSE).** Bạn được dùng, sửa và chia sẻ BubbleMap cho mọi mục đích
**phi thương mại** (dùng cá nhân, sở thích, học tập, tổ chức phi lợi nhuận). **Cấm bán, hoặc đưa vào sản phẩm hay
dịch vụ kinh doanh.** Khi chia sẻ lại (kể cả bản đã sửa), phải giữ nguyên dòng `Required Notice`.

App dùng [MapLibre Native](https://github.com/maplibre/maplibre-native)
(BSD-2-Clause), dữ liệu bản đồ © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors (ODbL) qua
[OpenFreeMap](https://openfreemap.org), định tuyến bằng [Valhalla](https://github.com/valhalla/valhalla) trên máy
chủ [FOSSGIS](https://fossgis.de), [ARSCLib](https://github.com/REAndroid/ARSCLib) (Apache-2.0),
[smali/dexlib2](https://github.com/google/smali) (BSD-3-Clause), apksig (Apache-2.0), và AndroidX / Material
Components (Apache-2.0).

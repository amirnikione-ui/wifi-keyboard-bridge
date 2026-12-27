# WiFi Keyboard Bridge — کیبورد بی‌سیم گوشی اندروید برای فدورا (KDE Wayland)

> گوشی اندروید خود را از طریق Wi-Fi مشترک به کیبورد بی‌سیم لپ‌تاپ Fedora Linux تبدیل کنید.
> ارتباط رمزنگاری‌شده، فقط در شبکه محلی، بدون اینترنت، با اتصال امن از طریق QR Code.

[![CI](https://github.com/amirnikione-ui/wifi-keyboard-bridge/actions/workflows/ci.yml/badge.svg)](https://github.com/amirnikione-ui/wifi-keyboard-bridge/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/amirnikione-ui/wifi-keyboard-bridge)](https://github.com/amirnikione-ui/wifi-keyboard-bridge/releases)

## فهرست

- [ویژگی‌ها](#ویژگی‌ها)
- [نصب سریع](#نصب-سریع)
- [نحوه استفاده](#نحوه-استفاده)
- [کیبورد و قابلیت‌ها](#کیبورد-و-قابلیت‌ها)
- [امنیت](#امنیت)
- [عیب‌یابی](#عیب‌یابی)
- [ساختار پروژه](#ساختار-پروژه)
- [تست‌های واقعی انجام‌شده](#تست‌های-واقعی-انجام‌شده)
- [ساخت از سورس](#ساخت-از-سورس)
- [مستندات بیشتر](#مستندات-بیشتر)

## ویژگی‌ها

| | |
|---|---|
| 📱 **اپ اندروید** | Kotlin + Jetpack Compose، اسکن QR با دوربین (ZXing)، جستجوی خودکار لپ‌تاپ در شبکه، اتصال دستی با IP، Dark/Light، فارسی و RTL، انیمیشن‌های ظریف |
| 💻 **سرویس فدورا** | Python 3 (بدون هیچ وابستگی pip)، سرویس systemd کاربر، QR Code در ترمینال (بدون نیاز به qrencode)، راه‌انداز منوی KDE |
| ⌨️ **تزریق ورودی** | کیبورد مجازی `uinput` (بدون نیاز به root) + کلیپ‌بورد Wayland (`wl-copy`) برای متن Unicode — سازگار با KDE Plasma Wayland |
| 🔐 **امنیت** | TLS 1.2/1.3 با Certificate Pinning (اثر انگشت SHA-256 داخل QR)، کد یک‌بارمصرف ۶ رقمی، کلید بلندمدت هر دستگاه، HMAC challenge-response، لغو دسترسی دستگاه |
| 🌐 **شبکه** | فقط LAN، بدون اینترنت، UDP Broadcast برای کشف خودکار، بدون باز کردن پورت روی اینترنت |
| 🧪 **تست** | ۴۴ تست واحد سرویس + ۲۵ تست JVM اندروید + تست‌های واقعی End-to-End روی Fedora 44 KDE Wayland (ترمینال Konsole، Chrome، VS Code، KWrite، متن طولانی، قطع/وصل اتصال) |

## نصب سریع

### ۱) لپ‌تاپ Fedora

از صفحه [Releases](https://github.com/amirnikione-ui/wifi-keyboard-bridge/releases) فایل `wifi-keyboard-bridge-server-*.tar.gz` را دانلود و نصب کنید:

```bash
tar xzf wifi-keyboard-bridge-server-*.tar.gz
cd wifi-keyboard-bridge-server-*
./install.sh            # سؤال «راه‌اندازی خودکار؟» پرسیده می‌شود؛ y/N
```

نصب‌کننده به‌صورت خودکار: `wkb` را در `~/.local/bin` می‌گذارد، مجوز `uinput` را تنظیم می‌کند (یک بار sudo)، دسترسی کلیپ‌بورد Wayland را بررسی می‌کند و میان‌بر «WiFi Keyboard Bridge» را در منوی KDE اضافه می‌کند.

یا از داخل مخزن گیت:

```bash
git clone https://github.com/amirnikione-ui/wifi-keyboard-bridge.git
cd wifi-keyboard-bridge
./scripts/install.sh --autostart     # یا بدون --autostart برای اجرای دستی
```

### ۲) اجرا روی لپ‌تاپ

```bash
wkb run          # سرور را اجرا می‌کند و QR Code + کد ۶ رقمی را نشان می‌دهد
```

اگر نصب را با `--autostart` انجام داده‌اید، سرویس در پس‌زمینه در حال اجراست و برای دیدن QR کافی است بزنید:

```bash
wkb pair         # نمایش دوباره QR Code روی ترمینال (یا: کلیک روی میان‌بر منوی KDE)
```

### ۳) گوشی اندروید

APK را از [Releases](https://github.com/amirnikione-ui/wifi-keyboard-bridge/releases) دانلود و نصب کنید
(`wifi-keyboard-bridge-<version>.apk` — نیاز به Android 8.0+).

۱. گوشی و لپ‌تاپ را به **یک Wi-Fi** وصل کنید.
۲. اپ را باز کنید → دکمه **«اسکن QR روی لپ‌تاپ»** → QR نمایش‌داده‌شده روی لپ‌تاپ را اسکن کنید.
۳. وارد صفحه کیبورد می‌شوید؛ از این لحظه هر چه تایپ کنید در پنجره فعال لپ‌تاپ (Chrome، ترمینال، VS Code، هر برنامه دیگر) تایپ می‌شود.

> اتصال دستی بدون QR: در صفحه اصلی اپ روی «اتصال دستی با IP» بزنید و IP لپ‌تاپ (مثلاً `192.168.1.103`)، پورت `45790` و کد ۶ رقمی نمایش‌داده‌شده در `wkb pair` را وارد کنید.

راهنمای کامل تصویری/گام‌به‌گام: [docs/INSTALL-fa.md](docs/INSTALL-fa.md)

## نحوه استفاده

- **تایپ زنده با کیبورد خود گوشی (حالت پیش‌فرض):** در صفحه کیبورد، یک فیلد متنی فوکوس‌شده هست که کیبورد خود اندروید (Gboard و…) را باز می‌کند. هر چیزی که در آن تایپ کنید — فارسی، انگلیسی، ایموجی، ویرایش وسط متن، Backspace، Enter — همان لحظه در پنجره فعال لپ‌تاپ تایپ می‌شود؛ بدون هیچ دکمه «ارسال». اپ تفاوت متن قبلی و جدید را حساب می‌کند و به‌صورت «Backspace + متن جدید» به لپ‌تاپ می‌فرستد تا حتی اصلاح خودکار و ویرایش هم درست منتقل شود.
- **کیبورد سفارشی (تب دوم):** همان کیبورد فارسی/انگلیسی درون‌برنامه‌ای با همه کلیدهای ویژه، برای وقتی که کیبورد گوشی را نمی‌خواهید؛ در بالای صفحه بین «تایپ زنده» و «کیبورد سفارشی» جابه‌جا شوید.
- **فارسی / انگلیسی:** دکمه `فا/EN` زبان کیبورد را عوض می‌کند. کلیدهای فارسی بر اساس چیدمان استاندارد فارسی (ض ص ث ق …) هستند؛ لایه Shift شامل اعراب و نشانه‌ها (`ً ٌ ٍ ژ أ إ آ ؟ !`) و لایه `۱۲۳` شامل اعداد و علائم است.
- **کلیدهای ویژه:** `Esc` · `Tab` · `Enter` · `Backspace` (نگه‌داشتن = تکرار) · جهت‌دارها (نگه‌داشتن = تکرار) · `Shift` (یک‌بار / قفل با دو ضربه) · `Ctrl` و `Alt` (چسبان) · میان‌برهای یک‌لمسی `^A ^C ^V ^Z ^X ^S`.
- **متن طولانی:** دکمه «متن طولانی» → متن چندخطی را با کیبورد خود گوشی بنویسید/بچسبانید → «ارسال» (گزینه «ارسال Enter در پایان»). متن ۳۵۰۰ کاراکتری در یک Paste منتقل می‌شود.
- **روش ارسال متن:** در تنظیمات اپ می‌توانید انتخاب کنید:
  - `خودکار (Ctrl+V)` — برای Chrome، VS Code، KWrite و بیشتر برنامه‌ها
  - `Ctrl+Shift+V` — برای ترمینال **Konsole** (میان‌بر Paste در Konsole این است)
  - `تایپ مستقیم (فقط انگلیسی)` — تایپ کاراکتربه‌کاراکتر ASCII با uinput (بدون دست‌زدن به کلیپ‌بورد)
  - این تنظیم هم‌زمان به سرویس لپ‌تاپ هم اعمال و ذخیره می‌شود.
- **وضعیت و سرعت:** نوار بالا تأخیر (ms)، تعداد کاراکتر ارسالی و وضعیت اتصال را نشان می‌دهد؛ در صورت قطع Wi-Fi، اپ به‌طور خودکار تلاش به اتصال مجدد می‌کند.
- **قطع دسترسی:** در اپ دکمه «قطع اتصال»؛ در لپ‌تاپ:
  ```bash
  wkb status               # وضعیت، دستگاه‌های متصل و ذخیره‌شده
  wkb devices              # لیست دستگاه‌های Pair شده
  wkb forget <id|all>      # لغو دسترسی یک دستگاه یا همه (نشست فعال هم قطع می‌شود)
  ```

## امنیت

- **فقط LAN:** سرور روی آدرس‌های محلی گوش می‌دهد و روی اینترنت منتشر نمی‌شود؛ به هیچ سرور خارجی متصل نمی‌شود.
- **TLS اجباری:** هیچ داده‌ای بدون TLS منتقل نمی‌شود. گواهی خودامضا در اولین اجرا ساخته می‌شود و **اثر انگشت SHA-256 آن داخل QR Code** قرار دارد؛ اپ فقط با گواهی دارای همان اثر انگشت ارتباط برقرار می‌کند (Certificate Pinning) و در اتصال دستی با IP، اثر انگشت گواهی مشاهده‌شده پس از تأیید کد یک‌بارمصرف pin می‌شود.
- **Pairing:** کد ۶ رقمی یک‌بارمصرف، ۱۰ دقیقه اعتبار، پس از اولین اتصال نامعتبر می‌شود، حداکثر ۵ تلاش اشتباه در دقیقه، و محدودیت اتصال‌های هم‌زمان احراز هویت‌نشده.
- **احراز هویت هر اتصال:** بعد از Pair، هر بار سرور یک nonce تصادفی ۳۲ بایتی می‌فرستد و اپ باید `HMAC-SHA256(key, nonce)` را ثابت کند (کلید ۳۲ بایتی تصادفی). کلیدها فقط در حافظه خصوصی اپ و فایل `0600` لپ‌تاپ ذخیره می‌شوند.
- **دستگاه ناشناس:** بدون کلید معتبر نمی‌تواند حتی یک کاراکتر ارسال کند؛ تلاش‌ها لاگ و رد می‌شوند.
- **لغو دسترسی:** `wkb forget <id>` یا `wkb forget all` کلید را حذف و نشست فعال را قطع می‌کند؛ اپ در اتصال بعدی متوجه می‌شود و کلید محلی را پاک می‌کند.

جزئیات کامل: [docs/SECURITY.md](docs/SECURITY.md) و [docs/PROTOCOL.md](docs/PROTOCOL.md)

## عیب‌یابی

```bash
wkb doctor        # بررسی کامل محیط: uinput، wl-copy، Wayland، openssl، وضعیت سرور
wkb status        # وضعیت سرور، نشست‌ها و دستگاه‌ها
systemctl --user status wifi-keyboard-bridge   # وضعیت سرویس پس‌زمینه
journalctl --user -u wifi-keyboard-bridge -f   # لاگ سرویس
```

| مشکل | راه‌حل |
|---|---|
| در ترمینال Konsole چیزی تایپ نمی‌شود | در تنظیمات اپ «روش ارسال متن» را روی `Ctrl+Shift+V — ترمینال Konsole` بگذارید |
| اتصال قطع و وصل می‌شود / متن نمی‌رسد | در صفحه اصلی اپ بخش «لاگ اتصال» را ببینید (و با دکمه «کپی» بفرستید)؛ هم‌زمان در لپ‌تاپ: `journalctl --user -u wifi-keyboard-bridge -f` دلیل بسته شدن هر نشست را نشان می‌دهد |
| اپ لپ‌تاپ را در شبکه پیدا نمی‌کند | هر دو باید در یک Wi-Fi باشند؛ `wkb run` باید فعال باشد؛ از اتصال دستی با IP هم می‌توانید استفاده کنید |
| `Cannot inject input: cannot open /dev/uinput` | `./install.sh` را دوباره اجرا کنید (قانون udev + گروه input)، سپس یک بار از حساب خارج و وارد شوید |
| پورت اشغال است | `wkb status` را ببینید؛ ممکن است سرویس پس‌زمینه فعال باشد (پس `wkb run` لازم نیست، `wkb pair` بزنید) |
| فایروال سفارشی | اگر از zone دیگری استفاده می‌کنید: `sudo firewall-cmd --add-port=45790/tcp --add-port=45789/udp` (zone پیش‌فرض FedoraWorkstation این پورت‌ها را باز گذاشته است) |
| `wkb: command not found` | `~/.local/bin/wkb` یا یک بار logout/login |

## ساختار پروژه

```
wifi-keyboard-bridge/
├── android-app/            # اپ اندروید (Kotlin + Jetpack Compose)
│   └── app/src/main/java/ir/wkb/bridge/
│       ├── core/           # پروتکل، TLS Pinning، کلاینت اتصال، کشف UDP، ذخیره دستگاه‌ها
│       └── ui/             # صفحه اتصال، اسکنر QR، کیبورد فارسی/انگلیسی، تنظیمات، تم
├── fedora-server/          # سرویس فدورا (Python 3، فقط کتابخانه استاندارد)
│   ├── src/wkb/            # server, injector (uinput+wl-copy), qr, tls, pairing, devices, cli…
│   ├── tests/              # ۴۴ تست واحد و یکپارچگی (unittest)
│   └── packaging/          # systemd user service, udev rule, desktop entry
├── scripts/
│   ├── install.sh          # نصب خودکار (کاربر عادی + یک بار sudo برای uinput)
│   ├── uninstall.sh        # حذف کامل
│   ├── build-release.sh    # ساخت zipapp و tarball
│   ├── wkb_client.py       # کلاینت مرجع پروتکل + CLI (تست و عیب‌یابی)
│   └── e2e_test.py         # تست‌های واقعی End-to-End روی دسکتاپ Wayland
├── docs/                   # نصب (فارسی)، معماری، امنیت، پروتکل، تست
├── .github/workflows/      # CI و Release (APK + بسته سرور)
└── README.md
```

## تست‌های واقعی انجام‌شده

روی همین ماشین (Fedora 44 KDE Plasma Wayland، `kwin_wayland`) سرور واقعی اجرا شد و با کلاینت مرجع (همان پروتکل اپ اندروید) متن تزریق و نتیجه از روی دیسک/سرور تست بررسی شد:

| سناریو | نتیجه |
|---|---|
| تایپ فارسی + انگلیسی در **Chrome** (صفحه واقعی Chrome) | ✅ |
| Enter (خط جدید)، Backspace، Tab (انتقال فوکوس)، Escape در Chrome | ✅ |
| Ctrl+A، Ctrl+C، Ctrl+V، Ctrl+Z در Chrome | ✅ |
| تایپ فارسی + انگلیسی در **VS Code 1.151.1** و ذخیره با Ctrl+S | ✅ |
| تایپ در **Konsole** (ترمینال فدورا) + Enter + Backspace + Ctrl+D | ✅ |
| تایپ فارسی/انگلیسی در ویرایشگر **KWrite** و ذخیره با Ctrl+S | ✅ |
| ارسال **متن طولانی** (۳۵۴۰ کاراکتر فارسی+انگلیسی) در یک Paste | ✅ (۱۵۱ms) |
| **قطع و وصل اتصال** (بستن ناگهانی سوکت و احراز هویت مجدد) | ✅ |
| کلیدهای ترکیبی و جهت‌دارها، Home/End | ✅ |
| Pairing با کد اشتباه → رد؛ دستگاه ناشناس → رد | ✅ (تست‌های واحد) |

جزئیات و محدودیت‌ها (از جمله اینکه اپ اندروید روی گوشی فیزیکی اجرا نشده و فقط build + تست JVM شده) در [docs/TESTING.md](docs/TESTING.md).

## ساخت از سورس

```bash
# سرور فدورا
cd fedora-server && PYTHONPATH=src python3 -m unittest discover -s tests
../scripts/build-release.sh          # dist/wkb و dist/wifi-keyboard-bridge-server-*.tar.gz

# اپ اندروید (JDK 17/21 + Android SDK 36)
cd android-app
./gradlew testDebugUnitTest assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
WKB_KEYSTORE_PATH=... WKB_KEYSTORE_PASSWORD=... WKB_KEY_ALIAS=... WKB_KEY_PASSWORD=... \
  ./gradlew assembleRelease
```

## مستندات بیشتر

- [راهنمای نصب فارسی](docs/INSTALL-fa.md)
- [معماری و دلیل انتخاب‌ها](docs/ARCHITECTURE.md)
- [امنیت و مدل تهدید](docs/SECURITY.md)
- [پروتکل ارتباطی](docs/PROTOCOL.md)
- [گزارش تست‌ها](docs/TESTING.md)

## مجوز

MIT — [LICENSE](LICENSE)

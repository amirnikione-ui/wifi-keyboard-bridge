"""Desktop panel: the phone's live screen, its info, and its files.

Run with ``wkb panel``. Everything it shows comes from the running server over
the local control socket; the picture is the last frame the phone shared.
Built on GTK so Persian text is shaped right-to-left properly.
"""

from __future__ import annotations

import subprocess
import threading
import time
from pathlib import Path

from . import __version__
from .control import ControlError, control_request
from .paths import download_dir

try:
    import gi

    gi.require_version("Gtk", "3.0")
    gi.require_version("GdkPixbuf", "2.0")
    from gi.repository import GdkPixbuf, GLib, Gtk
except Exception as exc:  # pragma: no cover - depends on the desktop
    Gtk = None
    _IMPORT_ERROR = exc
else:
    _IMPORT_ERROR = None

KINDS = (("تصاویر", "images"), ("ویدیوها", "videos"), ("دانلودها", "downloads"))
SCREEN_WIDTH = 380


def _human_size(size: float | int | None) -> str:
    try:
        value = float(size or 0)
    except (TypeError, ValueError):
        return "-"
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if value < 1024 or unit == "TB":
            return f"{value:.0f} {unit}" if unit == "B" else f"{value:.1f} {unit}"
        value /= 1024
    return "-"


class Panel:
    def __init__(self) -> None:
        self.frame_ts = 0.0
        self.files: list[dict] = []
        self.status: dict = {}

        self.window = Gtk.Window(title=f"WiFi Keyboard Bridge — پنل گوشی ({__version__})")
        self.window.set_default_size(1120, 740)
        self.window.connect("destroy", Gtk.main_quit)

        root = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        root.set_border_width(10)
        self.window.add(root)

        self.status_label = Gtk.Label(label="در حال اتصال به سرور…", xalign=0)
        root.pack_start(self.status_label, False, False, 0)

        body = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=12)
        root.pack_start(body, True, True, 0)

        # ---- the phone screen -------------------------------------------
        screen_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
        body.pack_start(screen_box, False, False, 0)
        self.screen_image = Gtk.Image()
        self.screen_image.set_size_request(SCREEN_WIDTH, 640)
        screen_box.pack_start(self.screen_image, True, True, 0)
        self.screen_caption = Gtk.Label(label="صفحهٔ گوشی هنوز به اشتراک گذاشته نشده")
        screen_box.pack_start(self.screen_caption, False, False, 0)

        # ---- info + files ------------------------------------------------
        right = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        body.pack_start(right, True, True, 0)

        info_frame = Gtk.Frame(label="اطلاعات گوشی")
        self.info_label = Gtk.Label(label="—", xalign=1)
        self.info_label.set_margin_top(6)
        self.info_label.set_margin_bottom(6)
        info_frame.add(self.info_label)
        right.pack_start(info_frame, False, False, 0)

        files_frame = Gtk.Frame(label="فایل‌های گوشی")
        files_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        files_box.set_border_width(6)
        files_frame.add(files_box)
        right.pack_start(files_frame, True, True, 0)

        controls = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        files_box.pack_start(controls, False, False, 0)

        self.kind_box = Gtk.ComboBoxText()
        for label, _value in KINDS:
            self.kind_box.append_text(label)
        self.kind_box.set_active(0)
        controls.pack_start(self.kind_box, False, False, 0)

        list_button = Gtk.Button(label="فهرست کن")
        list_button.connect("clicked", lambda _b: self.load_files())
        controls.pack_start(list_button, False, False, 0)

        get_button = Gtk.Button(label="دریافت فایل")
        get_button.connect("clicked", lambda _b: self.download_selected())
        controls.pack_start(get_button, False, False, 0)

        folder_button = Gtk.Button(label="پوشهٔ دانلود")
        folder_button.connect("clicked", lambda _b: self.open_folder())
        controls.pack_end(folder_button, False, False, 0)

        self.store = Gtk.ListStore(str, str, str)
        self.tree = Gtk.TreeView(model=self.store)
        for index, title in enumerate(("نام فایل", "حجم", "تاریخ")):
            renderer = Gtk.CellRendererText()
            column = Gtk.TreeViewColumn(title, renderer, text=index)
            self.tree.append_column(column)
        self.tree.connect("row-activated", lambda *_a: self.download_selected())
        scroll = Gtk.ScrolledWindow()
        scroll.set_vexpand(True)
        scroll.add(self.tree)
        files_box.pack_start(scroll, True, True, 0)

        self.footer = Gtk.Label(label="", xalign=0)
        root.pack_start(self.footer, False, False, 0)

        self.window.show_all()
        GLib.timeout_add(400, self.tick)

    # ------------------------------------------------------------------ status
    def tick(self) -> bool:
        try:
            status = control_request({"cmd": "status"}, timeout=1.5)
        except ControlError:
            self.status_label.set_text("سرور روشن نیست — آیکون «WiFi Keyboard Bridge» روی دسکتاپ را بزنید")
            return True
        if not status.get("ok"):
            self.status_label.set_text(f"خطا: {status.get('error')}")
            return True
        self.status = status
        self.update_status(status)
        self.update_screen(status.get("screen") or {})
        return True

    def update_status(self, status: dict) -> None:
        sessions = status.get("sessions") or []
        if sessions:
            names = ", ".join(s.get("name", "") for s in sessions)
            self.status_label.set_text(f"متصل: {names}  ·  {status.get('host')}:{status.get('port')}")
        else:
            self.status_label.set_text(
                f"گوشی وصل نیست  ·  منتظر اتصال روی {status.get('host')}:{status.get('port')}"
            )
        phone = status.get("phone") or {}
        if phone:
            battery = phone.get("battery")
            battery_text = "—" if battery is None or int(battery) < 0 else f"{int(battery)}٪"
            if phone.get("charging"):
                battery_text += " (در حال شارژ)"
            lines = [
                f"مدل: {phone.get('model') or '—'}",
                f"اندروید: {phone.get('android') or '—'}",
                f"باتری: {battery_text}",
                f"حافظه: {_human_size(phone.get('free'))} آزاد از {_human_size(phone.get('total'))}",
                f"حالت ارسال متن: {status.get('input_mode')}",
            ]
            self.info_label.set_text("\n".join(lines))

    def update_screen(self, screen: dict) -> None:
        ts = float(screen.get("ts") or 0)
        if ts <= self.frame_ts:
            return
        path = screen.get("png") or screen.get("jpeg")
        if not path or not Path(path).exists():
            return
        try:
            pixbuf = GdkPixbuf.Pixbuf.new_from_file(path)
            height = int(pixbuf.get_height() * SCREEN_WIDTH / max(1, pixbuf.get_width()))
            scaled = pixbuf.scale_simple(SCREEN_WIDTH, height, GdkPixbuf.InterpType.BILINEAR)
            self.screen_image.set_from_pixbuf(scaled)
            self.frame_ts = ts
            age = max(0.0, time.time() - ts)
            self.screen_caption.set_text(
                f"{screen.get('w')}×{screen.get('h')}  ·  آخرین فریم {age:.0f} ثانیه پیش"
            )
        except Exception as exc:  # keep the panel alive whatever the frame looks like
            self.footer.set_text(f"نمایش تصویر ممکن نشد: {exc}")

    # ------------------------------------------------------------------- files
    def kind(self) -> str:
        index = self.kind_box.get_active()
        return KINDS[max(0, index)][1] if index is not None else "images"

    def load_files(self) -> None:
        self.footer.set_text("در حال گرفتن فهرست از گوشی…")
        threading.Thread(target=self._load_files_worker, daemon=True).start()

    def _load_files_worker(self) -> None:
        try:
            reply = control_request({"cmd": "phone_ls", "kind": self.kind()}, timeout=15)
        except ControlError as exc:
            reply = {"ok": False, "error": str(exc)}
        GLib.idle_add(self.show_files, reply)

    def show_files(self, reply: dict) -> bool:
        if not reply.get("ok"):
            self.footer.set_text(f"خطا: {reply.get('error')}")
            return False
        self.files = reply.get("files") or []
        self.store.clear()
        for item in self.files:
            stamp = time.strftime("%Y-%m-%d %H:%M", time.localtime((item.get("mod") or 0) / 1000))
            self.store.append([item.get("name", ""), _human_size(item.get("size")), stamp])
        self.footer.set_text(f"{len(self.files)} فایل — روی فایل دوبار کلیک کنید تا دریافت شود")
        return False

    def download_selected(self) -> None:
        selection = self.tree.get_selection()
        model, tree_iter = selection.get_selected()
        if tree_iter is None:
            self.footer.set_text("اول یک فایل را انتخاب کنید")
            return
        index = model.get_path(tree_iter).get_indices()[0]
        if index >= len(self.files):
            return
        item = self.files[index]
        self.footer.set_text(f"در حال دریافت {item.get('name')}…")
        threading.Thread(target=self._download_worker, args=(item,), daemon=True).start()

    def _download_worker(self, item: dict) -> None:
        try:
            reply = control_request(
                {"cmd": "phone_get", "key": item.get("key"), "name": item.get("name")}, timeout=180
            )
        except ControlError as exc:
            reply = {"ok": False, "error": str(exc)}
        GLib.idle_add(self.show_download, reply)

    def show_download(self, reply: dict) -> bool:
        if reply.get("ok"):
            self.footer.set_text(f"ذخیره شد: {reply.get('path')}  ({_human_size(reply.get('size'))})")
        else:
            self.footer.set_text(f"دریافت نشد: {reply.get('error')}")
        return False

    def open_folder(self) -> None:
        path = download_dir()
        subprocess.Popen(["xdg-open", str(path)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def run_panel() -> int:
    if Gtk is None:
        print(f"GTK (PyGObject) در دسترس نیست: {_IMPORT_ERROR}")
        print("روی فدورا نصبش کنید:  sudo dnf install python3-gobject")
        return 1
    Panel()
    Gtk.main()
    return 0

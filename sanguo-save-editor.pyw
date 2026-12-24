import json
import os
import re
import tempfile
import tkinter as tk
from datetime import datetime
from pathlib import Path
from tkinter import messagebox, ttk


ROOT = Path(os.environ["APPDATA"]) / "SanguoClicker"
FIELDS = {"Ap": "战功", "Grain": "粮草", "Gold": "金"}
NUMBER = r"-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?"


def read_slot(raw):
    data = json.loads(raw)
    if not isinstance(data, dict) or data.get("Version") != 4:
        raise ValueError("不是本工具支持的版本 4 存档。")
    for key in FIELDS:
        if type(data.get(key)) not in (int, float):
            raise ValueError(f"存档缺少有效的{FIELDS[key]}字段。")
    return data


def updated_slot(raw, edits):
    before = read_slot(raw)
    text = raw.decode("utf-8-sig")
    for key, value in edits.items():
        pattern = re.compile(r'("' + key + r'"\s*:\s*)' + NUMBER + r'(?=\s*[,}])')
        if len(pattern.findall(text)) != 1:
            raise ValueError(f"无法唯一定位{FIELDS[key]}字段。")
        text = pattern.sub(lambda m: m[1] + str(value), text, count=1)
    result = (b"\xef\xbb\xbf" if raw.startswith(b"\xef\xbb\xbf") else b"") + text.encode("utf-8")
    if read_slot(result) != before | edits:
        raise ValueError("验证失败，未写入存档。")
    return result


def write_slot(path, original, result):
    if path.read_bytes() != original:
        raise ValueError("这个栏位刚被游戏改动。请重新读取后再试。")
    folder = path.parent.parent / "editor_backups"
    folder.mkdir(exist_ok=True)
    backup = folder / f'{path.stem}-{datetime.now():%Y%m%d-%H%M%S-%f}.json'
    with backup.open("xb") as handle:
        handle.write(original)
    with tempfile.NamedTemporaryFile(dir=path.parent, suffix=".tmp", delete=False) as handle:
        temporary = Path(handle.name)
        handle.write(result)
    try:
        if path.read_bytes() != original:
            raise ValueError("这个栏位刚被游戏改动。请重新读取后再试。")
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)
    return backup


class Editor(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title("三國 吞天食地 · 存档栏位编辑器")
        self.resizable(False, False)
        self.slot = tk.StringVar(value="5")
        self.values = {key: tk.StringVar() for key in FIELDS}
        self.current = {key: tk.StringVar(value="—") for key in FIELDS}
        self.status = tk.StringVar()
        self.snapshot = None
        frame = ttk.Frame(self, padding=18)
        frame.grid()
        ttk.Label(frame, text="① 在游戏里打开「系统 → 存档」，把当前进度存到选好的栏位。\n"
                              "② 在这里读取同一个栏位，填入想改的数值，然后保存。\n"
                              "③ 回游戏读取该栏位。无需重启；读档会回到战役据点。",
                  justify="left").grid(row=0, columnspan=3, sticky="w", pady=(0, 14))
        ttk.Label(frame, text="游戏存档栏位").grid(row=1, column=0, sticky="w")
        selector = ttk.Combobox(frame, textvariable=self.slot, values=tuple("12345"),
                                state="readonly", width=8)
        selector.grid(row=1, column=1, sticky="w")
        selector.bind("<<ComboboxSelected>>", self.load)
        ttk.Button(frame, text="读取栏位", command=self.load).grid(row=1, column=2, sticky="ew")
        for col, label in enumerate(("资源", "存档数值", "新数值（留空不改）")):
            ttk.Label(frame, text=label).grid(row=2, column=col, sticky="w", pady=(12, 0))
        for row, (key, label) in enumerate(FIELDS.items(), 3):
            ttk.Label(frame, text=label).grid(row=row, column=0, sticky="w", pady=4)
            ttk.Label(frame, textvariable=self.current[key], width=22).grid(row=row, column=1, sticky="w")
            ttk.Entry(frame, textvariable=self.values[key], width=23).grid(row=row, column=2, sticky="ew")
        self.save_button = ttk.Button(frame, text="备份并保存到此栏位", command=self.save)
        self.save_button.grid(row=6, columnspan=3, sticky="ew", pady=(12, 6))
        ttk.Label(frame, textvariable=self.status, wraplength=380).grid(row=7, columnspan=3, sticky="w")
        self.load()

    def path(self):
        return ROOT / "slots" / f"slot{self.slot.get()}.json"

    def load(self, _event=None):
        self.snapshot = None
        self.save_button.state(["disabled"])
        for key in FIELDS:
            self.current[key].set("—")
            self.values[key].set("")
        try:
            path = self.path()
            raw = path.read_bytes()
            data = read_slot(raw)
            for key in FIELDS:
                self.current[key].set(format(data[key], ".12g") if type(data[key]) is float else str(data[key]))
            self.snapshot = (path, raw)
            self.save_button.state(["!disabled"])
            self.status.set(f"已读取栏位 {self.slot.get()}。战役序号：{data.get('Stage', '—')}。")
        except FileNotFoundError:
            self.status.set(f"栏位 {self.slot.get()} 还没有存档。请先在游戏里保存到该栏位，再点「读取栏位」。")
        except (OSError, ValueError) as exc:
            self.status.set(f"无法读取栏位：{exc}")

    def save(self):
        if not self.snapshot:
            return
        try:
            edits = {}
            for key, field in self.values.items():
                value = field.get().strip()
                if not value:
                    continue
                if not re.fullmatch(r"[0-9]{1,10}", value) or int(value) > 2_147_483_647:
                    raise ValueError(f"{FIELDS[key]}请输入 0 到 2147483647 之间的整数。")
                edits[key] = int(value)
            if not edits:
                raise ValueError("请至少填一个新数值。")
            path, original = self.snapshot
            result = updated_slot(original, edits)
            backup = write_slot(path, original, result)
            self.load()
            self.status.set(f"已保存。回游戏读取栏位 {self.slot.get()}。原存档已备份为 {backup.name}。")
        except (OSError, ValueError) as exc:
            messagebox.showerror("未保存", str(exc), parent=self)


if __name__ == "__main__":
    Editor().mainloop()

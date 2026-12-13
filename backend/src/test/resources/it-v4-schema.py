"""Chuyển database/SQL_v4.1.sql (MySQL dump) thành schema H2 MODE=MySQL cho integration test.

Bỏ: COMMENT, CHARACTER SET/COLLATE, ENGINE, chỉ mục thường (KEY), khóa ngoại (để test xóa dữ liệu theo
thứ tự tùy ý), CHECK dùng hàm JSON của MySQL, cột GENERATED. Đổi json -> text, _utf8mb4'x' -> 'x'.
"""
import re
import sys

src, dst = sys.argv[1], sys.argv[2]
text = open(src, encoding="utf-8").read()

blocks = re.findall(r"CREATE TABLE IF NOT EXISTS `(\w+)` \((.*?)\n\) ENGINE=[^;]*;", text, re.S)
out = [
    "-- SINH TỰ ĐỘNG từ database/SQL_v4.1.sql bằng convert.py: đừng sửa tay, chạy lại script khi schema đổi.",
    "-- H2 MODE=MySQL: bỏ COMMENT, COLLATE, chỉ mục thường, khóa ngoại, CHECK dùng hàm JSON, cột GENERATED.",
]
for name, body in blocks:
    out.append(f"DROP TABLE IF EXISTS `{name}`;")
for name, body in blocks:
    cols = []
    generated = re.findall(r"`(\w+)` \w+ GENERATED ALWAYS", body)
    for line in body.split("\n"):
        if any(f"`{g}`" in line for g in generated):
            continue
        line = line.strip().rstrip(",")
        if not line:
            continue
        if re.match(r"(KEY|FULLTEXT KEY|INDEX) ", line):
            continue
        if "FOREIGN KEY" in line:
            continue
        if line.startswith("CONSTRAINT") and "CHECK" in line and "json" in line.lower():
            continue
        if "GENERATED ALWAYS" in line:
            continue
        line = re.sub(r" COMMENT '(?:[^'\\]|''|\\.)*'", "", line)
        line = re.sub(r" CHARACTER SET \w+ COLLATE \w+", "", line)
        line = re.sub(r" COLLATE \w+", "", line)
        line = line.replace("_utf8mb4'", "'")
        line = re.sub(r"^(`\w+`) json\b", r"\1 text", line)
        m = re.match(r"UNIQUE KEY `\w+` (\(.*\))$", line)
        if m:
            line = "UNIQUE " + m.group(1)
        # Tên CHECK phải duy nhất trong cả schema H2: thêm tên bảng nếu chưa có
        m = re.match(r"CONSTRAINT `(\w+)` CHECK (.*)$", line)
        if m and not m.group(1).startswith("ck_" + name):
            line = f"CONSTRAINT `ck_{name}__{m.group(1)}` CHECK {m.group(2)}"
        cols.append("  " + line)
    out.append(f"CREATE TABLE `{name}` (\n" + ",\n".join(cols) + "\n);")
# Hàm MySQL mà H2 không có: cài bằng Java (com.thors.it.H2Functions, chỉ có trong test)
out.append("CREATE ALIAS IF NOT EXISTS FIND_IN_SET FOR 'com.thors.it.H2Functions.findInSet';")
open(dst, "w", encoding="utf-8", newline="\n").write("\n".join(out) + "\n")
print(f"{len(blocks)} tables -> {dst}")

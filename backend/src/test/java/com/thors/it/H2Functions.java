package com.thors.it;

/** Hàm MySQL mà H2 không có, cài vào H2 bằng CREATE ALIAS ở cuối it-v4-schema.sql. Chỉ dùng trong test. */
public final class H2Functions {
    private H2Functions() {}

    /** FIND_IN_SET(needle, 'a,b,c'): vị trí (từ 1) của needle trong danh sách, 0 nếu không có / NULL nếu đối số NULL. */
    public static Integer findInSet(String needle, String list) {
        if (needle == null || list == null) return null;
        String[] parts = list.split(",", -1);
        for (int i = 0; i < parts.length; i++) if (parts[i].equals(needle)) return i + 1;
        return 0;
    }
}

package com.can.signal.lab;

import java.util.Locale;

final class CanFrame {
    final String id;
    final byte[] data;
    final long time;

    CanFrame(String id, byte[] data, long time) {
        this.id = id.toUpperCase(Locale.US);
        this.data = data;
        this.time = time;
    }

    static CanFrame parse(String text) {
        if (text == null) return null;
        String line = text.trim().replace(">", "");
        if (line.isEmpty() || line.startsWith("SEARCHING") || line.startsWith("NO DATA")
                || line.startsWith("STOPPED") || line.startsWith("ERROR") || line.startsWith("AT")) return null;
        line = line.replaceAll("[\\t,]+", " ");
        String[] parts = line.split("\\s+");
        if (parts.length < 2) return null;
        String id = parts[0].replace("0x", "").replace("0X", "");
        if (!(id.matches("[0-9A-Fa-f]{1,8}"))) return null;
        int start = 1;
        int declaredLength = -1;
        if (parts.length > 2 && parts[1].matches("[0-9A-Fa-f]{1,2}")) {
            int possible = Integer.parseInt(parts[1], 16);
            if (possible >= 0 && possible <= 8 && parts.length >= possible + 2) {
                declaredLength = possible;
                start = 2;
            }
        }
        int count = Math.min(8, parts.length - start);
        if (declaredLength >= 0) count = Math.min(count, declaredLength);
        if (count <= 0) return null;
        byte[] bytes = new byte[count];
        for (int i = 0; i < count; i++) {
            if (!parts[start + i].matches("[0-9A-Fa-f]{2}")) return null;
            bytes[i] = (byte) Integer.parseInt(parts[start + i], 16);
        }
        return new CanFrame(id, bytes, System.currentTimeMillis());
    }

    String hex() {
        StringBuilder out = new StringBuilder();
        for (byte value : data) {
            if (out.length() > 0) out.append(' ');
            out.append(String.format(Locale.US, "%02X", value & 0xFF));
        }
        return out.toString();
    }

    String key() { return id; }
}

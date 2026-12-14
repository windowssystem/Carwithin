package com.example.carwithin;

// SPDX-License-Identifier: AGPL-3.0-only
// Port of App/YadeaProtocol.swift (adapted from HyperCar YadeaWire.kt & YadeaAp.kt, GPL-3.0).
import java.io.IOException;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Locale;

/** Wire framing, UDP fragmentation and AP credential helpers for Yadea 5/6/7-inch dashboards. */
final class YadeaProtocol {
    static final String DEFAULT_ADDRESS = "192.168.7.1";
    static final int CONTROL_PORT = 8888;
    static final int VIDEO_PORT = 8889;

    static final int START_RESPONSE = 0x20;
    static final int END_RESPONSE = 0x23;
    static final int NEGATIVE_RESPONSE = 0xF1;

    static final int CHUNK_BYTES = 1434;
    static final int IMAGE_HARD_LIMIT = 81_920;

    private static final int IMAGE_HEADER_BYTES = 20;
    private static final int FRAME_HEADER_BYTES = 12;
    private static final int FRAME_OVERHEAD_BYTES = 15;
    private static final int LENGTH_OVERHEAD_BYTES = 8;
    static final int MAX_FRAME_BYTES = 1_048_576 + 7;

    private static final int MAGIC_Y = 0x59;
    private static final int MAGIC_D = 0x44;
    private static final int REQUEST_MARKER = 0x3C;
    private static final int RESPONSE_MARKER = 0x4C;
    private static final int TAIL_K = 0x4B;
    private static final int TAIL_J = 0x4A;

    private YadeaProtocol() {}

    record Display(int width, int height, int fps, boolean negotiated, Integer imageFormat, Integer capabilities) {
        static Display fallback() {
            return new Display(800, 480, 10, false, null, null);
        }
    }

    record APProfile(String ssid, String password, String wifiMac) {}

    record Reply(int command, byte[] payload) {}

    interface DatagramSink {
        void send(byte[] datagram) throws IOException;
    }

    private static final int[] CRC16_TABLE = new int[256];
    static {
        for (int index = 0; index < 256; index++) {
            int crc = index;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc & 1) != 0 ? (crc >>> 1) ^ 0xA001 : crc >>> 1;
            }
            CRC16_TABLE[index] = crc & 0xFFFF;
        }
    }

    static byte[] startup(int year, int month, int day, int hour, int minute, int second) {
        byte[] heartbeat = heartbeat(year, month, day, hour, minute, second);
        byte[] start = start();
        byte[] combined = new byte[heartbeat.length + start.length];
        System.arraycopy(heartbeat, 0, combined, 0, heartbeat.length);
        System.arraycopy(start, 0, combined, heartbeat.length, start.length);
        return combined;
    }

    static byte[] startupNow() {
        Calendar calendar = Calendar.getInstance();
        return startup(
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE),
            calendar.get(Calendar.SECOND)
        );
    }

    static byte[] start() {
        byte[] payload = new byte[8];
        putBE16(payload, 0, CHUNK_BYTES);
        payload[2] = (byte) 0xF0;
        payload[3] = (byte) 0xFF;
        putBE32(payload, 4, CHUNK_BYTES);
        return encode(0x10, payload);
    }

    static byte[] heartbeat(int year, int month, int day, int hour, int minute, int second) {
        byte[] payload = new byte[8];
        payload[0] = (byte) (year % 100);
        payload[1] = (byte) month;
        payload[2] = (byte) day;
        payload[3] = (byte) hour;
        payload[4] = (byte) minute;
        payload[5] = (byte) second;
        payload[6] = (byte) 0xFF;
        payload[7] = (byte) 0xFF;
        return encode(0x1F, payload);
    }

    static byte[] heartbeatNow() {
        Calendar calendar = Calendar.getInstance();
        return heartbeat(
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE),
            calendar.get(Calendar.SECOND)
        );
    }

    static byte[] end() {
        byte[] payload = new byte[8];
        payload[0] = 0x02;
        for (int index = 1; index < payload.length; index++) payload[index] = (byte) 0xFF;
        return encode(0x13, payload);
    }

    static Display display(byte[] payload) {
        return payload == null ? null : display(payload, 0, payload.length);
    }

    static Display display(byte[] payload, int offset, int length) {
        if (payload == null || length < 8) return null;
        int rawWidth = be16(payload, offset);
        int rawHeight = be16(payload, offset + 2);
        int imageFormat = payload[offset + 4] & 0xFF;
        int capabilities = payload[offset + 6] & 0xFF;
        int rawFps = payload[offset + 7] & 0xFF;
        boolean widthValid = rawWidth >= 320 && rawWidth <= 4096;
        boolean heightValid = rawHeight >= 160 && rawHeight <= 2160;
        boolean fpsValid = rawFps >= 1 && rawFps <= 30;
        Display fallback = Display.fallback();
        return new Display(
            widthValid ? rawWidth : fallback.width(),
            heightValid ? rawHeight : fallback.height(),
            fpsValid ? rawFps : fallback.fps(),
            widthValid && heightValid && fpsValid,
            imageFormat,
            capabilities
        );
    }

    /** Modbus CRC-16 (poly 0xA001, init 0xFFFF). */
    static int imageCRC(byte[] data, int offset, int length) {
        int crc = 0xFFFF;
        for (int index = offset; index < offset + length; index++) {
            crc = ((crc >>> 8) ^ CRC16_TABLE[(crc ^ data[index]) & 0xFF]) & 0xFFFF;
        }
        return crc;
    }

    static int imageCRC(byte[] data) {
        return data == null ? 0xFFFF : imageCRC(data, 0, data.length);
    }

    static int forEachImageDatagram(byte[] jpeg, int sequence, long capturedAtMs, DatagramSink sink) throws IOException {
        if (jpeg == null || jpeg.length == 0) return 0;
        int crc = imageCRC(jpeg, 0, jpeg.length);
        int totalCount = jpeg.length;
        int offset = 0;
        int datagrams = 0;
        while (offset < totalCount) {
            int count = Math.min(CHUNK_BYTES, totalCount - offset);
            byte[] payload = new byte[IMAGE_HEADER_BYTES + count];
            payload[0] = (byte) (crc & 0xFF);
            payload[1] = (byte) ((crc >> 8) & 0xFF);
            putBE16(payload, 2, count);
            putBE32(payload, 4, sequence);
            putBE32(payload, 8, totalCount);
            putBE32(payload, 12, offset);
            putBE32(payload, 16, (int) capturedAtMs);
            System.arraycopy(jpeg, offset, payload, IMAGE_HEADER_BYTES, count);
            sink.send(encode(0x12, payload));
            offset += count;
            datagrams++;
        }
        return datagrams;
    }

    static byte[] encode(int command, byte[] payload) {
        int length = payload == null ? 0 : payload.length;
        byte[] frame = new byte[FRAME_OVERHEAD_BYTES + length];
        frame[0] = (byte) MAGIC_Y;
        frame[1] = (byte) MAGIC_D;
        frame[2] = (byte) REQUEST_MARKER;
        putBE32(frame, 3, length + LENGTH_OVERHEAD_BYTES);
        frame[7] = (byte) command;
        putBE32(frame, 8, length);
        if (length > 0) System.arraycopy(payload, 0, frame, FRAME_HEADER_BYTES, length);
        int sum = 0;
        for (int index = 2; index < FRAME_HEADER_BYTES + length; index++) sum += frame[index] & 0xFF;
        frame[FRAME_HEADER_BYTES + length] = (byte) (sum & 0xFF);
        frame[FRAME_HEADER_BYTES + length + 1] = (byte) TAIL_K;
        frame[FRAME_HEADER_BYTES + length + 2] = (byte) TAIL_J;
        return frame;
    }

    /** Streaming parser for Yadea TCP replies. Tolerates split/coalesced reads and peer SUM8 mismatches. */
    static final class ReplyReader {
        private byte[] buffer = new byte[4096];
        private int start = 0;
        private int end = 0;

        void append(byte[] chunk) {
            if (chunk == null) return;
            append(chunk, 0, chunk.length);
        }

        void append(byte[] chunk, int offset, int length) {
            if (chunk == null || length <= 0) return;
            compactIfNeeded(length);
            ensureCapacity(end + length);
            System.arraycopy(chunk, offset, buffer, end, length);
            end += length;
        }

        Reply poll() {
            while (start < end) {
                if ((buffer[start] & 0xFF) != MAGIC_Y) {
                    start++;
                    continue;
                }
                if (end - start < 3) {
                    compactIfNeeded(0);
                    return null;
                }
                int marker = buffer[start + 2] & 0xFF;
                if ((buffer[start + 1] & 0xFF) != MAGIC_D || (marker != RESPONSE_MARKER && marker != REQUEST_MARKER)) {
                    start++;
                    continue;
                }
                if (end - start < FRAME_HEADER_BYTES) {
                    compactIfNeeded(0);
                    return null;
                }
                long outerLength = readBE32(start + 3) & 0xFFFFFFFFL;
                long payloadBytes = readBE32(start + 8) & 0xFFFFFFFFL;
                if (outerLength < LENGTH_OVERHEAD_BYTES || outerLength > MAX_FRAME_BYTES - 7 ||
                    payloadBytes != outerLength - LENGTH_OVERHEAD_BYTES) {
                    start++;
                    continue;
                }
                long frameBytesLong = FRAME_OVERHEAD_BYTES + payloadBytes;
                if (frameBytesLong > MAX_FRAME_BYTES) {
                    start++;
                    continue;
                }
                int frameBytes = (int) frameBytesLong;
                if (end - start < frameBytes) {
                    compactIfNeeded(0);
                    return null;
                }
                int next = start + frameBytes;
                if ((buffer[next - 2] & 0xFF) != TAIL_K || (buffer[next - 1] & 0xFF) != TAIL_J) {
                    start++;
                    continue;
                }
                int command = buffer[start + 7] & 0xFF;
                int payloadStart = start + FRAME_HEADER_BYTES;
                byte[] payload = Arrays.copyOfRange(buffer, payloadStart, next - 3);
                start = next;
                compactIfNeeded(0);
                return new Reply(command, payload);
            }
            compactIfNeeded(0);
            return null;
        }

        private void ensureCapacity(int needed) {
            if (needed <= buffer.length) return;
            int capacity = buffer.length;
            while (capacity < needed) capacity *= 2;
            buffer = Arrays.copyOf(buffer, capacity);
        }

        private int readBE32(int offset) {
            return ((buffer[offset] & 0xFF) << 24)
                | ((buffer[offset + 1] & 0xFF) << 16)
                | ((buffer[offset + 2] & 0xFF) << 8)
                | (buffer[offset + 3] & 0xFF);
        }

        private void compactIfNeeded(int incoming) {
            if (start >= end) {
                start = 0;
                end = 0;
                return;
            }
            if (start > 4096 || end + incoming > MAX_FRAME_BYTES) {
                int remaining = end - start;
                System.arraycopy(buffer, start, buffer, 0, remaining);
                start = 0;
                end = remaining;
                if (end > MAX_FRAME_BYTES) {
                    int drop = end - MAX_FRAME_BYTES;
                    System.arraycopy(buffer, drop, buffer, 0, end - drop);
                    end = MAX_FRAME_BYTES;
                }
            }
        }
    }

    static boolean matchesInstrumentName(String name) {
        if (name == null) return false;
        String trimmed = name.trim();
        if (trimmed.length() < 5) return false;
        String upper = trimmed.toUpperCase(Locale.ROOT);
        return upper.startsWith("YD") && upper.endsWith("ICM");
    }

    /**
     * Scan-mode AP password: "Yadea@" + ("C1" + BSSID bytes 2..5 + last 2 hex chars before "ICM").
     * Falls back to the raw BSSID when the SSID suffix or BSSID does not match that layout.
     */
    static String passwordFromAP(String ssid, String bssid) {
        String trimmedSsid = ssid == null ? "" : ssid.trim();
        String trimmedBssid = (bssid == null ? "" : bssid.trim()).replace('-', ':').toUpperCase(Locale.ROOT);
        String[] parts = trimmedBssid.split(":", -1);
        String last2 = trimmedSsid.length() >= 5
            ? trimmedSsid.substring(trimmedSsid.length() - 5, trimmedSsid.length() - 3).toUpperCase(Locale.ROOT)
            : "";
        boolean validMac = parts.length == 6;
        if (validMac) {
            for (String part : parts) {
                if (part.length() != 2 || !isHex(part)) {
                    validMac = false;
                    break;
                }
            }
        }
        if (last2.length() == 2 && isHex(last2) && validMac) {
            String mac = "C1:" + parts[1] + ":" + parts[2] + ":" + parts[3] + ":" + parts[4] + ":" + last2;
            return "Yadea@" + mac;
        }
        return "Yadea@" + trimmedBssid;
    }

    /**
     * BLE-derived AP profile: SSID = "YD" + last 4 BLE MAC bytes + "ICM";
     * password = "Yadea@" + Wi-Fi MAC with the second byte incremented by 0x82 (mod 256).
     */
    static APProfile profileFromBLEMAC(String bleMac) {
        if (bleMac == null) return null;
        String normalized = bleMac.trim().replace('-', ':');
        String[] parts = normalized.split(":", -1);
        if (parts.length != 6) return null;
        int[] bytes = new int[6];
        for (int index = 0; index < 6; index++) {
            String token = parts[index].trim();
            if (token.isEmpty() || token.length() > 2 || !isHex(token)) return null;
            bytes[index] = Integer.parseInt(token, 16);
        }
        int[] wifi = bytes.clone();
        wifi[1] = (wifi[1] + 0x82) & 0xFF;
        String wifiMac = String.format(Locale.ROOT, "%02X:%02X:%02X:%02X:%02X:%02X",
            wifi[0], wifi[1], wifi[2], wifi[3], wifi[4], wifi[5]);
        String suffix = String.format(Locale.ROOT, "%02X%02X%02X%02X", bytes[2], bytes[3], bytes[4], bytes[5]);
        return new APProfile("YD" + suffix + "ICM", "Yadea@" + wifiMac, wifiMac);
    }

    private static boolean isHex(String text) {
        for (int index = 0; index < text.length(); index++) {
            char c = text.charAt(index);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) return false;
        }
        return !text.isEmpty();
    }

    static void putBE16(byte[] target, int offset, int value) {
        target[offset] = (byte) ((value >>> 8) & 0xFF);
        target[offset + 1] = (byte) (value & 0xFF);
    }

    static void putBE32(byte[] target, int offset, int value) {
        target[offset] = (byte) ((value >>> 24) & 0xFF);
        target[offset + 1] = (byte) ((value >>> 16) & 0xFF);
        target[offset + 2] = (byte) ((value >>> 8) & 0xFF);
        target[offset + 3] = (byte) (value & 0xFF);
    }

    static int be16(byte[] source, int offset) {
        return ((source[offset] & 0xFF) << 8) | (source[offset + 1] & 0xFF);
    }
}

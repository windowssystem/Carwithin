package com.example.carwithin;

import java.nio.ByteBuffer;

/** Per-session hysteresis for the two RTCP transports. KCP ACKs are not RTT samples. */
final class NinebotQuality {
    private int level, slow, good;
    private long change = -6000, loss = -2000;
    private static final int[] RATE = {1500000,1200000,950000,750000};

    int rate(int configured) { return level == 0 ? configured : Math.min(configured, RATE[level]); }
    int quality(int configured) { return Math.min(configured,80 - level*10); }

    void sample(long rtt,long now) {
        slow = rtt >= 150 ? slow + 1 : 0;
        good = rtt < 80 && now-loss >= 2000 ? good + 1 : 0;
        if (slow >= 2) reduce(now);
        else if (good >= 6 && level > 0 && now-change >= 6000) {
            level--; good = 0; change = now;
        }
    }

    boolean report(byte[] packet,long now) { return report(packet,now,0); }
    boolean report(byte[] packet,long now,int streamId) {
        if (packet.length < 16 || packet[0] != (byte)129 || now-loss < 1000) return false;
        ByteBuffer p = ByteBuffer.wrap(packet);
        if (((p.getShort(2)&65535)+1)*4 != packet.length) return false;
        boolean dropped = packet.length == 32 && packet[1] == (byte)201 &&
                p.getInt(8)==streamId && (packet[12]&255)>=13;
        boolean missing = packet.length == 16 && packet[1] == (byte)204 &&
                p.getInt(4)==1 && p.getInt(12)!=0;
        if (!dropped && !missing) return false;
        loss = now; reduce(now); return true;
    }

    private void reduce(long now) {
        good = slow = 0;
        if (level < 3 && now-change >= 2000) { level++; change = now; }
    }
}

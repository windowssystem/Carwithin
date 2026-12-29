use super::Events;
use oxp_clink::trace::ClinkMediaTap;
use std::sync::atomic::Ordering;

// 只观察已完成 TCP 写入的前 24 个 RTP 包；借用字节不保存、不修改，更不输出画面或凭据。
impl ClinkMediaTap for Events {
    fn rtp(&self, packet: &[u8]) {
        if self.wire_samples.fetch_add(1, Ordering::Relaxed) < 24 {
            if let Some(summary) = summarize(packet) { self.diagnostic(summary); }
        }
    }
}

fn summarize(packet: &[u8]) -> Option<String> {
    if packet.len() < 12 || packet[0] >> 6 != 2 { return None; }
    let mut header = 12 + usize::from(packet[0] & 15) * 4;
    if header > packet.len() { return None; }
    if packet[0] & 16 != 0 {
        let extension = packet.get(header..header + 4)?;
        header += 4 + usize::from(u16::from_be_bytes([extension[2], extension[3]])) * 4;
    }
    let end = if packet[0] & 32 != 0 { packet.len().checked_sub(usize::from(*packet.last()?))? } else { packet.len() };
    let payload = packet.get(header..end)?;
    let sequence = u16::from_be_bytes([packet[2], packet[3]]);
    let clock = u32::from_be_bytes(packet[4..8].try_into().ok()?);
    let mut pids = Vec::new();
    let mut first_nals = Vec::new();
    let mut pts = Vec::new();
    let mut pcr = Vec::new();
    let mut invalid = 0;
    for ts in payload.chunks_exact(188) {
        if ts[0] != 0x47 { invalid += 1; continue; }
        let pid = u16::from(ts[1] & 31) * 256 + u16::from(ts[2]);
        if !pids.contains(&pid) { pids.push(pid); }
        let adaptation = (ts[3] >> 4) & 3;
        let mut offset = 4;
        if adaptation & 2 != 0 {
            offset += 1 + usize::from(ts[4]);
            if ts[4] >= 7 && offset <= 188 && ts[5] & 16 != 0 {
                pcr.push((u64::from(ts[6]) << 25) | (u64::from(ts[7]) << 17) | (u64::from(ts[8]) << 9) | (u64::from(ts[9]) << 1) | u64::from(ts[10] >> 7));
            }
        }
        if adaptation & 1 == 0 || offset > 188 || ts[1] & 64 == 0 { continue; }
        let pes = &ts[offset..];
        if pes.len() < 9 || pes[..4] != [0, 0, 1, 0xe0] { continue; }
        if pes[7] & 128 != 0 && pes[8] >= 5 && pes.len() >= 14 {
            pts.push((u64::from((pes[9] >> 1) & 7) << 30) | (u64::from(pes[10]) << 22) | (u64::from(pes[11] >> 1) << 15) | (u64::from(pes[12]) << 7) | u64::from(pes[13] >> 1));
        }
        if let Some(es) = pes.get(9 + usize::from(pes[8])..) {
            let start = if es.starts_with(&[0, 0, 0, 1]) { 4 } else if es.starts_with(&[0, 0, 1]) { 3 } else { continue };
            if let Some(nal) = es.get(start) { first_nals.push(nal & 31); }
        }
    }
    Some(format!("RTP/TS 只读检查：PT={}，序号={sequence}，RTP时钟90k={clock}，TS包={}，余数字节={}，同步错误={invalid}，PID={pids:?}，首NAL={first_nals:?}，PTS90k={pts:?}，PCR基准90k={pcr:?}；不记录负载", packet[1] & 127, payload.len() / 188, payload.len() % 188))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn packet_metadata_is_bounded_and_omits_payload() {
        let mut packet = vec![0x80, 33, 0, 9, 0, 0, 0, 90, 0, 0, 0, 1];
        let mut ts = [0xff; 188];
        ts[..4].copy_from_slice(&[0x47, 0x41, 0x01, 0x10]);
        ts[4..13].copy_from_slice(&[0, 0, 1, 0xe0, 0, 0, 0x80, 0, 0]);
        ts[13..18].copy_from_slice(&[0, 0, 0, 1, 0x67]);
        ts[18..32].copy_from_slice(b"secret-fixture");
        packet.extend_from_slice(&ts);
        let line = summarize(&packet).unwrap();
        assert!(line.contains("PT=33") && line.contains("PID=[257]") && line.contains("首NAL=[7]"));
        assert!(!line.contains("secret-fixture"));
        assert!(summarize(&[]).is_none());
        packet[0] = 0x9f;
        assert!(summarize(&packet[..12]).is_none());
    }
}

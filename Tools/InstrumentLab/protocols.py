"""Instrument-side wire adapters. No phone-side frame injection."""
import asyncio as aio
import json
import secrets
from struct import pack, unpack
from media import KCP, RTP, clock

MAX = 8 << 20
LEGACY = {56, 57, 58, 64, 65, 66, 67}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def control(cmd, body=b'', seq=0):
    n = 16 + len(body)
    return pack('<IIII', cmd, n, cmd ^ n, seq) + body


async def read_control(r):
    cmd, n, tag, seq = unpack('<IIII', await r.readexactly(16))
    # SQ variants use non-XOR tags.
    require(16 <= n <= 65536, 'control size')
    return cmd, await r.readexactly(n-16), seq


async def exchange(pair, cmd, obj=None):
    r, w = pair
    w.write(control(cmd, json.dumps(obj).encode() if obj else b''))
    for _ in range(32):
        reply, body, seq = await read_control(r)
        if reply == cmd + 1:
            return body
        if reply == 0x70000000:
            w.write(control(reply+1, seq=seq))
    raise ValueError('control reply')


async def listen_control(pair, lab, channel):
    r, w = pair
    while True:
        cmd, _, seq = await read_control(r)
        if lab.preset == 84 and cmd == 0x201d0:
            lab.log('rc_switch', channel=channel)
        if cmd == 0x70000000:
            w.write(control(cmd+1, seq=seq))
        elif cmd & 0xffff0000 == 0x20000 and not cmd & 1:
            w.write(control(0x80000010, seq=seq))


async def aux(pair, cmd, body=b''):
    r, w = pair
    w.write(pack('<HHI', cmd, len(body), 1) + body)
    head = await r.readexactly(8)
    # Voge 250RR writes a 16-byte control heartbeat on its media socket too.
    # The sender expects auxiliary framing here, so only consume that notice.
    while head == pack('<II', 0x70000000, 16):
        await r.readexactly(8)
        head = await r.readexactly(8)
    reply, n, _ = unpack('<HHI', head)
    require(reply == cmd+1 and n <= 8192, 'media reply')
    return await r.readexactly(n)


async def heartbeat(ctrl, media):
    while True:
        await aio.sleep(3)
        ctrl[1].write(control(0x70000000))
        await aux(media, 64)


async def pull(lab, pair, prefix, push):
    r, w = pair
    while True:
        before = clock()
        if not push:
            w.write(pack('<HHI', 114, 0, 0))
        n, = unpack('<I', await r.readexactly(4))
        if prefix and not n:
            # 150D can reply with an empty length before the first picture.
            # Only the first real access unit has two extra zero words.
            try:
                word = await aio.wait_for(r.readexactly(4), 0.08)
            except aio.TimeoutError:
                lab.empty += 1
                continue
            if word == bytes(4):
                n, = unpack('<I', await r.readexactly(4))
            else:
                n, = unpack('<I', word)
        if n:
            prefix = False
        require(n <= MAX, 'video size')
        if n:
            lab.monitor.unit(await r.readexactly(n))
        else:
            lab.empty += 1
        if not push:
            await aio.sleep(max(0, 1/max(10, lab.fps or 30) - (clock()-before)))


async def pxc(lab, r, w):
    cmd, _, seq = await read_control(r)
    require(cmd == 0x70000010, 'probe')
    w.write(control(cmd+1, b'{"status":true}', seq))
    await w.drain()
    lab.log("probe_accepted")
    wire = lab.wire
    sq, legacy = wire in ('sq', 'sqpush'), lab.preset in LEGACY
    ports107 = wire in ('zeeho', 'tailing', 'pxc107', 'sq', 'sqpush')
    ctrl = await lab.connect(10922)
    await exchange(ctrl, 0x10000)
    info = dict(HUID='CWLAB001', HUName='TL-DASH-V2' if wire == 'tailing' else 'CW-LAB',
                channel='37603', sdkVersion='0.9.21', pxcVersion='1.0.2',
                package_name='linux_no_package', supportScreenTouch=False)
    reply = json.loads(await exchange(ctrl, 0x10010, info))
    signature = reply.get('encryptedHUID', '').encode()
    if legacy:
        await exchange(ctrl, 0x10040)
        await exchange(ctrl, 0x10450)
        await exchange(ctrl, 0x103e0, {'sn': 'LAB'})
    push = None
    if not legacy:
        push = await lab.connect(10922)
        await exchange(push, 0x20000)

    media = await lab.connect(10711 if ports107 else 10921)
    video = await lab.connect(10920 if wire == 'sqpush' or not ports107 else 10710)
    config = pack('<HHII20x', lab.width, lab.height, lab.fps, 2)
    if wire in ('zeeho', 'tailing', 'pxc107') or sq:
        config += signature
    await aux(media, 16, config)
    if sq:
        area = dict(viewAreaConfig=dict(viewAreas=[dict(width=lab.width, height=lab.height)]))
        await aux(media, 96, json.dumps(area).encode())
        if wire == 'sqpush':
            data = await lab.connect(10921)
            await aux(data, 16, config[:32])
            await aux(data, 112)
    elif legacy:
        await aux(video, 128)
    else:
        await aux(media, 112)
    lab.monitor.negotiated()
    extra = [listen_control(push, lab, 'push')] if push else []
    extra += [listen_control(ctrl, lab, 'ctrl'), pull(lab, video, wire in ('zeeho', 'pxc107'), wire == 'sqpush')]
    if not legacy:
        extra.append(heartbeat(ctrl, media))
    await together(extra)


async def together(work):
    tasks = [aio.create_task(f) for f in work]
    try:
        await aio.gather(*tasks)
    finally:
        for task in tasks:
            task.cancel()
        await aio.gather(*tasks, return_exceptions=True)


def yun_packet(cmd, payload):
    hi, lo = divmod(len(payload), 256)
    body = bytes((cmd, hi, lo, (hi+lo) % 256)) + payload
    return b'\xfe'*4 + body + bytes([sum(body) % 256])


async def yunmo(lab, r, w):
    while True:
        head = await r.readexactly(8)
        require(head[:4] == b'\xfe'*4 and (head[5]+head[6]) % 256 == head[7], 'yunmo header')
        n, = unpack('>H', head[5:7])
        if head[4] == 0x1d:
            require(n >= 2, 'yunmo blocks')
            data = await r.readexactly(n*32)
            size, check = unpack('<IH', data[:6])
            frame = data[32:32+size]
            require(size == len(frame) and sum(frame) % 65536 == check, 'yunmo jpeg')
            lab.monitor.unit(frame)
            w.write(yun_packet(0xa0, b'\0'+data[8:12]))
        else:
            body = await r.readexactly(n+1)
            require(sum(head[4:]+body[:-1]) % 256 == body[-1], 'yunmo checksum')
            if head[4] == 0xb0:
                w.write(yun_packet(0x32, pack('>IHH', 0, lab.width, lab.height)))
            elif head[4] == 0xa0 and body[0] == 6:
                if lab.preset not in (74, 76):
                    w.write(yun_packet(0xa0, b'\6'))
                else:
                    lab.log('sym_no_confirm')
                lab.monitor.negotiated()


async def erya(lab, r, w):
    event = b'{"ack":1,"ver":1}'
    ack = b'\xaa\xbb\xcc\x0f' + pack('<II', 0, len(event)) + event
    width, height = (640, 352) if lab.wire == 'isle' else (lab.width, lab.height)
    encoding = 420 if lab.wire == 'eryajpeg' else 2000
    ok = b'OK' + pack('<HHHHBH', width, height, width, height, 30, encoding)
    while True:
        header = await r.readexactly(12)
        n, = unpack('<I', header[8:])
        require(n <= MAX and header[:3] == b'\xaa\xbb\xcc', 'EY frame')
        body = await r.readexactly(n)
        if header[3] == 4:
            w.write(ok)
            if lab.wire == 'eryajpeg':
                w.write(ack)
            lab.monitor.negotiated()
        elif header[3] in (0, 7):
            require(n > 4, 'EY video')
            # EY may send SPS and PPS in separate messages. Assemble Annex B
            # access units before decoding so metadata isn't counted as a bad picture.
            if lab.wire in ('isle', 'ey'):
                lab.monitor.raw(body[4:])
            else:
                lab.monitor.unit(body[4:])
            if lab.wire != 'isle':
                w.write(ack)
        elif header[3] == 5:
            break


async def reverse(lab):
    while True:
        if not lab.outage:
            try:
                r, w = await lab.connect(15456)
                header = await r.readexactly(69)
                require(header[1:8] == b'android', 'reverse video')
                lab.monitor.negotiated()
                while True:
                    data = await r.read(65536)
                    if not data:
                        break
                    # Kove sends an idle keepalive on this stream.
                    if data != b'\x02\x01\0\0\0\0':
                        lab.monitor.raw(data)
            except (OSError, aio.IncompleteReadError):
                pass
            finally:
                lab.disconnect()
        await aio.sleep(1)


class Ninebot:
    def __init__(self, lab):
        self.lab = lab
        self.rtp = RTP(lab.monitor, jpeg=lab.wire == 'jpeg')
        self.conv = secrets.randbelow(0x7fffffff)+1
        self.kcp = self.peer = None
        self.active = False

    def control(self, data, peer):
        if len(data) not in (16, 20) or data[:2] != b'\x85\xcc':
            return
        wide = self.lab.wire == 'kcp'
        if not self.active:
            if wide:
                self.kcp = KCP(self.conv, self.send)
            self.lab.monitor.negotiated()
            self.active = True
        reply = pack('>BBHII', 0x85, 0xcc, 5 if wide else 4, 1, 0) + data[12:16] + pack('<I', 2)
        self.lab.udp[5013].sendto(reply + (pack('<I', self.conv) if wide else b''), peer)

    def send(self, data):
        if not self.lab.outage and self.peer:
            self.lab.udp[5012].sendto(data, self.peer)

    def video(self, data, peer):
        self.peer = peer
        if self.kcp:
            for msg in self.kcp.input(data):
                self.rtp.input(msg)
        elif self.lab.wire != 'kcp':
            self.rtp.input(data)

    def close(self):
        if self.kcp:
            self.kcp.close()
            self.kcp = None

async def niu(lab, r, w):
    require(await r.readexactly(14) == bytes.fromhex('5aa5000a050900000000011cd396'), 'NX probe')
    hello = bytes.fromhex('5aa50006050700346896')
    require(await r.readexactly(10) == hello, 'NX hello')
    w.write(bytes.fromhex('5aa50003060796'))
    await w.drain()
    require(await r.readexactly(10) == hello, 'NX confirmation')
    lab.monitor.negotiated()
    frame = bytearray()
    while True:
        head = await r.readexactly(17)
        n = int.from_bytes(head[2:4], 'big') - 16
        size = int.from_bytes(head[12:15], 'big')
        left = int.from_bytes(head[15:17], 'big')
        require(head[:2] == b'\x5a\xa5' and head[4:6] == b'\x03\x05', 'NX header')
        require(0 < n <= 4096 and len(frame) + n <= size, 'NX length')
        if not frame:
            total = size
        require(total == size and n == min(size - len(frame), 4096) and (size - len(frame) - 1)//4096 == left, 'NX sequence')
        frame.extend(await r.readexactly(n))
        require(await r.readexactly(3) == b'\0\0\x96', 'NX tail')
        if not left:
            require(len(frame) == size, 'NX frame')
            lab.monitor.unit(bytes(frame))
            frame.clear()

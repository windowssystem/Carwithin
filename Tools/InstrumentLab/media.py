"""Independent video receiver. All time intervals are Mac monotonic seconds."""
import ctypes as C
import io
import struct
import time
from pathlib import Path

import av
from PIL import Image, ImageChops

clock = time.monotonic


class Monitor:
    def __init__(self, log, now=clock):
        self.log, self.now = log, now
        self.begin = now()
        self.frames = self.units = self.errors = self.drops = self.changes = 0
        self.first = self.last = self.change = self.packet = self.ready = None
        self.recovered = self.restore = self.motion_recovered = None
        self.preview = self.reference = None
        self.sample = -1
        self.blank = False
        self.max_gap = 0
        self.reset()

    def reset(self):
        self.reference = None
        self.sample = -1
        self.decoder = None
        self.parser = None
        self.ready = None
        self.session_frames = 0

    def negotiated(self):
        self.reset()
        self.ready = self.now()
        self.log("media_ready")

    def raw(self, data):
        if not self.parser:
            self.parser = av.CodecContext.create('h264', 'r')
        for packet in self.parser.parse(data):
            self.unit(bytes(packet))

    def unit(self, data):
        if not data:
            return
        self.units += 1
        self.packet = self.now()
        try:
            if data.startswith(b'\xff\xd8'):
                with Image.open(io.BytesIO(data)) as im:
                    if im.width * im.height > 4096 * 2160:
                        raise ValueError("oversize")
                    im.load()
                    self.picture(im.width, im.height, lambda: im.convert('RGB'))
            else:
                if self.decoder is None:
                    self.decoder = av.CodecContext.create('h264', 'r')
                    self.decoder.thread_count = 1
                    self.decoder.options = {'err_detect': 'explode'}
                for f in self.decoder.decode(av.Packet(data)):
                    if f.is_corrupt:
                        raise ValueError("corrupt")
                    self.picture(f.width, f.height, f.to_image)
        except (av.error.FFmpegError, ValueError, OSError, Image.DecompressionBombError) as error:
            self.errors += 1
            if self.errors <= 3 or self.errors % 100 == 0:
                self.log("decode_error", reason=type(error).__name__)

    def picture(self, w, h, image):
        t = self.now()
        if not self.session_frames:
            self.log("decoded", size=[w, h], after_ready=round(t-self.ready, 3) if self.ready is not None else None)
        first_picture = self.first is None
        if first_picture:
            self.first = t
        if self.last is not None:
            self.max_gap = max(self.max_gap, t - self.last)
        self.last = t
        self.frames += 1
        self.session_frames += 1
        if self.restore is not None and self.recovered is None:
            self.recovered = round(t-self.restore, 3)
            self.log("first_after_outage" if first_picture else "decode_resumed", seconds=self.recovered)
        if t - self.sample < 0.25:
            return
        self.sample = t
        im = image()
        im.thumbnail((800, 480))
        small = im.convert('L').resize((160, 90), Image.Resampling.BOX)
        self.blank = small.getextrema()[1] < 12
        if self.reference is None or sum(ImageChops.difference(self.reference, small).histogram()[12:]) >= 12:
            if self.reference is not None:
                self.changes += 1
                if self.restore is not None and self.motion_recovered is None:
                    self.motion_recovered = round(t-self.restore, 3)
                    self.log("content_changed_after_restore", seconds=self.motion_recovered)
            self.reference, self.change = small, t
        buf = io.BytesIO()
        im.save(buf, 'JPEG', quality=78)
        self.preview = buf.getvalue()

    def status(self):
        t = self.now()
        if self.restore is not None and self.recovered is None:
            return '恢复后等待解码'
        if self.last is None:
            if self.packet is not None:
                return '有数据，尚未解码'
            return '已协商，等待首帧' if self.ready is not None else '等待协商'
        if t - self.last >= 3:
            return '有数据，解码中断' if t - self.packet < 3 else '视频中断'
        if self.blank:
            return '疑似全黑'
        return '画面静止，需核对动态内容' if t - self.change >= 5 else '解码中'


class RTP:
    def __init__(self, monitor, jpeg=False):
        self.m = monitor
        self.jpeg = jpeg
        self.seq = self.stamp = self.complete = None
        self.buf = bytearray()

    def input(self, data):
        if len(data) <= 20 or data[0] != 0x90 or data[1] & 127 != 32:
            return
        seq, stamp = struct.unpack_from('>HI', data, 2)
        start = data[20:22] == b'\xff\xd8' if self.jpeg else data[17] & 16
        if self.buf and (self.seq != seq or self.stamp != stamp or start):
            self.buf.clear()
            self.m.drops += 1
        if not self.buf and not start:
            return
        self.seq, self.stamp = (seq + 1) & 65535, stamp
        self.buf.extend(data[20:])
        if len(self.buf) > 8 << 20:
            self.buf.clear()
            self.m.drops += 1
        if data[1] & 128 and self.buf:
            if self.complete != stamp:
                self.m.unit(bytes(self.buf))
                self.complete = stamp
            self.buf.clear()


class KCP:
    """Use the same ikcp implementation as iOS, including fragmentation and ACK windows."""
    def __init__(self, conv, send):
        lib = self.lib = C.CDLL(str(Path(__file__).resolve().parents[2]/'.local/ikcp.dylib'))
        ptr, integer, uint = C.c_void_p, C.c_int, C.c_uint32
        callback = C.CFUNCTYPE(integer, ptr, integer, ptr, ptr)
        self.output = callback(lambda buf, n, *_: send(C.string_at(buf, n)) or 0)
        lib.ikcp_create.restype = ptr
        for name, params in dict(create=[uint, ptr], setoutput=[ptr, callback], nodelay=[ptr]+[integer]*4,
                                 wndsize=[ptr, integer, integer], update=[ptr, uint], release=[ptr],
                                 input=[ptr, C.c_char_p, C.c_long], recv=[ptr, ptr, integer],
                                 send=[ptr, C.c_char_p, integer]).items():
            getattr(lib, 'ikcp_'+name).argtypes = params
        self.conn = lib.ikcp_create(conv, None)
        if not self.conn:
            raise MemoryError()
        lib.ikcp_setoutput(self.conn, self.output)
        lib.ikcp_nodelay(self.conn, 1, 10, 2, 1)
        lib.ikcp_wndsize(self.conn, 256, 256)
        self.buf = C.create_string_buffer(4096)

    def tick(self):
        self.lib.ikcp_update(self.conn, int(clock()*1000) & 0xffffffff)

    def input(self, data):
        if self.lib.ikcp_input(self.conn, data, len(data)) < 0:
            return
        while True:
            n = self.lib.ikcp_recv(self.conn, self.buf, len(self.buf))
            if n <= 0:
                break
            yield self.buf.raw[:n]

    def close(self):
        if self.conn:
            self.lib.ikcp_release(self.conn)
            self.conn = None

"""Run from the checkout root with Tools/InstrumentLab/run.sh."""
import argparse
import asyncio as aio
from preview import Preview
from PIL import ImageChops
import csv
import datetime
import ipaddress
import json
from pathlib import Path
import tempfile
import uuid

from media import Monitor, clock
from protocols import Ninebot, niu, erya, pxc, reverse, yunmo

ROOT = Path(__file__).resolve().parents[2]
WIRES = {'niu', 'pxc', 'pxc107', 'zeeho', 'tailing', 'sq', 'sqpush', 'ey', 'erya264',
         'eryajpeg', 'isle', 'yunmo', 'reverse', 'thinkerLab', 'jpeg', 'rtp', 'kcp'}
# Reported capture sizes, distinct from the iPhone source canvas.
# CarWithin issues #398, #96, #387 / #336 and #328.
ISSUE_SIZES = {32: (800, 350), 10: (800, 400), 18: (1280, 534), 31: (800, 480), 38: (1024, 515), 85: (416, 864)}
PRESETS = sorted(set(range(3, 86)) - {27})


class UDP(aio.DatagramProtocol):
    def __init__(self, callback):
        self.callback = callback

    def datagram_received(self, data, addr):
        self.callback(data, addr)


class Lab:
    def __init__(self, host, preset, output):
        self.host, self.preset = host, preset
        self.ticket = str(uuid.uuid4())
        self.output = output
        self.phone = self.wire = self.nine = self.last_report = None
        self.state = {}
        self.sockets, self.tasks = set(), set()
        self.udp, self.servers = {}, []
        self.empty = 0
        self.issue_sizes = False
        self.groups = {}
        self.started, self.done = aio.Event(), aio.Event()
        self.outage = False
        self.cycle = 0
        self.frames_at_cut = None
        self.monitor = Monitor(self.log)
        self.source = Monitor(lambda kind, **info: self.log("source_" + kind, **info))
        self.tracing = False
        self.locked_frames = self.locked_changes = self.locked_samples = 0
        self.background_frames = self.background_changes = self.background_samples = 0
        self.last_counts = None
        self.check = None
        self.page_trials = self.page_observed = self.page_followed = 0

    def elapsed(self):
        return round(clock() - self.monitor.begin, 3)

    def log(self, event, **fields):
        row = dict(t=self.elapsed(), event=event, **fields)
        print(json.dumps(row, ensure_ascii=False), file=self.output, flush=True)
        if event not in ('phone', 'sample'):
            print(f'  {row["t"]:6.1f}s {event} {fields}', flush=True)

    @staticmethod
    def difference(before, after):
        if before is None or after is None:
            return None
        changed = sum(ImageChops.difference(before, after).histogram()[24:])
        return round(100 * changed / (before.width * before.height), 2)

    def finish_page_check(self):
        if self.check is None or clock() < self.check[0]:
            return
        _, source, output = self.check
        self.check = None
        src = self.difference(source, self.source.reference)
        dst = self.difference(output, self.monitor.reference)
        # Avoid counting small focus, timestamp and compression changes as a page switch.
        self.page_trials += 1
        if src is not None and src >= 1:
            self.page_observed += 1
            if dst is not None and dst >= 1:
                self.page_followed += 1
        self.log('page_result', source_pct=src, instrument_pct=dst)

    def report(self, data, addr):
        try:
            d = json.loads(data)
            if d.pop('ticket') != self.ticket or d['preset'] != self.preset or d['wire'] not in WIRES:
                return
            if d['seq'] <= self.state.get('seq', 0):
                return
            if self.wire is None:
                self.wire = d['wire']
                self.width, self.height, self.fps = d['width'], d['height'], d['fps']
                if self.issue_sizes and self.preset in ISSUE_SIZES:
                    self.width, self.height = ISSUE_SIZES[self.preset]
                    self.fps = 24 if self.preset == 31 else 0
                self.monitor.begin = clock()
                self.log('phone_ready', name=d['name'], wire=self.wire, width=self.width, height=self.height, fps=self.fps)
                self.started.set()
            if d.get('wifiReturns', 0) > self.state.get('wifiReturns', 0):
                # Physical Wi-Fi loss is observed passively. Do not close the
                # dashboard TCP connection or reset the decoder for this event.
                self.log('wifi_return', cycle=d['wifiReturns'], absent_ms=d['wifiAbsentMs'],
                         background=d['wifiBackground'], address_changed=d['wifiAddressChanged'],
                         frames=self.monitor.frames, changes=self.monitor.changes)
                self.check = None
                self.frames_at_cut = self.monitor.frames
                self.monitor.restore = clock()
                self.monitor.recovered = self.monitor.motion_recovered = None
                self.monitor.reference = None
            if addr[0] != self.phone:
                self.disconnect()
                self.phone = addr[0]
            if self.state.get('phase') != d['phase'] or self.state.get('protected') != d['protected']:
                self.log("phase", phase=d['phase'], protected=d['protected'])
            if d['phase'] == 'background':
                self.background_samples += 1
                if self.last_counts and self.state.get('phase') == 'background' and clock()-self.last_report < 2.5:
                    self.background_frames += self.monitor.frames - self.last_counts[0]
                    self.background_changes += self.monitor.changes - self.last_counts[1]
            if d['protected']:
                self.locked_samples += 1
                if self.last_counts and self.state.get('protected') and clock()-self.last_report < 2.5:
                    self.locked_frames += self.monitor.frames - self.last_counts[0]
                    self.locked_changes += self.monitor.changes - self.last_counts[1]
            self.last_counts = (self.monitor.frames, self.monitor.changes)
            if not self.outage and d.get('pageCheck') and d['phase'] == 'background' and d.get('pageCheck') != self.state.get('pageCheck'):
                self.check = (clock()+1.7, self.source.reference, self.monitor.reference)
            self.last_report, self.state = clock(), d
            self.log("phone", report=d)
            if d['event'] in ('sourceStall', 'sourceRestored', 'listenerDefunct', 'audioPause', 'audioReturn', 'automaticFullscreen'):
                self.log(d['event'], phase=d['phase'], source=d['source'], frames=self.monitor.frames, changes=self.monitor.changes)
            if d['event'] in ('end', 'noIdentity'):
                self.done.set()
        except (ValueError, TypeError, KeyError, AttributeError):
            return

    async def bind_udp(self, port, func):
        transport, _ = await aio.get_running_loop().create_datagram_endpoint(
            lambda: UDP(func), local_addr=(self.host, port))
        self.udp[port] = transport

    async def connect(self, port):
        pair = await aio.wait_for(aio.open_connection(self.phone, port, local_addr=(self.host, 0)), 3)
        self.sockets.add(pair[1])
        if aio.current_task() in self.groups:
            self.groups[aio.current_task()].add(pair[1])
        return pair

    def disconnect(self):
        for w in self.sockets:
            w.close()
        self.sockets.clear()

    async def incoming(self, r, w):
        if self.outage or w.get_extra_info('peername')[0] != self.phone:
            w.close()
            return
        port = w.get_extra_info('sockname')[1]
        task = aio.current_task()
        self.tasks.add(task)
        self.sockets.add(w)
        # Reverse PXC channels belong to this probe only.
        self.groups[task] = {w}
        self.log("tcp", port=port)
        try:
            if port == 11113:
                while await r.read(4096):
                    pass
            else:
                await {11119: niu, 10930: pxc, 8200: yunmo, 11111: erya}[port](self, r, w)
        except (OSError, ValueError, aio.IncompleteReadError, aio.TimeoutError) as e:
            self.log('tcp_closed', port=port, reason=type(e).__name__, detail=str(e)[:120])
        finally:
            self.tasks.discard(task)
            group = self.groups.pop(task)
            for sock in group:
                sock.close()
                self.sockets.discard(sock)

    async def read_source(self, reader, writer):
        """Compare unmodified input to the instrument output without retaining raw packets."""
        task = aio.current_task()
        self.tasks.add(task)
        try:
            ticket = await aio.wait_for(reader.readexactly(36), 3)
            if ticket != self.ticket.encode():
                return
            await aio.wait_for(self.started.wait(), 5)
            if writer.get_extra_info("peername")[0] != self.phone:
                return
            self.source.negotiated()
            config = b''
            while True:
                n = int.from_bytes(await reader.readexactly(4), "big")
                if not 0 < n <= 8 << 20:
                    return
                data = await reader.readexactly(n)
                # CarPlay emits SPS/PPS separately. Preserve order, avoid a one-frame
                # parser delay on static screens with infrequent refreshes.
                units = data.split(b'\x00\x00\x01')[1:]
                if not any(unit and 1 <= unit[0] & 31 <= 5 for unit in units):
                    if len(config) + n > 1 << 20:
                        return
                    config += data
                    continue
                self.source.unit(config + data)
                config = b''
        except (OSError, aio.IncompleteReadError, aio.TimeoutError):
            pass
        finally:
            self.tasks.discard(task)
            writer.close()

    def comparison(self):
        if not self.tracing:
            return {}
        return dict(inputFrames=self.source.frames, inputChanges=self.source.changes,
                    inputErrors=self.source.errors,
                    **{k: self.state.get(k) for k in ('decoded', 'decodedChanges', 'scaled',
                       'scaledChanges', 'decoderErrors', 'traceFailed')})

    async def listen(self):
        if self.wire in ('rtp', 'jpeg', 'kcp'):
            self.nine = Ninebot(self)
            def handle(kind):
                def receive(data, addr):
                    if addr[0] == self.phone and not self.outage:
                        getattr(self.nine, kind)(data, addr)
                return receive
            await self.bind_udp(5012, handle('video'))
            await self.bind_udp(5013, handle('control'))
        elif self.wire in ('reverse', 'thinkerLab'):
            self.tasks.add(aio.create_task(reverse(self)))
        else:
            ports = [11111, 11113] if self.wire in ('ey', 'eryajpeg', 'erya264', 'isle') else (
                [11119] if self.wire == 'niu' else [8200] if self.wire == 'yunmo' else [10930])
            for port in ports:
                self.servers.append(await aio.start_server(self.incoming, self.host, port))

    async def close(self):
        self.disconnect()
        if self.nine:
            self.nine.close()
        for udp in self.udp.values():
            udp.close()
        for server in self.servers:
            server.close()
            await server.wait_closed()
        tasks = list(self.tasks)
        for task in tasks:
            task.cancel()
        await aio.gather(*tasks, return_exceptions=True)

    def drop(self):
        self.outage = True
        self.check = None
        self.cycle += 1
        self.monitor.recovered = self.monitor.motion_recovered = self.monitor.restore = None
        self.frames_at_cut = self.monitor.frames
        self.disconnect()
        self.monitor.reset()
        self.log('cut', frames=self.frames_at_cut, cycle=self.cycle)

    def restore(self, fresh):
        if self.nine:
            if fresh:
                self.nine.close()
                self.nine = Ninebot(self)
            else:
                from media import RTP
                self.nine.rtp = RTP(self.monitor, jpeg=self.wire == 'jpeg')
        self.monitor.restore = clock()
        self.outage = False
        self.log('restore', fresh=fresh, cycle=self.cycle)

    def sample(self):
        m, t = self.monitor, clock()
        def age(v):
            return round(t-v, 2) if v is not None else None
        status = '模拟断线' if self.outage else m.status()
        row = dict(status=status, phoneAge=age(self.last_report), source=self.state.get('source'),
                   phase=self.state.get('phase'), protected=self.state.get('protected'), units=m.units, frames=m.frames, changes=m.changes,
                   decodeAge=age(m.last), changeAge=age(m.change), errors=m.errors, drops=m.drops,
                   empty=self.empty, player=self.state.get('event'), sourceAgeMs=self.state.get('sourceAge'))
        row.update(self.comparison())
        self.latest = row
        self.log("sample", **row)
        print(f"  {self.elapsed():5.1f}s {row['phase']}  源 {row['source']}  解码 {m.frames}  "
              f"变化 {m.changes}  {status}  手机状态延迟 {row['phoneAge']}s", flush=True)
        return row

    def summary(self):
        m = self.monitor
        return dict(preset=self.preset, name=self.state.get('name', ''), wire=self.wire,
                    first_s=round(m.first-m.begin, 3) if m.first is not None else None,
                    omitted_idr=self.state.get('omitted', 0), frames=m.frames, changes=m.changes, errors=m.errors, drops=m.drops,
                    longest_gap_s=round(max(m.max_gap, clock() - (m.last or m.begin)), 2),
                    bg_reports=self.background_samples, bg_frames=self.background_frames,
                    protected_reports=self.locked_samples, protected_frames=self.locked_frames,
                    protected_changes=self.locked_changes, bg_changes=self.background_changes, cut=m.restore is not None,
                    frames_at_cut=self.frames_at_cut,
                    resumed_s=m.recovered if self.frames_at_cut else None,
                    changed_after_restore_s=m.motion_recovered if self.frames_at_cut else None,
                    page_trials=self.page_trials, page_observed=self.page_observed, page_followed=self.page_followed,
                    **self.comparison(), last_status=m.status() if self.wire else '未收到手机状态')


async def observe_lock(lab, device):
    # Keep only lock state, not the device identifier or devicectl output.
    previous = None
    while True:
        with tempfile.TemporaryDirectory() as root:
            state = Path(root)/'state.json'
            proc = await aio.create_subprocess_exec(
                'xcrun', 'devicectl', 'device', 'info', 'lockState', '--device', device,
                '--json-output', str(state), stdout=aio.subprocess.DEVNULL, stderr=aio.subprocess.DEVNULL)
            try:
                await aio.wait_for(proc.wait(), 6)
                required = json.loads(state.read_text())['result']['passcodeRequired']
            except (aio.TimeoutError, OSError, KeyError, ValueError, TypeError):
                required = None
            finally:
                if proc.returncode is None:
                    try:
                        proc.kill()
                    except ProcessLookupError:
                        pass
                    await proc.wait()
        if previous != required:
            lab.log("device_lock", passcode_required=required)
        previous = required
        await aio.sleep(2)


async def trial(lab, args):
    lab.log("plan", label=args.label, trace=args.trace_source, page_check=args.page_check, seconds=args.seconds, motion=args.motion, background=args.background,
            issue_sizes=args.issue_sizes, stall_source=args.stall_source or args.stall_only, stall_only=args.stall_only, defunct_listener=args.defunct_listener, audio_interruption=args.audio_interruption, walk=args.walk, cut=args.cut, gap=args.gap, new_kcp=args.new_kcp, omit_first_idr=args.omit_first_idr)
    lab.issue_sizes = args.issue_sizes
    if args.trace_source:
        lab.tracing = True
        lab.servers.append(await aio.start_server(lab.read_source, lab.host, 24933))
    await lab.bind_udp(24931, lab.report)
    proc = await aio.create_subprocess_exec(
        'xcrun', 'devicectl', 'device', 'process', 'launch', '--device', args.device,
        '--terminate-existing', args.bundle_id, '--instrument-lab',
        lab.host, str(lab.preset), str(args.seconds), lab.ticket,
        *(['--lab-' + args.dashboard] if args.dashboard else []),
        *(['--lab-map'] if args.map else []),
        *(['--lab-ratio3'] if args.ratio3 else []),
        *(['--lab-width-mm=' + str(args.width_mm)] if args.width_mm else []),
        *(['--lab-fullscreen'] if args.fullscreen else []),
        *(['--lab-right-drive'] if args.right_drive else []),
        *(['--lab-audio-interruption'] if args.audio_interruption else []),
        *(['--lab-defunct-listener'] if args.defunct_listener else []),
        *(['--lab-stall-only'] if args.stall_only else ['--lab-stall-source'] if args.stall_source else []),
        *(['--lab-page-check'] if args.page_check else []),
        *(['--lab-trace-source'] if args.trace_source else []),
        *(['--lab-omit-first-idr'] if args.omit_first_idr else []), *(['--lab-motion'] if args.motion else []))
    async def launch():
        if await proc.wait():
            raise RuntimeError('请检查手机连接、解锁状态和开发签名')
        await lab.started.wait()
    try:
        await aio.wait_for(launch(), timeout=25)
    except aio.TimeoutError:
        lab.log('no_telemetry')
        raise RuntimeError('没有收到手机诊断数据，请检查诊断包、Wi-Fi 地址和本地网络权限')
    await lab.listen()
    if args.observe_lock:
        lab.tasks.add(aio.create_task(observe_lock(lab, args.device)))
    next_sample = 0
    background = None
    windows = iter(args.walk or ([(args.cut, args.gap)] if args.cut else []))
    window = next(windows, None)
    while not lab.done.is_set() and lab.elapsed() < args.seconds + 1:
        elapsed = lab.elapsed()
        if args.background and elapsed >= args.background and background is None:
            lab.log("switch_to_settings")
            background = await aio.create_subprocess_exec(
                'xcrun', 'devicectl', 'device', 'process', 'launch', '--device', args.device,
                'com.apple.Preferences')
        if window and elapsed >= window[0]:
            if not lab.outage:
                lab.drop()
            if elapsed >= sum(window):
                lab.restore(args.new_kcp)
                window = next(windows, None)
        if lab.nine and lab.nine.kcp and not lab.outage:
            lab.nine.kcp.tick()
        lab.finish_page_check()
        if elapsed >= next_sample:
            lab.sample()
            next_sample = elapsed+1
        await aio.sleep(.01 if lab.wire == 'kcp' else .05)


async def main(args):
    folder = ROOT/'.local/runs'/datetime.datetime.now().strftime('%Y%m%d-%H%M%S')
    folder.mkdir(parents=True, mode=0o700)
    print('结果目录', folder)
    preview = Preview()
    server = await aio.start_server(preview.handle, '127.0.0.1', 24932)
    print('预览 http://127.0.0.1:24932/', flush=True)
    async with server:
        try:
            await batch(args, folder, preview)
        finally:
            from report import write
            write([folder], folder/'report.html')


async def batch(args, folder, preview):
    with (folder/'summary.csv').open('w', encoding='utf-8-sig') as f:
        csvout = None
        for number, preset in enumerate(args.presets*args.repeat, 1):
            print(f'第 {number} 轮 · 预设 {preset}')
            with (folder/f'{number:03}-{preset}.jsonl').open('w') as stream:
                lab = Lab(args.host, preset, stream)
                preview.active = lab
                try:
                    await trial(lab, args)
                finally:
                    summary = lab.summary()
                    lab.log('summary', **summary)
                    if not csvout:
                        csvout = csv.DictWriter(f, fieldnames=summary)
                        csvout.writeheader()
                    csvout.writerow(summary)
                    f.flush()
                    await lab.close()
            await aio.sleep(1)


if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('--label', default='', help='local report label')
    p.add_argument('--host', required=True)
    p.add_argument('--device', required=True)
    p.add_argument('--bundle-id', default='com.hanlinzhou.SameDeviceCarPlayPoC', help='Bundle ID of your signed Debug build')
    selection = p.add_mutually_exclusive_group()
    selection.add_argument('--presets', type=int, nargs='+', choices=PRESETS, default=[10])
    selection.add_argument('--all', dest='presets', action='store_const', const=PRESETS)
    p.add_argument('--observe-lock', action='store_true', help='sample devicectl passcodeRequired during a manual lock test')
    p.add_argument('--seconds', type=int, default=60)
    p.add_argument('--repeat', type=int, default=1)
    p.add_argument('--walk', action='append', type=lambda arg: tuple(map(float, arg.split(':'))),
                   help='repeatable disconnect start:duration in seconds, e.g. --walk 45:8 --walk 310:35')
    p.add_argument('--cut', type=float, help='seconds from first telemetry')
    p.add_argument('--gap', type=float, default=12)
    p.add_argument('--background', type=int, help='open Settings after N seconds to background CarWithin')
    p.add_argument('--issue-sizes', action='store_true', help='use dimensions reported in issues')
    p.add_argument('--page-check', action='store_true', help='CarPlay home at t=10 and 14 every 30 seconds to check layout changes')
    p.add_argument('--width-mm', type=int, choices=[100, 125, 200, 250, 300])
    p.add_argument('--fullscreen', action='store_true', help='enable first-frame fullscreen for this Debug session')
    p.add_argument('--right-drive', action='store_true')
    p.add_argument('--audio-interruption', action='store_true', help='Debug: pause/resume at 8/15s, or 4/32s with --defunct-listener')
    p.add_argument('--defunct-listener', action='store_true', help='Debug: inject one DNS listener failure (-65569)')
    p.add_argument('--stall-only', action='store_true', help='Debug: freeze only video with Wi-Fi and sockets intact')
    p.add_argument('--stall-source', action='store_true', help='Debug: freeze one source session and mask Wi-Fi for the receiver monitor only')
    p.add_argument('--trace-source', action='store_true', help='also stream the raw CarPlay source to this Mac for independent in-memory decoding')
    p.add_argument('--omit-first-idr', action='store_true', help='omit first input keyframe in the Debug sender')
    p.add_argument('--dashboard', choices=['pattern', 'speed', 'hybrid'], help='test dashboard output with a synthetic speed sample')
    p.add_argument('--map', action='store_true', help='request the map display')
    p.add_argument('--ratio3', action='store_true', help='use a 3:1 hybrid layout')
    p.add_argument('--motion', action='store_true', help='alternate CarPlay knob focus every two seconds')
    p.add_argument('--new-kcp', action='store_true')
    args = p.parse_args()
    if args.audio_interruption and (args.stall_only or args.stall_source or args.walk or args.cut is not None or args.seconds < (50 if args.defunct_listener else 20)):
        p.error('--audio-interruption 需要至少 20 秒，与 --defunct-listener 联用时至少 50 秒，不能叠加其他故障')
    if args.defunct_listener and (args.stall_only or args.stall_source or args.walk or args.cut is not None or args.seconds < 20):
        p.error('--defunct-listener 需要至少 20 秒，不能叠加断网或冻结')
    if args.stall_only and (args.stall_source or args.walk or args.cut is not None or args.seconds < 35):
        p.error('--stall-only 需要独立运行至少 35 秒，不能同时注入断线')
    if not any(ipaddress.IPv4Address(args.host) in ipaddress.ip_network(net)
               for net in ['192.168.0.0/16', '10.0.0.0/8', '172.16.0.0/12']):
        p.error('需要 Mac 的局域网 IPv4 地址')
    if not args.presets:
        args.presets = [10]
    if args.walk:
        previous = 0
        for window in args.walk:
            if args.cut is not None or len(window) != 2 or not (previous < window[0] < sum(window) < args.seconds):
                p.error('断线窗口需按起始时间排列、互不重叠且不能与 --cut 共用')
            previous = sum(window)
    if args.background is not None and not 0 < args.background < args.seconds:
        p.error('切后台的时间必须在测试时间内')
    if not 5 <= args.seconds <= 14400 or args.repeat < 1 or args.gap <= 0 or (
            args.cut is not None and not 0 < args.cut < args.seconds - args.gap):
        p.error('测试时间必须在 5 至 14400 秒之间，断线窗口需在测试时间内')
    try:
        aio.run(main(args))
    except (KeyboardInterrupt, RuntimeError, OSError) as error:
        raise SystemExit(str(error) or '已结束')

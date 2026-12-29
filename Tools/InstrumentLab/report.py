"""Create an offline report from a selection of lab runs. Do not embed frames or raw telemetry."""
import argparse
import json
from pathlib import Path


def trial(path, scenario=""):
    with path.open() as f:
        rows = [json.loads(line) for line in f]
    summary = next((r for r in rows if r['event'] == 'summary'), None)
    if not summary or not summary['wire']:
        return None
    samples = []
    events = []
    size = ''
    latency = None
    plan = {}
    recoveries = []
    for r in rows:
        t, event = r['t'], r['event']
        if event == 'wifi_return':
            recoveries.append(dict(cut=max(0, t-r['absent_ms']/1000), frames=r['frames'], restore=t,
                                   decode=None, change=None, wifi=True, background=r['background'],
                                   addressChanged=r['address_changed']))
        elif event == 'cut':
            recoveries.append(dict(cut=t, frames=r.get('frames'), restore=None, decode=None, change=None))
        elif event == 'restore' and recoveries:
            recoveries[-1]['restore'] = t
        elif event in ('decode_resumed', 'content_changed_after_restore') and recoveries:
            recovery = recoveries[-1]
            if recovery['frames'] and recovery['restore'] is not None:
                recovery['decode' if event == 'decode_resumed' else 'change'] = r['seconds']
        if event == 'sample':
            samples.append([t, r['source'], r['frames'], r['changes'], r['phase'], r['status'],
                            r.get('protected'), r['phoneAge'], r.get('inputChanges'),
                            r.get('decodedChanges'), r.get('scaledChanges')])
        elif event == 'decoded':
            if not size:
                size = '×'.join(map(str, r['size']))
                latency = r['after_ready']
        elif event == 'phone' and r['report']['event'] == 'requestHome':
            events.append([t, '请求返回主屏'])
        elif event == 'phone' and r['report'].get('pageCheck') and r['report']['event'] in ('playing', 'silentStopped'):
            events.append([t, 'CarPlay 切页指令'])
        elif event in ('audioPause', 'audioReturn'):
            events.append([t, '模拟音频中断开始' if event == 'audioPause' else '模拟音频中断结束'])
        elif event == 'listenerDefunct':
            events.append([t, '模拟系统监听失效 -65569'])
        elif event in ('sourceStall', 'sourceRestored'):
            events.append([t, '冻结旧视频源' if event == 'sourceStall' else '收到新源首个关键帧'])
        elif event == 'wifi_return':
            events.append([t, '手机 Wi-Fi 地址恢复，缺失 %.1f 秒' % (r['absent_ms']/1000)])
        elif event == 'content_changed_after_restore':
            events.append([t, '仪表画面变化'])
        elif event == 'page_result':
            def pct(key):
                return str(r[key])+'%' if r[key] is not None else '—'
            events.append([t, '变化面积 源 '+pct('source_pct')+' / 仪表 '+pct('instrument_pct')])
        elif event == 'plan':
            plan = r
        elif event in ('cut', 'restore', 'media_ready', 'decode_resumed', 'device_lock', 'phase'):
            label = {'cut': '断开', 'restore': '恢复网络', 'media_ready': '媒体协商',
                     'decode_resumed': '恢复解码'}.get(event)
            if event == 'device_lock':
                label = {True: '设备要求解锁', False: '设备已解锁', None: '无法读取锁定状态'}[r['passcode_required']]
            elif event == 'phase':
                label = {'background': '后台', 'inactive': '非活跃', 'active': '前台'}.get(r['phase'])
                if r['protected']:
                    label += ' · 数据受保护'
            events.append([t, label])
    return dict(summary, file=path.parent.name+'/'+path.name, samples=samples, marks=events,
                size=size, recoveries=recoveries, motion=plan.get('motion'), latency=latency,
                label=scenario or plan.get('label', ''))


def write(paths, dest, labels=None):
    results = [trial(p, (labels or {}).get(folder.name, '')) for folder in paths for p in sorted(folder.glob('*.jsonl'))]
    payload = json.dumps([r for r in results if r], ensure_ascii=False).replace('<', r'\u003c')
    template = Path(__file__).with_name('report.html').read_text()
    dest.write_text(template.replace('/*DATA*/[]', payload))
    print(dest)


if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('folders', nargs='+', type=Path)
    p.add_argument('-o', type=Path, required=True)
    p.add_argument('--labels', type=Path, help='optional JSON mapping from run folder names to labels')
    args = p.parse_args()
    write(args.folders, args.o, json.loads(args.labels.read_text()) if args.labels else None)

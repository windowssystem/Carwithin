import asyncio
import json
from pathlib import Path


class Preview:
    def __init__(self):
        self.active = None
        self.page = Path(__file__).with_name('preview.html').read_bytes()

    async def handle(self, r, w):
        try:
            req = await asyncio.wait_for(r.readuntil(b'\r\n\r\n'), 2)
            if b'\r\nhost: 127.0.0.1:24932\r\n' not in req.lower():
                return
            lab = self.active
            if req.startswith(b'GET /frame ') and lab and lab.monitor.preview:
                body, mime = lab.monitor.preview, 'image/jpeg'
            elif req.startswith(b'GET /status '):
                data = {} if not lab else dict(getattr(lab, 'latest', {}), name=lab.state.get('name'), t=lab.elapsed())
                body, mime = json.dumps(data).encode(), 'application/json'
            elif req.startswith(b'GET / '):
                body, mime = self.page, 'text/html; charset=utf-8'
            else:
                return
            w.write(('HTTP/1.1 200 OK\r\nContent-Type: ' + mime + '\r\nCache-Control: no-store\r\n'
                     'Cross-Origin-Resource-Policy: same-origin\r\nX-Frame-Options: DENY\r\n'
                     f'Content-Length: {len(body)}\r\nConnection: close\r\n\r\n').encode() + body)
            await w.drain()
        except (asyncio.TimeoutError, asyncio.IncompleteReadError, asyncio.LimitOverrunError, OSError):
            pass
        finally:
            w.close()

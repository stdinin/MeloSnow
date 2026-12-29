#!/usr/bin/env python3
"""Loopback HTTP Range source for the Android playback QA runner."""
import argparse
from array import array
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import math
import struct
import sys
from threading import Lock
import time


RATE = 16_000
SECONDS = 300
cycle = array('h', (round(2500 * math.sin(2 * math.pi * 440 * i / RATE)) for i in range(RATE // 40)))
if sys.byteorder != 'little':
    cycle.byteswap()
pcm = cycle.tobytes() * (SECONDS * 40)
audio = struct.pack('<4sI4s4sIHHIIHH4sI', b'RIFF', 36 + len(pcm), b'WAVE', b'fmt ',
                    16, 1, 1, RATE, RATE * 2, 2, 16, b'data', len(pcm)) + pcm


class FixtureHandler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    streams = Counter()
    lock = Lock()

    def do_GET(self):
        if self.path not in {'/stall.wav', '/expired-1.wav', '/expired-2.wav', '/backup.wav', '/soak.wav'}:
            self.send_error(404)
            return
        offset = 0
        if self.headers.get('Range'):
            start, _, _ = self.headers['Range'].removeprefix('bytes=').partition('-')
            if not start.isdecimal() or int(start) >= len(audio):
                self.send_error(416)
                return
            offset = int(start)
        with self.lock:
            self.streams[self.path] += 1
            attempt = self.streams[self.path]
        print(f'path={self.path} attempt={attempt} range={offset}', flush=True)
        backup_headers_ok = (self.headers.get('User-Agent') == 'MeloSnow QA backup' and
                             self.headers.get('Referer') == f'http://127.0.0.1:{self.server.server_port}/fixture')
        if self.path.startswith('/expired-') or (self.path == '/backup.wav' and not backup_headers_ok):
            self.send_error(410)
            return
        partial = self.headers.get('Range') is not None
        self.send_response(206 if partial else 200)
        self.send_header('Content-Type', 'audio/wav')
        self.send_header('Accept-Ranges', 'bytes')
        self.send_header('Content-Length', str(len(audio) - offset))
        if partial:
            self.send_header('Content-Range', f'bytes {offset}-{len(audio) - 1}/{len(audio)}')
        self.end_headers()
        try:
            if self.path == '/stall.wav' and attempt == 1:
                cutoff = 44 + 4 * RATE * 2
                self.wfile.write(audio[offset:cutoff])
                # Keep the TCP stream alive but starve the playback buffer long
                # enough to exercise the service watchdog rather than a socket timeout.
                for step in range(8):
                    time.sleep(4)
                    start = cutoff + step * 2
                    self.wfile.write(audio[start:start + 2])
                self.close_connection = True
            else:
                self.wfile.write(audio[offset:])
        except (BrokenPipeError, ConnectionResetError):
            pass


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, required=True)
    with ThreadingHTTPServer(('127.0.0.1', parser.parse_args().port), FixtureHandler) as server:
        server.serve_forever()

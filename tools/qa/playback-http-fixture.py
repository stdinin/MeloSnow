#!/usr/bin/env python3
"""Loopback HTTP Range source for the Android playback QA runner."""
import argparse
from array import array
from collections import Counter, defaultdict
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import math
import re
import struct
import sys
from threading import Event, Lock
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
    edge_requests = defaultdict(list)
    edge_gates = {}
    lock = Lock()

    def do_GET(self):
        edge = re.fullmatch(r'/edge/([a-f0-9]{12})/([a-z0-9.-]+)', self.path)
        scenario, route = edge.groups() if edge else (None, self.path)
        if scenario and route in {'events', 'release-drop', 'release-drop-resume', 'release-delayed'}:
            self.edge_control(scenario, route)
            return
        if scenario:
            allowed = {'drop.wav', 'gone-1.wav', 'gone-2.wav', 'backup-gone.wav', 'delayed.wav', 'next.wav'}
        else:
            allowed = {'/stall.wav', '/expired-1.wav', '/expired-2.wav', '/backup.wav', '/soak.wav'}
        if route not in allowed:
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
            if scenario:
                self.edge_requests[scenario].append((route, offset))
        print(f'path={self.path} attempt={attempt} range={offset}', flush=True)
        backup_headers_ok = (self.headers.get('User-Agent') == 'MeloSnow QA backup' and
                             self.headers.get('Referer') == f'http://127.0.0.1:{self.server.server_port}/fixture')
        try:
            if route == 'delayed.wav':
                # Keep the superseded request open until the Android test changes tracks.
                self.edge_gate(scenario, 'delayed').wait(25)
            if route == 'drop.wav' and attempt > 1:
                self.edge_gate(scenario, 'drop-resume').wait(25)
            expired = route.startswith('/expired-') or route in {'gone-1.wav', 'gone-2.wav', 'backup-gone.wav', 'delayed.wav'}
            if expired or (route == '/backup.wav' and not backup_headers_ok):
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
            if route == '/stall.wav' and attempt == 1:
                cutoff = 44 + 4 * RATE * 2
                self.wfile.write(audio[offset:cutoff])
                # Keep the TCP stream alive but starve the playback buffer long
                # enough to exercise the service watchdog rather than a socket timeout.
                for step in range(8):
                    time.sleep(4)
                    start = cutoff + step * 2
                    self.wfile.write(audio[start:start + 2])
                self.close_connection = True
            elif route == 'drop.wav' and attempt == 1:
                cutoff = 44 + 8 * RATE * 2
                self.wfile.write(audio[offset:cutoff])
                self.wfile.flush()
                self.edge_gate(scenario, 'drop').wait(25)
                # End a partial response immediately, with no trickle or explicit HTTP error.
                self.close_connection = True
            else:
                self.wfile.write(audio[offset:])
        except (BrokenPipeError, ConnectionResetError):
            pass

    def edge_gate(self, scenario, response):
        with self.lock:
            return self.edge_gates.setdefault((scenario, response), Event())

    def edge_control(self, scenario, route):
        payload = b''
        if route == 'events':
            with self.lock:
                payload = ''.join(f'{name}\t{offset}\n' for name, offset in self.edge_requests[scenario]).encode()
        else:
            self.edge_gate(scenario, route.removeprefix('release-')).set()
        self.send_response(200)
        self.send_header('Content-Type', 'text/plain; charset=utf-8')
        self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, required=True)
    with ThreadingHTTPServer(('127.0.0.1', parser.parse_args().port), FixtureHandler) as server:
        server.serve_forever()

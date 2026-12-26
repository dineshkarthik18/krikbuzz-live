"""Read-only telemetry for the existing Krikbuzz VM; JSON lines, no ball payloads."""
import base64
import hashlib
import json
import os
import shutil
import socket
import struct
import subprocess
import threading
import time
import urllib.request

output_lock = threading.Lock()
done = threading.Event()

def emit(sample):
    with output_lock:
        print(json.dumps(sample), flush=True)

def run(args):
    return subprocess.check_output(args, text=True, timeout=12).strip()

def cpu():
    with open('/proc/stat') as stream:
        fields = [int(x) for x in stream.readline().split()[1:9]]
    return sum(fields), fields[3] + fields[4], fields[7]

def resources():
    first = cpu()
    memory = {}
    with open('/proc/meminfo') as stream:
        for line in stream:
            if line.startswith(('MemAvailable:', 'MemTotal:', 'SwapFree:', 'SwapTotal:')):
                name, count = line.split()[:2]
                memory[name[:-1]] = int(count) // 1024
    disk = shutil.disk_usage('/opt')
    db = int(run(['docker', 'exec', 'krikbuzz-db', 'sh', '-c',
        '''exec psql -XAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT pg_database_size(current_database())"''']))
    rows = run(['docker', 'stats', '--no-stream', '--format', '{{json .}}',
                'krikbuzz-app', 'krikbuzz-db', 'krikbuzz-edge'])
    containers = {
        r['Name']: {'mem_pct': float(r['MemPerc'].rstrip('%')), 'mem': r['MemUsage'],
                    'cpu_pct': float(r['CPUPerc'].rstrip('%'))}
        for r in map(json.loads, rows.splitlines())
    }
    end = cpu()
    span = end[0] - first[0]
    return {'t': time.time(), 'host_memory': memory,
            'host_cpu_pct': round(100 * (1 - (end[1] - first[1]) / span), 2),
            'host_steal_pct': round(100 * (end[2] - first[2]) / span, 2),
            'disk_total_mib': disk.total // 2**20, 'disk_free_mib': disk.free // 2**20,
            'db_bytes': db, 'containers': containers}

def read_exact(stream, size):
    data = stream.read(size)
    if len(data) != size:
        raise EOFError('Socket closed')
    return data

def listen_loopback():
    """Receive the same deliveries through one actual direct Spring WS connection."""
    try:
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with opener.open('http://127.0.0.1:8080/api/matches/demo/scoreboard', timeout=5) as response:
            cursor = int(json.load(response)['seq'])
        with socket.create_connection(('127.0.0.1', 8080), timeout=15) as sock:
            key = base64.b64encode(os.urandom(16)).decode()
            message = (
                f'GET /ws?matchId=demo&since={cursor} HTTP/1.1\r\n'
                'Host: 127.0.0.1:8080\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n'
                f'Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n'
            )
            sock.sendall(message.encode('ascii'))
            with sock.makefile('rb') as stream:
                if not stream.readline(1024).startswith(b'HTTP/1.1 101 '):
                    raise ValueError('No upgrade')
                headers = {}
                for _ in range(32):
                    line = stream.readline(4096)
                    if line == b'\r\n':
                        break
                    name, value = line.decode('ascii').split(':', 1)
                    headers[name.lower()] = value.strip()
                else:
                    raise ValueError('Too many handshake headers')
                magic = b'258EAFA5-E914-47DA-95CA-C5AB0DC85B11'
                expected = base64.b64encode(hashlib.sha1(key.encode() + magic).digest()).decode()
                if headers.get('sec-websocket-accept') != expected:
                    raise ValueError('Upgrade verification failed')
                while not done.is_set():
                    first, length = read_exact(stream, 2)
                    if first not in (0x81, 0x88, 0x89, 0x8A) or length & 0x80:
                        raise ValueError('Unsupported frame')
                    if length == 126:
                        length = struct.unpack('!H', read_exact(stream, 2))[0]
                    elif length == 127:
                        length = struct.unpack('!Q', read_exact(stream, 8))[0]
                    if length > 65536:
                        raise ValueError('Unexpected frame size')
                    body = read_exact(stream, length)
                    at = time.time_ns() // 1_000_000
                    if first == 0x88:
                        raise EOFError('Server closed witness')
                    if first == 0x89:
                        mask = os.urandom(4)
                        sock.sendall(bytes([0x8A, 0x80 | length]) + mask +
                            bytes(b ^ mask[i % 4] for i, b in enumerate(body)))
                    if first != 0x81:
                        continue
                    frame = json.loads(body)
                    if frame.get('type') != 'ball':
                        continue
                    if frame['seq'] != cursor + 1:
                        raise ValueError('Witness sequence gap')
                    cursor = frame['seq']
                    commit = frame.get('commitObservedAtMs')
                    if isinstance(commit, int):
                        emit({'witness': {'seq': cursor, 'commit': commit, 'receipt': at, 'latencyMs': at - commit}})
    except Exception as error:
        emit({'witnessError': type(error).__name__})

threading.Thread(target=listen_loopback, daemon=True).start()
start = time.monotonic()
try:
    for i in range(45):
        try:
            emit(resources())
        except Exception as error:
            emit({'error': type(error).__name__, 't': time.time()})
            break
        time.sleep(max(0, start + 30 * (i + 1) - time.monotonic()))
finally:
    done.set()

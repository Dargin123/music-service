"""Inspect the application filesystem; write a private, atomic monitoring snapshot."""
import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import shutil
import tempfile

GIB = 1024**3


def check(path, *, warning_gib=30, critical_gib=10, warning_percent=10, critical_percent=5):
    if not 0 <= critical_gib < warning_gib or not 0 <= critical_percent < warning_percent <= 100:
        raise ValueError('Critical thresholds must be lower than warning thresholds')
    usage = shutil.disk_usage(path)
    percent = usage.free / usage.total * 100
    inodes = None
    if hasattr(os, 'statvfs'):
        stats = os.statvfs(path)
        if stats.f_files:
            inodes = {'total': stats.f_files, 'free': stats.f_favail,
                      'free_percent': stats.f_favail / stats.f_files * 100}
    status = 'ok'
    if usage.free < warning_gib * GIB or percent < warning_percent or (inodes and inodes['free_percent'] < 5):
        status = 'warning'
    if usage.free < critical_gib * GIB or percent < critical_percent or (inodes and inodes['free_percent'] < 1):
        status = 'critical'
    return {'version': 1, 'checked_at': datetime.now(timezone.utc).isoformat(), 'status': status,
            'total_bytes': usage.total, 'used_bytes': usage.used, 'free_bytes': usage.free,
            'free_percent': round(percent, 2), 'inodes': inodes,
            'thresholds': {'warning_gib': warning_gib, 'critical_gib': critical_gib,
                           'warning_percent': warning_percent, 'critical_percent': critical_percent}}


def write_snapshot(target, data):
    target = Path(target)
    target.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode='w', encoding='utf-8', dir=target.parent, prefix='.disk-', delete=False) as stream:
            temporary = Path(stream.name)
            json.dump(data, stream)
            stream.flush()
            os.fsync(stream.fileno())
        os.chmod(temporary, 0o600)
        os.replace(temporary, target)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def main():
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--path', type=Path, default=root)
    parser.add_argument('--state', type=Path, default=root/'server-files/disk-status.json')
    parser.add_argument('--warning-gib', type=float, default=30)
    parser.add_argument('--critical-gib', type=float, default=10)
    parser.add_argument('--warning-percent', type=float, default=10)
    parser.add_argument('--critical-percent', type=float, default=5)
    args = parser.parse_args()
    result = check(args.path, warning_gib=args.warning_gib, critical_gib=args.critical_gib,
                   warning_percent=args.warning_percent, critical_percent=args.critical_percent)
    write_snapshot(args.state, result)
    priority = {'ok': 6, 'warning': 4, 'critical': 2}[result['status']]
    print(f'<{priority}>Disk status={result["status"]}; available={result["free_bytes"]/GIB:.1f} GiB '
          f'({result["free_percent"]:.1f}%); snapshot saved.', flush=True)


if __name__ == '__main__':
    main()

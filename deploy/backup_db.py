"""Consistent SQLite backup before a migration; no media files are copied."""
import sqlite3
import sys
from contextlib import closing
from pathlib import Path

root = Path(__file__).resolve().parent.parent
name = sys.argv[1]
if Path(name).name != name or not name.endswith(".sqlite3"):
    raise SystemExit("Expected a .sqlite3 filename without directories")
folder = root / "server-files"
folder.mkdir(mode=0o700, exist_ok=True)
folder.chmod(0o700)
target = folder / name
with target.open("xb"):
    pass
target.chmod(0o600)
with closing(sqlite3.connect(root / "db.sqlite3")) as source, closing(sqlite3.connect(target)) as destination:
    source.backup(destination)
print("Database backup saved:", target.name)

"""
Run a .sql file that uses DELIMITER (as MySQL Workbench does) against the timelineofwealth database.

    python apply_sql.py 01_procedures.sql                # live database from DataBaseAccess/db_config.ini
    python apply_sql.py 01_procedures.sql --schema X     # another schema on the same server (for testing)

Stops at the first error and says which statement failed.
"""
import argparse
import re
import sys
from pathlib import Path

sys.path.insert(0, r"C:\MyDocuments\03Business\02workspace\JupyterProjects\DataBaseAccess")
import db_config  # noqa: E402


def statements(text):
    """Split SQL text into statements, honouring DELIMITER lines."""
    delim, buf = ";", []
    for line in text.replace("\r\n", "\n").split("\n"):
        m = re.match(r"^\s*DELIMITER\s+(\S+)\s*$", line, re.I)
        if m:
            if "".join(buf).strip():
                yield "\n".join(buf).strip()
            delim, buf = m.group(1), []
            continue
        buf.append(line)
        joined = "\n".join(buf)
        if joined.rstrip().endswith(delim):
            stmt = joined.rstrip()[: -len(delim)].strip()
            if stmt:
                yield stmt
            buf = []
    if "\n".join(buf).strip():
        yield "\n".join(buf).strip()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("files", nargs="+")
    ap.add_argument("--schema")
    a = ap.parse_args()
    conn = db_config.get_connection(autocommit=True)
    with conn.cursor() as cur:
        if a.schema:
            cur.execute(f"USE `{a.schema}`")
        cur.execute("SELECT DATABASE()")
        print("Database:", cur.fetchone()[0])
        for f in a.files:
            n = 0
            for stmt in statements(Path(f).read_text(encoding="utf-8")):
                # skip pure comment chunks
                if not re.sub(r"(--[^\n]*|/\*.*?\*/)", "", stmt, flags=re.S).strip():
                    continue
                try:
                    cur.execute(stmt)
                    while cur.nextset():
                        pass
                except Exception as e:
                    print(f"\n*** FAILED in {f}, statement {n + 1}:\n{stmt[:300]}\n\n{e}")
                    sys.exit(1)
                n += 1
            print(f"{f}: {n} statements OK")
    conn.close()


if __name__ == "__main__":
    main()

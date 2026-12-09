"""
Compare the stored procedures in the database with the files in this folder (one file per procedure).

    python check_procs_in_sync.py

For each procedure prints SAME, DIFFERENT (with the differing lines), ONLY IN DB or ONLY IN FILES.
Comments, blank lines, spacing, letter case, DEFINER, backticks and DELIMITER lines are ignored.
Exit code 1 if anything differs, so it can be used from a bat.
Database login: C:\\MyDocuments\\03Business\\02workspace\\JupyterProjects\\DataBaseAccess\\db_config.ini
"""
import difflib
import re
import sys
from pathlib import Path

sys.path.insert(0, r"C:\MyDocuments\03Business\02workspace\JupyterProjects\DataBaseAccess")
import db_config  # noqa: E402

HERE = Path(__file__).resolve().parent
HEADER = re.compile(r"CREATE\s+(?:DEFINER=\S+\s+)?PROCEDURE\s+(\w+)", re.I)


def body(text):
    """Procedure text from its name onwards, without DROP/DELIMITER lines and $$ markers."""
    t = text.replace("\r", "").replace("`", "")
    m = HEADER.search(t)
    t = t[m.start(1):]
    t = re.sub(r"(?im)^\s*(DELIMITER|DROP PROCEDURE).*$", "", t)
    return t.replace("$$", "")


def lines(text):
    t = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    t = re.sub(r"--[^\n]*", "", t)
    out = [re.sub(r"\s+", " ", ln).strip().lower() for ln in t.split("\n")]
    return [ln for ln in out if ln and ln not in ("end", "end;")]


def main():
    files = {p.stem: p.read_text(encoding="utf-8") for p in HERE.glob("*.sql") if p.name != "all_procedures.sql"}
    conn = db_config.get_connection(autocommit=True)
    with conn.cursor() as cur:
        cur.execute("SELECT DATABASE()")
        print("Database:", cur.fetchone()[0])
        cur.execute("SELECT routine_name FROM information_schema.routines "
                    "WHERE routine_schema = DATABASE() AND routine_type = 'PROCEDURE' ORDER BY routine_name")
        db = {}
        for (name,) in cur.fetchall():
            cur.execute(f"SHOW CREATE PROCEDURE `{name}`")
            db[name] = cur.fetchone()[2] or ""
    conn.close()

    bad = 0
    for name in sorted(set(db) | set(files)):
        if name not in files:
            print(f"ONLY IN DB     {name}")
            bad += 1
        elif name not in db:
            print(f"ONLY IN FILES  {name}")
            bad += 1
        else:
            a, b = lines(body(db[name])), lines(body(files[name]))
            if a == b:
                print(f"SAME           {name}")
            else:
                bad += 1
                print(f"DIFFERENT      {name}")
                diff = [d for d in difflib.unified_diff(a, b, "database", "file", n=0, lineterm="")
                        if not d.startswith("@@")]
                for d in diff[:40]:
                    print("    " + d)
                if len(diff) > 40:
                    print(f"    ... {len(diff) - 40} more lines")
    print("\nAll procedures match the files." if not bad else f"\n{bad} procedure(s) do not match.")
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()

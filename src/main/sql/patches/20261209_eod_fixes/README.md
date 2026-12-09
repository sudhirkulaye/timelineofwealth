# EOD fixes 20261209

Apply to any laptop whose MySQL `timelineofwealth` database should run the new EOD (this laptop and the Redmi
laptop). Takes a minute. Do not run it while an EOD is running.

## What changes

| Where | Change |
|---|---|
| `ap_process_stock_returns` | Stock returns follow ticker changes. Price history is joined across every NSE symbol of the company (ticker, `stock_universe.nse_code` / `ticker` / `ticker_old`, and the same ISIN in `nse_price_history`). NSE or BSE is chosen by which has the later price. No price for a period = NULL (site shows "-"), not 0%. Last price older than 7 days = returns NULL. About 50 s. |
| `ap_process_eod` | Whole EOD is one transaction. Any MySQL error rolls it all back (site keeps the previous EOD), writes `ap_process_eod: FAILED in <step>: <error>` to `log_table` and returns the error. A lock stops two EODs running at once (bat window + admin page). |
| 7 EOD sub-procedures | Their own `COMMIT` removed (`ap_process_eod` commits once); each sets `@eod_step` so a failure names the step. Nothing else changed in them. |
| other procedures | Same text as the database already had (the repo files were behind). |
| `run_eod_procs.py`, `eod_common.py`, `2_RunEODProcs.bat` | On failure: says the run was rolled back, keeps `log_table`, exit code 1, bat prints EOD FAILED. On success: also lists Screener stocks with no current price (ticker change to map, suspended, delisted). |
| site jar | Admin EOD page shows the real MySQL error instead of a 500 page; NSE bhav upload also loads REITs (RR) and InvITs (IV); stock list shows "-" for missing returns; ResultTracker.xlsx gets an empty cell for a missing value (it got the number 3). |

## Steps on the Redmi laptop

1. Get the files: the repo (with this folder), `JupyterProjects\EODProcess\` (python), and
   `03DailyData\2_RunEODProcs.bat`. They all sit under `C:\MyDocuments\03Business`, so the usual 03Business copy
   brings them.
2. Double-click `apply_patch.bat` in this folder and answer `y`. It runs `01_all_procedures.sql` (drops and
   re-creates all 16 procedures), then `check_procs_in_sync.py`, which must end with
   `All procedures match the files.`
   Or, in MySQL Workbench: open `REDMI_run_in_workbench.sql`, run it all (lightning icon, nothing selected) and
   check the last result grid: 16 rows, all `OK`. It is the same procedures plus that check.
3. Site: stop the site, copy the new `wealthmanagement-0.0.1-SNAPSHOT.jar` (built from this branch:
   `mvnw package -DskipTests`, file in `target\`) to `C:\MyDocuments\03Business\ShareFolder\`, start the site.
   The EOD procedures work with the old jar too; the jar only adds the admin-page message, REIT/InvIT upload and "-".
4. Run the daily programs as usual (`1_UploadDailyData.bat`, `2_RunEODProcs.bat`, `3_ProcessIndexData.bat`).

Optional, when the site is quiet: `python apply_sql.py 02_optional_myisam_to_innodb.sql` converts the 8 MyISAM
tables the EOD writes to InnoDB, so a failed EOD rolls those back too (see the comments in the file).

## Undo

The previous procedure text is in git (`git show b3e9a4a:src/main/sql/procedures/<name>.sql`, run it in Workbench).

## Tested on 2026-12-09 (main laptop, against live data, nothing left behind)

- All 16 procedures compile on MySQL 5.7.24.
- New stock returns run on a copy of `stock_price_movement`: 52 s, no error. Ordinary stocks give exactly the old
  values; renamed tickers now get full returns (HEG/HEGAM, BAJAJNIV, ICICILIFE, LTM, ABREL, ACUTAAS, GVT&D, GEPIL via
  BSE); delisted / suspended stocks (PEL, JBCHEPHARM, DHFL ...) show "-" instead of a stale 1D move and 0%.
- Transaction test: a forced error after the stock returns step rolled back all 52 s of changes, wrote the FAILED
  line and released the lock; a second session holding the lock was refused; a clean run committed.

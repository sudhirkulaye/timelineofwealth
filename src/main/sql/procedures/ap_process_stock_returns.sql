DROP PROCEDURE IF EXISTS ap_process_stock_returns;
DELIMITER $$
CREATE PROCEDURE ap_process_stock_returns()
BEGIN
  /*
   Price returns for every ticker in stock_price_movement (tickers come from the Screener file, daily_data_s.name).

   20261209 changes:
   - A ticker's price series is no longer just nse_price_history rows WHERE nse_ticker = ticker. It joins every NSE
     symbol that belongs to the same company: the ticker itself, stock_universe.nse_code / ticker / ticker_old, and
     any other NSE symbol with the same ISIN (nse_price_history.isin_code, filled since 2024-07). So a ticker change
     (HEG -> HEGAM, MAHSCOOTER -> BAJAJNIV) no longer resets the returns to 0. On a date two symbols both have, the
     symbol that traded last wins. A symbol whose ISIN is a different company's is never joined (reused tickers).
   - NSE or BSE is chosen by which has the later price, not by whether nse_code = ticker.
   - "No price for that period" is NULL, not 0, so the site shows "-" instead of 0%.
   - If the last price is more than 7 days older than date_today (suspended, delisted, renamed and not mapped),
     CMP is the last price and all returns are NULL.
   - No COMMIT here: ap_process_eod commits once at the end.
   Window rules are the same as before: 1W = last close in (today-14d, today-7d], ... , 10Y = last close <= today-10y;
   2Y/3Y/5Y/10Y are annualised.
  */

  DECLARE var_finished INT DEFAULT 0;
  DECLARE var_ticker, var_su_ticker, var_su_nse, var_su_old, var_su_bse VARCHAR(30);
  DECLARE var_su_isin, var_isin VARCHAR(20);
  DECLARE var_nse_last, var_bse_last, var_date_today, var_date_price_today, var_date_current_year_start,
          var_date_1_w_before, var_date_2_w_before, var_date_1_mt_before, var_date_2_mt_before, var_date_3_mt_before,
          var_date_6_mt_before, var_date_9_mt_before, var_date_1_yr_before, var_date_2_yr_before, var_date_3_yr_before,
          var_date_5_yr_before, var_date_10_yr_before DATE;
  DECLARE var_price_today, var_p_1d, var_p_1w, var_p_2w, var_p_1m, var_p_2m, var_p_3m, var_p_6m, var_p_9m,
          var_p_1y, var_p_2y, var_p_3y, var_p_5y, var_p_10y, var_p_ytd, var_52w_min, var_52w_max,
          var_1w_min, var_1w_max, var_2w_min, var_2w_max, var_1m_min, var_1m_max, var_2m_min, var_2m_max,
          var_3m_min, var_3m_max, var_6m_min, var_6m_max DECIMAL(20,3);

  DECLARE stock_price_movement_cursor CURSOR FOR
    SELECT ticker
    FROM   stock_price_movement
    ORDER BY ticker;

  DECLARE CONTINUE HANDLER
  FOR NOT FOUND
    SET var_finished = 1;

  SET SQL_SAFE_UPDATES = 0;
  SET @eod_step = 'ap_process_stock_returns';

  INSERT INTO log_table
  VALUES      (now(), 'ap_process_stock_returns: Begin');

  SET var_date_today = (SELECT date_today FROM setup_dates LIMIT 1);

  INSERT INTO stock_price_movement (ticker)
  (SELECT name FROM daily_data_s a WHERE date = var_date_today AND
   name NOT IN (SELECT ticker FROM stock_price_movement));

  UPDATE stock_price_movement
  SET CMP = 0, 52w_min = 0, 52w_max = 0, up_52w_min = NULL, down_52w_max = NULL,
      return_1D = NULL, return_1W = NULL, return_2W = NULL, return_1M = NULL, return_2M = NULL,
      return_3M = NULL, return_6M = NULL, return_9M = NULL, return_1Y = NULL, return_2Y = NULL,
      return_3Y = NULL, return_5Y = NULL, return_10Y = NULL, return_YTD = NULL,
      1w_min = 0, 1w_max = 0, 2w_min = 0, 2w_max = 0, 1m_min = 0, 1m_max = 0,
      2m_min = 0, 2m_max = 0, 3m_min = 0, 3m_max = 0, 6m_min = 0, 6m_max = 0;

  SET var_date_1_w_before = date_sub(var_date_today, INTERVAL 7 DAY);
  SET var_date_2_w_before = date_sub(var_date_today, INTERVAL 14 DAY);
  SET var_date_1_mt_before = date_sub(var_date_today, INTERVAL 1 MONTH);
  SET var_date_2_mt_before = date_sub(var_date_today, INTERVAL 2 MONTH);
  SET var_date_3_mt_before = date_sub(var_date_today, INTERVAL 3 MONTH);
  SET var_date_6_mt_before = date_sub(var_date_today, INTERVAL 6 MONTH);
  SET var_date_9_mt_before = date_sub(var_date_today, INTERVAL 9 MONTH);
  SET var_date_1_yr_before = date_sub(var_date_today, INTERVAL 12 MONTH);
  SET var_date_2_yr_before = date_sub(var_date_today, INTERVAL 24 MONTH);
  SET var_date_3_yr_before = date_sub(var_date_today, INTERVAL 36 MONTH);
  SET var_date_5_yr_before = date_sub(var_date_today, INTERVAL 60 MONTH);
  SET var_date_10_yr_before = date_sub(var_date_today, INTERVAL 120 MONTH);
  SET var_date_current_year_start = Makedate(Year(var_date_today), 1);

  -- Every NSE symbol with its first / last date and the ISIN on its last date (index-only scan, a few seconds)
  DROP TEMPORARY TABLE IF EXISTS tmp_spm_symbol;
  CREATE TEMPORARY TABLE tmp_spm_symbol (
    sym        VARCHAR(30) COLLATE utf8_unicode_ci NOT NULL,
    first_date DATE,
    last_date  DATE,
    isin       VARCHAR(20) COLLATE utf8_unicode_ci DEFAULT '',
    PRIMARY KEY (sym),
    KEY (isin)
  ) ENGINE = MEMORY DEFAULT CHARSET = utf8 COLLATE = utf8_unicode_ci;

  INSERT INTO tmp_spm_symbol (sym, first_date, last_date, isin)
  SELECT s.nse_ticker, s.d0, s.d1, IFNULL(n.isin_code, '')
  FROM   (SELECT nse_ticker, MIN(date) d0, MAX(date) d1
          FROM   nse_price_history
          WHERE  date <= var_date_today
          GROUP BY nse_ticker) s
         JOIN nse_price_history n ON n.nse_ticker = s.nse_ticker AND n.date = s.d1;

  DROP TEMPORARY TABLE IF EXISTS tmp_spm_cand;
  CREATE TEMPORARY TABLE tmp_spm_cand (
    sym       VARCHAR(30) COLLATE utf8_unicode_ci NOT NULL,
    PRIMARY KEY (sym)
  ) ENGINE = MEMORY DEFAULT CHARSET = utf8 COLLATE = utf8_unicode_ci;

  DROP TEMPORARY TABLE IF EXISTS tmp_spm_price;
  CREATE TEMPORARY TABLE tmp_spm_price (
    date        DATE NOT NULL,
    close_price DECIMAL(20,3),
    PRIMARY KEY (date)
  ) ENGINE = MEMORY;

  OPEN stock_price_movement_cursor;
  SET var_finished = 0;

 FETCH_DATA:
  LOOP
    FETCH stock_price_movement_cursor INTO var_ticker;

    IF var_finished = 1
    THEN
      LEAVE fetch_data;
    END IF;

    -- stock_universe row: by ticker, else by nse_code (aggregates always return one row, so no NOT FOUND)
    SELECT MAX(ticker), MAX(nse_code), MAX(ticker_old), MAX(bse_code), MAX(isin_code)
    INTO   var_su_ticker, var_su_nse, var_su_old, var_su_bse, var_su_isin
    FROM   stock_universe
    WHERE  ticker = var_ticker;

    IF (var_su_ticker IS NULL) THEN
      SELECT MAX(ticker), MAX(nse_code), MAX(ticker_old), MAX(bse_code), MAX(isin_code)
      INTO   var_su_ticker, var_su_nse, var_su_old, var_su_bse, var_su_isin
      FROM   stock_universe
      WHERE  nse_code = var_ticker;
    END IF;

    -- NSE symbols for this company
    DELETE FROM tmp_spm_cand;
    INSERT IGNORE INTO tmp_spm_cand (sym)
    SELECT sym FROM tmp_spm_symbol
    WHERE  sym IN (var_ticker, IFNULL(var_su_ticker, ''), IFNULL(var_su_nse, ''), IFNULL(var_su_old, ''));

    -- The company's ISIN: stock_universe's if NSE knows it, else the ISIN of the symbol that traded last
    SET var_isin = NULL;
    IF (IFNULL(var_su_isin, '') <> '') THEN
      SET var_isin = (SELECT MAX(isin) FROM tmp_spm_symbol WHERE isin = var_su_isin);
    END IF;
    IF (var_isin IS NULL) THEN
      SET var_isin = (SELECT s.isin
                      FROM   tmp_spm_cand c JOIN tmp_spm_symbol s ON s.sym = c.sym
                      WHERE  s.isin <> ''
                      ORDER BY s.last_date DESC
                      LIMIT 1);
    END IF;

    IF (IFNULL(var_isin, '') <> '') THEN
      -- add the company's other symbols (ticker changes), drop symbols that belong to another company
      INSERT IGNORE INTO tmp_spm_cand (sym)
      SELECT sym FROM tmp_spm_symbol WHERE isin = var_isin;

      DELETE c FROM tmp_spm_cand c JOIN tmp_spm_symbol s ON s.sym = c.sym
      WHERE  s.isin <> '' AND s.isin <> var_isin;
    END IF;

    SET var_nse_last = (SELECT MAX(s.last_date) FROM tmp_spm_cand c JOIN tmp_spm_symbol s ON s.sym = c.sym);
    SET var_bse_last = (SELECT MAX(date) FROM bse_price_history
                        WHERE  bse_ticker IN (var_ticker, IFNULL(var_su_bse, '')) AND date <= var_date_today);

    DELETE FROM tmp_spm_price;
    IF (var_nse_last IS NOT NULL AND (var_bse_last IS NULL OR var_nse_last >= var_bse_last)) THEN
      -- rows are inserted newest symbol first, so on a shared date the symbol that traded last wins
      INSERT IGNORE INTO tmp_spm_price (date, close_price)
      SELECT n.date, n.close_price
      FROM   tmp_spm_cand c
             JOIN tmp_spm_symbol s ON s.sym = c.sym
             JOIN nse_price_history n ON n.nse_ticker = c.sym
      WHERE  n.date <= var_date_today AND n.close_price > 0
      ORDER BY s.last_date DESC, n.date;
    ELSEIF (var_bse_last IS NOT NULL) THEN
      INSERT IGNORE INTO tmp_spm_price (date, close_price)
      SELECT date, close_price
      FROM   bse_price_history
      WHERE  bse_ticker IN (var_ticker, IFNULL(var_su_bse, '')) AND date <= var_date_today AND close_price > 0
      ORDER BY (bse_ticker = var_ticker) DESC, date;
    END IF;

    SET var_date_price_today = (SELECT MAX(date) FROM tmp_spm_price);

    IF (var_date_price_today IS NOT NULL) THEN
      SET var_price_today = (SELECT close_price FROM tmp_spm_price WHERE date = var_date_price_today);

      IF (var_date_price_today < date_sub(var_date_today, INTERVAL 7 DAY)) THEN
        -- stale price: show the last price, no returns
        UPDATE stock_price_movement SET CMP = var_price_today WHERE ticker = var_ticker;
      ELSE
        SET var_p_1d  = (SELECT close_price FROM tmp_spm_price WHERE date < var_date_price_today ORDER BY date DESC LIMIT 1);
        SET var_p_1w  = (SELECT close_price FROM tmp_spm_price WHERE date <= var_date_1_w_before  AND date > var_date_2_w_before  ORDER BY date DESC LIMIT 1);
        SET var_p_2w  = (SELECT close_price FROM tmp_spm_price WHERE date <= var_date_2_w_before  AND date > var_date_1_mt_before ORDER BY date DESC LIMIT 1);
        SET var_p_1m  = (SELECT close_price FROM tmp_spm_price WHERE date <= var_date_1_mt_before AND date > var_date_2_mt_before ORDER BY date DESC LIMIT 1);
        SET var_p_2m  = (SELECT close_price FROM tmp_spm_price WHERE date <= var_date_2_mt_before AND date > var_date_3_mt_before ORDER BY date DESC LIMIT 1);
        SET var_p_3m  = (SELECT close_price FROM tmp_spm_price WHERE date <= var_date_3_mt_before AND date > var_date_6_mt_before ORDER BY date DESC LIMIT 1);
        SET var_p_6m  = (SELECT close_price FROM tmp_spm_price WHERE date <= var_date_6_mt_before AND date > var_date_9_mt_before ORDER BY date DESC LIMIT 1);
        SET var_p_9m  = (SELECT close_price FROM tmp_spm_price WHERE date <= var_date_9_mt_before AND date > var_date_1_yr_before ORDER BY date DESC LIMIT 1);
        SET var_p_1y  = (SELECT close_price FROM tmp_spm_price WHERE date <= var_date_1_yr_before AND date > var_date_2_yr_before ORDER BY date DESC LIMIT 1);
        SET var_p_2y  = (SELECT close_price FROM tmp_spm_price WHERE date <= var_date_2_yr_before AND date > var_date_3_yr_before ORDER BY date DESC LIMIT 1);
        SET var_p_3y  = (SELECT close_price FROM tmp_spm_price WHERE date <= var_date_3_yr_before AND date > var_date_5_yr_before ORDER BY date DESC LIMIT 1);
        SET var_p_5y  = (SELECT close_price FROM tmp_spm_price WHERE date <= var_date_5_yr_before AND date > var_date_10_yr_before ORDER BY date DESC LIMIT 1);
        SET var_p_10y = (SELECT close_price FROM tmp_spm_price WHERE date <= var_date_10_yr_before ORDER BY date DESC LIMIT 1);
        SET var_p_ytd = (SELECT close_price FROM tmp_spm_price WHERE date <  var_date_current_year_start ORDER BY date DESC LIMIT 1);

        SET var_52w_min = (SELECT MIN(close_price) FROM tmp_spm_price WHERE date > var_date_1_yr_before);
        SET var_52w_max = (SELECT MAX(close_price) FROM tmp_spm_price WHERE date > var_date_1_yr_before);
        SET var_1w_min  = (SELECT MIN(close_price) FROM tmp_spm_price WHERE date BETWEEN var_date_1_w_before  AND var_date_today);
        SET var_1w_max  = (SELECT MAX(close_price) FROM tmp_spm_price WHERE date BETWEEN var_date_1_w_before  AND var_date_today);
        SET var_2w_min  = (SELECT MIN(close_price) FROM tmp_spm_price WHERE date BETWEEN var_date_2_w_before  AND var_date_today);
        SET var_2w_max  = (SELECT MAX(close_price) FROM tmp_spm_price WHERE date BETWEEN var_date_2_w_before  AND var_date_today);
        SET var_1m_min  = (SELECT MIN(close_price) FROM tmp_spm_price WHERE date BETWEEN var_date_1_mt_before AND var_date_today);
        SET var_1m_max  = (SELECT MAX(close_price) FROM tmp_spm_price WHERE date BETWEEN var_date_1_mt_before AND var_date_today);
        SET var_2m_min  = (SELECT MIN(close_price) FROM tmp_spm_price WHERE date BETWEEN var_date_2_mt_before AND var_date_today);
        SET var_2m_max  = (SELECT MAX(close_price) FROM tmp_spm_price WHERE date BETWEEN var_date_2_mt_before AND var_date_today);
        SET var_3m_min  = (SELECT MIN(close_price) FROM tmp_spm_price WHERE date BETWEEN var_date_3_mt_before AND var_date_today);
        SET var_3m_max  = (SELECT MAX(close_price) FROM tmp_spm_price WHERE date BETWEEN var_date_3_mt_before AND var_date_today);
        SET var_6m_min  = (SELECT MIN(close_price) FROM tmp_spm_price WHERE date BETWEEN var_date_6_mt_before AND var_date_today);
        SET var_6m_max  = (SELECT MAX(close_price) FROM tmp_spm_price WHERE date BETWEEN var_date_6_mt_before AND var_date_today);

        UPDATE stock_price_movement
        SET    CMP        = var_price_today,
               return_1D  = ((var_price_today / var_p_1d)  - 1) * 100,
               return_1W  = ((var_price_today / var_p_1w)  - 1) * 100,
               return_2W  = ((var_price_today / var_p_2w)  - 1) * 100,
               return_1M  = ((var_price_today / var_p_1m)  - 1) * 100,
               return_2M  = ((var_price_today / var_p_2m)  - 1) * 100,
               return_3M  = ((var_price_today / var_p_3m)  - 1) * 100,
               return_6M  = ((var_price_today / var_p_6m)  - 1) * 100,
               return_9M  = ((var_price_today / var_p_9m)  - 1) * 100,
               return_1Y  = ((var_price_today / var_p_1y)  - 1) * 100,
               return_2Y  = (pow(var_price_today / var_p_2y, 0.5)    - 1) * 100,
               return_3Y  = (pow(var_price_today / var_p_3y, (1/3))  - 1) * 100,
               return_5Y  = (pow(var_price_today / var_p_5y, 0.2)    - 1) * 100,
               return_10Y = (pow(var_price_today / var_p_10y, 0.1)   - 1) * 100,
               return_YTD = ((var_price_today / var_p_ytd) - 1) * 100,
               52w_min    = IFNULL(var_52w_min, 0),
               52w_max    = IFNULL(var_52w_max, 0),
               up_52w_min   = ((var_price_today / var_52w_min) - 1) * 100,
               down_52w_max = ((var_price_today / var_52w_max) - 1) * 100,
               1w_min = IFNULL(var_1w_min, 0), 1w_max = IFNULL(var_1w_max, 0),
               2w_min = IFNULL(var_2w_min, 0), 2w_max = IFNULL(var_2w_max, 0),
               1m_min = IFNULL(var_1m_min, 0), 1m_max = IFNULL(var_1m_max, 0),
               2m_min = IFNULL(var_2m_min, 0), 2m_max = IFNULL(var_2m_max, 0),
               3m_min = IFNULL(var_3m_min, 0), 3m_max = IFNULL(var_3m_max, 0),
               6m_min = IFNULL(var_6m_min, 0), 6m_max = IFNULL(var_6m_max, 0)
        WHERE  ticker = var_ticker;
      END IF;
    END IF;

    SET var_finished = 0;
  END LOOP fetch_data;

  CLOSE stock_price_movement_cursor;

  DROP TEMPORARY TABLE IF EXISTS tmp_spm_symbol;
  DROP TEMPORARY TABLE IF EXISTS tmp_spm_cand;
  DROP TEMPORARY TABLE IF EXISTS tmp_spm_price;

  DELETE FROM stock_price_movement_history WHERE date = var_date_today;
  INSERT INTO stock_price_movement_history (date, ticker, return_1D, return_1W, return_2W, return_1M)
  (SELECT var_date_today, ticker,  return_1D, return_1W, return_2W, return_1M FROM stock_price_movement);

  INSERT INTO log_table
  VALUES      (now(), 'ap_process_stock_returns: End');

END$$
DELIMITER ;

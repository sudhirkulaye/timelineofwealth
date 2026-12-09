-- OPTIONAL. Not run by apply_patch.bat; run it on its own when the site is quiet (not during EOD).
--
-- These tables are MyISAM, which ignores transactions. The EOD writes them, so when an EOD run fails and rolls
-- back, these keep the values written before the failure (only today's rows: each step deletes and re-inserts
-- them, so the next successful run makes them right again). As InnoDB they roll back with everything else.
--
-- Each ALTER copies the table; on this data it takes seconds to a minute or two. Take a backup first if unsure.
-- Check the engines afterwards:
--   SELECT table_name, engine FROM information_schema.tables WHERE table_schema = DATABASE() AND engine = 'MyISAM';

ALTER TABLE portfolio_value_history          ENGINE = InnoDB;
ALTER TABLE portfolio_historical_holdings    ENGINE = InnoDB;
ALTER TABLE portfolio_asset_allocation       ENGINE = InnoDB;
ALTER TABLE portfolio_returns_calculation_support ENGINE = InnoDB;
ALTER TABLE wealth_history                   ENGINE = InnoDB;
ALTER TABLE wealth_asset_allocation_history  ENGINE = InnoDB;
ALTER TABLE sip_process_log                  ENGINE = InnoDB;
ALTER TABLE sip_process_msg_log              ENGINE = InnoDB;

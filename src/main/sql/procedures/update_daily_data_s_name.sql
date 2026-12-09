DROP PROCEDURE IF EXISTS update_daily_data_s_name;
DELIMITER $$
CREATE PROCEDURE update_daily_data_s_name()
BEGIN
    DECLARE done INT DEFAULT FALSE;
    DECLARE var_ticker VARCHAR(255);
    DECLARE var_ticker4 VARCHAR(255);
    DECLARE cur CURSOR FOR SELECT ticker, ticker4 FROM stock_universe;
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = TRUE;

    OPEN cur;

    read_loop: LOOP
        FETCH cur INTO var_ticker, var_ticker4;
        IF done THEN
            LEAVE read_loop;
        END IF;

        UPDATE daily_data_s SET name = var_ticker WHERE name = var_ticker4;
    END LOOP;

    CLOSE cur;
END$$
DELIMITER ;

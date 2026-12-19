package com.timelineofwealth.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * Every PMS change made from the adviser pages goes through here, so both laptops' databases stay the same:
 * the statements run on this laptop's database in one transaction, and the identical SQL is saved as a file
 * that Sudhir runs in Workbench on the other laptop.
 *
 * Statements must carry explicit values (no now(), auto-increment or setup_dates lookups) and be safe to run
 * twice, so the file gives the same result wherever and however often it is run. If the file cannot be
 * written, the database change is rolled back too.
 */
@Service
public class PmsSqlScriptService {
    private final Logger logger = LoggerFactory.getLogger(PmsSqlScriptService.class);

    @PersistenceContext
    private EntityManager entityManager;

    private final String folder;

    public PmsSqlScriptService(
            @Value("${pms.sqlscripts.folder:C:\\MyDocuments\\03Business\\06ClientData\\PMS\\SqlScripts}") String folder) {
        this.folder = folder;
    }

    /**
     * Runs the statements here and saves them to a file.
     * @param fileTag    short name for the file, e.g. "close_client_1063_H0822"
     * @param heading    one line saying what the script does, written as a comment at the top
     * @param statements complete SQL statements without the trailing semicolon
     * @return the full path of the saved file
     */
    @Transactional
    public String applyAndSave(String fileTag, String heading, List<String> statements) {
        return applyAndSave(fileTag, heading, statements, java.util.Collections.emptyList());
    }

    /**
     * Same, plus SELECT checks written after COMMIT in the file only (not run here), e.g. to show on the other
     * laptop that an id the INSERT IGNORE used was free there.
     */
    @Transactional
    public String applyAndSave(String fileTag, String heading, List<String> statements, List<String> fileChecks) {
        for (String sql : statements) {
            int rows = entityManager.createNativeQuery(sql).executeUpdate();
            logger.info("PMS SQL ({} rows): {}", rows, sql);
        }
        return save(fileTag, heading, statements, fileChecks);
    }

    private String save(String fileTag, String heading, List<String> statements, List<String> fileChecks) {
        Date now = new Date();
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss").format(now);
        String safeTag = fileTag.replaceAll("[^A-Za-z0-9_-]", "_");
        Path file = Paths.get(folder, stamp + "_" + safeTag + ".sql");

        StringBuilder sb = new StringBuilder();
        sb.append("-- ").append(heading).append("\r\n");
        sb.append("-- Already applied on ").append(hostName()).append(" at ")
          .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(now))
          .append(". Run this file in Workbench on the other laptop. Safe to run more than once.\r\n");
        sb.append("USE timelineofwealth;\r\n");
        sb.append("START TRANSACTION;\r\n");
        for (String sql : statements) {
            sb.append(sql).append(";\r\n");
        }
        sb.append("COMMIT;\r\n");
        if (!fileChecks.isEmpty()) sb.append("-- Checks: each result should start with OK\r\n");
        for (String sql : fileChecks) {
            sb.append(sql).append(";\r\n");
        }

        try {
            Files.createDirectories(file.getParent());
            Files.write(file, sb.toString().getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
        } catch (IOException e) {
            // unchecked, so the @Transactional caller rolls the database change back
            throw new UncheckedIOException("Could not save the SQL file " + file + "; nothing was changed", e);
        }
        return file.toString();
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "this laptop";
        }
    }
}

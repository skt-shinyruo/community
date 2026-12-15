package com.nowcoder.community.testsupport;

import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * One shared MySQL image per test run. Every suite asks for its own schema, so
 * tables and fixtures never collide while the image starts only once.
 *
 * <p>With {@code testcontainers.reuse.enable=true} the container is reused
 * across Maven module JVM forks as well; without reuse it lives for the current
 * test JVM and is reaped by Ryuk on exit.</p>
 */
public final class SharedMySqlContainer {

    private static final String IMAGE = "mysql:8.0";
    private static final String DEFAULT_SCHEMA = "community_test_support";
    private static final String APP_USERNAME = "community_test";
    private static final String PASSWORD = "communitytestpass";
    private static final String ROOT_USERNAME = "root";
    private static final Pattern SAFE_SCHEMA = Pattern.compile("^[a-z][a-z0-9_]{0,63}$");
    private static final Set<String> BUSINESS_SCHEMAS = Set.of("community", "community_oss", "im_core");

    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse(IMAGE))
            .withDatabaseName(DEFAULT_SCHEMA)
            .withUsername(APP_USERNAME)
            .withPassword(PASSWORD)
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_unicode_ci")
            .withReuse(true);

    private static final Map<String, Database> DATABASES = new ConcurrentHashMap<>();

    static {
        MYSQL.start();
    }

    private SharedMySqlContainer() {
    }

    public static Database schema(String schema) {
        if (schema == null || !SAFE_SCHEMA.matcher(schema).matches()) {
            throw new IllegalArgumentException("unsafe MySQL test schema name: " + schema);
        }
        return DATABASES.computeIfAbsent(schema, SharedMySqlContainer::createDatabase);
    }

    private static Database createDatabase(String schema) {
        List<String> schemasToReset = BUSINESS_SCHEMAS.contains(schema)
                ? BUSINESS_SCHEMAS.stream().sorted().toList()
                : List.of(schema);
        try (Connection root = rootConnection(); Statement statement = root.createStatement()) {
            for (String database : schemasToReset) {
                statement.execute("drop database if exists `" + database + "`");
            }
            statement.execute("create database `" + schema + "` character set utf8mb4 collate utf8mb4_unicode_ci");
            statement.execute("grant all privileges on `" + schema + "`.* to '" + APP_USERNAME + "'@'%'");
        } catch (SQLException exception) {
            throw new IllegalStateException("failed to prepare shared MySQL schema " + schema, exception);
        }
        String jdbcUrl = MYSQL.getJdbcUrl().replace("/" + DEFAULT_SCHEMA, "/" + schema);
        return new Database(schema, jdbcUrl, APP_USERNAME, PASSWORD, MYSQL.getJdbcUrl(), ROOT_USERNAME, PASSWORD);
    }

    private static Connection rootConnection() throws SQLException {
        return DriverManager.getConnection(MYSQL.getJdbcUrl(), ROOT_USERNAME, PASSWORD);
    }

    public record Database(
            String schema,
            String jdbcUrl,
            String username,
            String password,
            String rootJdbcUrl,
            String rootUsername,
            String rootPassword
    ) {
        public Connection rootConnection() throws SQLException {
            return DriverManager.getConnection(rootJdbcUrl, rootUsername, rootPassword);
        }
    }
}

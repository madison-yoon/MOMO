package com.momo.backend.migration;

import com.momo.backend.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in only: a disposable MySQL server, never the developer's DB or .env.
 * Run separately from H2 tests: see docs/DATABASE.md. No clean or Hibernate DDL.
 */
@EnabledIfEnvironmentVariable(named = "MOMO_FLYWAY_MYSQL_ISOLATED", matches = "true")
class FlywayMySqlIntegrationTest {
    private static final String URL = System.getenv("MOMO_FLYWAY_MYSQL_URL");
    private static final String PASSWORD = System.getenv("MOMO_FLYWAY_MYSQL_PASSWORD");

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = User.class)
    static class DatabaseApplication { }

    private String url(String suffix) throws Exception {
        if (URL == null || !URL.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/momo_stage4_[a-f0-9]{12}[?]useSSL=false&allowPublicKeyRetrieval=true")) {
            throw new IllegalStateException("Only explicitly created momo_stage4_* disposable databases are allowed");
        }
        String database = URL.substring(URL.lastIndexOf('/') + 1, URL.indexOf('?')) + suffix;
        try (var c = DriverManager.getConnection(URL, "root", PASSWORD); var s = c.createStatement()) {
            s.execute("CREATE DATABASE IF NOT EXISTS `" + database + "` CHARACTER SET utf8mb4");
        }
        return URL.replaceFirst("/momo_stage4_[a-f0-9]{12}[?]", "/" + database + "?");
    }

    private Flyway flyway(String url) {
        return Flyway.configure().dataSource(url, "root", PASSWORD)
                .locations("classpath:db/migration").baselineOnMigrate(false)
                .baselineVersion("20261130").cleanDisabled(true).load();
    }

    private void springValidate(String url) throws Exception {
        // A DB-only Spring Boot context: no component scan, Firebase, jobs or HTTP clients.
        // Command-line properties override application/test resources and Gradle's H2 defaults.
        try (var context = new SpringApplicationBuilder(DatabaseApplication.class)
                .web(WebApplicationType.NONE).run(
                        "--spring.config.location=optional:classpath:/stage4-no-config.properties",
                        "--spring.config.import=",
                        "--spring.datasource.url=" + url,
                        "--spring.datasource.username=root", "--spring.datasource.password=" + PASSWORD,
                        "--spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
                        "--spring.flyway.enabled=true", "--spring.flyway.baseline-on-migrate=false",
                        "--spring.flyway.clean-disabled=true", "--spring.flyway.validate-on-migrate=true",
                        "--spring.jpa.hibernate.ddl-auto=validate", "--spring.jpa.open-in-view=false",
                        "--spring.main.banner-mode=off", "--logging.level.root=WARN")) {
            var factory = context.getBean(EntityManagerFactory.class);
            assertEquals(16, factory.getMetamodel().getEntities().size());
            try (var c = DriverManager.getConnection(url, "root", PASSWORD)) {
                for (var entity : factory.getMetamodel().getEntities()) {
                    Class<?> type = entity.getJavaType();
                    Table table = type.getAnnotation(Table.class);
                    String name = table.name();
                    for (var index : table.indexes()) {
                        assertIndex(c, name, index.name(), index.columnList().replace(" ", ""), index.unique());
                    }
                    for (var unique : table.uniqueConstraints()) {
                        assertIndex(c, name, unique.name(), String.join(",", unique.columnNames()), true);
                    }
                    for (var field : type.getDeclaredFields()) {
                        Column column = field.getAnnotation(Column.class);
                        JoinColumn join = field.getAnnotation(JoinColumn.class);
                        String columnName = column != null && !column.name().isEmpty() ? column.name()
                                : join != null ? join.name() : field.getName().replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase();
                        if ((column != null && !column.nullable()) || (join != null && !join.nullable())) {
                            assertEquals("NO", scalar(c, "SELECT is_nullable FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='" + name + "' AND column_name='" + columnName + "'"), name + "." + columnName);
                        }
                        if (column != null && column.unique()) {
                            assertEquals("1", scalar(c, "SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='" + name + "' AND column_name='" + columnName + "' AND non_unique=0"));
                        }
                        if (join != null) {
                            assertEquals("1", scalar(c, "SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema=DATABASE() AND table_name='" + name + "' AND column_name='" + columnName + "' AND referenced_table_name IS NOT NULL"));
                        }
                    }
                }
                assertEquals("13", scalar(c, "SELECT COUNT(*) FROM information_schema.referential_constraints WHERE constraint_schema=DATABASE()"));
                assertEquals("2", scalar(c, "SELECT COUNT(*) FROM information_schema.referential_constraints WHERE constraint_schema=DATABASE() AND table_name IN ('chat_messages','chat_images') AND delete_rule='CASCADE'"));
                assertEquals("utf8mb4_bin", scalar(c, "SELECT collation_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='users' AND column_name='provider_id'"));
                assertEquals("INDEXING", scalar(c, "SELECT column_default FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='reviews' AND column_name='index_status'"));
                assertEquals("0", scalar(c, "SELECT column_default FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='movies' AND column_name='row_version'"));
            }
        }
    }

    private static String scalar(Connection c, String sql) throws Exception {
        try (var s = c.createStatement(); var r = s.executeQuery(sql)) {
            assertTrue(r.next(), sql);
            return r.getString(1);
        }
    }

    private void assertIndex(Connection c, String table, String name, String columns, boolean unique) throws Exception {
        String filter = " FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='" + table + "' AND index_name='" + name + "'";
        assertEquals(columns, scalar(c, "SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index)" + filter), table + "." + name);
        if (unique) assertEquals("0", scalar(c, "SELECT MAX(non_unique)" + filter));
    }

    @Test void emptyDatabaseMigratesAndSpringValidatesWithoutDuplicateMigrations() throws Exception {
        String url = url("_empty");
        assertEquals(3, flyway(url).migrate().migrationsExecuted);
        try (var c = DriverManager.getConnection(url, "root", PASSWORD)) {
            assertEquals("20261130,20261201,20261202", scalar(c, "SELECT GROUP_CONCAT(version ORDER BY installed_rank) FROM flyway_schema_history WHERE success=1"));
            Set<String> actual = new TreeSet<>();
            try (var s = c.createStatement(); var r = s.executeQuery("SHOW TABLES")) { while (r.next()) actual.add(r.getString(1)); }
            assertEquals(new TreeSet<>(List.of("api_call_budget", "chat_images", "chat_messages", "comment_reactions", "comments", "flyway_schema_history", "movie_cache", "movie_catalog_sync_state", "movie_external_id_mappings", "movie_poster_cache", "movie_ratings", "movies", "refresh_token", "review_reactions", "reviews", "user_favorite_movies", "users")), actual);
        }
        springValidate(url);
        assertEquals(0, flyway(url).migrate().migrationsExecuted);
    }

    @Test void recordedPreviousVersionUpgradesWithoutReplayingBaselineOrChangingData() throws Exception {
        String url = url("_previous");
        var previous = Flyway.configure().dataSource(url, "root", PASSWORD)
                .locations("classpath:db/migration").baselineOnMigrate(false).cleanDisabled(true).target("20261201").load();
        assertEquals(2, previous.migrate().migrationsExecuted);
        try (var c = DriverManager.getConnection(url, "root", PASSWORD); var s = c.createStatement()) {
            s.execute("INSERT INTO users(user_id,login_id,password_hash,nickname,created_at) VALUES(901,'stage4','fake-hash','fixture',NOW(6))");
            s.execute("INSERT INTO reviews(review_id,user_id,movie_code,title,content,created_at,updated_at) VALUES(902,901,'TEST0001','fixture','preserve me',NOW(6),NOW(6))");
        }
        assertEquals(1, flyway(url).migrate().migrationsExecuted);
        springValidate(url);
        try (var c = DriverManager.getConnection(url, "root", PASSWORD)) {
            assertEquals("preserve me", scalar(c, "SELECT content FROM reviews WHERE review_id=902"));
            assertEquals("fixture", scalar(c, "SELECT nickname FROM users WHERE user_id=901"));
        }
        assertEquals(0, flyway(url).migrate().migrationsExecuted);
    }

    @Test void unmanagedLegacyFixtureIsRejectedUntilExplicitBaselineThenPreservesRows() throws Exception {
        String url = url("_legacy");
        String fixture = Files.readString(Path.of("../server/scripts/mysql-baseline-fixture.sql"));
        try (var c = DriverManager.getConnection(url, "root", PASSWORD); var s = c.createStatement()) {
            for (String sql : fixture.split(";")) if (!sql.isBlank()) s.execute(sql);
            s.execute("INSERT INTO users VALUES(901,'legacy','fake-hash','fixture','test@example.invalid')");
            s.execute("INSERT INTO movies VALUES('TEST0001','preserve title')");
            s.execute("INSERT INTO reviews VALUES(902,901,'TEST0001','fixture','preserve me',NOW(6),NOW(6))");
        }
        assertThrows(FlywayException.class, () -> flyway(url).migrate());
        // A deliberate, isolated test of the approved legacy procedure, NOT automatic baseline.
        flyway(url).baseline();
        assertEquals(2, flyway(url).migrate().migrationsExecuted);
        try (var c = DriverManager.getConnection(url, "root", PASSWORD)) {
            assertEquals("preserve me", scalar(c, "SELECT content FROM reviews WHERE review_id=902"));
            assertEquals("preserve title", scalar(c, "SELECT title FROM movies WHERE movie_code='TEST0001'"));
            assertEquals("LOCAL", scalar(c, "SELECT provider FROM users WHERE user_id=901"));
            assertEquals("0", scalar(c, "SELECT row_version FROM movies WHERE movie_code='TEST0001'"));
            assertEquals("0", scalar(c, "SELECT COUNT(*) FROM flyway_schema_history WHERE script='B20261130__create_momo_schema.sql'"));
        }
        assertEquals(0, flyway(url).migrate().migrationsExecuted);
        // This repository fixture has only 3 partial tables; it cannot prove full legacy JPA validation.
    }
}

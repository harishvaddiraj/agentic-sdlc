package com.example.sdlc;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.sdlc.model.Artifacts.*;
import com.example.sdlc.stage.Policy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PolicyTest {
    @TempDir Path base;

    List<String> check(String path, ChangeAction action, String content) {
        var task = new Task("T", "", TaskKind.CODE, "", List.of(), List.of("src/", "build.gradle"));
        return Policy.check(new ChangeSet("", List.of(new FileChange(path, action, content))), task, base);
    }

    @Test
    void allowsAnOrdinaryChange() {
        assertThat(check("src/main/java/A.java", ChangeAction.WRITE, "class A {}")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "../outside.txt|x|SEC-01", "/etc/passwd|x|SEC-01", "src/main/../../build.gradle|x|SEC-01",
            "build.gradle|x|CHG-02", "README.md|x|CHG-03",
            "src/main/A.java|String k = \"AKIAABCDEFGHIJKLMNOP\";|SEC-02",
            "src/main/A.java|// sk-proj-abcdefghij0123456789XYZ|SEC-02",
            "src/main/A.java|// AIzaSyA0123456789abcdefghijklmnopqrstu|SEC-02",
            "src/main/A.java|// xai-abcdefghij0123456789XYZ|SEC-02",
            "src/main/A.java|new ProcessBuilder()|SEC-03",
            "src/main/A.java|' '|CHG-06",
            "src/main/resources/db/migration/V9__x.sql|DROP TABLE links;|CMP-01",
            "src/test/ATest.java|@Disabled class ATest {}|CMP-02"})
    void blocksViolations(String path, String content, String control) {
        assertThat(check(path, ChangeAction.WRITE, content)).anyMatch(v -> v.startsWith(control));
    }

    @Test
    void protectsAppliedMigrationsAndExistingTests() throws Exception {
        String sql = "src/main/resources/db/migration/V1__a.sql";
        for (String p : List.of(sql, "src/test/ATest.java")) {
            Files.createDirectories(base.resolve(p).getParent());
            Files.writeString(base.resolve(p), "x");
        }
        assertThat(check(sql, ChangeAction.WRITE, "ALTER TABLE a ADD b INT;")).anyMatch(v -> v.startsWith("CHG-04"));
        assertThat(check("src/test/ATest.java", ChangeAction.DELETE, null)).anyMatch(v -> v.startsWith("CHG-05"));
        assertThat(check(sql, ChangeAction.DELETE, null)).anyMatch(v -> v.startsWith("CHG-04"));
    }

    @Test
    void anExistingTestFileMayGrowButNotShrink() throws Exception {
        String path = "src/test/ATest.java";
        Files.createDirectories(base.resolve(path).getParent());
        Files.writeString(base.resolve(path), "@Test void a() {} @ParameterizedTest void b() {}");
        assertThat(check(path, ChangeAction.WRITE, "@Test void a() {}")).anyMatch(v -> v.startsWith("CMP-03"));
        assertThat(check(path, ChangeAction.WRITE, "@Test void a() {} @Test void b() {} @Test void c() {}")).isEmpty();
    }

    @Test
    void refusesEmptyAndOversizedChangeSets() {
        var task = new Task("T", "", TaskKind.CODE, "", List.of(), List.of("src/"));
        assertThat(Policy.check(new ChangeSet("", List.of()), task, base)).anyMatch(v -> v.startsWith("CHG-00"));
        var many = java.util.stream.IntStream.range(0, 26).mapToObj(i -> new FileChange("src/main/F" + i + ".java", ChangeAction.WRITE, "x")).toList();
        assertThat(Policy.check(new ChangeSet("", many), task, base)).anyMatch(v -> v.startsWith("CHG-01"));
        assertThat(check("src/main/A.java", ChangeAction.WRITE, "x".repeat(60_001))).anyMatch(v -> v.startsWith("CHG-07"));
    }
}

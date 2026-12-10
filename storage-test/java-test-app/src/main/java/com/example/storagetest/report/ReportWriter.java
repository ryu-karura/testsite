package com.example.storagetest.report;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

public final class ReportWriter {
    private ReportWriter() {
    }

    public static void print(List<Result> results) {
        System.out.printf("%n%-6s %-44s %-4s %8s  %s%n", "PROTO", "STEP", "RES", "ms", "DETAIL");
        System.out.println("-".repeat(110));
        for (Result r : results) {
            System.out.printf("%-6s %-44s %-4s %8d  %s%n", r.protocol(), r.step(), r.status(), r.millis(),
                    r.detail() == null ? "" : r.detail());
        }
        long ng = results.stream().filter(r -> r.status() == Result.Status.NG).count();
        long ok = results.stream().filter(r -> r.status() == Result.Status.OK).count();
        long skip = results.stream().filter(r -> r.status() == Result.Status.SKIP).count();
        System.out.printf("%nOK=%d NG=%d SKIP=%d%n", ok, ng, skip);
    }

    public static void writeMarkdown(List<Result> results, Path dir) throws IOException {
        Files.createDirectories(dir);
        String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        StringBuilder sb = new StringBuilder("# storage-test result " + ts + "\n\n");
        sb.append("| protocol | step | result | ms | detail |\n|---|---|---|---|---|\n");
        for (Result r : results) {
            sb.append("| ").append(r.protocol()).append(" | ").append(r.step()).append(" | ")
                    .append(r.status()).append(" | ").append(r.millis()).append(" | ")
                    .append(r.detail() == null ? "" : r.detail().replace("|", "\\|").replace("\n", " "))
                    .append(" |\n");
        }
        Path f = dir.resolve("result-" + ts + ".md");
        Files.writeString(f, sb);
        System.out.println("report: " + f);
    }
}

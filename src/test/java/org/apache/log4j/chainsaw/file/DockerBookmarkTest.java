/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to you under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.log4j.chainsaw.file;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEvent;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class DockerBookmarkTest {
    @Rule
    public TemporaryFolder home = new TemporaryFolder();

    private java.util.function.Supplier<ProcessBuilder> cli() throws Exception {
        var args = List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                Path.of(Fake.class
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI())
                        .toString(),
                Fake.class.getName(),
                home.getRoot().toString());
        return () -> new ProcessBuilder(new java.util.ArrayList<>(args));
    }

    public static class Fake {
        public static void main(String[] args) throws Exception {
            Path dir = Path.of(args[0]);
            if (!args[1].equals("--context") || !args[2].equals("local-dev")) System.exit(2);
            if (args[3].equals("ps")) {
                System.out.print(Files.readString(dir.resolve("ps")));
            } else if (args[3].equals("logs")) {
                Files.writeString(dir.resolve("args"), String.join(" ", args));
                if (Files.exists(dir.resolve("custom"))) {
                    System.out.println("12:34:56|INFO|orders.Api|first");
                    System.out.println("java.lang.IllegalStateException: failure");
                    System.out.println("\tat orders.Api.run(Api.java:42)");
                    return;
                }
                System.out.println("INFO orders - Über");
                System.err.println("WARN orders - late");
                if (List.of(args).contains("--follow")) {
                    for (int i = 0; i < 5000; i++) System.out.println("INFO orders - row " + i);
                    Files.writeString(
                            dir.resolve("pid"),
                            Long.toString(ProcessHandle.current().pid()));
                    Thread.sleep(30000);
                }
            } else System.exit(3);
        }
    }

    @Test
    public void resolvesReplacementsAndNeverPicksAnArbitraryReplica() throws Exception {
        Path dir = home.getRoot().toPath();
        String one = "abc123\tapi-1\tapp:v1\trunning\tshop\tapi\n";
        String two = one.replace("abc123", "def456").replace("api-1", "api-2");
        Files.writeString(dir.resolve("ps"), one);
        var first = DockerBookmark.running(cli(), "local-dev").get(0);
        var bookmark = new DockerBookmark("Orders", "local-dev", first, true, 250, false, "", "");
        bookmark.save(dir);
        var restored = DockerBookmark.load(dir, "Orders");
        Files.writeString(dir.resolve("ps"), two);
        assertEquals("def456", restored.matches(cli()).get(0).id);
        Files.writeString(dir.resolve("ps"), one + two);
        assertEquals(2, restored.matches(cli()).size());
        Files.writeString(dir.resolve("ps"), "");
        assertTrue(restored.matches(cli()).isEmpty());
        assertFalse(Files.readString(dir.resolve("Orders.properties")).contains("abc123"));
        assertThrows(IllegalArgumentException.class, () -> DockerBookmark.load(dir, "../escape"));
    }

    @Test
    public void readsBothStreamsTwiceAndStopsOnlyTheReader() throws Exception {
        Path dir = home.getRoot().toPath();
        Files.writeString(dir.resolve("ps"), "abc123\tapi-1\tapp:v1\trunning\t\t\n");
        var target = DockerBookmark.running(cli(), "local-dev").get(0);
        for (boolean follow : List.of(false, true)) {
            var bookmark = new DockerBookmark("Orders", "local-dev", target, false, 125, follow, "", "");
            var done = new LinkedBlockingQueue<String>();
            var rows = new LinkedBlockingQueue<ChainsawLoggingEvent>();
            var source = bookmark.source(cli(), target, done::add);
            source.addChainsawEventBatchListener(rows::addAll);
            source.start();
            try {
                assertEquals("Über", rows.poll(6, TimeUnit.SECONDS).getMessageBody());
                assertEquals("late", rows.poll(6, TimeUnit.SECONDS).getMessageBody());
                assertTrue(source.getSourceLabel().contains("local-dev"));
                assertFalse(source.getStreamStatus().contains("SSH"));
                assertTrue(Files.readString(dir.resolve("args"))
                        .endsWith("--context local-dev logs --tail 125 " + (follow ? "--follow " : "") + "abc123"));
                if (follow) {
                    for (int i = 0; i < 5000; i++)
                        assertEquals("row " + i, rows.poll(6, TimeUnit.SECONDS).getMessageBody());
                    long pid = Long.parseLong(Files.readString(dir.resolve("pid")));
                    source.shutdown();
                    ProcessHandle.of(pid).ifPresent(process -> process.onExit()
                            .orTimeout(5, TimeUnit.SECONDS)
                            .join());
                } else assertNotNull(done.poll(5, TimeUnit.SECONDS));
            } finally {
                source.shutdown();
            }
        }
    }

    @Test
    public void savedLayoutSurvivesContainerReplacement() throws Exception {
        Path dir = home.getRoot().toPath();
        Files.createFile(dir.resolve("custom"));
        Files.writeString(dir.resolve("ps"), "abc123\tapi-1\tapp:v1\trunning\t\t\n");
        var target = DockerBookmark.running(cli(), "local-dev").get(0);
        new DockerBookmark(
                        "Orders",
                        "local-dev",
                        target,
                        false,
                        125,
                        false,
                        "LOG4J2",
                        "%d{HH:mm:ss}|%level|%logger|%msg%n")
                .save(dir);
        Files.writeString(dir.resolve("ps"), "def456\tapi-1\tapp:v2\trunning\t\t\n");
        var restored = DockerBookmark.load(dir, "Orders");
        var rows = new LinkedBlockingQueue<ChainsawLoggingEvent>();
        var source = restored.source(cli(), restored.matches(cli()).get(0), text -> {});
        source.addChainsawEventBatchListener(rows::addAll);
        source.start();
        try {
            var row = rows.poll(5, TimeUnit.SECONDS);
            assertEquals("orders.Api", row.m_logger);
            assertTrue(row.getMessageBody().contains("Api.java:42"));
            assertTrue(Files.readString(dir.resolve("args")).endsWith("def456"));
        } finally {
            source.shutdown();
        }
    }

    @Test
    public void rejectsUnknownContextsAndInvalidBounds() throws Exception {
        var command = cli();
        assertThrows(IllegalArgumentException.class, () -> DockerBookmark.running(command, "--help"));
        assertThrows(java.io.IOException.class, () -> DockerBookmark.running(command, "other"));
        assertThrows(
                java.io.IOException.class,
                () -> DockerBookmark.running(() -> new ProcessBuilder(home.getRoot() + "/nonexistent"), "local-dev"));
        var target = new DockerBookmark.Container("abc123\tapi-1\tapp:v1\trunning\t\t");
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerBookmark("Orders", "local-dev", target, false, 10001, true, "", ""));
    }
}

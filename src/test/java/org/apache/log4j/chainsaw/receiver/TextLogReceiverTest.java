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
package org.apache.log4j.chainsaw.receiver;

import static java.nio.file.StandardOpenOption.APPEND;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEvent;
import org.apache.log4j.chainsaw.logevents.Level;
import org.apache.log4j.rule.ExpressionRule;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class TextLogReceiverTest {
    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private final BlockingQueue<String> rows = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> status = new LinkedBlockingQueue<>();
    private TextLogReceiver receiver;

    private void start(TextLogReceiver source) {
        receiver = source;
        receiver.addChainsawEventBatchListener(events -> events.forEach(event -> rows.add(event.m_message)));
        receiver.start();
    }

    @After
    public void stop() {
        if (receiver != null) {
            receiver.shutdown();
        }
    }

    @Test
    public void snapshotIncludesEmptyAndUnterminatedLines() throws Exception {
        Path file = folder.newFile("example.log").toPath();
        Files.writeString(file, "first\r\n\r\nlast");
        start(new TextLogReceiver(file, false, status::add));
        assertEquals("Finished reading example.log", status.poll(5, SECONDS));
        assertEquals(List.of("first", "", "last"), List.copyOf(rows));
        assertFalse(receiver.isRunning());
    }

    @Test
    public void followPreservesPartialUtf8AndFollowsThePath() throws Exception {
        Path file = folder.newFile("app.log").toPath();
        Files.writeString(file, "first\npart ");
        Files.write(file, new byte[] {(byte) 0xc3}, APPEND);
        start(new TextLogReceiver(file, true, status::add));
        assertEquals("first", rows.poll(5, SECONDS));
        Files.write(file, new byte[] {(byte) 0xa9, '\r', '\n'}, APPEND);
        assertEquals("part é", rows.poll(5, SECONDS));
        Files.writeString(file, "new\n");
        assertEquals("new", rows.poll(5, SECONDS));
        Files.move(file, file.resolveSibling("app.log.1"));
        Files.writeString(file, "after rotation\n");
        assertEquals("after rotation", rows.poll(5, SECONDS));
        receiver.shutdown();
        assertFalse(receiver.isRunning());
        assertTrue(rows.isEmpty());
    }

    @Test
    public void recognisesLevelAndLoggerWithoutLosingTheOriginalLine() throws Exception {
        Path file = folder.newFile("example.log").toPath();
        Files.writeString(file, "INFO app.core - started\nWARN app.core - late\nERROR app.db - failed\nplain text\n");
        BlockingQueue<ChainsawLoggingEvent> events = new LinkedBlockingQueue<>();
        TextLogReceiver source = new TextLogReceiver(file, false, status::add);
        source.addChainsawEventBatchListener(events::addAll);
        start(source);
        assertEquals("Finished reading example.log", status.poll(5, SECONDS));
        assertEquals(4, events.size());
        assertEquals(
                2,
                events.stream()
                        .filter(e -> ExpressionRule.getRule("LEVEL >= WARN").evaluate(e, null))
                        .count());
        ChainsawLoggingEvent error = List.copyOf(events).get(2);
        assertEquals(Level.ERROR, error.m_level);
        assertEquals("app.db", error.m_logger);
        assertEquals("ERROR app.db - failed", error.m_message);
    }

    @Test
    public void missingFileReportsAnError() throws Exception {
        Path file = folder.getRoot().toPath().resolve("missing.log");
        start(new TextLogReceiver(file, false, status::add));
        assertTrue(status.poll(5, SECONDS).startsWith("Cannot read missing.log"));
        assertTrue(rows.isEmpty());
    }

    @Test
    public void sshPassesOneRemoteCommandAndRequiresAKnownHost() {
        String command = "journalctl -fu 'my service' | grep -i warning";
        List<String> args = TextLogReceiver.sshCommand("dev@work-host", command).command();
        assertEquals("ssh", args.get(0));
        assertTrue(args.contains("BatchMode=yes"));
        assertTrue(args.contains("StrictHostKeyChecking=yes"));
        assertEquals(List.of("--", "dev@work-host", command), args.subList(args.size() - 3, args.size()));
        assertThrows(IllegalArgumentException.class, () -> TextLogReceiver.sshCommand("-V", command));
        assertThrows(IllegalArgumentException.class, () -> TextLogReceiver.sshCommand("a b", command));
        assertThrows(IllegalArgumentException.class, () -> TextLogReceiver.sshCommand("dev", " "));
    }

    @Test
    public void commandReportsFailureAfterDeliveringItsOutput() throws Exception {
        start(testCommand("fail"));
        assertTrue(status.poll(5, SECONDS).contains("status 7"));
        assertEquals(List.of("first", "last"), List.copyOf(rows));
        assertFalse(receiver.isRunning());
    }

    @Test
    public void stopTerminatesACommandBlockedBetweenLines() throws Exception {
        start(testCommand("wait"));
        ProcessHandle child =
                ProcessHandle.of(Long.parseLong(rows.poll(5, SECONDS))).orElseThrow();
        receiver.shutdown();
        child.onExit().get(5, SECONDS);
        assertFalse(child.isAlive());
        assertFalse(receiver.isRunning());
        assertEquals("Stopped fixture", status.poll(5, SECONDS));
    }

    private TextLogReceiver testCommand(String mode) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classes = Path.of(Fixture.class
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .toURI())
                .toString();
        return new TextLogReceiver(
                "fixture", new ProcessBuilder(java, "-cp", classes, Fixture.class.getName(), mode), status::add);
    }

    public static class Fixture {
        public static void main(String[] args) throws InterruptedException {
            if ("wait".equals(args[0])) {
                System.out.println(ProcessHandle.current().pid());
                Thread.sleep(30000);
            } else {
                System.out.print("first\nlast");
                System.exit(7);
            }
        }
    }
}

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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEvent;
import org.apache.log4j.xml.XMLDecoder;

/** A single tab with a local text file or the standard output of an SSH command. */
public final class TextLogReceiver extends ChainsawReceiverSkeleton {
    private final Path file;
    private final boolean follow;
    private final boolean xmlSnapshot;
    private final ProcessBuilder command;
    private final Consumer<String> status;
    private volatile Thread worker;
    private Process process;

    public TextLogReceiver(Path file, boolean follow, Consumer<String> status) {
        this.file = file;
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        this.xmlSnapshot = name.endsWith(".xml") || name.endsWith(".zip");
        this.follow = follow && !xmlSnapshot;
        this.command = null;
        this.status = status;
        setName(file.getFileName().toString());
    }

    public static TextLogReceiver ssh(String host, String command, Consumer<String> status) {
        return new TextLogReceiver("SSH " + host, sshCommand(host, command), status);
    }

    static ProcessBuilder sshCommand(String host, String command) {
        String[] parts = host.split("@", -1);
        if (parts.length > 2 || host.length() > 255) {
            throw new IllegalArgumentException("Enter an SSH alias, a host name or user@host.");
        }
        for (String part : parts) {
            if (!part.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]*")) {
                throw new IllegalArgumentException("Enter an SSH alias, a host name or user@host.");
            }
        }
        if (command.isBlank() || command.indexOf(0) >= 0) {
            throw new IllegalArgumentException("Enter a remote command.");
        }

        // Only SSH interprets the destination. The remote shell runs the command the user confirmed.
        ProcessBuilder ssh = new ProcessBuilder(
                "ssh",
                "-nT",
                "-o",
                "BatchMode=yes",
                "-o",
                "StrictHostKeyChecking=yes",
                "-o",
                "ClearAllForwardings=yes",
                "--");
        ssh.command().add(host);
        ssh.command().add(command);
        return ssh;
    }

    TextLogReceiver(String name, ProcessBuilder command, Consumer<String> status) {
        this.file = null;
        this.xmlSnapshot = false;
        this.follow = false;
        this.command = command;
        this.status = status;
        setName(name);
    }

    public boolean isRunning() {
        return worker != null;
    }

    public boolean isLive() {
        return follow || command != null;
    }

    @Override
    public synchronized void start() {
        if (worker != null) {
            return;
        }
        worker = new Thread(this::read, "Chainsaw text reader");
        worker.setDaemon(true);
        worker.start();
    }

    @Override
    public synchronized void shutdown() {
        if (worker != null) {
            worker.interrupt();
            worker = null;
            if (process != null) {
                process.toHandle().destroyForcibly();
                process = null;
            }
            status.accept("Stopped " + getName());
        }
    }

    private void read() {
        String result = "Reading failed for " + getName();
        try {
            Lines lines = new Lines();
            if (xmlSnapshot) {
                for (ChainsawLoggingEvent event :
                        new XMLDecoder().decode(file.toUri().toURL())) {
                    lines.events.add(event);
                    if (lines.events.size() >= 256) {
                        lines.flush();
                    }
                }
                lines.flush();
            } else if (file != null) {
                LogFileReader reader = new LogFileReader(file);
                do {
                    lines.receivedLine = false;
                    reader.readAvailable(lines);
                    if (follow) {
                        if (!lines.receivedLine) {
                            lines.finishEvent();
                        }
                        Thread.sleep(500);
                    }
                } while (follow);
                lines.finish();
            } else {
                readCommand(lines);
            }
            result = "Finished reading " + getName();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            result = "Cannot read " + getName() + ". " + e.getMessage();
        } finally {
            synchronized (this) {
                if (worker == Thread.currentThread()) {
                    worker = null;
                    process = null;
                    status.accept(result);
                }
            }
        }
    }

    private void readCommand(Lines lines) throws IOException, InterruptedException {
        if (worker != Thread.currentThread()) {
            return;
        }
        Process child = command.redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            synchronized (this) {
                if (worker != Thread.currentThread()) {
                    return;
                }
                process = child;
            }
            child.getOutputStream().close();
            try (InputStream stream = child.getInputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = stream.read(buffer)) != -1) {
                    lines.accept(buffer, count);
                    // A blocking read cannot flush the last event while a live command is idle.
                    long deadline = System.nanoTime() + 500_000_000L;
                    while (lines.parser.hasPending() && child.isAlive() && stream.available() == 0) {
                        if (System.nanoTime() - deadline >= 0) {
                            lines.finishEvent();
                            break;
                        }
                        Thread.sleep(25);
                    }
                }
            }
            lines.finish();
            int exit = child.waitFor();
            if (exit != 0) {
                throw new IOException("SSH exited with status " + exit + ". Check the host, key and command.");
            }
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
            }
        }
    }

    /** Keep incomplete bytes until a newline, even if a UTF-8 character spans reads. */
    final class Lines {
        private final ByteArrayOutputStream partial = new ByteArrayOutputStream();
        private final List<ChainsawLoggingEvent> events = new ArrayList<>();
        private final TextLogParser parser = new TextLogParser(getName());
        private boolean receivedLine;
        private final Thread owner = Thread.currentThread();

        void accept(byte[] bytes, int count) throws IOException, InterruptedException {
            if (owner.isInterrupted()) {
                throw new InterruptedException();
            }
            for (int i = 0; i < count; i++) {
                if (bytes[i] == '\n') {
                    addLine();
                } else if (partial.size() >= 1024 * 1024) {
                    throw new IOException("A log line exceeds 1 MiB.");
                } else {
                    partial.write(bytes[i]);
                }
            }
            flush();
        }

        void discardPartialLine() throws InterruptedException {
            partial.reset();
            finishEvent();
        }

        void finish() throws InterruptedException {
            if (partial.size() > 0) {
                addLine();
            }
            finishEvent();
        }

        private void finishEvent() throws InterruptedException {
            parser.finish(events);
            flush();
        }

        private void addLine() throws InterruptedException {
            String message = partial.toString(StandardCharsets.UTF_8);
            partial.reset();
            if (message.endsWith("\r")) {
                message = message.substring(0, message.length() - 1);
            }
            receivedLine = true;
            parser.accept(message, events);
            if (events.size() >= 256) {
                flush();
            }
        }

        private void flush() throws InterruptedException {
            if (events.isEmpty()) {
                return;
            }
            // Wait for this batch before reading more, so a fast producer cannot flood the event queue.
            List<ChainsawLoggingEvent> batch = List.copyOf(events);
            events.clear();
            try {
                SwingUtilities.invokeAndWait(() -> {
                    if (worker == owner && !getPaused()) {
                        deliverBatch(batch);
                    }
                });
            } catch (InvocationTargetException e) {
                throw new IllegalStateException(e.getCause());
            }
        }
    }
}

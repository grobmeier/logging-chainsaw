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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.apache.log4j.chainsaw.source.JavaLayout;
import org.apache.log4j.chainsaw.source.TextLogSource;

final class DockerBookmark {
    private static final String FORMAT = "{{.ID}}\t{{.Names}}\t{{.Image}}\t{{.State}}\t"
            + "{{.Label \"com.docker.compose.project\"}}\t{{.Label \"com.docker.compose.service\"}}";

    static final class Container {
        final String id, name, image, state, project, service;

        Container(String row) throws IOException {
            String[] parts = row.split("\\t", -1);
            if (parts.length != 6 || !parts[0].matches("[a-f0-9]{6,64}") || parts[1].isBlank())
                throw new IOException("Unexpected Docker container listing.");
            id = parts[0];
            name = parts[1];
            image = parts[2];
            state = parts[3];
            project = parts[4];
            service = parts[5];
        }

        boolean compose() {
            return !project.isBlank() && !service.isBlank();
        }

        @Override
        public String toString() {
            return name + " · " + image + " · " + state + (compose() ? " · " + project + "/" + service : "");
        }
    }

    final String name, context, target, project, dialect, pattern;
    final int tail;
    final boolean follow;

    DockerBookmark(
            String name,
            String context,
            Container selected,
            boolean compose,
            int tail,
            boolean follow,
            String dialect,
            String pattern) {
        this(
                name,
                context,
                compose ? selected.service : selected.name,
                compose ? selected.project : "",
                tail,
                follow,
                dialect,
                pattern);
        if (compose && !selected.compose()) throw new IllegalArgumentException("Select a Compose workload.");
    }

    private DockerBookmark(
            String name,
            String context,
            String target,
            String project,
            int tail,
            boolean follow,
            String dialect,
            String pattern) {
        JournalBookmark.validateName(name);
        validateContext(context);
        if (target.isBlank() || tail < 1 || tail > 10000)
            throw new IllegalArgumentException("Select a container and 1 to 10,000 lines.");
        if (!dialect.isEmpty()) JavaLayout.compile(JavaLayout.Dialect.valueOf(dialect), pattern);
        this.name = name;
        this.context = context;
        this.target = target;
        this.project = project;
        this.tail = tail;
        this.follow = follow;
        this.dialect = dialect;
        this.pattern = pattern;
    }

    private static void validateContext(String context) {
        if (!context.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]*"))
            throw new IllegalArgumentException("Enter a named Docker context.");
    }

    static void createContext(Supplier<ProcessBuilder> cli, String name, String host)
            throws IOException, InterruptedException {
        validateContext(name);
        int separator = host.indexOf('@');
        if (host.length() > 320
                || (separator >= 0 && !host.substring(0, separator).matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]*"))
                || !host.substring(separator + 1).matches("[a-zA-Z0-9][a-zA-Z0-9_.-]*")) {
            throw new IllegalArgumentException("Enter an SSH alias, hostname or user@host.");
        }
        var builder = cli.get();
        builder.command().addAll(List.of("context", "create", name, "--docker", "host=ssh://" + host));
        listing(builder, "Cannot create the Docker context. Check the name and Docker CLI settings.");
    }

    record Context(String name, boolean current, boolean local) {
        @Override
        public String toString() {
            return name + (current ? " (current)" : "") + (local ? "" : " · remote");
        }
    }

    static List<Context> contexts(Supplier<ProcessBuilder> cli) throws IOException, InterruptedException {
        var builder = cli.get();
        builder.command().addAll(List.of("context", "ls", "--format", "{{.Name}}\t{{.Current}}\t{{.DockerEndpoint}}"));
        List<Context> contexts = new ArrayList<>();
        for (String line : listing(builder)) {
            if (line.isBlank()) continue;
            var fields = line.split("\t", -1);
            if (fields.length != 3) throw new IOException("Unexpected Docker context listing.");
            String endpoint = fields[2];
            validateContext(fields[0]);
            contexts.add(new Context(
                    fields[0],
                    Boolean.parseBoolean(fields[1]),
                    endpoint.startsWith("unix://") || endpoint.startsWith("npipe://")));
        }
        return contexts;
    }

    static List<Container> running(Supplier<ProcessBuilder> cli, String context)
            throws IOException, InterruptedException {
        validateContext(context);
        var builder = cli.get();
        builder.command().addAll(List.of("--context", context, "ps", "--no-trunc", "--format", FORMAT));
        List<Container> containers = new ArrayList<>();
        for (String row : listing(builder)) {
            if (!row.isBlank()) containers.add(new Container(row));
        }
        return containers;
    }

    private static String[] listing(ProcessBuilder builder) throws IOException, InterruptedException {
        return listing(builder, "Cannot reach Docker. Start the daemon or select another context.");
    }

    private static String[] listing(ProcessBuilder builder, String failure) throws IOException, InterruptedException {
        Process process;
        try {
            process = builder.start();
        } catch (IOException missing) {
            throw new IOException("Cannot start Docker. Check that the Docker CLI is on PATH.", missing);
        }
        try {
            CompletableFuture.delayedExecutor(12, TimeUnit.SECONDS).execute(() -> {
                if (process.isAlive()) process.destroyForcibly();
            });
            process.getOutputStream().close();
            // Docker may emit warnings on stderr even when the listing succeeds.
            var diagnostic = new StringBuilder();
            var drain = Thread.startVirtualThread(() -> {
                try (var errors = process.getErrorStream()) {
                    diagnostic.append(new String(errors.readNBytes(8192), StandardCharsets.UTF_8));
                    errors.transferTo(java.io.OutputStream.nullOutputStream());
                } catch (IOException ignored) {
                    // A timed-out process can close its pipes.
                }
            });
            byte[] data;
            try (var stream = process.getInputStream()) {
                data = stream.readNBytes(1048577);
            }
            if (data.length > 1048576) throw new IOException("Container listing exceeds 1 MiB.");
            String text = new String(data, StandardCharsets.UTF_8);
            if (process.waitFor() != 0) {
                drain.join(1000);
                if (!drain.isAlive()
                        && diagnostic
                                .toString()
                                .toLowerCase(java.util.Locale.ROOT)
                                .contains("permission denied"))
                    throw new IOException("Docker denied permission. Check your access to this context.");
                throw new IOException(failure);
            }
            return text.split("\\R");
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    List<Container> matches(Supplier<ProcessBuilder> cli) throws IOException, InterruptedException {
        return running(cli, context).stream()
                .filter(c -> project.isEmpty()
                        ? target.equals(c.name)
                        : project.equals(c.project) && target.equals(c.service))
                .collect(Collectors.toList());
    }

    TextLogSource source(Supplier<ProcessBuilder> cli, Container selected, Consumer<String> status) {
        var builder = cli.get();
        var args = builder.command();
        args.addAll(List.of("--context", context, "logs", "--tail", Integer.toString(tail)));
        if (follow) args.add("--follow");
        args.add(selected.id);
        var source = TextLogSource.docker(name + " · Docker " + context + "/" + selected.name, builder, status);
        if (!dialect.isEmpty()) source.setLayout(JavaLayout.compile(JavaLayout.Dialect.valueOf(dialect), pattern));
        return source;
    }

    void save(Path directory) throws IOException {
        Files.createDirectories(directory);
        var fields = new Properties();
        fields.setProperty("context", context);
        fields.setProperty("target", target);
        fields.setProperty("project", project);
        fields.setProperty("tail", Integer.toString(tail));
        fields.setProperty("follow", Boolean.toString(follow));
        fields.setProperty("dialect", dialect);
        fields.setProperty("pattern", pattern);
        try (var out = Files.newOutputStream(directory.resolve(name + ".properties"), StandardOpenOption.CREATE_NEW)) {
            fields.store(out, "Chainsaw Docker logs");
        }
    }

    static DockerBookmark load(Path directory, String name) throws IOException {
        JournalBookmark.validateName(name);
        var fields = new Properties();
        try (var in = Files.newInputStream(directory.resolve(name + ".properties"))) {
            fields.load(in);
        }
        return new DockerBookmark(
                name,
                fields.getProperty("context", ""),
                fields.getProperty("target", ""),
                fields.getProperty("project", ""),
                Integer.parseInt(fields.getProperty("tail", "")),
                Boolean.parseBoolean(fields.getProperty("follow")),
                fields.getProperty("dialect", ""),
                fields.getProperty("pattern", ""));
    }
}

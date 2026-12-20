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

    static List<Container> running(Supplier<ProcessBuilder> cli, String context)
            throws IOException, InterruptedException {
        validateContext(context);
        var builder = cli.get();
        var args = builder.command();
        args.addAll(List.of("--context", context, "ps", "--no-trunc", "--format", FORMAT));
        Process process;
        try {
            process = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException missing) {
            throw new IOException("Cannot start Docker. Check that the Docker CLI is on PATH.", missing);
        }
        try {
            CompletableFuture.delayedExecutor(12, TimeUnit.SECONDS).execute(() -> {
                if (process.isAlive()) process.destroyForcibly();
            });
            process.getOutputStream().close();
            byte[] data;
            try (var stream = process.getInputStream()) {
                data = stream.readNBytes(1048577);
            }
            if (data.length > 1048576) throw new IOException("Container listing exceeds 1 MiB.");
            if (process.waitFor() != 0)
                throw new IOException(
                        "Cannot list containers. Check the context, Docker daemon and access permissions.");
            List<Container> containers = new ArrayList<>();
            for (String row : new String(data, StandardCharsets.UTF_8).split("\\R")) {
                if (!row.isBlank()) containers.add(new Container(row));
            }
            return containers;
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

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
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Properties;
import org.apache.log4j.chainsaw.receiver.TextLogReceiver;

final class JournalBookmark {
    final String name;
    final String host;
    final String units;
    final Path identity;
    final boolean sudo;

    JournalBookmark(String name, String host, String units, String identity, boolean sudo) {
        validateName(name);
        TextLogReceiver.validateSshHost(host);
        String[] names = units.trim().split("[, ]+");
        for (String unit : names) {
            if (!unit.matches("[a-zA-Z0-9_][a-zA-Z0-9_.@-]*")) {
                throw new IllegalArgumentException("Enter systemd unit names separated by commas or spaces.");
            }
        }
        this.identity = identity.isEmpty() ? null : Path.of(identity);
        if (this.identity != null
                && (!this.identity.isAbsolute() || !this.identity.equals(this.identity.normalize()))) {
            throw new IllegalArgumentException("Select an SSH identity file or leave the field empty.");
        }
        this.name = name;
        this.host = host;
        this.units = String.join(" ", names);
        this.sudo = sudo;
    }

    private static void validateName(String name) {
        if (!name.matches("[a-zA-Z0-9][a-zA-Z0-9 _-]{0,63}")) {
            throw new IllegalArgumentException(
                    "Use a short bookmark name with letters, numbers, spaces, underscores or hyphens.");
        }
    }

    String command() {
        return (sudo ? "sudo -n " : "") + "journalctl --no-pager -f -n 100 -o json"
                + " --output-fields=MESSAGE,PRIORITY,UNIT,_SYSTEMD_UNIT -u " + units.replace(" ", " -u ");
    }

    void save(Path directory) throws IOException {
        Files.createDirectories(directory);
        Properties fields = new Properties();
        fields.setProperty("host", host);
        fields.setProperty("units", units);
        fields.setProperty("identity", identity == null ? "" : identity.toString());
        fields.setProperty("sudo", Boolean.toString(sudo));
        try (OutputStream out =
                Files.newOutputStream(directory.resolve(name + ".properties"), StandardOpenOption.CREATE_NEW)) {
            fields.store(out, "Chainsaw journal");
        }
    }

    static JournalBookmark load(Path directory, String name) throws IOException {
        validateName(name);
        Properties fields = new Properties();
        try (InputStream in = Files.newInputStream(directory.resolve(name + ".properties"))) {
            fields.load(in);
        }
        return new JournalBookmark(
                name,
                fields.getProperty("host", ""),
                fields.getProperty("units", ""),
                fields.getProperty("identity", ""),
                Boolean.parseBoolean(fields.getProperty("sudo")));
    }

    void remove(Path directory) throws IOException {
        Files.delete(directory.resolve(name + ".properties"));
    }
}

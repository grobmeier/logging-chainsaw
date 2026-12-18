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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

/** Reads a snapshot or follows the file at a path across appends and rotation. */
final class LogFileReader {
    private final Path path;
    private long position;
    private Object fileKey;
    private boolean opened;

    LogFileReader(Path path) {
        this.path = path;
    }

    void readAvailable(TextLogReceiver.Lines lines) throws IOException, InterruptedException {
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            if (!attributes.isRegularFile()) {
                throw new IOException("Select a regular log file.");
            }
            if (opened && (!Objects.equals(fileKey, attributes.fileKey()) || attributes.size() < position)) {
                lines.discardPartialLine();
                position = 0;
            }
            if (attributes.size() == position && opened) {
                return;
            }
            try (SeekableByteChannel channel = Files.newByteChannel(path)) {
                fileKey = attributes.fileKey();
                opened = true;
                channel.position(position);
                // Each read yields to Swing. Bound both the read size and the event count per batch.
                ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(2 * 1024 * 1024, attributes.size() - position));
                while (position < attributes.size()) {
                    buffer.clear();
                    buffer.limit((int) Math.min(buffer.capacity(), attributes.size() - position));
                    int count = channel.read(buffer);
                    if (count < 0) {
                        break;
                    }
                    position += count;
                    lines.accept(buffer.array(), count);
                }
            }
        } catch (NoSuchFileException e) {
            if (!opened) {
                throw e;
            }
            // The writer can rename the old file before it creates the new one.
            position = 0;
            lines.discardPartialLine();
        }
    }
}

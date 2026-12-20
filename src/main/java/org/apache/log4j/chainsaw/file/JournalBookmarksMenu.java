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
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.util.Arrays;
import javax.swing.*;
import org.apache.log4j.chainsaw.logui.LogUI;
import org.apache.log4j.chainsaw.prefs.SettingsManager;

public final class JournalBookmarksMenu extends JMenu {
    private final Path directory =
            SettingsManager.getSettingsDirectory().toPath().resolve("journals");
    private final LogUI ui;

    public JournalBookmarksMenu(LogUI ui) {
        super("Bookmarks");
        this.ui = ui;
        refresh();
    }

    private void refresh() {
        removeAll();
        JMenu remove = new JMenu("Remove journal");
        String[] files = directory.toFile().list((dir, file) -> file.endsWith(".properties"));
        if (files != null) {
            Arrays.sort(files);
            for (String file : files) {
                String name = file.substring(0, file.length() - ".properties".length());
                try {
                    JournalBookmark bookmark = JournalBookmark.load(directory, name);
                    JMenuItem item = add(name);
                    item.setToolTipText(bookmark.host + " · " + bookmark.units);
                    item.addActionListener(event -> connect(bookmark));
                    remove.add(name).addActionListener(event -> removeBookmark(bookmark));
                } catch (IOException | IllegalArgumentException ex) {
                    add("Unavailable journal · " + name).setEnabled(false);
                }
            }
        }
        if (getItemCount() > 0) {
            addSeparator();
        }
        add("Add SSH journal…").addActionListener(event -> createBookmark());
        add(new DockerMenu(ui));
        if (remove.getItemCount() > 0) {
            add(remove);
        }
    }

    private void connect(JournalBookmark bookmark) {
        try {
            ui.streamSsh(
                    bookmark.host,
                    bookmark.command(),
                    bookmark.identity == null ? null : bookmark.identity.toFile(),
                    bookmark.name);
        } catch (IllegalArgumentException ex) {
            error(ex.getMessage());
        }
    }

    private void createBookmark() {
        JTextField name = new JTextField(32);
        JTextField host = new JTextField();
        JTextField units = new JTextField();
        JCheckBox sudo = new JCheckBox("Use sudo -n for journalctl");
        JTextField identity = new JTextField();
        identity.setEditable(false);
        JButton browse = new JButton("Choose identity file…");
        browse.addActionListener(event -> {
            JFileChooser chooser = new JFileChooser();
            if (chooser.showOpenDialog(ui) == JFileChooser.APPROVE_OPTION) {
                identity.setText(chooser.getSelectedFile().getAbsolutePath());
            }
        });
        JButton clear = new JButton("Use SSH defaults");
        clear.addActionListener(event -> identity.setText(""));
        JPanel buttons = new JPanel();
        buttons.add(browse);
        buttons.add(clear);
        Object[] fields = {
            "Bookmark name",
            name,
            "SSH host or alias",
            host,
            "Systemd units separated by commas",
            units,
            sudo,
            "Optional identity file · only the path is saved locally",
            identity,
            buttons,
            "Select the saved bookmark to follow the journal."
        };
        while (JOptionPane.showConfirmDialog(
                        ui, fields, "Add SSH journal", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE)
                == JOptionPane.OK_OPTION) {
            try {
                new JournalBookmark(
                                name.getText().trim(),
                                host.getText().trim(),
                                units.getText(),
                                identity.getText(),
                                sudo.isSelected())
                        .save(directory);
                refresh();
                return;
            } catch (FileAlreadyExistsException ex) {
                error("Choose a different bookmark name.");
            } catch (IOException | IllegalArgumentException ex) {
                error(ex.getMessage());
            }
        }
    }

    private void removeBookmark(JournalBookmark bookmark) {
        if (JOptionPane.showConfirmDialog(
                        ui,
                        "Remove " + bookmark.name + " from Bookmarks?",
                        "Remove journal",
                        JOptionPane.OK_CANCEL_OPTION)
                == JOptionPane.OK_OPTION) {
            try {
                bookmark.remove(directory);
                refresh();
            } catch (IOException ex) {
                error(ex.getMessage());
            }
        }
    }

    private void error(String message) {
        JOptionPane.showMessageDialog(ui, message, "Journal bookmark", JOptionPane.WARNING_MESSAGE);
    }
}

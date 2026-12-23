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
import javax.swing.*;
import org.apache.log4j.chainsaw.logui.LogUI;
import org.apache.log4j.chainsaw.prefs.SettingsManager;

public final class JournalBookmarksMenu extends JMenu {
    private final Path directory =
            SettingsManager.getSettingsDirectory().toPath().resolve("journals");
    private final LogUI ui;
    private final BookmarkLibrary library = new BookmarkLibrary(directory.getParent());
    private final DockerMenu docker;

    public JournalBookmarksMenu(LogUI ui) {
        super("Bookmarks");
        this.ui = ui;
        docker = new DockerMenu(ui, this::refresh);
        refresh();
    }

    public void openDockerLogs() {
        docker.create();
    }

    private java.util.List<BookmarkLibrary.Entry> saved = java.util.List.of();

    java.util.List<BookmarkLibrary.Entry> saved() {
        return saved;
    }

    private void refresh() {
        removeAll();
        var browse = add("Open bookmarks…");
        browse.setAccelerator(KeyStroke.getKeyStroke(
                java.awt.event.KeyEvent.VK_B,
                java.awt.Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()
                        | java.awt.event.InputEvent.SHIFT_DOWN_MASK));
        browse.addActionListener(event -> browse());
        addSeparator();
        var previous = saved;
        saved = library.entries();
        firePropertyChange("saved", previous, saved);
        for (var entry : saved) {
            if (!entry.favourite && entry.journal == null) continue;
            var item = add((entry.favourite ? "★  " : "") + entry.name + " · " + entry.type);
            item.setToolTipText(entry.target);
            item.setEnabled(entry.journal != null || entry.docker != null || entry.file != null);
            item.addActionListener(event -> open(entry));
        }
        if (getItemCount() > 2) addSeparator();
        add("Add file…").addActionListener(event -> addFile());
        add("Add SSH journal…").addActionListener(event -> createBookmark());
        docker.refresh();
        add(docker);
    }

    void open(BookmarkLibrary.Entry entry) {
        if (entry.journal != null) connect(entry.journal);
        else if (entry.docker != null) docker.discover(entry.docker.context, entry.docker);
        else ui.openLogFile(entry.file.toFile(), entry.follow);
    }

    void browse() {
        JDialog dialog = new JDialog(ui, "Bookmarks", true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var menu = new JPopupMenu();
        var panel = new BookmarkPanel(
                library,
                entry -> {
                    dialog.dispose();
                    open(entry);
                },
                menu,
                this::refresh);
        menu.add("Local file…").addActionListener(e -> {
            addFile();
            panel.reload();
        });
        menu.add("SSH journal…").addActionListener(e -> {
            createBookmark();
            panel.reload();
        });
        menu.add("Docker container…").addActionListener(e -> {
            dialog.dispose();
            docker.create();
        });
        dialog.setContentPane(panel);
        dialog.getRootPane()
                .registerKeyboardAction(
                        e -> dialog.dispose(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.pack();
        dialog.setMinimumSize(new java.awt.Dimension(610, 340));
        dialog.setLocationRelativeTo(ui);
        dialog.setVisible(true);
    }

    private void addFile() {
        JFileChooser chooser = new JFileChooser();
        if (chooser.showOpenDialog(ui) != JFileChooser.APPROVE_OPTION) return;
        var file = chooser.getSelectedFile();
        String suggested =
                file.getName().replaceAll("[^a-zA-Z0-9 _-]", " ").strip().replaceFirst("^[-_ ]+", "");
        JTextField name = new JTextField(suggested.substring(0, Math.min(64, suggested.length())), 30);
        JCheckBox follow = new JCheckBox("Follow new lines", true);
        while (JOptionPane.showConfirmDialog(
                        ui,
                        new Object[] {"Bookmark name", name, follow},
                        "Add file",
                        JOptionPane.OK_CANCEL_OPTION,
                        JOptionPane.PLAIN_MESSAGE)
                == JOptionPane.OK_OPTION) {
            try {
                library.addFile(name.getText().strip(), file.toPath(), follow.isSelected());
                refresh();
                return;
            } catch (FileAlreadyExistsException ex) {
                error("Choose a different file bookmark name.");
            } catch (IOException | IllegalArgumentException ex) {
                error(ex.getMessage());
            }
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

    private void error(String message) {
        JOptionPane.showMessageDialog(ui, message, "Bookmarks", JOptionPane.WARNING_MESSAGE);
    }
}

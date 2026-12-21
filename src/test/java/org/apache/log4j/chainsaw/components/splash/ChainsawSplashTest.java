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
package org.apache.log4j.chainsaw.components.splash;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.util.Properties;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.junit.Test;

public class ChainsawSplashTest {
    @Test
    public void displaysTheBuildVersionBelowTheArtwork() throws Exception {
        var build = new Properties();
        try (var stream = getClass().getResourceAsStream("/chainsaw-build.properties")) {
            assertNotNull(stream);
            build.load(stream);
        }
        String version = build.getProperty("version");
        assertNotNull(version);
        assertTrue(!version.isBlank() && !version.contains("$"));

        assumeFalse(GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(() -> {
            var owner = new java.awt.Frame();
            var splash = new ChainsawSplash(owner);
            try {
                JLabel label = (JLabel) splash.getContentPane().getComponent(0);
                assertEquals(version, label.getText());
                assertTrue(label.getHeight() >= label.getPreferredSize().height);
                assertTrue(label.getY() > splash.getHeight() * 0.8);
            } finally {
                owner.dispose();
            }
        });
    }
}

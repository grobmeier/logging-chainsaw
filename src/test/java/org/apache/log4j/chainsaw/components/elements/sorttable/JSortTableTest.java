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
package org.apache.log4j.chainsaw.components.elements.sorttable;

import static org.junit.Assert.assertEquals;

import javax.swing.JTable;
import javax.swing.SwingUtilities;
import org.junit.Test;

public class JSortTableTest {
    @Test
    public void fillsSpareWidthAndPreservesScrollingInSmallWindows() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JTable table = new JTable(new Object[][] {}, new String[] {"MESSAGE", "LEVEL"});
            table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
            table.getColumn("LEVEL").setPreferredWidth(90);
            table.setSize(600, 100);
            JSortTable.layoutMessage(table);
            assertEquals(510, table.getColumn("MESSAGE").getWidth());
            assertEquals(90, table.getColumn("LEVEL").getWidth());
            table.setSize(100, 100);
            JSortTable.layoutMessage(table);
            assertEquals(75, table.getColumn("MESSAGE").getWidth());
        });
    }
}

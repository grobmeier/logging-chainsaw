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
package org.apache.log4j.chainsaw.logui;

import java.util.ArrayList;
import java.util.List;
import org.apache.log4j.chainsaw.ChainsawEventBatchListener;
import org.apache.log4j.chainsaw.logevents.ChainsawLoggingEvent;
import org.apache.log4j.rule.Rule;

/** Source panels forward accepted batches on the same Swing thread that takes the history snapshot. */
final class ExpressionTabs implements ChainsawEventBatchListener {
    private final List<ChainsawEventBatchListener> tabs = new ArrayList<>();

    void add(Rule rule, ChainsawEventBatchListener tab) {
        tabs.add(events -> {
            List<ChainsawLoggingEvent> matches = new ArrayList<>();
            for (ChainsawLoggingEvent event : events) {
                if (rule.evaluate(event, null)) {
                    matches.add(event);
                }
            }
            if (!matches.isEmpty()) {
                tab.receiveChainsawEventBatch(matches);
            }
        });
    }

    @Override
    public void receiveChainsawEventBatch(List<ChainsawLoggingEvent> events) {
        for (ChainsawEventBatchListener tab : tabs) {
            tab.receiveChainsawEventBatch(events);
        }
    }
}

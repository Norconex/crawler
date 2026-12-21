/* Copyright 2026 Norconex Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.norconex.crawler.core.cmd.crawl;

/**
 * Thrown when a deletion request was refused by {@link DeletionGuard}. The
 * document being processed is then left as it is, for the crawl session to
 * resume with it.
 */
public class DeletionLimitException extends ProcessingHaltedException {

    private static final long serialVersionUID = 1L;

    public DeletionLimitException(String message) {
        super(message);
    }
}

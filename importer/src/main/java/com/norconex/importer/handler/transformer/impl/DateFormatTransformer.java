/* Copyright 2014-2024 Norconex Inc.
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
package com.norconex.importer.handler.transformer.impl;

import static java.util.Optional.ofNullable;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.apache.commons.lang3.StringUtils;

import com.norconex.commons.lang.collection.CollectionUtil;
import com.norconex.importer.handler.ConfigurableDocHandler;
import com.norconex.commons.lang.map.PropertySetter;
import com.norconex.commons.lang.time.ZonedDateTimeParser;
import com.norconex.importer.handler.DocHandlerContext;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;

/**
 * <p>Formats a date from any given format to a format of choice, as per the
 * formatting options found on {@link ZonedDateTimeParser} with the addition
 * of the format "EPOCH", which represents the difference, measured in
 * milliseconds, between the date and midnight, January 1, 1970.
 * The default format
 * for <code>fromFormat</code> or <code>toFormat</code> when not specified
 * is EPOCH.</p>
 *
 * <p>When omitting the <code>toField</code>, the value will replace the one
 * in the same field.</p>
 *
 * <h2>Storing values in an existing field</h2>
 * <p>
 * If a target field with the same name already exists for a document,
 * values will be added to the end of the existing value list.
 * It is possible to change this default behavior
 * with {@link DateFormatTransformerConfig#setOnSet(PropertySetter)}.
 * </p>
 *
 * <p>Can be used both as a pre-parse or post-parse handler.</p>
 *
 * <p>It is possible to specify a locale used for parsing and formatting dates.
 * The locale is the ISO two-letter language code, with an optional
 * ISO country code, separated with an underscore (e.g., "fr" for French,
 * "fr_CA" for Canadian French). When no locale is specified, the default is
 * English.</p>
 *
 * <p>
 * Multiple <code>fromFormat</code> values can be specified. Each formats will
 * be tried in the order provided and the first format that succeed in
 * parsing a date will be used.
 * A date will be considered "bad" only if none of the formats could parse the
 * date.
 * </p>
 *
 * <p>
 * The following converts a date that is sometimes obtained from the
 * HTTP header "Last-Modified" and sometimes is an EPOCH date,
 * into an Apache Solr date format:
 * </p>
 *
 * @see <a href="https://crawler.norconex.com/docs/reference/importer/DateFormatTransformer">
 *      DateFormatTransformer configuration reference</a>
 */
@SuppressWarnings("javadoc")

@Data
@Slf4j
public class DateFormatTransformer
        implements ConfigurableDocHandler<DateFormatTransformerConfig> {

    private final DateFormatTransformerConfig configuration =
            new DateFormatTransformerConfig();

    @Override
    public boolean handle(DocHandlerContext docCtx) throws IOException {
        validateArguments();

        var matches = docCtx.metadata().matchKeys(
                configuration.getFieldMatcher());
        var allToDates = new ArrayList<String>();
        for (var en : matches.entrySet()) {
            var toDates = formatDates(en.getValue());
            if (StringUtils.isBlank(configuration.getToField())) {
                PropertySetter.REPLACE.apply(
                        docCtx.metadata(), en.getKey(), toDates);
            } else {
                allToDates.addAll(toDates);
            }
        }
        // All matching fields end up in the one target field, together.
        if (StringUtils.isNotBlank(configuration.getToField())
                && !matches.isEmpty()) {
            PropertySetter.orAppend(configuration.getOnSet()).apply(
                    docCtx.metadata(), configuration.getToField(), allToDates);
        }
        return true;

    }

    private List<String> formatDates(List<String> fromDates) {
        List<String> toDates = new ArrayList<>(fromDates.size());
        for (String fromDate : fromDates) {
            var toDate = formatDate(fromDate);
            if (StringUtils.isNotBlank(toDate)) {
                toDates.add(toDate);
            } else if (configuration.isKeepBadDates()) {
                toDates.add(fromDate);
            }
        }
        return toDates;
    }

    private String formatDate(String fromDate) {
        List<String> formats = new ArrayList<>();
        List<String> cfgFormat =
                new ArrayList<>(configuration.getFromFormats());
        CollectionUtil.removeNulls(cfgFormat);
        if (cfgFormat.isEmpty()) {
            formats.add("EPOCH");
        } else {
            formats.addAll(cfgFormat);
        }
        for (String fromFormat : formats) {
            try {
                var fromZdt = ZonedDateTimeParser.builder()
                        .format(nullIfEpoch(fromFormat))
                        .locale(
                                ofNullable(configuration.getFromLocale())
                                        .orElse(Locale.ENGLISH))
                        .build()
                        .parse(fromDate);
                if (nullIfEpoch(configuration.getToFormat()) == null) {
                    return Long.toString(fromZdt.toInstant().toEpochMilli());
                }
                var toDate =
                        fromZdt.format(
                                DateTimeFormatter
                                        .ofPattern(configuration.getToFormat())
                                        .localizedBy(
                                                ofNullable(
                                                        configuration
                                                                .getToLocale())
                                                                        .orElse(Locale.ENGLISH)));
                if (StringUtils.isNotBlank(toDate)) {
                    return toDate;
                }
            } catch (DateTimeException e) {
                LOG.debug(
                        "Could not parse date '{}' with format '{}' "
                                + "and locale {}.",
                        fromDate, fromFormat,
                        configuration.getFromLocale());
            }
        }
        return null;
    }

    private void validateArguments() {
        if (!configuration.getFieldMatcher().isSet()) {
            throw new IllegalArgumentException(
                    "\"fieldMatcher\" cannot be empty.");
        }
    }

    private static String nullIfEpoch(String format) {
        return "EPOCH".equalsIgnoreCase(StringUtils.trimToEmpty(format))
                ? null
                : format;
    }
}

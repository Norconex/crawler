/* Copyright 2020-2026 Norconex Inc.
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
package com.norconex.crawler.web.fetch.impl.httpclient;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.norconex.commons.lang.collection.CollectionUtil;
import com.norconex.commons.lang.net.Host;
import com.norconex.commons.lang.security.Credentials;
import com.norconex.commons.lang.text.TextMatcher;

import lombok.Data;
import lombok.experimental.Accessors;
import lombok.experimental.FieldNameConstants;

/**
 * <p>
 * Generic HTTP Fetcher authentication configuration.
 * </p>
 * @since 3.0.0
 */
@Data
@Accessors(chain = true)
@FieldNameConstants
public class HttpAuthConfig {

    public static final Duration DEFAULT_FORM_RELOGIN_MIN_INTERVAL =
            Duration.ofSeconds(30);

    /**
     * The authentication method.
     */
    private HttpAuthMethod method;

    /**
     * The URL for "form" authentication.
     * The username and password will be POSTed to this URL unless
     * {@link #setFormSelector(String)} is set, then it is assumed to be
     * the URL of the page containing the form.
     * This is used only for "form" authentication.
     */
    private String url;

    /**
     * The name of the HTML field where the username is set.
     * This is used only for "form" authentication.
     */
    private String formUsernameField;

    /**
     * The name of the HTML field where the password is set.
     * This is used only for "form" authentication.
     */
    private String formPasswordField;

    /**
     * User name and password.
     */
    private final Credentials credentials = new Credentials();

    /**
     * The host for the current authentication scope.
     * {@code null} (default value) indicates "any host" for the
     * scope.
     * Used for BASIC and DIGEST authentication.
     */
    private Host host;

    /**
     * The realm name for the current authentication scope.
     * {@code null} (default) indicates "any realm" for the scope.
     * Used for BASIC and DIGEST authentication.
     */
    private String realm;

    /**
     * The authentication form character set for the form field values.
     * Default is UTF-8.
     */
    private Charset formCharset = StandardCharsets.UTF_8;

    /**
     * The CSS selector that identifies the form in a login page.
     * When set, requires {@link #getUrl()} to be pointing to a login
     * page containing a login form.
     */
    private String formSelector;

    /**
     * Additional form parameters possibly expected by the login form.
     */
    private final Map<String, String> formParams = new HashMap<>();

    /**
     * <p>
     * A page that can only be obtained once logged in, requested right after
     * "form" authentication to confirm it worked. It must answer with a
     * 2xx status code: a redirect (usually to the login page) or an error
     * means the login failed. Redirects are not followed.
     * </p>
     * <p>
     * A login that fails (e.g., because the credentials changed) otherwise
     * goes unnoticed: the crawler carries on without being logged in, and
     * every document behind the login could be deleted (as redirected or
     * not found) or overwritten (with the content of the login page).
     * When the login cannot be confirmed, the crawler stops before
     * processing any document.
     * </p>
     * <p>
     * Optional. Used only for "form" authentication.
     * </p>
     * @see #setFormSuccessText(TextMatcher)
     */
    private String formSuccessUrl;

    /**
     * <p>
     * Text the response must contain for "form" authentication to be
     * considered successful (e.g., the user name or a "Log out" link
     * shown only once logged in). It is checked against the
     * {@link #getFormSuccessUrl()} page when one is set, or against the
     * response to the login form submission otherwise. To instead require
     * text to be absent (e.g., the login form or an error message), negate
     * the matcher. When the login cannot be confirmed, the crawler stops
     * before processing any document.
     * </p>
     * <p>
     * Optional. Used only for "form" authentication.
     * </p>
     */
    private TextMatcher formSuccessText = new TextMatcher();

    /**
     * <p>
     * Text that, when found in a fetched page, tells the "form"
     * authentication session ended (e.g., timed out) and the login page was
     * returned instead. The crawler then logs in again and fetches the page
     * again. Without it, the end of a session is recognized from a 401
     * status code or a redirect to the login {@link #getUrl()} only, which
     * suits sites that do not answer with the login page directly.
     * </p>
     * <p>
     * Optional. Used only for "form" authentication.
     * </p>
     */
    private TextMatcher formLoggedOutText = new TextMatcher();

    /**
     * <p>
     * Minimum time between two logins when the "form" authentication session
     * ends during a crawl. A page that looks logged out sooner than that
     * after the last login is kept as fetched (e.g., one the user really is
     * not allowed to see), rather than logging in again. Zero or
     * {@code null} means no minimum.
     * </p>
     * <p>
     * Default is 30 seconds. Used only for "form" authentication.
     * </p>
     */
    private Duration formReloginMinInterval =
            DEFAULT_FORM_RELOGIN_MIN_INTERVAL;

    /**
     * The NTLM authentication workstation name.
     */
    private String workstation;

    /**
     * Gets the NTLM authentication domain.
     */
    private String domain;

    /**
     * Kerberos/SPNEGO configuration. Required when using
     * {@link HttpAuthMethod#SPNEGO} or
     * {@link HttpAuthMethod#KERBEROS}.
     */
    private KerberosConfig kerberosConfig;

    /**
     * Whether to perform preemptive authentication
     * (valid for "basic" authentication method).
     */
    private boolean preemptive;

    public Credentials getCredentials() {
        return credentials;
    }

    public void setCredentials(Credentials authCredentials) {
        credentials.copyFrom(authCredentials);
    }

    /**
     * Sets an authentication form parameter (equivalent to "input" or other
     * fields in HTML forms).
     * @param name form parameter name
     * @param value form parameter value
     */
    @JsonIgnore
    public void setFormParam(String name, String value) {
        formParams.put(name, value);
    }

    /**
     * Sets authentication form parameters (equivalent to "input" or other
     * fields in HTML forms).
     * @param params map of form parameter names and values
     */
    public void setFormParams(Map<String, String> params) {
        CollectionUtil.setAll(formParams, params);
    }

    /**
     * Gets an authentication form parameter (equivalent to "input" or other
     * fields in HTML forms).
     * @param name form parameter name
     * @return form parameter value or {@code null} if
     *         no match is found
     */
    @JsonIgnore
    public String getFormParam(String name) {
        return formParams.get(name);
    }

    /**
     * Gets all authentication form parameters (equivalent to "input" or other
     * fields in HTML forms).
     * @return form parameters map (name and value)
     */
    public Map<String, String> getFormParams() {
        return new HashMap<>(formParams);
    }

    /**
     * Gets all authentication form parameter names. If no form parameters
     * are set, it returns an empty array.
     * @return HTTP request header names
     */
    @JsonIgnore
    public List<String> getFormParamNames() {
        return Collections.unmodifiableList(
                new ArrayList<>(formParams.keySet()));
    }
}

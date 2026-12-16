/*
 * Copyright (c) 2010-2026. Axon Framework
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.axonframework.extension.spring.authorization;

import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.GenericCommandMessage;
import org.axonframework.messaging.core.MessageDispatchInterceptorChain;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.security.Principal;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating which {@code username} the {@link MessageAuthorizationDispatchInterceptor} stores for the
 * {@link Authentication} types a Spring Security application produces, and that no secret of the principal ends up
 * in the metadata.
 */
class MessageAuthorizationDispatchInterceptorPrincipalTest {

    private static final String SECRET = "secret-value-42";

    /**
     * Constructed the way a user of 5.4 or earlier had to, with the Spring Boot default general converter.
     */
    @SuppressWarnings({"deprecation", "removal"})
    private final MessageAuthorizationDispatchInterceptor<CommandMessage> testSubject =
            new MessageAuthorizationDispatchInterceptor<>(new JacksonConverter());

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void userDetailsPrincipalStoresUsernameOnly() {
        User user = (User) User.withUsername("alice").password("{noop}" + SECRET).roles("USER").build();

        assertUsernameWithoutSecret(UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities()),
                                    "alice");
    }

    @Test
    void jwtPrincipalStoresSubjectOnly() {
        Jwt jwt = Jwt.withTokenValue(SECRET)
                     .header("alg", "none")
                     .subject("alice")
                     .issuedAt(Instant.parse("2026-12-17T10:00:00Z"))
                     .expiresAt(Instant.parse("2026-12-17T11:00:00Z"))
                     .build();

        assertUsernameWithoutSecret(new JwtAuthenticationToken(jwt, AuthorityUtils.createAuthorityList("SCOPE_read")),
                                    "alice");
    }

    @Test
    void oidcUserPrincipalStoresSubjectOnly() {
        OidcIdToken idToken = new OidcIdToken(SECRET,
                                              Instant.parse("2026-12-17T10:00:00Z"),
                                              Instant.parse("2026-12-17T11:00:00Z"),
                                              Map.of("sub", "alice"));
        var authorities = AuthorityUtils.createAuthorityList("OIDC_USER");
        var oidcUser = new DefaultOidcUser(authorities, idToken);

        assertUsernameWithoutSecret(new OAuth2AuthenticationToken(oidcUser, authorities, "idp"), "alice");
    }

    @Test
    void anonymousPrincipalStoresAnonymousUser() {
        assertUsernameWithoutSecret(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")
        ), "anonymousUser");
    }

    @Test
    void customJavaSecurityPrincipalStoresItsName() {
        assertUsernameWithoutSecret(UsernamePasswordAuthenticationToken.authenticated(
                new NamedAppUser("alice", SECRET), null, AuthorityUtils.createAuthorityList("ROLE_USER")
        ), "alice");
    }

    @Test
    void customRecordPrincipalStoresNoSecret() {
        assertUsernameWithoutSecret(UsernamePasswordAuthenticationToken.authenticated(
                new AppUser("alice", SECRET), null, AuthorityUtils.createAuthorityList("ROLE_USER")
        ), "alice");
    }

    private void assertUsernameWithoutSecret(Authentication authentication, String expectedUsername) {
        // given
        SecurityContextHolder.getContext().setAuthentication(authentication);

        // when
        CommandMessage result = intercept();

        // then
        System.out.println("PROBE " + authentication.getClass().getSimpleName() + " / "
                                   + authentication.getPrincipal().getClass().getSimpleName()
                                   + " -> username=" + result.metadata().get("username"));
        assertThat(result.metadata().values()).noneMatch(value -> value.contains(SECRET));
        assertThat(result.metadata().get("username")).isEqualTo(expectedUsername);
    }

    private CommandMessage intercept() {
        CommandMessage message = new GenericCommandMessage(new MessageType("command"), "payload");
        AtomicReference<CommandMessage> proceeded = new AtomicReference<>();
        MessageDispatchInterceptorChain<CommandMessage> chain = (msg, ctx) -> {
            proceeded.set(msg);
            return MessageStream.empty();
        };
        testSubject.interceptOnDispatch(message, null, chain);
        return proceeded.get();
    }

    record AppUser(String name, String token) {

    }

    record NamedAppUser(String name, String token) implements Principal {

        @Override
        public String getName() {
            return name;
        }
    }
}

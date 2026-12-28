/**
 *    Copyright 2016 Sven Loesekann

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
 */
package ch.xxx.trader.usecase.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.SecretKey;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import ch.xxx.trader.domain.common.JwtUtils;
import ch.xxx.trader.domain.common.Role;
import ch.xxx.trader.domain.exceptions.AuthenticationException;
import ch.xxx.trader.domain.exceptions.JwtTokenValidationException;
import ch.xxx.trader.domain.model.entity.RevokedToken;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.WeakKeyException;

public class JwtTokenServiceTest {
	private static final String SECRET = Base64.getUrlEncoder().withoutPadding()
			.encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
	private static final long VALIDITY_IN_MILLISECONDS = 60_000L;
	private static final String USERNAME = "TestUser";

	private JwtTokenService jwtTokenService;

	@BeforeEach
	public void init() {
		this.jwtTokenService = new JwtTokenService();
		ReflectionTestUtils.setField(this.jwtTokenService, "secretKey", SECRET);
		ReflectionTestUtils.setField(this.jwtTokenService, "validityInMilliseconds", VALIDITY_IN_MILLISECONDS);
		this.jwtTokenService.init();
	}

	@Test
	public void initRejectsInvalidBase64Secret() {
		JwtTokenService service = new JwtTokenService();
		ReflectionTestUtils.setField(service, "secretKey", "%");

		assertThrows(IllegalArgumentException.class, service::init);
	}

	@Test
	public void initRejectsTooShortSecret() {
		JwtTokenService service = new JwtTokenService();
		String shortSecret = Base64.getUrlEncoder().withoutPadding()
				.encodeToString("short".getBytes(StandardCharsets.UTF_8));
		ReflectionTestUtils.setField(service, "secretKey", shortSecret);

		assertThrows(WeakKeyException.class, service::init);
	}

	@Test
	public void updateLoggedOutUsersReplacesPreviousEntries() {
		String aliceToken = this.jwtTokenService.createToken("alice", List.of(Role.USERS));
		String bobToken = this.jwtTokenService.createToken("bob", List.of(Role.USERS));
		String aliceUuid = uuidOf(aliceToken);
		String bobUuid = uuidOf(bobToken);

		this.jwtTokenService.updateLoggedOutUsers(List.of(revoked("alice", aliceUuid), revoked("bob", bobUuid)));
		assertFalse(this.jwtTokenService.validateToken(aliceToken));
		assertFalse(this.jwtTokenService.validateToken(bobToken));

		this.jwtTokenService.updateLoggedOutUsers(List.of(revoked("bob", bobUuid)));
		assertTrue(this.jwtTokenService.validateToken(aliceToken));
		assertFalse(this.jwtTokenService.validateToken(bobToken));

		this.jwtTokenService.updateLoggedOutUsers(List.of());
		assertTrue(this.jwtTokenService.validateToken(aliceToken));
		assertTrue(this.jwtTokenService.validateToken(bobToken));
	}

	@Test
	public void createTokenPopulatesAllClaimsAndAuthorities() {
		long before = System.currentTimeMillis();
		String token = this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS, Role.GUEST));
		long after = System.currentTimeMillis();
		long beforeSecond = before / 1000;
		long afterSecond = after / 1000;

		Claims claims = parseClaims(token);
		long issuedAt = claims.getIssuedAt().getTime();
		long expiration = claims.getExpiration().getTime();
		long lastMessage = ((Number) claims.get(JwtUtils.TOKENLASTMSGKEY)).longValue();
		String uuid = claims.get(JwtUtils.UUID, String.class);

		assertEquals(USERNAME, claims.getSubject());
		assertEquals(USERNAME, this.jwtTokenService.getUsername(token));
		assertTrue(issuedAt / 1000 >= beforeSecond && issuedAt / 1000 <= afterSecond);
		assertEquals(VALIDITY_IN_MILLISECONDS, expiration - issuedAt);
		assertTrue(lastMessage >= before && lastMessage <= after);
		assertNotNull(uuid);
		assertEquals(uuid, UUID.fromString(uuid).toString());
		assertEquals(
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name()),
						Map.of(JwtUtils.AUTHORITY, Role.GUEST.name())),
				new ArrayList<>(authClaim(token)));
		assertEquals(List.of(Role.USERS, Role.GUEST), new ArrayList<>(this.jwtTokenService.getAuthorities(token)));
	}

	@Test
	public void createTokenWithEmptyRolesProducesEmptyAuthorities() {
		String token = this.jwtTokenService.createToken(USERNAME, List.of());

		Claims claims = parseClaims(token);
		assertEquals(USERNAME, claims.getSubject());
		assertEquals(VALIDITY_IN_MILLISECONDS,
				claims.getExpiration().getTime() - claims.getIssuedAt().getTime());
		assertTrue(authClaim(token).isEmpty());
		assertTrue(this.jwtTokenService.getAuthorities(token).isEmpty());
	}

	@Test
	public void createTokenSkipsNullRolesAndHandlesNullRoleList() {
		String tokenWithNullRole = this.jwtTokenService.createToken(USERNAME,
				Arrays.asList(Role.USERS, null, Role.GUEST));

		assertEquals(List.of(Role.USERS, Role.GUEST),
				new ArrayList<>(this.jwtTokenService.getAuthorities(tokenWithNullRole)));
		assertEquals(
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name()),
						Map.of(JwtUtils.AUTHORITY, Role.GUEST.name())),
				new ArrayList<>(authClaim(tokenWithNullRole)));

		String tokenWithNullList = this.jwtTokenService.createToken(USERNAME, null);

		assertEquals(USERNAME, parseClaims(tokenWithNullList).getSubject());
		assertTrue(authClaim(tokenWithNullList).isEmpty());
		assertTrue(this.jwtTokenService.getAuthorities(tokenWithNullList).isEmpty());
	}

	@Test
	public void createTokenGeneratesUniqueUuids() {
		String firstToken = this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS));
		String secondToken = this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS));

		assertNotEquals(uuidOf(firstToken), uuidOf(secondToken));
	}

	@Test
	public void getClaimsWithEmptyOptionalReturnsEmpty() {
		assertFalse(this.jwtTokenService.getClaims(Optional.empty()).isPresent());
	}

	@Test
	public void getClaimsWithValidTokenReturnsPayload() {
		String token = this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS));

		Optional<Jws<Claims>> result = this.jwtTokenService.getClaims(Optional.of(token));

		assertTrue(result.isPresent());
		assertEquals(USERNAME, result.get().getPayload().getSubject());
		assertEquals(uuidOf(token), result.get().getPayload().get(JwtUtils.UUID, String.class));
	}

	@Test
	public void getClaimsWithMalformedOrWronglySignedTokenThrowsJwtException() {
		assertThrows(JwtException.class, () -> this.jwtTokenService.getClaims(Optional.of("not-a-jwt")));
		assertThrows(JwtException.class,
				() -> this.jwtTokenService.getClaims(Optional.of(wrongKeyToken())));
	}

	@Test
	public void getClaimsWithExpiredTokenThrowsExpiredJwtException() {
		assertThrows(ExpiredJwtException.class,
				() -> this.jwtTokenService.getClaims(Optional.of(expiredToken())));
	}

	@Test
	public void getUserAuthenticationTokenWithUsersRoleReturnsAuthorities() {
		String token = createValidToken();

		UsernamePasswordAuthenticationToken authentication = this.jwtTokenService
				.getUserAuthenticationToken(token);

		assertEquals(USERNAME, authentication.getName());
		assertEquals("", authentication.getCredentials());
		assertTrue(authentication.isAuthenticated());
		assertEquals(List.of(Role.USERS.name()), authorityNames(authentication));
	}

	@Test
	public void getUserAuthenticationTokenWithGuestRoleUsesGuestBranch() {
		String token = this.jwtTokenService.createToken(USERNAME, List.of(Role.GUEST));

		UsernamePasswordAuthenticationToken authentication = this.jwtTokenService
				.getUserAuthenticationToken(token);

		assertEquals(USERNAME, authentication.getName());
		assertNull(authentication.getCredentials());
		assertFalse(authentication.isAuthenticated());
		assertTrue(authentication.getAuthorities().isEmpty());
	}

	@Test
	public void getUserAuthenticationTokenWithMixedRolesUsesGuestBranch() {
		String token = this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS, Role.GUEST));

		UsernamePasswordAuthenticationToken authentication = this.jwtTokenService
				.getUserAuthenticationToken(token);

		assertEquals(USERNAME, authentication.getName());
		assertNull(authentication.getCredentials());
		assertFalse(authentication.isAuthenticated());
		assertTrue(authentication.getAuthorities().isEmpty());
	}

	@Test
	public void getUserAuthenticationTokenWithUnknownRoleUsesGuestBranch() {
		String token = customToken(USERNAME, UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, "UNKNOWN")));

		UsernamePasswordAuthenticationToken authentication = this.jwtTokenService
				.getUserAuthenticationToken(token);

		assertEquals(USERNAME, authentication.getName());
		assertNull(authentication.getCredentials());
		assertFalse(authentication.isAuthenticated());
		assertTrue(authentication.getAuthorities().isEmpty());
	}

	@Test
	public void getUserAuthenticationTokenWithEmptyRolesReturnsAuthenticatedTokenWithoutAuthorities() {
		String token = this.jwtTokenService.createToken(USERNAME, List.of());

		UsernamePasswordAuthenticationToken authentication = this.jwtTokenService
				.getUserAuthenticationToken(token);

		assertEquals(USERNAME, authentication.getName());
		assertEquals("", authentication.getCredentials());
		assertTrue(authentication.isAuthenticated());
		assertTrue(authentication.getAuthorities().isEmpty());
	}

	@Test
	public void getUserAuthenticationTokenWithInvalidTokenThrowsJwtException() {
		assertThrows(JwtException.class, () -> this.jwtTokenService.getUserAuthenticationToken("not-a-jwt"));
		assertThrows(JwtException.class, () -> this.jwtTokenService.getUserAuthenticationToken(wrongKeyToken()));
	}

	@Test
	public void getAuthoritiesReturnsKnownRolesInClaimOrder() {
		String token = this.jwtTokenService.createToken(USERNAME,
				List.of(Role.USERS, Role.GUEST, Role.USERS));

		assertEquals(List.of(Role.USERS, Role.GUEST, Role.USERS),
				new ArrayList<>(this.jwtTokenService.getAuthorities(token)));
	}

	@Test
	public void getAuthoritiesMapsUnknownMissingAndWrongCaseRolesToGuest() {
		String token = customToken(USERNAME, UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name()),
						Map.of(JwtUtils.AUTHORITY, "UNKNOWN"),
						Map.of(),
						Map.of(JwtUtils.AUTHORITY, "users")));

		assertEquals(List.of(Role.USERS, Role.GUEST, Role.GUEST, Role.GUEST),
				new ArrayList<>(this.jwtTokenService.getAuthorities(token)));
	}

	@Test
	public void getAuthoritiesWithEmptyClaimReturnsEmptyCollection() {
		String token = customToken(USERNAME, UUID.randomUUID().toString(), List.of());

		assertTrue(this.jwtTokenService.getAuthorities(token).isEmpty());
	}

	@Test
	public void getAuthoritiesRejectsInvalidToken() {
		assertThrows(JwtException.class, () -> this.jwtTokenService.getAuthorities("not-a-jwt"));
		assertThrows(JwtException.class, () -> this.jwtTokenService.getAuthorities(wrongKeyToken()));
		assertThrows(ExpiredJwtException.class, () -> this.jwtTokenService.getAuthorities(expiredToken()));
	}

	@Test
	public void getAuthenticationWithUsersRoleReturnsAuthorities() {
		String token = createValidToken();

		Authentication authentication = this.jwtTokenService.getAuthentication(token);

		assertInstanceOf(UsernamePasswordAuthenticationToken.class, authentication);
		assertEquals(USERNAME, authentication.getName());
		assertEquals("", authentication.getCredentials());
		assertTrue(authentication.isAuthenticated());
		assertEquals(List.of(Role.USERS.name()), authorityNames(authentication));
	}

	@Test
	public void getAuthenticationWithGuestRoleUsesGuestBranch() {
		String token = this.jwtTokenService.createToken(USERNAME, List.of(Role.GUEST));

		Authentication authentication = this.jwtTokenService.getAuthentication(token);

		assertEquals(USERNAME, authentication.getName());
		assertNull(authentication.getCredentials());
		assertFalse(authentication.isAuthenticated());
		assertTrue(authentication.getAuthorities().isEmpty());
	}

	@Test
	public void getAuthenticationWithMixedRolesUsesGuestBranch() {
		String token = this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS, Role.GUEST));

		Authentication authentication = this.jwtTokenService.getAuthentication(token);

		assertEquals(USERNAME, authentication.getName());
		assertNull(authentication.getCredentials());
		assertFalse(authentication.isAuthenticated());
		assertTrue(authentication.getAuthorities().isEmpty());
	}

	@Test
	public void getAuthenticationWithUnknownRoleUsesGuestBranch() {
		String token = customToken(USERNAME, UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, "UNKNOWN")));

		Authentication authentication = this.jwtTokenService.getAuthentication(token);

		assertEquals(USERNAME, authentication.getName());
		assertNull(authentication.getCredentials());
		assertFalse(authentication.isAuthenticated());
		assertTrue(authentication.getAuthorities().isEmpty());
	}

	@Test
	public void getAuthenticationWithEmptyRolesReturnsEmptyAuthorities() {
		String token = this.jwtTokenService.createToken(USERNAME, List.of());

		Authentication authentication = this.jwtTokenService.getAuthentication(token);

		assertEquals(USERNAME, authentication.getName());
		assertEquals("", authentication.getCredentials());
		assertTrue(authentication.isAuthenticated());
		assertTrue(authentication.getAuthorities().isEmpty());
	}

	@Test
	public void getAuthenticationWithInvalidTokenThrowsJwtException() {
		assertThrows(JwtException.class, () -> this.jwtTokenService.getAuthentication("not-a-jwt"));
		assertThrows(JwtException.class, () -> this.jwtTokenService.getAuthentication(wrongKeyToken()));
	}

	@Test
	public void getUsernameReturnsSubject() {
		assertEquals(USERNAME, this.jwtTokenService.getUsername(createValidToken()));
	}

	@Test
	public void getUsernameReturnsNullWhenSubjectIsMissing() {
		String token = customToken(null, UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));

		assertNull(this.jwtTokenService.getUsername(token));
	}

	@Test
	public void getUsernameRejectsInvalidTokens() {
		assertThrows(JwtException.class, () -> this.jwtTokenService.getUsername("not-a-jwt"));
		assertThrows(JwtException.class, () -> this.jwtTokenService.getUsername(wrongKeyToken()));
		assertThrows(ExpiredJwtException.class, () -> this.jwtTokenService.getUsername(expiredToken()));
	}

	@Test
	public void getUuidReturnsUuid() {
		String token = createValidToken();

		assertEquals(uuidOf(token), this.jwtTokenService.getUuid(token));
	}

	@Test
	public void getUuidRejectsRevokedToken() {
		String token = createValidToken();
		String uuid = uuidOf(token);
		revoke(USERNAME, uuid);

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.getUuid(token));

		assertEquals("Invalid JWT token", exception.getMessage());
		assertNull(exception.getCause());
		assertFalse(this.jwtTokenService.validateToken(token));
	}

	@Test
	public void getUuidRejectsTokenWithoutUuid() {
		String token = customToken(USERNAME, null, List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.getUuid(token));

		assertEquals("Invalid JWT token", exception.getMessage());
		assertNull(exception.getCause());
	}

	@Test
	public void getUuidRejectsTokenWithoutSubject() {
		String token = customToken(null, UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.getUuid(token));

		assertEquals("Invalid JWT token", exception.getMessage());
		assertNull(exception.getCause());
	}

	@Test
	public void getUuidRejectsInvalidTokens() {
		assertThrows(JwtTokenValidationException.class, () -> this.jwtTokenService.getUuid("not-a-jwt"));
		assertThrows(JwtTokenValidationException.class, () -> this.jwtTokenService.getUuid(wrongKeyToken()));
		assertThrows(JwtTokenValidationException.class, () -> this.jwtTokenService.getUuid(expiredToken()));
		assertThrows(JwtTokenValidationException.class, () -> this.jwtTokenService.getUuid(null));
		assertThrows(JwtTokenValidationException.class, () -> this.jwtTokenService.getUuid(""));
	}

	@Test
	public void refreshTokenPreservesClaimsAndExtendsValidity() {
		Date oldIssuedAt = new Date(System.currentTimeMillis() - 20_000L);
		Date oldExpiration = new Date(System.currentTimeMillis() + 20_000L);
		String oldUuid = UUID.randomUUID().toString();
		String token = customToken(USERNAME, oldUuid,
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name()),
						Map.of(JwtUtils.AUTHORITY, Role.GUEST.name())),
				oldIssuedAt, oldExpiration);
		Claims oldClaims = parseClaims(token);
		long before = Instant.now().getEpochSecond();

		String refreshedToken = this.jwtTokenService.refreshToken(token);

		long after = Instant.now().getEpochSecond();
		Claims refreshedClaims = parseClaims(refreshedToken);
		long issuedAt = refreshedClaims.getIssuedAt().toInstant().getEpochSecond();
		long expiresIn = refreshedClaims.getExpiration().toInstant().getEpochSecond() - issuedAt;
		assertNotEquals(token, refreshedToken);
		assertEquals(USERNAME, refreshedClaims.getSubject());
		assertEquals(oldUuid, refreshedClaims.get(JwtUtils.UUID, String.class));
		assertEquals(new ArrayList<>(authClaim(token)), new ArrayList<>(authClaim(refreshedToken)));
		assertTrue(issuedAt >= before && issuedAt <= after);
		assertTrue(expiresIn >= VALIDITY_IN_MILLISECONDS / 1000 && expiresIn <= VALIDITY_IN_MILLISECONDS / 1000 + 1);
		assertTrue(refreshedClaims.getExpiration().after(oldClaims.getExpiration()));
	}

	@Test
	public void refreshTokenThrowsAuthenticationExceptionWhenGetClaimsReturnsEmpty() {
		String token = createValidToken();
		JwtTokenService spy = Mockito.spy(this.jwtTokenService);
		Mockito.doReturn(Optional.empty()).when(spy).getClaims(Optional.of(token));

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> spy.refreshToken(token));

		assertEquals("Invalid token claims", exception.getMessage());
		assertNull(exception.getCause());
	}

	@Test
	public void refreshTokenRejectsRevokedToken() {
		String uuid = UUID.randomUUID().toString();
		String token = customToken(USERNAME, uuid, List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())),
				new Date(System.currentTimeMillis() - 20_000L), new Date(System.currentTimeMillis() + 20_000L));
		revoke(USERNAME, uuid);

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.refreshToken(token));

		assertEquals("Invalid JWT token", exception.getMessage());
		assertNull(exception.getCause());
		assertFalse(this.jwtTokenService.validateToken(token));
	}

	@Test
	public void refreshTokenRejectsExpiredToken() {
		JwtTokenValidationException exception = assertThrows(JwtTokenValidationException.class,
				() -> this.jwtTokenService.refreshToken(expiredToken()));

		assertEquals("Expired or invalid JWT token", exception.getMessage());
		assertInstanceOf(ExpiredJwtException.class, exception.getCause());
	}

	@Test
	public void refreshTokenRejectsMalformedWronglySignedAndEmptyTokens() {
		JwtTokenValidationException malformed = assertThrows(JwtTokenValidationException.class,
				() -> this.jwtTokenService.refreshToken("not-a-jwt"));
		JwtTokenValidationException wrongKey = assertThrows(JwtTokenValidationException.class,
				() -> this.jwtTokenService.refreshToken(wrongKeyToken()));
		JwtTokenValidationException nullToken = assertThrows(JwtTokenValidationException.class,
				() -> this.jwtTokenService.refreshToken(null));

		assertInstanceOf(JwtException.class, malformed.getCause());
		assertInstanceOf(JwtException.class, wrongKey.getCause());
		assertInstanceOf(IllegalArgumentException.class, nullToken.getCause());
	}

	@Test
	public void refreshTokenRejectsTokenWithoutSubjectOrUuid() {
		String withoutSubject = customToken(null, UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));
		String withoutUuid = customToken(USERNAME, null,
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));

		AuthenticationException subjectException = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.refreshToken(withoutSubject));
		AuthenticationException uuidException = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.refreshToken(withoutUuid));

		assertEquals("Invalid JWT token", subjectException.getMessage());
		assertEquals("Invalid JWT token", uuidException.getMessage());
	}

	@Test
	public void resolveTokenFromRequestReturnsBearerToken() {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.addHeader("Authorization", "Bearer abc");

		assertEquals("abc", this.jwtTokenService.resolveToken(request));
	}

	@Test
	public void resolveTokenFromRequestReturnsNullWhenHeaderMissingOrNotBearer() {
		MockHttpServletRequest missingHeader = new MockHttpServletRequest();
		MockHttpServletRequest nonBearerHeader = new MockHttpServletRequest();
		nonBearerHeader.addHeader("Authorization", "Basic abc");
		MockHttpServletRequest lowerCaseHeader = new MockHttpServletRequest();
		lowerCaseHeader.addHeader("Authorization", "bearer abc");
		MockHttpServletRequest withoutSpace = new MockHttpServletRequest();
		withoutSpace.addHeader("Authorization", "Bearer");

		assertNull(this.jwtTokenService.resolveToken(missingHeader));
		assertNull(this.jwtTokenService.resolveToken(nonBearerHeader));
		assertNull(this.jwtTokenService.resolveToken(lowerCaseHeader));
		assertNull(this.jwtTokenService.resolveToken(withoutSpace));
	}

	@Test
	public void resolveTokenFromRequestReturnsEmptyStringForBareBearerPrefix() {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.addHeader("Authorization", "Bearer ");

		assertEquals("", this.jwtTokenService.resolveToken(request));
	}

	@Test
	public void resolveTokenFromStringHandlesNullNonBearerAndBearerValues() {
		assertTrue(this.jwtTokenService.resolveToken((String) null).isEmpty());
		assertTrue(this.jwtTokenService.resolveToken("Basic abc").isEmpty());
		assertTrue(this.jwtTokenService.resolveToken("bearer abc").isEmpty());
		assertTrue(this.jwtTokenService.resolveToken("Bearerabc").isEmpty());
		assertEquals(Optional.of("abc"), this.jwtTokenService.resolveToken("Bearer abc"));
		assertEquals(Optional.of(""), this.jwtTokenService.resolveToken("Bearer "));
	}

	@Test
	public void validateTokenReturnsTrueForValidToken() {
		assertTrue(this.jwtTokenService.validateToken(createValidToken()));
		assertTrue(this.jwtTokenService.validateToken(customToken(USERNAME, UUID.randomUUID().toString(), null)));
	}

	@Test
	public void validateTokenMatchesUsernameCaseInsensitively() {
		String token = this.jwtTokenService.createToken("Alice", List.of(Role.USERS));
		this.jwtTokenService.updateLoggedOutUsers(List.of(revoked("alice", uuidOf(token))));

		assertFalse(this.jwtTokenService.validateToken(token));
	}

	@Test
	public void validateTokenMatchesUuidCaseSensitively() {
		String uuid = UUID.randomUUID().toString();
		String token = customToken("Alice", uuid, List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));
		this.jwtTokenService.updateLoggedOutUsers(List.of(revoked("alice", uuid.toUpperCase())));

		assertTrue(this.jwtTokenService.validateToken(token));
	}

	@Test
	public void validateTokenMatchesUsernameAndUuidTogether() {
		String uuid = UUID.randomUUID().toString();
		String aliceToken = customToken("alice", uuid, List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));
		String otherUserToken = customToken("bob", uuid, List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));
		String otherUuidToken = customToken("alice", UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));
		this.jwtTokenService.updateLoggedOutUsers(List.of(revoked("ALICE", uuid)));

		assertFalse(this.jwtTokenService.validateToken(aliceToken));
		assertTrue(this.jwtTokenService.validateToken(otherUserToken));
		assertTrue(this.jwtTokenService.validateToken(otherUuidToken));
	}

	@Test
	public void validateTokenReturnsFalseWhenTokenMatchesSecondRevokedEntry() {
		String aliceToken = this.jwtTokenService.createToken("alice", List.of(Role.USERS));
		String bobToken = this.jwtTokenService.createToken("bob", List.of(Role.USERS));
		String carolToken = this.jwtTokenService.createToken("carol", List.of(Role.USERS));
		this.jwtTokenService.updateLoggedOutUsers(List.of(revoked("alice", uuidOf(aliceToken)),
				revoked("bob", uuidOf(bobToken))));

		assertFalse(this.jwtTokenService.validateToken(aliceToken));
		assertFalse(this.jwtTokenService.validateToken(bobToken));
		assertTrue(this.jwtTokenService.validateToken(carolToken));
	}

	@Test
	public void validateTokenRejectsTokenWithoutSubject() {
		String token = customToken(null, UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.validateToken(token));

		assertEquals("Invalid JWT token", exception.getMessage());
		assertNull(exception.getCause());
	}

	@Test
	public void validateTokenRejectsTokenWithoutUuid() {
		String token = customToken(USERNAME, null, List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())));

		AuthenticationException exception = assertThrows(AuthenticationException.class,
				() -> this.jwtTokenService.validateToken(token));

		assertEquals("Invalid JWT token", exception.getMessage());
		assertNull(exception.getCause());
	}

	@Test
	public void validateTokenWrapsExpiredToken() {
		JwtTokenValidationException exception = assertThrows(JwtTokenValidationException.class,
				() -> this.jwtTokenService.validateToken(expiredToken()));

		assertEquals("Expired or invalid JWT token", exception.getMessage());
		assertInstanceOf(ExpiredJwtException.class, exception.getCause());
	}

	@Test
	public void validateTokenWrapsMalformedToken() {
		JwtTokenValidationException exception = assertThrows(JwtTokenValidationException.class,
				() -> this.jwtTokenService.validateToken("not-a-jwt"));

		assertEquals("Expired or invalid JWT token", exception.getMessage());
		assertInstanceOf(JwtException.class, exception.getCause());
	}

	@Test
	public void validateTokenWrapsWronglySignedToken() {
		JwtTokenValidationException exception = assertThrows(JwtTokenValidationException.class,
				() -> this.jwtTokenService.validateToken(wrongKeyToken()));

		assertEquals("Expired or invalid JWT token", exception.getMessage());
		assertInstanceOf(JwtException.class, exception.getCause());
	}

	@Test
	public void validateTokenWrapsTamperedToken() {
		JwtTokenValidationException exception = assertThrows(JwtTokenValidationException.class,
				() -> this.jwtTokenService.validateToken(tamperedToken()));

		assertEquals("Expired or invalid JWT token", exception.getMessage());
		assertInstanceOf(JwtException.class, exception.getCause());
	}

	@Test
	public void validateTokenWrapsNullAndEmptyTokens() {
		JwtTokenValidationException nullToken = assertThrows(JwtTokenValidationException.class,
				() -> this.jwtTokenService.validateToken(null));
		JwtTokenValidationException emptyToken = assertThrows(JwtTokenValidationException.class,
				() -> this.jwtTokenService.validateToken(""));

		assertEquals("Expired or invalid JWT token", nullToken.getMessage());
		assertInstanceOf(IllegalArgumentException.class, nullToken.getCause());
		assertEquals("Expired or invalid JWT token", emptyToken.getMessage());
		assertInstanceOf(IllegalArgumentException.class, emptyToken.getCause());
	}

	private String createValidToken() {
		return this.jwtTokenService.createToken(USERNAME, List.of(Role.USERS));
	}

	private String expiredToken() {
		return customToken(USERNAME, UUID.randomUUID().toString(),
				List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())), secondsAgo(120), secondsAgo(60));
	}

	private Date secondsAgo(long seconds) {
		return Date.from(Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(seconds));
	}

	private void revoke(String username, String uuid) {
		this.jwtTokenService.updateLoggedOutUsers(List.of(revoked(username, uuid)));
	}

	private RevokedToken revoked(String username, String uuid) {
		return new RevokedToken(null, username, uuid, LocalDateTime.now());
	}

	private String uuidOf(String token) {
		return parseClaims(token).get(JwtUtils.UUID, String.class);
	}

	private Claims parseClaims(String token) {
		return Jwts.parser().verifyWith(signingKey()).build().parseSignedClaims(token).getPayload();
	}

	@SuppressWarnings("unchecked")
	private Collection<Map<String, String>> authClaim(String token) {
		return (Collection<Map<String, String>>) parseClaims(token).get(JwtUtils.TOKENAUTHKEY);
	}

	private List<String> authorityNames(Authentication authentication) {
		return authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
	}

	private SecretKey signingKey() {
		return Keys.hmacShaKeyFor(Base64.getUrlDecoder().decode(SECRET));
	}

	private String wrongKeyToken() {
		SecretKey otherKey = Keys.hmacShaKeyFor(
				"abcdefghijklmnopqrstuvwxyz012345".getBytes(StandardCharsets.UTF_8));
		return Jwts.builder().subject(USERNAME).claim(JwtUtils.UUID, UUID.randomUUID().toString())
				.claim(JwtUtils.TOKENAUTHKEY, List.of(Map.of(JwtUtils.AUTHORITY, Role.USERS.name())))
				.issuedAt(new Date()).expiration(new Date(System.currentTimeMillis() + VALIDITY_IN_MILLISECONDS))
				.signWith(otherKey, Jwts.SIG.HS256).compact();
	}

	private String tamperedToken() {
		String[] parts = createValidToken().split("\\.");
		char firstChar = parts[1].charAt(0);
		parts[1] = (firstChar == 'e' ? 'f' : 'e') + parts[1].substring(1);
		return String.join(".", parts);
	}

	private String customToken(String subject, String uuid, Object authorities) {
		Date issuedAt = new Date();
		Date expiration = new Date(issuedAt.getTime() + VALIDITY_IN_MILLISECONDS);
		return customToken(subject, uuid, authorities, issuedAt, expiration);
	}

	private String customToken(String subject, String uuid, Object authorities, Date issuedAt, Date expiration) {
		var builder = Jwts.builder().issuedAt(issuedAt).expiration(expiration);
		if (subject != null) {
			builder.subject(subject);
		}
		if (uuid != null) {
			builder.claim(JwtUtils.UUID, uuid);
		}
		if (authorities != null) {
			builder.claim(JwtUtils.TOKENAUTHKEY, authorities);
		}
		return builder.signWith(signingKey(), Jwts.SIG.HS256).compact();
	}
}

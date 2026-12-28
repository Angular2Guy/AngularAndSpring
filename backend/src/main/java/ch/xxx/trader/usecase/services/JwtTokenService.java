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

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import javax.crypto.SecretKey;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import ch.xxx.trader.domain.common.JwtUtils;
import ch.xxx.trader.domain.common.Role;
import ch.xxx.trader.domain.exceptions.AuthenticationException;
import ch.xxx.trader.domain.exceptions.JwtTokenValidationException;
import ch.xxx.trader.domain.model.entity.RevokedToken;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;

@Component
public class JwtTokenService {
	private static final Logger LOG = LoggerFactory.getLogger(JwtTokenService.class);
	@Value("${security.jwt.token.secret-key}")
	private String secretKey;

	@Value("${security.jwt.token.expire-length}")
	private long validityInMilliseconds; // 24h

	private final List<UserNameUuid> loggedOutUsers = new CopyOnWriteArrayList<>();

	public record UserNameUuid(String userName, String uuid) {
	}

	private SecretKey jwtTokenKey;

	@PostConstruct
	public void init() {
		this.jwtTokenKey = Keys
				.hmacShaKeyFor(Base64.getUrlDecoder().decode(secretKey.getBytes(StandardCharsets.ISO_8859_1)));
	}

	public void updateLoggedOutUsers(List<RevokedToken> users) {
		this.loggedOutUsers.clear();
		this.loggedOutUsers
				.addAll(users.stream().map(myUser -> new UserNameUuid(myUser.getName(), myUser.getUuid())).toList());
		LOG.info("updateLoggedOutUsers: {}", this.loggedOutUsers.size());
	}

	public String createToken(String username, List<Role> roles) {
		List<SimpleGrantedAuthority> authorities = Optional.ofNullable(roles).stream()
				.flatMap(Collection::stream)
				.filter(Objects::nonNull)
				.map(role -> new SimpleGrantedAuthority(role.getAuthority()))
				.collect(Collectors.toList());
		Claims claims = Jwts.claims().subject(username)
				.add(JwtUtils.TOKENAUTHKEY, authorities)
				.add(JwtUtils.TOKENLASTMSGKEY, new Date().getTime())
				.add(JwtUtils.UUID, UUID.randomUUID().toString()).build();
		Date now = new Date();
		Date validity = new Date(now.getTime() + validityInMilliseconds);

		return Jwts.builder().claims(claims).issuedAt(now).expiration(validity)
				.signWith(this.jwtTokenKey, Jwts.SIG.HS256).compact();
	}

	public Optional<Jws<Claims>> getClaims(Optional<String> token) {
		if (!token.isPresent()) {
			return Optional.empty();
		}
		return Optional.of(Jwts.parser().verifyWith(this.jwtTokenKey).build().parseSignedClaims(token.get()));
	}

	public UsernamePasswordAuthenticationToken getUserAuthenticationToken(String token) {
		if (this.getAuthorities(token).stream().anyMatch(role -> role.equals(Role.GUEST))) {
			return new UsernamePasswordAuthenticationToken(this.getUsername(token), null);
		}
		return new UsernamePasswordAuthenticationToken(this.getUsername(token), "", this.getAuthorities(token));
	}

	@SuppressWarnings("unchecked")
	public Collection<Role> getAuthorities(String token) {
        Collection<Role> roles = new LinkedList<>(Arrays.asList(Role.values()));
		Collection<Map<String, String>> rolestrs = (Collection<Map<String, String>>) Jwts.parser()
				.verifyWith(this.jwtTokenKey).build().parseSignedClaims(token).getPayload().get(JwtUtils.TOKENAUTHKEY);
		return rolestrs.stream().map(str -> roles.stream()
				.filter(r -> r.name().equals(str.getOrDefault(JwtUtils.AUTHORITY, ""))).findFirst().orElse(Role.GUEST))
				.collect(Collectors.toList());
	}

	public Authentication getAuthentication(String token) {
		if (this.getAuthorities(token).stream().anyMatch(role -> role.equals(Role.GUEST))) {
			return new UsernamePasswordAuthenticationToken(this.getUsername(token), null);
		}
		return new UsernamePasswordAuthenticationToken(this.getUsername(token), "", this.getAuthorities(token));
	}
	
	public String getUsername(String token) {
		return Jwts.parser().verifyWith(this.jwtTokenKey).build().parseSignedClaims(token).getPayload()
				.getSubject();
	}

	public String getUuid(String token) {
		if (!this.validateToken(token)) {
			throw new AuthenticationException("Invalid JWT token");
		}
		return Jwts.parser().verifyWith(this.jwtTokenKey).build().parseSignedClaims(token).getPayload()
				.get(JwtUtils.UUID, String.class);
	}

	public String refreshToken(String token) {
		if (!this.validateToken(token)) {
			throw new AuthenticationException("Invalid JWT token");
		}
		Optional<Jws<Claims>> claimsOpt = this.getClaims(Optional.of(token));
		if (claimsOpt.isEmpty()) {
			throw new AuthenticationException("Invalid token claims");
		}
		Claims claims = claimsOpt.get().getPayload();
		String newToken = Jwts.builder().claims(claims).issuedAt(new Date())
				.expiration(new Date(Instant.now().toEpochMilli() + validityInMilliseconds))
				.signWith(this.jwtTokenKey, Jwts.SIG.HS256).compact();
		return newToken;
	}

	public String resolveToken(HttpServletRequest req) {
		String bearerToken = req.getHeader("Authorization");
		if (bearerToken != null && bearerToken.startsWith("Bearer ")) {
			return bearerToken.substring(7, bearerToken.length());
		}
		return null;
	}

	public Optional<String> resolveToken(String bearerToken) {
		if (bearerToken != null && bearerToken.startsWith(JwtUtils.BEARER)) {
			return Optional.of(bearerToken.substring(7, bearerToken.length()));
		}
		return Optional.empty();
	}

	public boolean validateToken(String token) {
		try {
			Jws<Claims> claimsJws = Jwts.parser().verifyWith(this.jwtTokenKey).build().parseSignedClaims(token);
			String subject = Optional.ofNullable(claimsJws.getPayload().getSubject())
					.orElseThrow(() -> new AuthenticationException("Invalid JWT token"));
			String uuid = Optional.ofNullable(claimsJws.getPayload().get(JwtUtils.UUID, String.class))
					.orElseThrow(() -> new AuthenticationException("Invalid JWT token"));
			// LOG.info("Subject: {}, Uuid: {}, LoggedOutUsers: {}", subject, uuid,
			// JwtTokenService.loggedOutUsers.size());
			return this.loggedOutUsers.stream().noneMatch(
					myUserName -> subject.equalsIgnoreCase(myUserName.userName()) && uuid.equals(myUserName.uuid()));
		} catch (JwtException | IllegalArgumentException e) {
			throw new JwtTokenValidationException("Expired or invalid JWT token", e);
		}
	}

}

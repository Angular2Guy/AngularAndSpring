/**
 *    Copyright 2019 Sven Loesekann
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
package ch.xxx.trader.domain.common;

import java.util.Date;
import java.util.Map;
import java.util.Optional;

import javax.crypto.SecretKey;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;

public class JwtUtils {
	public static final String AUTHORIZATION = HttpHeaders.AUTHORIZATION.toLowerCase();
	public static final String TOKENAUTHKEY = "auth";
	public static final String TOKENLASTMSGKEY = "lastmsg";
	public static final String BEARER = "Bearer ";
	public static final String AUTHORITY = "authority";
	public static final String UUID = "uuid";
	public record TokenSubjectRole(String subject, String role) {}

	public static Optional<String> extractToken(Map<String,String> headers) {
		String authStr = headers.get(AUTHORIZATION);
		return extractToken(Optional.ofNullable(authStr));
	}

	private static Optional<String> extractToken(Optional<String> authStr) {
		var result = authStr.stream().filter(token -> token.startsWith(BEARER)).map(token -> token.substring(7)).findFirst();
		return result;
	}

	public static Optional<String> resolveToken(String bearerToken) {
		var result = Optional.ofNullable(bearerToken).stream().filter(token -> token.startsWith(BEARER))
				.map(token -> token.substring(7, token.length())).findFirst();
		return result;
	}
	
	public static Optional<Jws<Claims>> getClaims(Optional<String> token, SecretKey jwtTokenKey) {
		var result = token.stream().map(myToken -> Jwts.parser().verifyWith(jwtTokenKey).build().parseSignedClaims(myToken)).findFirst();
		return result;
	}
	
	public static String getTokenRoles(Map<String,String> headers, SecretKey jwtTokenKey) {
		Optional<String> tokenStr = extractToken(headers);
		Optional<Jws<Claims>> claims = JwtUtils.getClaims(tokenStr, jwtTokenKey);
		if (claims.isPresent() && new Date().before(claims.get().getPayload().getExpiration())) {
			return claims.get().getPayload().get(TOKENAUTHKEY).toString();
		}
		return "";
	}

	public static TokenSubjectRole getTokenUserRoles(Map<String,String> headers,
			SecretKey jwtTokenKey) {
		Optional<String> tokenStr = extractToken(headers);
		Optional<Jws<Claims>> claims = JwtUtils.getClaims(tokenStr, jwtTokenKey);
		if (claims.isPresent() && new Date().before(claims.get().getPayload().getExpiration())) {
			return new TokenSubjectRole(claims.get().getPayload().getSubject(),
					claims.get().getPayload().get(TOKENAUTHKEY).toString());
		}
		return new TokenSubjectRole(null, null);
	}

	public static boolean checkToken(HttpServletRequest request, SecretKey jwtTokenKey) {
		Optional<String> tokenStr = JwtUtils
				.extractToken(Optional.ofNullable(request.getHeader(JwtUtils.AUTHORIZATION)));
		Optional<Jws<Claims>> claims = JwtUtils.getClaims(tokenStr, jwtTokenKey);
		if (claims.isPresent() && new Date().before(claims.get().getPayload().getExpiration())
				&& claims.get().getPayload().get(TOKENAUTHKEY).toString().contains(Role.USERS.name())
				&& !claims.get().getPayload().get(TOKENAUTHKEY).toString().contains(Role.GUEST.name())) {
			return true;
		}
		return false;
	}
}

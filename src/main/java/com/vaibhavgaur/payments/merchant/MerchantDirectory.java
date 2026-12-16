package com.vaibhavgaur.payments.merchant;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Maps the OAuth client in an access token to the merchant it acts for. The token is the only source of
 * the merchant id: no request can name another merchant.
 */
@Component
public class MerchantDirectory {

	private final JdbcClient jdbc;

	private final Map<String, Long> byClient = new ConcurrentHashMap<>();

	public MerchantDirectory(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public long merchantOf(Jwt token) {
		// Cognito access tokens carry client_id; Spring Authorization Server puts the client in sub.
		String client = Optional.ofNullable(token.getClaimAsString("client_id")).orElse(token.getSubject());
		Long id = byClient.computeIfAbsent(client, c -> jdbc.sql("select id from merchants where oauth_client_id = ?")
			.param(c)
			.query(Long.class)
			.optional()
			.orElse(null));
		if (id == null) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN, "No merchant is linked to this client");
		}
		return id;
	}

}

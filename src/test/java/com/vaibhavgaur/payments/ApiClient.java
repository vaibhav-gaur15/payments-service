package com.vaibhavgaur.payments;

import com.vaibhavgaur.payments.security.SecurityConfig;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Calls the API as an OAuth client of a merchant, the way MockMvc's jwt() support fakes a validated token. */
public record ApiClient(MockMvc mvc, JsonMapper json, String clientId, String... scopes) {

	public record Response(int status, JsonNode body, String replayed) {

		public String text(String field) {
			return body.path(field).asString();
		}

	}

	public static ApiClient merchant(MockMvc mvc, JsonMapper json, String clientId) {
		return new ApiClient(mvc, json, clientId, SecurityConfig.WRITE, SecurityConfig.READ);
	}

	RequestPostProcessor token() {
		SimpleGrantedAuthority[] authorities = java.util.Arrays.stream(scopes)
			.map(SimpleGrantedAuthority::new)
			.toArray(SimpleGrantedAuthority[]::new);
		return jwt().jwt(j -> j.subject(clientId).claim("client_id", clientId)).authorities(authorities);
	}

	public Response pay(String key, long amountMinor) {
		return call(post("/v1/payments").header("Idempotency-Key", key)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"amountMinor\":" + amountMinor + ",\"currency\":\"INR\"}"));
	}

	public Response refund(String paymentId, String key, long amountMinor) {
		return call(post("/v1/payments/" + paymentId + "/refunds").header("Idempotency-Key", key)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"amountMinor\":" + amountMinor + "}"));
	}

	public Response payment(String id) {
		return call(get("/v1/payments/" + id));
	}

	public Response graphql(String query) {
		return call(post("/graphql").contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(java.util.Map.of("query", query))));
	}

	public Response call(MockHttpServletRequestBuilder request) {
		try {
			MvcResult r = mvc.perform(request.with(token())).andReturn();
			if (r.getRequest().isAsyncStarted()) { // GraphQL over HTTP answers asynchronously
				r = mvc.perform(asyncDispatch(r)).andReturn();
			}
			String body = r.getResponse().getContentAsString();
			return new Response(r.getResponse().getStatus(), body.isEmpty() ? json.nullNode() : json.readTree(body),
					r.getResponse().getHeader("Idempotent-Replayed"));
		}
		catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}

}

package com.santhoshbalaguru.aiassistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Calls the AI service. Blocking; ChatView runs it on a background thread. */
public final class AssistantClient {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final HttpClient HTTP = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(10)).build();

	private AssistantClient() {
	}

	public record Reply(String conversationId, String answer) {
	}
	
	public static Reply ask(String question, String conversationId) throws IOException, InterruptedException {
		String base = System.getProperty("aiassistant.url", "http://localhost:8081");
		var node = MAPPER.createObjectNode().put("message", question);
		if (conversationId != null)
			node.put("conversationId", conversationId);
		String body = node.toString();

		HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/v1/chat"))
				.timeout(Duration.ofSeconds(60))
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + token())
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();

		HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
		if (res.statusCode() / 100 != 2)
			throw new IOException("service answered HTTP " + res.statusCode());
		JsonNode json = MAPPER.readTree(res.body());
		return new Reply(json.path("conversationId").asText(null), json.path("answer").asText("(empty answer)"));
	}

	/** Dev stopgap only: the service needs the user's iDempiere role-scoped token. */
	private static String token() {
		return System.getProperty("aiassistant.token", "");
	}
}
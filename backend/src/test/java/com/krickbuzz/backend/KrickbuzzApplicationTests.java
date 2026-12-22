package com.krickbuzz.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class KrickbuzzApplicationTests {

	@LocalServerPort
	int port;

	@Test
	void springDataSourceExecutesSelectOne(@Autowired DataSource dataSource) {
		var jdbc = new JdbcTemplate(dataSource);
		assertEquals("krikbuzz", jdbc.queryForObject("SELECT current_database()", String.class));
		assertEquals(1, jdbc.queryForObject("SELECT 1", Integer.class));
	}

	@Test
	void healthReturnsExactJson() throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/health"))
				.timeout(Duration.ofSeconds(10))
				.GET()
				.build();

		try (var client = HttpClient.newHttpClient()) {
			var response = client.send(request, HttpResponse.BodyHandlers.ofString());
			assertEquals(200, response.statusCode());
			assertEquals("{\"status\":\"ok\"}", response.body());
		}
	}

}

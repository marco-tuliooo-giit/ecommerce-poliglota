package br.edu.senai.ecommerce;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;


@Service
public class SemanticService implements ApplicationRunner {
    private static final Logger LOG = LoggerFactory.getLogger(SemanticService.class);
    private static final String COLLECTION = "/collections/produtos_v1";
    private static final int DIM = 384;
    private final JdbcTemplate jdbc;
    private final RestClient qdrant;
    private final RestClient embeddings;
    private volatile boolean ready;

    public SemanticService(JdbcTemplate jdbc, @Value("${app.qdrant-url}") String qdrantUrl,
                           @Value("${app.embeddings-url}") String embeddingsUrl) {
        this.jdbc = jdbc;
        this.qdrant = client(qdrantUrl);
        this.embeddings = client(embeddingsUrl);
    }

    private static RestClient client(String url) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(120));
        return RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    public boolean ready() { return ready; }

    private JsonNode vectors(List<String> texts) {
        JsonNode response = embeddings.post().uri("/embed")
            .body(Map.of("texts", texts)).retrieve().body(JsonNode.class);
        if (response == null) throw new IllegalStateException("Serviço de embeddings sem resposta");
        JsonNode vectors = response.path("vectors");
        if (!vectors.isArray() || vectors.size() != texts.size()) throw new IllegalStateException("Vetores inválidos");
        for (JsonNode v : vectors)
            if (!v.isArray() || v.size() != DIM) throw new IllegalStateException("Dimensão incorreta");
        return vectors;
    }

    @Override
    public void run(ApplicationArguments arguments) throws Exception {
        for (int attempt = 1; attempt <= 30; attempt++) {
            try {
                index();
                ready = true;
                LOG.info("Catálogo vetorial pronto");
                return;
            } catch (Exception e) {
                LOG.warn("Indexação tentativa {}: {}", attempt, e.getMessage());
                if (attempt == 30) throw e;
                Thread.sleep(3000);
            }
        }
    }

    private void index() {
        try {
            qdrant.get().uri(COLLECTION).retrieve().toBodilessEntity();
        } catch (HttpClientErrorException.NotFound e) {
            qdrant.put().uri(COLLECTION).body(Map.of("vectors", Map.of("size", DIM, "distance", "Cosine")))
                .retrieve().toBodilessEntity();
        }
        var products = jdbc.queryForList("SELECT id, nome, descricao, categoria FROM produtos ORDER BY id");
        for (int start = 0; start < products.size(); start += 32) {
            var batch = products.subList(start, Math.min(start + 32, products.size()));
            var texts = batch.stream().map(p -> p.get("descricao").toString()).toList();
            JsonNode embedded = vectors(texts);
            List<Map<String, Object>> points = new ArrayList<>();
            for (int i = 0; i < batch.size(); i++) {
                var p = batch.get(i);
                points.add(Map.of("id", p.get("id"), "vector", embedded.get(i), "payload", p));
            }
            qdrant.put().uri(COLLECTION + "/points?wait=true")
                .body(Map.of("points", points)).retrieve().toBodilessEntity();
        }
    }

    public List<Map<String, Object>> search(String query) {
        if (query == null || query.isBlank() || query.length() > 1000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Consulta de 1 a 1000 caracteres");
        if (!ready) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Índice ainda não pronto");
        JsonNode vector = vectors(List.of(query)).get(0);
        JsonNode response = qdrant.post().uri(COLLECTION + "/points/query")
            .body(Map.of("query", vector, "limit", 3, "with_payload", true))
            .retrieve().body(JsonNode.class);
        if (response == null || !response.path("result").path("points").isArray())
            throw new IllegalStateException("Resposta indevida do Qdrant");
        List<Map<String,Object>> results = new ArrayList<>();
        for (JsonNode point : response.path("result").path("points")) {
            JsonNode p = point.path("payload");
            results.add(Map.of("id", point.path("id").asLong(), "nome", p.path("nome").asText(),
                "descricao", p.path("descricao").asText(), "categoria", p.path("categoria").asText(),
                "similaridade", point.path("score").asDouble()));
        }
        return results;
    }
}

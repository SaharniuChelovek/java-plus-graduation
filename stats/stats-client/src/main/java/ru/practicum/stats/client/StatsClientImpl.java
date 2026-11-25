package ru.practicum.stats.client;

import org.springframework.cloud.client.discovery.DiscoveryClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import ru.practicum.stats.dto.EndpointHitDto;
import ru.practicum.stats.dto.ViewStatsDto;

import java.net.URI;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Slf4j
@Component
public class StatsClientImpl implements StatsClient {
    private final RestClient restClient;
    private final DiscoveryClient discoveryClient;

    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final String HIT = "/hit";
    private static final String STATS = "/stats";
    private static final String STATS_SERVICE_ID = "stats-server"; // = spring.application.name

    public StatsClientImpl(DiscoveryClient discoveryClient) {
        this.discoveryClient = discoveryClient;
        this.restClient = RestClient.builder()
                .requestFactory(new HttpComponentsClientHttpRequestFactory())
                .defaultHeader("Content-Type", "application/json")
                .build(); // baseUrl больше не нужен
    }

    private URI getStatsServerUri() {
        return discoveryClient.getInstances(STATS_SERVICE_ID).stream()
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "Сервис " + STATS_SERVICE_ID + " не найден в Eureka"))
                .getUri();
    }

    @Override
    public void hit(EndpointHitDto hitDto) {
        try {
            restClient.post()
                    .uri(getStatsServerUri().resolve(HIT))
                    .body(hitDto)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            log.error("Не удалось отправить статистику для uri: {}. Ошибка: {}",
                    hitDto.getUri(), e.getMessage());
        }
    }

    @Override
    public List<ViewStatsDto> getStats(LocalDateTime start, LocalDateTime end,
                                       List<String> uris, Boolean unique) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUri(getStatsServerUri())
                .path(STATS)
                .queryParam("start", start.format(FORMATTER))
                .queryParam("end", end.format(FORMATTER));

        if (uris != null && !uris.isEmpty()) {
            builder.queryParam("uris", uris.toArray());
        }
        if (unique != null) {
            builder.queryParam("unique", unique);
        }
        //тут немного переписан блок с uri(раньше тут был uribuilder
        return restClient.get()
                .uri(builder.encode().build().toUri())
                .retrieve()
                // Перехват ответа ошибки и проброс нового исключения для дальнейшей обработке в мэйне
                .onStatus(HttpStatusCode::is4xxClientError, (request, response) -> {
                    log.error("Ошибка запроса статистики (4xx): {}", response.getStatusCode());
                    throw new IllegalArgumentException("Некорректный интервал дат для сбора статистики");
                })
                // Перехват ответа ошибки и проброс нового исключения для дальнейшей обработке в мэйне
                .onStatus(HttpStatusCode::is5xxServerError, (request, response) -> {
                    log.error("Сервер статистики недоступен (5xx): {}", response.getStatusCode());
                    throw new IllegalStateException("Сервер статистики временно недоступен");
                })
                .body(new ParameterizedTypeReference<List<ViewStatsDto>>() {
                });
    }
}

package ru.practicum.stats.client;

import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.retry.backoff.FixedBackOffPolicy;
import org.springframework.retry.policy.SimpleRetryPolicy;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import ru.practicum.stats.dto.EndpointHitDto;
import ru.practicum.stats.dto.ViewStatsDto;
import ru.practicum.stats.exception.StatsServerUnavailable;

import java.net.URI;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Slf4j
@Component
public class StatsClientImpl implements StatsClient {
    private final RestClient restClient;
    private final DiscoveryClient discoveryClient;
    private final RetryTemplate retryTemplate;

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

        this.retryTemplate = new RetryTemplate();
        FixedBackOffPolicy backOff = new FixedBackOffPolicy();
        backOff.setBackOffPeriod(3000L);
        retryTemplate.setBackOffPolicy(backOff);
        SimpleRetryPolicy retryPolicy = new SimpleRetryPolicy();
        retryPolicy.setMaxAttempts(3);
        retryTemplate.setRetryPolicy(retryPolicy);

    }

    private URI makeUri(String path) {
        ServiceInstance instance = retryTemplate.execute(ctx -> getInstance());
        return URI.create("http://" + instance.getHost() + ":" + instance.getPort() + path);
    }

    private ServiceInstance getInstance() {
        try {
            return discoveryClient.getInstances(STATS_SERVICE_ID).getFirst();
        } catch (Exception e) {
            throw new StatsServerUnavailable(
                    "Ошибка обнаружения адреса сервиса статистики с id: " + STATS_SERVICE_ID, e);
        }
    }

    @Override
    public void hit(EndpointHitDto hitDto) {
        try {
            restClient.post()
                    .uri(makeUri(HIT))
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
        UriComponentsBuilder builder = UriComponentsBuilder.fromUri(makeUri(STATS))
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
                    log.error("Ошибка запроса статистики (4xx): {} {}", response.getStatusCode(), request.getURI());
                    throw new IllegalArgumentException("Некорректный интервал дат для сбора статистики");
                })
                // Перехват ответа ошибки и проброс нового исключения для дальнейшей обработке в мэйне
                .onStatus(HttpStatusCode::is5xxServerError, (request, response) -> {
                    log.error("Сервер статистики недоступен (5xx): {} {}", response.getStatusCode(), request.getURI());
                    throw new IllegalStateException("Сервер статистики временно недоступен");
                })
                .body(new ParameterizedTypeReference<List<ViewStatsDto>>() {
                });
    }
}

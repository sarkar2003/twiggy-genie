package com.twiggy.context;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.twiggy.profile.City;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class WeatherContextService {
    private final RestClient restClient;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, CachedWeather> cache = new ConcurrentHashMap<>();

    public WeatherContextService() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2_000);
        factory.setReadTimeout(2_000);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    private record CachedWeather(double tempC, int weatherCode, boolean isRainy, String condition, Instant fetchedAt) {}

    public record ContextSuggestion(
            String city,
            String mealSlot,
            double tempC,
            String weatherCondition,
            String vibePrompt,
            List<String> quickPrompts
    ) {}

    public ContextSuggestion forCity(String cityName) {
        City city = City.parse(cityName);
        CachedWeather w = cache.compute(city.name(), (k, old) ->
                (old != null && old.fetchedAt().isAfter(Instant.now().minus(Duration.ofMinutes(30))))
                        ? old : fetchOpenMeteo(city)
        );
        int hourIst = ZonedDateTime.now(ZoneId.of("Asia/Kolkata")).getHour();
        String mealSlot = hourIst < 11 ? "breakfast"
                : hourIst < 16 ? "lunch"
                : hourIst < 19 ? "evening_snacks"
                : hourIst < 23 ? "dinner"
                : "late_night";

        String vibe;
        List<String> chips;
        if (w.isRainy()) {
            vibe = "Rainy (" + w.tempC() + "C) — great for hot comfort food, spicy biryani, soup, or chaat";
            chips = List.of("Hot spicy comfort food under 350", "Rainy evening chaat snacks", "Warm soup or biryani");
        } else if (w.tempC() >= 32.0) {
            vibe = "Hot (" + w.tempC() + "C) — great for light South Indian meals, salads, or chilled desserts";
            chips = List.of("Light meal under 300", "Sweet dessert under 200", "Fast South Indian delivery");
        } else {
            vibe = "Pleasant (" + w.tempC() + "C) during " + mealSlot.replace('_', ' ');
            chips = switch (mealSlot) {
                case "breakfast" -> List.of("Quick South Indian breakfast", "Light dosa under 300", "Healthy breakfast bowl");
                case "lunch" -> List.of("Filling lunch under 350", "Quick biryani in 30 mins", "Light Jain lunch");
                case "evening_snacks" -> List.of("Evening street food chaat", "Dessert under 150", "Spicy snacks under 250");
                default -> List.of("Dinner under 400", "Spicy North Indian dinner", "Bhai kuch veg dinner mangwa de");
            };
        }
        return new ContextSuggestion(city.name(), mealSlot, w.tempC(), w.condition(), vibe, chips);
    }

    private CachedWeather fetchOpenMeteo(City city) {
        try {
            String url = String.format(
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code",
                    city.lat(), city.lng()
            );
            String body = restClient.get().uri(url).retrieve().body(String.class);
            JsonNode current = mapper.readTree(body).path("current");
            double temp = current.path("temperature_2m").asDouble(27.0);
            int code = current.path("weather_code").asInt(0);
            boolean rainy = (code >= 51 && code <= 67) || (code >= 80 && code <= 99);
            String cond = rainy ? "Rainy" : (code <= 3 ? "Clear/Partly Cloudy" : "Cloudy");
            return new CachedWeather(temp, code, rainy, cond, Instant.now());
        } catch (Exception e) {
            // Fast 2s timeout fallback so weather never stalls chat or UI startup
            return new CachedWeather(27.0, 0, false, "Clear", Instant.now());
        }
    }
}

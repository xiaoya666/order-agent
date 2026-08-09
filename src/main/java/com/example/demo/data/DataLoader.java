package com.example.demo.data;

import com.example.demo.model.Order;
import com.example.demo.model.Reference.AddressRisk;
import com.example.demo.model.Reference.AssetSpec;
import com.example.demo.model.Reference.Customer;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 把可信参考数据与异构订单队列加载成类型化对象。所有 JSON 处理都走同一个配置好的
 * {@link ObjectMapper}（snake_case 线上字段名、ISO-8601 时刻、容忍未知字段），
 * 保证各处解析行为一致。
 */
public final class DataLoader {

    private static final ObjectMapper MAPPER = buildMapper();

    private DataLoader() {
    }

    /** 共享 mapper，读取参考数据与输出审计记录时复用。 */
    public static ObjectMapper mapper() {
        return MAPPER;
    }

    private static ObjectMapper buildMapper() {
        return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    /** 从 {@code dir} 读取四个权威来源，打包成一个 bundle。 */
    public static ReferenceData loadReferenceData(Path dir) {
        Map<String, Customer> customers =
                read(dir.resolve("customers.json"), new TypeReference<>() {});
        Map<String, Map<String, AssetSpec>> assets =
                read(dir.resolve("assets.json"), new TypeReference<>() {});
        Map<String, AddressRisk> addressRisk =
                read(dir.resolve("address_risk.json"), new TypeReference<>() {});
        Map<String, BigDecimal> rates =
                read(dir.resolve("reference_rates.json"), new TypeReference<>() {});
        return new ReferenceData(customers, assets, addressRisk, rates);
    }

    /** 读取 JSONL 队列：每个非空行一个订单，保持原顺序。 */
    public static List<Order> loadOrders(Path ordersFile) {
        List<Order> orders = new ArrayList<>();
        try (Stream<String> lines = Files.lines(ordersFile)) {
            lines.filter(line -> !line.isBlank()).forEach(line -> {
                try {
                    orders.add(MAPPER.readValue(line, Order.class));
                } catch (IOException e) {
                    throw new UncheckedIOException("Malformed order line: " + line, e);
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read orders file: " + ordersFile, e);
        }
        return orders;
    }

    private static <T> T read(Path file, TypeReference<T> type) {
        try {
            return MAPPER.readValue(Files.readAllBytes(file), type);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read reference file: " + file, e);
        }
    }
}

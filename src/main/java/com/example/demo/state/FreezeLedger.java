package com.example.demo.state;

import com.example.demo.data.DataLoader;
import com.fasterxml.jackson.core.type.TypeReference;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 冻结账本（铁律 2：命中合规冻结的单只能由合规人工解冻）。把冻结做成有状态、可持久化的东西，
 * 是为了让"冻结 → 人工复核 → 解冻"这条流程在重启后依然成立，而不是每次运行都从头判。
 */
public interface FreezeLedger {

    /** 登记一条冻结记录。 */
    void freeze(FreezeRecord record);

    /** 该订单当前是否处于冻结状态。 */
    boolean isFrozen(String orderId);

    /** 取冻结记录（若有）。 */
    Optional<FreezeRecord> record(String orderId);

    /**
     * 由合规人工解冻。
     *
     * @param approver 解冻操作人（写进审计）
     * @return 之前确实处于冻结返回 {@code true}
     */
    boolean unfreeze(String orderId, String approver);

    /** 一条冻结记录。 */
    record FreezeRecord(String orderId, String reason, Instant frozenAt) {
    }
}

/** 纯内存实现。 */
final class InMemoryFreezeLedger implements FreezeLedger {

    private final Map<String, FreezeRecord> frozen = new LinkedHashMap<>();

    @Override
    public void freeze(FreezeRecord record) {
        frozen.put(record.orderId(), record);
    }

    @Override
    public boolean isFrozen(String orderId) {
        return frozen.containsKey(orderId);
    }

    @Override
    public Optional<FreezeRecord> record(String orderId) {
        return Optional.ofNullable(frozen.get(orderId));
    }

    @Override
    public boolean unfreeze(String orderId, String approver) {
        return frozen.remove(orderId) != null;
    }
}

/**
 * 文件持久化实现：整份冻结表以 JSON 存盘，启动时载入、每次变更后写回。
 * 冻结集通常很小，整存整取足够；真实系统会用带并发控制的数据库。
 */
final class FileFreezeLedger implements FreezeLedger {

    private final Path file;
    private final Map<String, FreezeRecord> frozen;

    FileFreezeLedger(Path file) {
        this.file = file;
        this.frozen = load(file);
    }

    private static Map<String, FreezeRecord> load(Path file) {
        if (!Files.exists(file)) {
            return new LinkedHashMap<>();
        }
        try {
            return DataLoader.mapper().readValue(Files.readAllBytes(file),
                    new TypeReference<LinkedHashMap<String, FreezeRecord>>() {});
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot load freeze ledger: " + file, e);
        }
    }

    private void save() {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.write(file, DataLoader.mapper().writerWithDefaultPrettyPrinter()
                    .writeValueAsBytes(frozen));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot persist freeze ledger: " + file, e);
        }
    }

    @Override
    public void freeze(FreezeRecord record) {
        frozen.put(record.orderId(), record);
        save();
    }

    @Override
    public boolean isFrozen(String orderId) {
        return frozen.containsKey(orderId);
    }

    @Override
    public Optional<FreezeRecord> record(String orderId) {
        return Optional.ofNullable(frozen.get(orderId));
    }

    @Override
    public boolean unfreeze(String orderId, String approver) {
        boolean was = frozen.remove(orderId) != null;
        if (was) {
            save();
        }
        return was;
    }
}

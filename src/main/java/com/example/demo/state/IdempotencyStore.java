package com.example.demo.state;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Set;

/**
 * 已消费链上交易的账本（铁律 3：每笔 tx 只处理一次）。抽象成接口，是为了让"跨运行 / 跨进程"
 * 的持久化实现可以替换掉纯内存实现——真实系统重启后，重复的 tx 仍不能被当成新钱。
 */
public interface IdempotencyStore {

    /**
     * 把 {@code txHash} 登记为已消费。
     *
     * @return 首次登记返回 {@code true}（可继续处理）；已登记过返回 {@code false}（重复 → 拒绝）
     */
    boolean claim(String txHash);
}

/** 纯内存实现：单次运行内有效，评测与单批处理用它，确定、无副作用。 */
final class InMemoryIdempotencyStore implements IdempotencyStore {

    private final Set<String> seen = new HashSet<>();

    @Override
    public boolean claim(String txHash) {
        return seen.add(txHash);
    }
}

/**
 * 文件持久化实现：启动时把历史已见 tx 读进内存，claim 时同步追加到文件。
 * 这样进程重启、跨批次也能保证"同一笔 tx 只处理一次"。单线程批处理够用；
 * 并发 / 多进程需换成原子存储（DB 唯一约束、Redis SETNX 等）。
 */
final class FileIdempotencyStore implements IdempotencyStore {

    private final Path file;
    private final Set<String> seen = new HashSet<>();

    FileIdempotencyStore(Path file) {
        this.file = file;
        load();
    }

    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) {
                    seen.add(line.strip());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot load idempotency ledger: " + file, e);
        }
    }

    @Override
    public synchronized boolean claim(String txHash) {
        if (!seen.add(txHash)) {
            return false;
        }
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, txHash + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot persist claimed tx: " + txHash, e);
        }
        return true;
    }
}

package com.team.assistant.infrastructure;

import com.team.assistant.*;
import org.springframework.stereotype.Component;

import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/** Single-instance gate. A successful switch waits for in-flight transactions to finish. */
@Component
public class WriteGate {
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);
    private volatile boolean readOnly;

    public boolean readOnly() {
        return readOnly;
    }

    public void switchMode(Actor actor, boolean value) {
        if (!"ADM".equals(actor.role())) {
            throw new BusinessException("PERMISSION_DENIED", "仅管理员可以切换只读模式。");
        }
        set(value);
    }

    public void unavailable() {
        set(true);
    }

    private void set(boolean next) {
        lock.writeLock().lock();
        try {
            readOnly = next;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public static BusinessException refused() {
        return new BusinessException("READ_ONLY", "当前仅支持查询，请在恢复后重新提交操作。");
    }

    public <T> T write(Supplier<T> work) {
        lock.readLock().lock();
        try {
            if (readOnly) throw refused();
            return work.get();
        } finally {
            lock.readLock().unlock();
        }
    }
}

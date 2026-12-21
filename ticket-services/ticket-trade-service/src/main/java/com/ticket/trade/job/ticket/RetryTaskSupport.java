package com.ticket.trade.job.ticket;

import org.slf4j.Logger;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 定时重试任务的共同边界：扫描失败记录后结束这一段，单条失败记录后继续处理后续条目。
 */
final class RetryTaskSupport {

    private RetryTaskSupport() {
    }

    static <T> void scanAndProcess(Logger log, String scanFailureMessage, Supplier<List<T>> scanner,
                                   String itemFailureMessage, Function<T, ?> itemKey, Consumer<T> processor) {
        List<T> items;
        try {
            items = scanner.get();
        } catch (RuntimeException e) {
            log.error(scanFailureMessage, e);
            return;
        }
        for (T item : items) {
            try {
                processor.accept(item);
            } catch (RuntimeException e) {
                log.warn(itemFailureMessage, itemKey.apply(item), e);
            }
        }
    }
}
